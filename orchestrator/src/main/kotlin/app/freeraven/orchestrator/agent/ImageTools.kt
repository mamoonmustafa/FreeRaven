package app.freeraven.orchestrator.agent

import app.freeraven.imagegen.ImageGenException
import app.freeraven.imagegen.ImageGenerator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject

/**
 * Makes a picture on the phone with Jeveration and shows it under the reply. Offered only once the model is
 * downloaded. READ risk like web_screenshot: it only writes a picture into FreeRaven's own storage.
 */
class ImageGenerateTool @Inject constructor(private val images: ImageGenerator) : AgentTool {
    override val spec = ToolSpec(
        "image_generate",
        "Draw a new 512×512 picture on the phone from a description and show it to the user. " +
            "Write the description in English: subject, setting, style, light and colours. " +
            "Use it when the user asks you to draw, create, generate or paint an image.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("prompt") { put("type", "string"); put("description", "What the picture shows, in English, one or two sentences") }
                putJsonObject("seed") { put("type", "integer"); put("description", "Optional. The same prompt and seed give the same picture; omit for a new one") }
            }
            putJsonArray("required") { add(JsonPrimitive("prompt")) }
        },
    )
    override val risk = ToolRisk.READ
    /** The first picture loads about 4.6 GB from storage; later ones take seconds. */
    override val timeoutMs: Long = 300_000

    override suspend fun available(): Boolean = images.isInstalled()

    override suspend fun describe(args: JsonObject): String? = args.str("prompt")?.let { "Draw: $it" }

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val prompt = args.str("prompt")?.take(600) ?: return ToolResult("Missing prompt", isError = true)
        val seed = (args["seed"] as? JsonPrimitive)?.let { it.longOrNull ?: it.content.trim().toLongOrNull() }
        return try {
            val img = images.generate(prompt, seed)
            ToolResult("The picture is made and already shown to the user under your reply (seed ${img.seed}). " +
                "Say in one short sentence what you drew; do not describe a link or file.", images = listOf(img.file.absolutePath))
        } catch (e: ImageGenException) {
            ToolResult(e.message ?: "The picture could not be made.", isError = true)
        }
    }
}
