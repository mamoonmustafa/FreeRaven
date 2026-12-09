package app.freeraven.core.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.db.ModelCategory
import app.freeraven.core.data.db.ModelDao
import app.freeraven.core.data.db.ModelEntity
import app.freeraven.core.data.db.ModelStatus
import app.freeraven.core.model.catalog.CatalogModel
import app.freeraven.core.model.catalog.ModelCatalog
import app.freeraven.core.model.download.DownloadControl
import app.freeraven.core.model.download.ModelDownloadWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** A catalog entry (or imported file) together with its state on this phone. */
data class ModelItem(
    val id: String,
    val name: String,
    val category: ModelCategory,
    val catalog: CatalogModel?,
    val status: ModelStatus,
    val downloadedBytes: Long,
    val sizeBytes: Long,
    val error: String?,
    val localPath: String?,
) {
    val progress: Float get() = if (sizeBytes > 0) (downloadedBytes.toFloat() / sizeBytes).coerceIn(0f, 1f) else 0f
    val installed: Boolean get() = status == ModelStatus.INSTALLED
    /** A model whose runtime arrives in a later phase can be downloaded but not used yet. */
    val usableNow: Boolean get() = catalog?.usableFromPhase == null
}

/** A chat model that can be loaded right now. */
data class InstalledChatModel(val id: String, val name: String, val ggufPath: String, val family: String?)

@Singleton
class ModelRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: ModelDao,
    val catalog: ModelCatalog,
    private val storage: ModelStorage,
    private val settings: SettingsRepository,
    private val control: DownloadControl,
) {
    /** Every catalog model plus imported files, with live download state. */
    val items: Flow<List<ModelItem>> = dao.observeAll().map { rows ->
        val byId = rows.associateBy { it.id }
        catalog.models.map { m ->
            val r = byId[m.id]
            ModelItem(m.id, m.name, m.category, m, r?.status ?: ModelStatus.NOT_INSTALLED, r?.downloadedBytes ?: 0,
                m.sizeBytes, r?.error, r?.localPath)
        } + rows.filter { it.imported }.map { r ->
            ModelItem(r.id, r.displayName, r.category, null, r.status, r.downloadedBytes, r.sizeBytes, r.error, r.localPath)
        }
    }

    val installedChatModels: Flow<List<InstalledChatModel>> = items.map { list ->
        list.filter { it.installed && it.category == ModelCategory.CHAT && it.usableNow }
            .mapNotNull { item -> ggufPath(item)?.let { InstalledChatModel(item.id, item.name, it, item.catalog?.family) } }
    }

    suspend fun installedChatModel(id: String): InstalledChatModel? = installedChatModels.first().firstOrNull { it.id == id }

    /** The installed embedding model used for memory and knowledge search, if any (EmbeddingGemma first). */
    /** Folder of an installed model (e.g. the gallery model's ONNX files), or null. */
    suspend fun installedDir(id: String): java.io.File? = items.first().firstOrNull { it.id == id && it.installed }
        ?.localPath?.let(::File)?.let { if (it.isFile) it.parentFile else it }

    suspend fun installedEmbeddingModel(): InstalledChatModel? = items.first()
        .filter { it.installed && it.category == ModelCategory.EMBEDDING && it.usableNow }
        .sortedBy { if (it.id.startsWith("embeddinggemma")) 0 else 1 }
        .firstNotNullOfOrNull { item -> ggufPath(item)?.let { InstalledChatModel(item.id, item.name, it, item.catalog?.family) } }

    private fun ggufPath(item: ModelItem): String? {
        val path = item.localPath ?: return null
        val f = File(path)
        return when {
            f.isFile -> f.absolutePath
            else -> item.catalog?.files?.firstOrNull { it.name.endsWith(".gguf") }?.let { File(f, it.name).absolutePath }
        }
    }

    /** The installed vision projector (mmproj) that lets chat model [modelId] see photos, if any. */
    suspend fun visionProjectorFor(modelId: String): String? = items.first()
        .firstOrNull { it.installed && it.category == ModelCategory.VISION && it.catalog?.requires == modelId }
        ?.let { ggufPath(it) }

    /** Adds a catalog model to the download queue. */
    suspend fun download(id: String) {
        val m = catalog.byId(id) ?: return
        val existing = dao.get(id)
        if (existing?.status == ModelStatus.INSTALLED || existing?.status == ModelStatus.DOWNLOADING) return
        dao.upsert(
            (existing ?: ModelEntity(id, m.category, m.name, m.files.first().name, m.sizeBytes, m.files.first().sha256))
                .copy(status = ModelStatus.QUEUED, queuedAt = System.currentTimeMillis(), error = null,
                    downloadedBytes = storage.bytesOnDisk(id)),
        )
        startWorker()
    }

    /** Restarts the queue worker, e.g. after the Wi-Fi-only setting changes. */
    suspend fun startWorker() {
        val wifiOnly = settings.wifiOnlyDownloads.first()
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // APPEND_OR_REPLACE: a worker that is just finishing may already have seen an empty
        // queue, so always chain another run. Each run drains the whole queue; an extra run
        // that finds nothing simply succeeds.
        WorkManager.getInstance(context).enqueueUniqueWork(ModelDownloadWorker.UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Called at app start: resumes downloads left in the queue by a previous run. */
    suspend fun resumePending() {
        dao.requeueInterrupted()
        if (dao.pendingCount() > 0) startWorker()
    }

    /** Re-applies the network constraint to a pending queue. */
    suspend fun restartWorker() {
        WorkManager.getInstance(context).cancelUniqueWork(ModelDownloadWorker.UNIQUE_NAME)
        dao.requeueInterrupted()
        if (dao.pendingCount() > 0) startWorker()
    }

    /** Cancels a queued or running download and removes partial files. */
    suspend fun cancel(id: String) {
        dao.setProgress(id, ModelStatus.NOT_INSTALLED, 0)
        if (!control.cancel(id)) withContext(Dispatchers.IO) { storage.delete(id) }
    }

    /** Deletes an installed model's files. */
    suspend fun delete(id: String) {
        val row = dao.get(id) ?: return
        if (row.status == ModelStatus.DOWNLOADING || row.status == ModelStatus.QUEUED) return cancel(id)
        withContext(Dispatchers.IO) {
            if (row.imported) row.localPath?.let { File(it).delete() } else storage.delete(id)
        }
        if (row.imported) dao.delete(id) else dao.setProgress(id, ModelStatus.NOT_INSTALLED, 0)
    }

    /**
     * Copies a GGUF file the user picked into app storage (llama.cpp needs a
     * real path it can memory-map) and registers it as a chat model.
     */
    suspend fun importGguf(uri: Uri, onProgress: (Float) -> Unit): InstalledChatModel = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.gguf"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: name
                size = c.getLong(1)
            }
        }
        require(name.endsWith(".gguf", ignoreCase = true)) { "Not a .gguf file: $name" }
        if (size > 0) require(size + ModelStorage.SPACE_MARGIN_BYTES < storage.freeBytes()) { "Not enough storage for $name" }
        val safe = name.replace(Regex("[^A-Za-z0-9._\\-]"), "_")
        val target = File(storage.importedDir, safe)
        val tmp = File(storage.importedDir, "$safe.part")
        resolver.openInputStream(uri)!!.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var copied = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    if (size > 0) onProgress(copied.toFloat() / size)
                }
            }
        }
        check(tmp.renameTo(target)) { "Could not save $safe" }
        val id = "imported:${safe.removeSuffix(".gguf")}"
        dao.upsert(ModelEntity(id, ModelCategory.CHAT, safe.removeSuffix(".gguf"), safe, target.length(), null,
            status = ModelStatus.INSTALLED, downloadedBytes = target.length(), localPath = target.absolutePath,
            installedAt = System.currentTimeMillis(), imported = true))
        InstalledChatModel(id, safe.removeSuffix(".gguf"), target.absolutePath, null)
    }

    /** Models suggested for this phone, ready to queue in one tap. */
    fun suggestedFor(ramTierGb: Int): List<CatalogModel> = catalog.suggestedPack(ramTierGb)

    val storageUsedBytes: Flow<Long> = items.map { list -> list.filter { it.installed }.sumOf { it.sizeBytes } }

    fun freeBytes(): Long = storage.freeBytes()

    /** Combines items with the accepted-licence set, for the download confirmation. */
    fun needsLicenseAcceptance(model: CatalogModel): Flow<Boolean> =
        settings.acceptedLicenses.map { model.licenseNeedsAcceptance && model.license !in it }

    val itemsWithLicenses: Flow<Pair<List<ModelItem>, Set<String>>> = combine(items, settings.acceptedLicenses) { a, b -> a to b }
}
