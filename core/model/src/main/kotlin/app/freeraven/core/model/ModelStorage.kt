package app.freeraven.core.model

import android.content.Context
import android.os.StatFs
import java.io.File

/** Where model files live: app-specific internal storage, removed with the app. */
class ModelStorage(context: Context) {
    val root: File = File(context.filesDir, "models").apply { mkdirs() }
    val importedDir: File = File(root, "imported").apply { mkdirs() }

    fun dirFor(modelId: String): File = File(root, modelId)

    fun freeBytes(): Long = StatFs(root.absolutePath).availableBytes

    /** Bytes already on disk for a model (finished files and partial downloads). */
    fun bytesOnDisk(modelId: String): Long =
        dirFor(modelId).listFiles()?.sumOf { it.length() } ?: 0L

    fun delete(modelId: String) {
        dirFor(modelId).deleteRecursively()
    }

    companion object {
        /** Kept free after a download so the phone does not run out of space. */
        const val SPACE_MARGIN_BYTES = 1_000_000_000L
    }
}
