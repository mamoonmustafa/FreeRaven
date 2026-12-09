package app.freeraven.core.model.catalog

import app.freeraven.core.data.db.ModelCategory
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Downloadable model catalog. Bundled as
 * assets/model_catalog.json; URLs are pinned to a Hugging Face commit so the
 * SHA-256 values cannot drift when a repo updates.
 */
@Serializable
data class ModelCatalog(
    val version: Int,
    /** Largest on-device model allowed, in billions of parameters (user decision: about 8B; over 4B is optional). */
    val maxParamsB: Double = 9.0,
    val models: List<CatalogModel>,
) {
    fun byId(id: String): CatalogModel? = models.firstOrNull { it.id == id }

    /** Models that fit a phone with [ramTierGb] of memory. */
    fun forRamTier(ramTierGb: Int): List<CatalogModel> = models.filter { it.minRamGb <= ramTierGb }

    /** The suggested download pack for a RAM tier, and its total size. */
    /** Suggested models the app can use today (later phases' models are not queued yet). */
    fun suggestedPack(ramTierGb: Int): List<CatalogModel> = forRamTier(ramTierGb).filter { it.suggested && it.usableFromPhase == null }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): ModelCatalog = json.decodeFromString(serializer(), text)
    }
}

@Serializable
data class CatalogModel(
    val id: String,
    val name: String,
    val category: ModelCategory,
    val quant: String,
    val minRamGb: Int,
    val runtime: String,
    /** Parameters in billions ("effective" count for Gemma E-models). */
    val paramsB: Double,
    val license: String,
    val licenseUrl: String,
    /** Gemma and Llama licences are shown for acceptance before the first download. */
    val licenseNeedsAcceptance: Boolean = false,
    val description: String,
    val suggested: Boolean = false,
    /** null = usable now; otherwise the development phase whose runtime will use it (downloadable, not usable yet). */
    val usableFromPhase: Int? = null,
    /** Another model this one extends (a vision projector needs its base model). */
    val requires: String? = null,
    /** Prompt quirks shared by a model family, e.g. "qwen3". */
    val family: String? = null,
    val files: List<CatalogFile>,
) {
    val sizeBytes: Long get() = files.sumOf { it.sizeBytes }
}

@Serializable
data class CatalogFile(
    /** Name on disk inside the model's folder. */
    val name: String,
    val url: String,
    val sizeBytes: Long,
    /** null for small non-LFS files Hugging Face only hashes with git SHA-1; size is checked instead. */
    val sha256: String? = null,
)

fun List<CatalogModel>.totalBytes(): Long = sumOf { it.sizeBytes }
