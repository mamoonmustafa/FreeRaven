package app.freeraven.gallery

import app.freeraven.core.data.db.PhotoDao
import app.freeraven.core.data.db.PhotoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One indexed photo as search sees it. */
class IndexedPhoto(val id: Long, val vector: FloatArray?, val dateTaken: Long, val latitude: Double?, val longitude: Double?)

data class PhotoQuery(
    /** What is in the photo, e.g. "dog on a beach at sunset". */
    val description: String? = null,
    /** Words that must appear as text in the photo (receipts, signs, screenshots). */
    val textInImage: String? = null,
    val fromMillis: Long? = null,
    val toMillis: Long? = null,
    /** Only photos taken within [radiusKm] of this point. */
    val near: Pair<Double, Double>? = null,
    val radiusKm: Double = 25.0,
    val limit: Int = 12,
)

data class PhotoHit(val id: Long, val score: Float)

/** Pure ranking, kept apart from Android so it can be unit-tested. */
object PhotoRanking {
    /**
     * Scores every photo that passes the filters against [query] (if any), best first.
     * Keeps hits close to the best one ([margin]) and above [floor]; with no query vector,
     * newest first. [textMatches] limits results to photos whose text matched.
     */
    fun rank(
        photos: List<IndexedPhoto>, query: FloatArray?, q: PhotoQuery, textMatches: Set<Long>?,
        floor: Float, margin: Float = 0.08f,
    ): List<PhotoHit> {
        val passing = photos.filter { p ->
            (textMatches == null || p.id in textMatches) &&
                (q.fromMillis == null || p.dateTaken >= q.fromMillis) &&
                (q.toMillis == null || p.dateTaken < q.toMillis) &&
                (q.near == null || (p.latitude != null && p.longitude != null &&
                    km(q.near.first, q.near.second, p.latitude, p.longitude) <= q.radiusKm))
        }
        if (query == null) return passing.sortedByDescending { it.dateTaken }.take(q.limit).map { PhotoHit(it.id, 1f) }
        val scored = passing.mapNotNull { p -> p.vector?.let { PhotoHit(p.id, Vectors.dot(query, it)) } }.sortedByDescending { it.score }
        val best = scored.firstOrNull()?.score ?: return emptyList()
        if (best < floor) return emptyList()
        return scored.takeWhile { it.score >= maxOf(floor, best - margin) }.take(q.limit)
    }

    /** Great-circle distance in km. */
    fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = Math.toRadians(1.0)
        val a = sin((lat2 - lat1) * r / 2).pow(2) + cos(lat1 * r) * cos(lat2 * r) * sin((lon2 - lon1) * r / 2).pow(2)
        return 2 * 6371.0 * asin(sqrt(a))
    }
}

@Singleton
class GallerySearch @Inject constructor(
    private val dao: PhotoDao,
    private val encoders: PhotoEncoderFactory,
    private val indexer: PhotoIndexer,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) {
    private val lock = Mutex()
    private var cached: Pair<String, List<IndexedPhoto>>? = null
    private var cachedCount = -1

    sealed interface Outcome {
        data class Found(val photos: List<PhotoEntity>, val scores: Map<Long, Float>, val indexed: Int) : Outcome
        data class NotReady(val reason: String) : Outcome
    }

    /** Search by description and/or text in the image, or [example] (a photo to find similar ones). */
    suspend fun search(q: PhotoQuery, example: android.net.Uri? = null): Outcome = withContext(Dispatchers.Default) {
        if (!context.canReadPhotos()) return@withContext Outcome.NotReady("FreeRaven is no longer allowed to see photos. Allow it in Settings → Phone access.")
        val encoder = encoders.open() ?: return@withContext Outcome.NotReady("The photo search model is not downloaded (Settings → Models → Helpers).")
        encoder.use { enc ->
            val photos = photos(enc.modelId)
            if (photos.isEmpty()) return@withContext Outcome.NotReady("No photos are indexed yet. Photo search is off, or the first index is still running (Settings → Phone access).")
            val query: FloatArray? = when {
                example != null -> indexer.decode(example)?.let { b -> try { Vectors.normalise(enc.embedImage(b)) } finally { b.recycle() } }
                    ?: return@withContext Outcome.NotReady("That example photo could not be opened.")
                !q.description.isNullOrBlank() -> Vectors.normalise(enc.embedText(q.description))
                else -> null
            }
            val textMatches = q.textInImage?.takeIf { it.isNotBlank() }?.let { textIds(it) }
            // An example photo finds itself first; it is not a result.
            val hits = PhotoRanking.rank(photos, query, q.copy(limit = q.limit + 1), textMatches, floor = if (example != null) 0.6f else enc.minScore,
                margin = if (example != null) 0.15f else enc.scoreMargin)
                .filter { example == null || it.id.toString() != example.lastPathSegment }.take(q.limit)
            val rows = dao.byIds(hits.map { it.id }).associateBy { it.id }
            Outcome.Found(hits.mapNotNull { rows[it.id] }, hits.associate { it.id to it.score }, photos.size)
        }
    }

    /** Photos whose text contains every word (case-insensitive). */
    private suspend fun textIds(text: String): Set<Long> {
        val words = text.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }.take(4)
        if (words.isEmpty()) return emptySet()
        // Escaped so "%" or "_" in the user's words match themselves, not anything.
        return words.map { w -> dao.withText(w.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"), limit = 2000)
            .map { it.id }.toSet() }.reduce { a, b -> a intersect b }
    }

    private suspend fun photos(model: String): List<IndexedPhoto> = lock.withLock {
        val count = dao.countIndexed(model)
        cached?.takeIf { it.first == model && count == cachedCount }?.let { return it.second }
        val list = dao.vectors(model).map { IndexedPhoto(it.id, it.embedding?.let(Vectors::fromBytes), it.dateTaken, it.latitude, it.longitude) }
        cached = model to list
        cachedCount = count
        list
    }
}

/** Lets the encoder say how similar a match must be (CLIP and SigLIP score differently). */
val PhotoEncoder.minScore: Float get() = (this as? ScoredEncoder)?.matchFloor ?: 0.2f
val PhotoEncoder.scoreMargin: Float get() = (this as? ScoredEncoder)?.matchMargin ?: 0.08f

interface ScoredEncoder {
    val matchFloor: Float
    val matchMargin: Float
}

