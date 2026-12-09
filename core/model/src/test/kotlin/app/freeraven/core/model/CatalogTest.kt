package app.freeraven.core.model

import app.freeraven.core.data.db.ModelCategory
import app.freeraven.core.model.catalog.ModelCatalog
import app.freeraven.core.model.catalog.totalBytes
import app.freeraven.core.model.chat.ModelRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogTest {
    // The real bundled catalog, so a broken edit to the JSON fails the build.
    private val catalog = ModelCatalog.parse(File("src/main/assets/model_catalog.json").readText())

    @Test fun bundledCatalogIsWellFormed() {
        assertTrue(catalog.models.size >= 15)
        assertEquals(catalog.models.size, catalog.models.map { it.id }.toSet().size)
        for (m in catalog.models) {
            assertTrue("${m.id} has files", m.files.isNotEmpty())
            for (f in m.files) {
                assertTrue("${m.id}: pinned commit URL", Regex("https://huggingface\\.co/.+/resolve/[0-9a-f]{40}/.+").matches(f.url))
                assertTrue("${m.id}: size", f.sizeBytes > 0)
                f.sha256?.let { assertTrue("${m.id}: sha256 format", Regex("[0-9a-f]{64}").matches(it)) }
            }
            m.requires?.let { assertTrue("${m.id} requires a real model", catalog.byId(it) != null) }
        }
    }

    @Test fun largeFilesAllHaveChecksums() {
        for (m in catalog.models) for (f in m.files) if (f.sizeBytes > 10_000_000) assertTrue("${f.name}", f.sha256 != null)
    }

    @Test fun noModelIsOverTheParameterLimit() {
        assertEquals(9.0, catalog.maxParamsB, 0.0)
        for (m in catalog.models) assertTrue("${m.id} is ${m.paramsB}B", m.paramsB <= catalog.maxParamsB)
    }

    @Test fun modelsOver4BAreNeverSuggested() {
        val big = catalog.models.filter { it.paramsB > 4.0 }
        assertTrue(big.any { it.id == "lfm2.5-8b-a1b" } && big.any { it.id == "granite4-h-tiny" })
        big.forEach { assertFalse("${it.id} is suggested", it.suggested) }
        assertTrue(catalog.byId("nemotron3-nano-4b")!!.licenseNeedsAcceptance)
    }

    @Test fun ramTierHidesModelsNeedingMoreMemory() {
        assertTrue(catalog.forRamTier(6).all { it.minRamGb <= 6 })
        assertTrue(catalog.forRamTier(6).any { it.id == "qwen3.5-0.8b" })
        assertFalse(catalog.forRamTier(6).any { it.id == "qwen3.5-4b" })
        assertEquals(catalog.models.size, catalog.forRamTier(16).size)
    }

    @Test fun defaultsAreTheNewestSmallModels() {
        val chat = catalog.suggestedPack(16).filter { it.category == ModelCategory.CHAT }.map { it.id }
        assertEquals(listOf("qwen3.5-4b"), chat)
        assertEquals("qwen3.5-4b", catalog.byId("qwen3.5-4b-vision")!!.requires)
    }

    @Test fun suggestedPackFor16GbIsComputedFromTheCatalog() {
        val pack = catalog.suggestedPack(16)
        assertTrue(pack.any { it.id == "qwen3.5-4b" })
        assertTrue(pack.any { it.category == ModelCategory.CHAT })
        val gb = pack.totalBytes() / 1e9
        assertTrue("pack is $gb GB", gb in 3.0..8.0)
    }

    @Test fun chatModelsUsableNowAreGguf() {
        val usable = catalog.models.filter { it.category == ModelCategory.CHAT && it.usableFromPhase == null }
        assertTrue(usable.size >= 5)
        usable.forEach { assertTrue(it.id, it.files.first().name.endsWith(".gguf")) }
    }

    @Test fun modelRefs() {
        assertEquals("qwen3-4b", ModelRef.localId("local:qwen3-4b"))
        assertNull(ModelRef.localId("cloud:openai/gpt"))
        assertEquals("openrouter" to "meta-llama/llama-4", ModelRef.cloudParts("cloud:openrouter/meta-llama/llama-4"))
        assertNull(ModelRef.cloudParts("cloud:broken"))
    }
}
