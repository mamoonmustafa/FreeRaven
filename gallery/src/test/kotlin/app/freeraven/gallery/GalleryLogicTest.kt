package app.freeraven.gallery

import app.freeraven.core.data.db.PhotoStamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryLogicTest {
    private fun photo(id: Long, modified: Long = 1, taken: Long = id) = MediaPhoto(id, taken, modified, 100, 100, "Camera")

    @Test fun onlyNewChangedOrOtherModelPhotosAreIndexed() {
        val gallery = listOf(photo(1), photo(2, modified = 5), photo(3), photo(4))
        val indexed = listOf(
            PhotoStamp(1, 1, "clip"),      // unchanged: skip
            PhotoStamp(2, 1, "clip"),      // edited since: redo
            PhotoStamp(3, 1, "old-model"), // other model: redo
            PhotoStamp(9, 1, "clip"),      // deleted from the gallery
        )
        val plan = IndexPlanner.plan(gallery, indexed, "clip")
        assertEquals(listOf(4L, 3L, 2L), plan.toIndex.map { it.id }) // newest first
        assertEquals(listOf(9L), plan.toDelete)
    }

    @Test fun fifteenThousandPhotosPlanQuickly() {
        val gallery = (1L..15_000L).map { photo(it) }
        val indexed = (1L..14_990L).map { PhotoStamp(it, 1, "clip") }
        val started = System.nanoTime()
        val plan = IndexPlanner.plan(gallery, indexed, "clip")
        assertEquals(10, plan.toIndex.size)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 500)
    }

    private fun v(vararg x: Float) = Vectors.normalise(x)

    @Test fun rankingKeepsCloseMatchesAndRespectsFilters() {
        val photos = listOf(
            IndexedPhoto(1, v(1f, 0f, 0f), dateTaken = 100, latitude = 38.72, longitude = -9.14), // Lisbon
            IndexedPhoto(2, v(0.95f, 0.3f, 0f), dateTaken = 200, latitude = 48.86, longitude = 2.35), // Paris
            IndexedPhoto(3, v(0f, 1f, 0f), dateTaken = 300, latitude = null, longitude = null),
        )
        val query = v(1f, 0f, 0f)
        assertEquals(listOf(1L, 2L), PhotoRanking.rank(photos, query, PhotoQuery(), null, floor = 0.2f).map { it.id })
        // Near Lisbon only.
        assertEquals(listOf(1L), PhotoRanking.rank(photos, query, PhotoQuery(near = 38.7 to -9.1), null, 0.2f).map { it.id })
        // Date range.
        assertEquals(listOf(2L), PhotoRanking.rank(photos, query, PhotoQuery(fromMillis = 150, toMillis = 250), null, 0.2f).map { it.id })
        // Text matches only, newest first when there is no description.
        assertEquals(listOf(3L, 1L), PhotoRanking.rank(photos, null, PhotoQuery(), setOf(1L, 3L), 0.2f).map { it.id })
        // Nothing similar enough: no results rather than random photos.
        assertEquals(emptyList<Long>(), PhotoRanking.rank(photos, v(0f, 0f, 1f), PhotoQuery(), null, 0.2f).map { it.id })
    }

    @Test fun vectorsRoundTrip() {
        val a = floatArrayOf(0.25f, -1.5f, 3f)
        assertTrue(a.contentEquals(Vectors.fromBytes(Vectors.toBytes(a))))
        assertEquals(1f, Vectors.dot(Vectors.normalise(a), Vectors.normalise(a)), 1e-5f)
        assertEquals(343.0, PhotoRanking.km(48.8566, 2.3522, 51.5074, -0.1278), 5.0) // Paris–London
    }
}
