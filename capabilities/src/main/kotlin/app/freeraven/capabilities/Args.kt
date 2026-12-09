package app.freeraven.capabilities

import app.freeraven.orchestrator.agent.ForegroundBridge
import app.freeraven.orchestrator.agent.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Builds the JSON Schema of a tool's arguments. */
class Params {
    private val props = mutableListOf<Pair<String, JsonObject>>()
    private val required = mutableListOf<String>()

    fun string(name: String, description: String, required: Boolean = true, oneOf: List<String>? = null) = add(name, required, buildJsonObject {
        put("type", "string")
        put("description", description)
        if (oneOf != null) putJsonArray("enum") { oneOf.forEach { add(JsonPrimitive(it)) } }
    })

    fun integer(name: String, description: String, required: Boolean = true) =
        add(name, required, buildJsonObject { put("type", "integer"); put("description", description) })

    fun boolean(name: String, description: String, required: Boolean = true) =
        add(name, required, buildJsonObject { put("type", "boolean"); put("description", description) })

    private fun add(name: String, isRequired: Boolean, schema: JsonObject) {
        props += name to schema
        if (isRequired) required += name
    }

    fun build(): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { for ((n, s) in props) put(n, s) }
        putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
    }
}

fun params(block: Params.() -> Unit = {}): JsonObject = Params().apply(block).build()

/** Small models send numbers and booleans as text too; accept both. */
fun JsonObject.text(key: String): String? = when (val v = this[key]) {
    is JsonPrimitive -> v.contentOrNull?.trim()?.ifEmpty { null }
    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(",").ifEmpty { null }
    else -> null
}

fun JsonObject.int(key: String): Int? = text(key)?.toDoubleOrNull()?.toInt()

fun JsonObject.bool(key: String): Boolean? = when (text(key)?.lowercase()) {
    "true", "yes", "on", "1" -> true
    "false", "no", "off", "0" -> false
    else -> null
}

fun error(text: String) = ToolResult(text, isError = true)

/** Opens [intent] on the visible screen; returns an error result, or null when it opened. */
suspend fun ForegroundBridge.open(intent: android.content.Intent, what: String): ToolResult? = when (start(intent)) {
    null -> error(ForegroundBridge.NOT_VISIBLE)
    false -> error("No app on this phone can $what.")
    true -> null
}
