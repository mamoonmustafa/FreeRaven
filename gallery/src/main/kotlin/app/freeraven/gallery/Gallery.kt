package app.freeraven.gallery

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import app.freeraven.core.data.db.PhotoDao
import app.freeraven.core.data.db.PhotoEntity
import app.freeraven.core.data.db.PhotoStamp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.sqrt

/** An image–text embedding model: photos and descriptions land in the same vector space. */
interface PhotoEncoder : Closeable {
    /** Catalog id of the model; stored with each embedding. */
    val modelId: String
    fun embedImage(bitmap: Bitmap): FloatArray
    fun embedText(text: String): FloatArray
}

/** Opens the installed photo model, or returns null if it is not downloaded. */
fun interface PhotoEncoderFactory {
    suspend fun open(): PhotoEncoder?
}

object Vectors {
    fun normalise(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x * x
        val n = sqrt(s).toFloat().takeIf { it > 0f } ?: return v
        return FloatArray(v.size) { v[it] / n }
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    fun toBytes(v: FloatArray): ByteArray =
        ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(v) }.array()

    fun fromBytes(b: ByteArray): FloatArray =
        FloatArray(b.size / 4).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
}

/** A photo as MediaStore lists it. */
data class MediaPhoto(val id: Long, val dateTaken: Long, val modified: Long, val width: Int, val height: Int, val album: String?) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
}

/** What the indexer has to do: photos to (re)index and index rows whose photo is gone. */
data class IndexPlan(val toIndex: List<MediaPhoto>, val toDelete: List<Long>)

object IndexPlanner {
    /**
     * New photos, photos edited since they were indexed, and photos indexed with another model are
     * (re)indexed, newest first; rows for deleted photos are removed. Nothing else is touched.
     */
    fun plan(gallery: List<MediaPhoto>, indexed: List<PhotoStamp>, modelId: String): IndexPlan {
        val known = indexed.associateBy { it.id }
        val present = gallery.mapTo(HashSet()) { it.id }
        val todo = gallery.filter { p -> known[p.id].let { it == null || it.modified != p.modified || it.embedModel != modelId } }
            .sortedByDescending { it.dateTaken }
        return IndexPlan(todo, indexed.map { it.id }.filter { it !in present })
    }
}

@Singleton
class GalleryScanner @Inject constructor(@ApplicationContext private val context: Context) {
    fun scan(): List<MediaPhoto> {
        val out = ArrayList<MediaPhoto>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val taken = c.getLong(1).takeIf { it > 0 } ?: (c.getLong(2) * 1000)
                out += MediaPhoto(c.getLong(0), taken, c.getLong(3), c.getInt(4), c.getInt(5), c.getString(6))
            }
        }
        return out
    }
}

/** Reads text in a photo with ML Kit (Latin script model bundled in the app, works offline). */
@Singleton
class TextReader @Inject constructor() : Closeable {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun read(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { cont.resume(it.text.replace(Regex("\\s+"), " ").trim().take(2000)) }
            .addOnFailureListener { cont.resume("") }
    }

    override fun close() = recognizer.close()
}

/** Turns photos into index rows: one decode at most 1024 px, then embedding, text and place. */
@Singleton
class PhotoIndexer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: PhotoDao,
    private val reader: TextReader,
) {
    /** What one batch did; [firstError] is the first problem seen, for the log. */
    data class BatchResult(val indexed: Int, val failed: Int, val firstError: String?)

    suspend fun index(batch: List<MediaPhoto>, encoder: PhotoEncoder): BatchResult {
        var failed = 0
        var firstError: String? = null
        val rows = batch.map { p ->
            try {
                val bitmap = decode(p.uri) ?: throw IllegalStateException("could not decode the photo")
                try {
                    val vector = Vectors.normalise(encoder.embedImage(bitmap))
                    // Text reading is optional: a failure there must not lose the photo.
                    val text = runCatching { reader.read(bitmap) }.getOrDefault("").ifBlank { null }
                    val (lat, lon) = location(p.uri)
                    PhotoEntity(p.id, p.uri.toString(), p.dateTaken, p.modified, p.width, p.height, p.album, lat, lon,
                        text, Vectors.toBytes(vector), encoder.modelId, System.currentTimeMillis())
                } finally {
                    bitmap.recycle()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed++
                if (firstError == null) firstError = "photo ${p.id}: ${e.javaClass.simpleName}: ${e.message}"
                // Recorded without a vector, so it is not retried every run (search skips it).
                PhotoEntity(p.id, p.uri.toString(), p.dateTaken, p.modified, p.width, p.height, p.album,
                    indexedAt = System.currentTimeMillis(), embedModel = encoder.modelId)
            }
        }
        dao.upsert(rows)
        return BatchResult(batch.size - failed, failed, firstError)
    }

    /** Software bitmap, longest side at most [max] px (enough for reading receipts). */
    fun decode(uri: Uri, max: Int = 1024): Bitmap? = runCatching {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // 10-bit/HDR photos (OnePlus can shoot them) would decode to F16/1010102: ask for plain sRGB.
            d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
            val s = info.size
            val scale = max.toFloat() / maxOf(s.width, s.height)
            if (scale < 1f) d.setTargetSize((s.width * scale).toInt().coerceAtLeast(1), (s.height * scale).toInt().coerceAtLeast(1))
        }
        if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false).also { b.recycle() }
    }.getOrNull()
        // Some files (unusual HEIF, damaged JPEGs) fail to decode: the gallery's own thumbnail still works.
        ?: runCatching {
            context.contentResolver.loadThumbnail(uri, android.util.Size(max, max), null).let { t ->
                if (t.config == Bitmap.Config.ARGB_8888) t else t.copy(Bitmap.Config.ARGB_8888, false).also { t.recycle() }
            }
        }.getOrNull()

    /** GPS position from EXIF; needs "access media location", otherwise Android hides it. */
    private fun location(uri: Uri): Pair<Double?, Double?> = runCatching {
        // A file descriptor (seekable) reads EXIF from HEIC too; a stream may not.
        context.contentResolver.openFileDescriptor(MediaStore.setRequireOriginal(uri), "r")?.use { fd ->
            ExifInterface(fd.fileDescriptor).latLong?.let { it[0] to it[1] }
        }
    }.getOrNull() ?: (null to null)
}
