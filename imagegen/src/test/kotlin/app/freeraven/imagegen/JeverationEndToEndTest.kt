package app.freeraven.imagegen

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.freeraven.inference.llm.BackboneEntry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.minutes

/**
 * FreeRaven's Jeveration pipeline end to end on the PC, in the phone's configuration: the GGUF backbone on llama.cpp
 * (v1.1.0, the commit the app builds) and the head, CLIP text tower and decoder on desktop ONNX Runtime.
 *
 * Three steps, because the PC has no JNI build of llama.cpp:
 * 1. [writeBackboneInputs]: prompt ids, random state and decision embeddings → <JEVERATION_DIR>/out;
 * 2. scripts/gguf_hidden.py runs llama.cpp on them exactly as jevForward does → out/case<i>_hidden_gguf.bin;
 * 3. [pictureFromTheGgufBackbone]: FreeRaven's JeverationPipeline turns those hidden states into pictures.
 * Skipped when the files are not on this machine.
 */
class JeverationEndToEndTest {
    /** Work folder with onnx/ (linoyts/Jeveration-int8-ONNX), fixtures_prompts.json and out/; skipped when unset. */
    private val root = File(System.getenv("JEVERATION_DIR") ?: "models/jeveration")
    private val onnx = File(root, "onnx")
    private val out = File(root, "out")

    private fun partsPresent() = listOf(JeverationModel.DECISION_EMBED, JeverationModel.HEAD, JeverationModel.CLIP_TEXT, JeverationModel.DECODER)
        .all { File(onnx, "${it}_data").let { f -> f.isFile && f.length() == EXPECTED_DATA.getValue(it) } }

    /** The ONNX repo's files under the flat names FreeRaven's model folder uses (hard links: no copies). */
    private fun flatDir(): File {
        val flat = File(root, "flat").apply { mkdirs() }
        val names = listOf(JeverationModel.DECISION_EMBED, JeverationModel.HEAD, JeverationModel.CLIP_TEXT, JeverationModel.DECODER)
            .flatMap { listOf(it to it, "${it}_data" to "${it}_data") } + listOf(
            "assets/codebook_std.bin" to JeverationModel.CODEBOOK_STD, "assets/mask_emb.bin" to JeverationModel.MASK_EMB,
            "assets/sampling.json" to JeverationModel.SAMPLING, "assets/prompt_template.json" to JeverationModel.TEMPLATE,
            "tokenizer/clip/tokenizer.json" to JeverationModel.CLIP_TOKENIZER)
        for ((src, name) in names) {
            val to = File(flat, name)
            if (!to.exists()) Files.createLink(to.toPath(), File(onnx, src).toPath())
        }
        return flat
    }

    private fun prompts(): Map<String, IntArray> {
        val f = File(root, "fixtures_prompts.json")
        assumeTrue("prompt fixtures not made yet (node/fixtures_prompts.mjs)", f.isFile)
        return Json.parseToJsonElement(f.readText()).jsonArray.associate { o ->
            o.jsonObject["text"]!!.jsonPrimitive.content to o.jsonObject["ids"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
        }
    }

    /** Step 1: what the backbone gets for each case (seed = case number). */
    @Test fun writeBackboneInputs() = runTest(timeout = 30.minutes) {
        assumeTrue("Jeveration ONNX parts not present", partsPresent())
        val ids = prompts()
        out.mkdirs()
        JeverationModel(flatDir(), threads = 8).use { model ->
            for ((i, prompt) in ids.keys.withIndex()) {
                val rng = JeverationRng(i.toLong())
                val state = JeverationSampling.randomState(rng, model.maskEmb, model.codebookStd, model.maskProb, model.stateNoise)
                val tail = model.decisionTail(state)
                assertEquals(Jev.N_CODES * 2560, tail.size)
                writeInts(File(out, "case${i}_ids.bin"), model.template.ids(ids.getValue(prompt)))
                writeFloats(File(out, "case${i}_tail.bin"), tail)
            }
        }
    }

    /** Step 3: the pipeline with the GGUF backbone's hidden states, as on the phone. */
    @Test fun pictureFromTheGgufBackbone() = runTest(timeout = 30.minutes) {
        assumeTrue("Jeveration ONNX parts not present", partsPresent())
        val ids = prompts()
        val hidden = ids.keys.mapIndexedNotNull { i, p -> File(out, "case${i}_hidden_gguf.bin").takeIf { it.isFile }?.let { p to readFloats(it) } }.toMap()
        assumeTrue("no GGUF hidden states yet (scripts/gguf_hidden.py)", hidden.isNotEmpty())
        JeverationModel(flatDir(), threads = 8).use { model ->
            val backbone = RecordedBackbone(ids, hidden, model.template)
            val pipeline = JeverationPipeline(model, backbone)
            for ((i, prompt) in ids.keys.withIndex()) {
                if (prompt !in hidden) continue
                val result = pipeline.generate(prompt, i.toLong())
                println("case $i: ${result.timings} · \"$prompt\"")
                assertTrue(result.codes.all { it in 0 until Jev.CODEBOOK })
                // The tail the backbone got is the one step 1 wrote: the seed decides it.
                assertArrayEquals(readFloats(File(out, "case${i}_tail.bin")), backbone.lastTail, 0f)
                val (sd, rough) = stats(result.rgb)
                println("case $i: luminance sd %.1f, sharp neighbour steps %.3f".format(sd, rough))
                writePng(result.rgb, File(out, "gguf_case$i.png"))
                writeInts(File(out, "case${i}_codes_gguf.bin"), result.codes.map { it.toInt() }.toIntArray())
                // A picture, not a flat field or noise.
                assertTrue("flat picture (sd $sd)", sd > 12)
                assertTrue("noise, not a picture ($rough)", rough < 0.15)
                // Same prompt and seed: the same picture again.
                if (i == 0) assertArrayEquals(result.codes, pipeline.generate(prompt, 0).codes)
            }
        }
    }

    /** Optional: the published int8 ONNX backbone on the same inputs (needs the 4 GB of chunks). */
    @Test fun onnxBackboneAgreesWithGguf() = runTest(timeout = 30.minutes) {
        assumeTrue("ONNX backbone chunks not present", File(onnx, "backbone_int8/chunk_7.onnx_data").isFile && partsPresent())
        val cases = (0 until 3).filter { File(out, "case${it}_codes_gguf.bin").isFile }
        assumeTrue("run pictureFromTheGgufBackbone first", cases.isNotEmpty())
        val ids = prompts()
        JeverationModel(flatDir(), threads = 8).use { model ->
            for (i in cases) {
                val prompt = ids.keys.elementAt(i)
                val rng = JeverationRng(i.toLong())
                val state = JeverationSampling.randomState(rng, model.maskEmb, model.codebookStd, model.maskProb, model.stateNoise)
                val noise = JeverationSampling.gumbel(rng)
                val promptIds = model.template.ids(ids.getValue(prompt))
                val hidden = onnxBackbone(JeverationPipeline.prefixEntries(promptIds), JeverationPipeline.decisionEntries(promptIds.size), model.decisionTail(state))
                val codes = JeverationSampling.sampleCodes(model.logits(hidden, state), noise)
                val gguf = readInts(File(out, "case${i}_codes_gguf.bin"))
                val same = codes.indices.count { codes[it].toInt() == gguf[it] }
                println("case $i: ONNX int8 vs GGUF Q4_K_M backbone: $same / ${Jev.N_CODES} codes identical")
                writePng(JeverationSampling.toRgb(model.decode(codes, model.textGuidance(prompt))), File(out, "onnx_case$i.png"))
                assertTrue("only $same / 128 codes agree", same >= 40)
            }
        }
    }

    /** The backbone replayed from step 2's files; checks it gets the ids FreeRaven sends. */
    private class RecordedBackbone(private val ids: Map<String, IntArray>, private val hidden: Map<String, FloatArray>,
                                   private val template: PromptTemplate) : ImageBackbone {
        private var lastPrompt: String? = null
        var lastTail = FloatArray(0)
        override suspend fun tokenize(text: String): IntArray { lastPrompt = text; return ids.getValue(text) }
        override suspend fun forward(prefix: List<BackboneEntry>, block: List<BackboneEntry>, embd: FloatArray): FloatArray {
            val prompt = lastPrompt!!
            assertArrayEquals(template.ids(ids.getValue(prompt)), prefix.map { it.token }.toIntArray())
            assertEquals(Jev.N_CODES, block.size)
            lastTail = embd
            return hidden.getValue(prompt)
        }
    }

    /** The int8 ONNX backbone, one 4-layer chunk in memory at a time. */
    private fun onnxBackbone(prefix: List<BackboneEntry>, block: List<BackboneEntry>, embd: FloatArray): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        val all = prefix + block
        val l = all.size
        val hidden = embd.size / block.size
        OrtSession.SessionOptions().use { opt ->
            opt.setIntraOpNumThreads(8)
            val x = FloatArray(l * hidden)
            val tokens = prefix.map { it.token.toLong() }.toLongArray()
            env.createSession(File(onnx, "embed_tokens_q4f16.onnx").absolutePath, opt).use { s ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), longArrayOf(1, tokens.size.toLong())).use { t ->
                    s.run(mapOf("input_ids" to t)).use { r -> (r.get(0) as OnnxTensor).floatBuffer.get(x, 0, tokens.size * hidden) }
                }
            }
            System.arraycopy(embd, 0, x, prefix.size * hidden, embd.size)
            val pos = LongArray(3 * l)
            all.forEachIndexed { i, e -> pos[i] = e.t.toLong(); pos[l + i] = e.y.toLong(); pos[2 * l + i] = e.x.toLong() }
            var h = x
            for (c in 0 until 8) {
                env.createSession(File(onnx, "backbone_int8/chunk_$c.onnx").absolutePath, opt).use { s ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(1, (h.size / hidden).toLong(), hidden.toLong())).use { hin ->
                        OnnxTensor.createTensor(env, LongBuffer.wrap(pos), longArrayOf(3, 1, l.toLong())).use { p ->
                            s.run(mapOf("hidden_in" to hin, "position_ids" to p)).use { r ->
                                val fb = (r.get(0) as OnnxTensor).floatBuffer
                                h = FloatArray(fb.remaining()).also { fb.get(it) }
                            }
                        }
                    }
                }
            }
            return h
        }
    }

    /** Luminance spread, and the share of sharp jumps between neighbouring pixels (high for noise). */
    private fun stats(rgb: ByteArray): Pair<Double, Double> {
        val lum = IntArray(Jev.SIZE * Jev.SIZE) { p -> (0 until 3).sumOf { rgb[3 * p + it].toInt() and 0xFF } / 3 }
        val mean = lum.average()
        val sd = kotlin.math.sqrt(lum.sumOf { (it - mean) * (it - mean) } / lum.size)
        val rough = (1 until lum.size).count { it % Jev.SIZE != 0 && kotlin.math.abs(lum[it] - lum[it - 1]) > 40 }.toDouble() / lum.size
        return sd to rough
    }

    private fun writePng(rgb: ByteArray, f: File) {
        val img = BufferedImage(Jev.SIZE, Jev.SIZE, BufferedImage.TYPE_INT_RGB)
        for (p in 0 until Jev.SIZE * Jev.SIZE) {
            img.setRGB(p % Jev.SIZE, p / Jev.SIZE, ((rgb[3 * p].toInt() and 0xFF) shl 16) or ((rgb[3 * p + 1].toInt() and 0xFF) shl 8) or (rgb[3 * p + 2].toInt() and 0xFF))
        }
        ImageIO.write(img, "png", f)
    }

    private fun writeFloats(f: File, v: FloatArray) = f.writeBytes(ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(v) }.array())
    private fun writeInts(f: File, v: IntArray) = f.writeBytes(ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asIntBuffer().put(v) }.array())
    private fun readFloats(f: File): FloatArray = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { b -> FloatArray(b.remaining()).also { b.get(it) } }
    private fun readInts(f: File): IntArray = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().let { b -> IntArray(b.remaining()).also { b.get(it) } }

    companion object {
        private val EXPECTED_DATA = mapOf(JeverationModel.DECISION_EMBED to 29839360L, JeverationModel.HEAD to 958679040L,
            JeverationModel.CLIP_TEXT to 246120960L, JeverationModel.DECODER to 611481088L)
    }
}
