package app.freeraven.gallery

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File

class SiglipTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResource("siglip/$name")!!.readText()
    private val tokenizer by lazy { SiglipTokenizer(resource("tokenizer.json")) }

    /** Fixtures made with HF `tokenizers` + transformers' SiglipTokenizer canonicalisation. */
    @Test fun matchesReferenceTokenIds() {
        val cases = Json.parseToJsonElement(resource("tokenizer_fixtures.json")).jsonObject["cases"]!!.jsonArray
        assertEquals(true, cases.size >= 8)
        for (c in cases) {
            val o = c.jsonObject
            val text = o["text"]!!.jsonPrimitive.content
            val expected = o["input_ids"]!!.jsonArray.map { it.jsonPrimitive.int.toLong() }
            assertEquals("canonical form of \"$text\"", o["canonical"]!!.jsonPrimitive.content, tokenizer.canonicalise(text))
            assertEquals("ids for \"$text\"", expected, tokenizer.encode(text).toList())
        }
    }

    @Test fun pixelsAreNchwInMinusOneToOne() {
        val px = IntArray(224 * 224) { 0xFFFF8000.toInt() } // orange: r=255, g=128, b=0
        val x = SiglipPixels.toInput(px)
        assertEquals(1f, x[0], 1e-6f)
        assertEquals(128 / 127.5f - 1f, x[224 * 224], 1e-6f)
        assertEquals(-1f, x[2 * 224 * 224], 1e-6f)
    }

    // ---- End to end with the real model (desktop ONNX Runtime). Skipped unless SIGLIP_DIR points at a download of
    // Xenova/siglip-base-patch16-224 (the repo layout: onnx/*.onnx and tokenizer.json).
    private val modelDir = File(System.getenv("SIGLIP_DIR") ?: "models/siglip-base-patch16-224")

    private fun image(draw: (java.awt.Graphics2D) -> Unit): IntArray {
        val big = BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB)
        big.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            color = Color.WHITE; fillRect(0, 0, 320, 320)
            draw(this); dispose()
        }
        val small = BufferedImage(224, 224, BufferedImage.TYPE_INT_RGB)
        small.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            drawImage(big, 0, 0, 224, 224, null); dispose()
        }
        return small.getRGB(0, 0, 224, 224, null, 0, 224)
    }

    @Test fun rightCaptionWinsForEachImage() {
        val dir = File(modelDir, "onnx")
        assumeTrue("SigLIP model files not present", File(dir, SiglipModel.VISION).isFile)
        // Lay the files out as the app stores them (all in one folder).
        val flat = File(System.getProperty("java.io.tmpdir"), "siglip-flat").apply { mkdirs() }
        for ((src, name) in listOf(File(dir, SiglipModel.VISION) to SiglipModel.VISION, File(dir, SiglipModel.TEXT) to SiglipModel.TEXT,
            File(modelDir, "tokenizer.json") to SiglipModel.TOKENIZER)) {
            val to = File(flat, name)
            if (!to.exists() || to.length() != src.length()) src.copyTo(to, overwrite = true)
        }
        SiglipModel(flat).use { m ->
            val images = listOf(
                image { it.color = Color.RED; it.fillRect(80, 80, 160, 160) },
                image { it.color = Color.BLUE; it.fillOval(70, 70, 180, 180) },
                image { it.color = Color.BLACK; it.font = Font("Arial", Font.BOLD, 110); it.drawString("STOP", 18, 200) },
                image { it.color = Color(0, 160, 0); it.fillPolygon(intArrayOf(160, 60, 260), intArrayOf(60, 250, 250), 3); it.stroke = BasicStroke(1f) },
            ).map { m.embedPixels(it) }
            val texts = listOf("a red square", "a blue circle", "the word STOP", "a green triangle", "a photo of a dog").map { m.embedText(it) }
            assertEquals(768, images[0].size)
            for ((i, img) in images.withIndex()) {
                val scores = texts.map { Vectors.dot(img, it) }
                println("image $i: " + scores.joinToString { "%.4f".format(it) })
                assertEquals("best caption for image $i", i, scores.indices.maxBy { scores[it] })
                assertEquals(true, scores[i] > SiglipModel.TEXT_FLOOR)
            }
        }
    }
}
