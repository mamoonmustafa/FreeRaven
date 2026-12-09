package app.freeraven.inference.cloud

import java.net.InetAddress
import java.net.URI

enum class ProviderKind { ANTHROPIC, GEMINI, OPENAI_COMPAT }

/**
 * A cloud provider the user can add a key for.
 * Anthropic and Gemini have their own clients; everything else speaks the
 * OpenAI Chat Completions format, so adding one is a new preset, not new code.
 */
data class ProviderPreset(
    val id: String,
    val name: String,
    val kind: ProviderKind,
    /** Base URL; for OpenAI-compatible providers `/chat/completions` and `/models` are appended. */
    val baseUrl: String,
    val keyRequired: Boolean = true,
    val note: String? = null,
)

object Providers {
    val all: List<ProviderPreset> = listOf(
        ProviderPreset("anthropic", "Anthropic Claude", ProviderKind.ANTHROPIC, "https://api.anthropic.com"),
        ProviderPreset("gemini", "Google Gemini", ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta"),
        ProviderPreset("openai", "OpenAI", ProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1"),
        ProviderPreset("xai", "xAI", ProviderKind.OPENAI_COMPAT, "https://api.x.ai/v1"),
        ProviderPreset("openrouter", "OpenRouter", ProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", note = "Many models with one key"),
        ProviderPreset("groq", "Groq", ProviderKind.OPENAI_COMPAT, "https://api.groq.com/openai/v1"),
        ProviderPreset("mistral", "Mistral", ProviderKind.OPENAI_COMPAT, "https://api.mistral.ai/v1"),
        ProviderPreset("deepseek", "DeepSeek", ProviderKind.OPENAI_COMPAT, "https://api.deepseek.com/v1"),
        ProviderPreset("together", "Together AI", ProviderKind.OPENAI_COMPAT, "https://api.together.xyz/v1"),
        ProviderPreset("fireworks", "Fireworks AI", ProviderKind.OPENAI_COMPAT, "https://api.fireworks.ai/inference/v1"),
        ProviderPreset("perplexity", "Perplexity", ProviderKind.OPENAI_COMPAT, "https://api.perplexity.ai", note = "Type model names yourself if the list is empty"),
        ProviderPreset("custom", "Custom endpoint", ProviderKind.OPENAI_COMPAT, "", keyRequired = false,
            note = "Ollama, LM Studio or any OpenAI-compatible server, e.g. http://192.168.1.20:11434/v1"),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** Model preselected for Anthropic (the current default Claude model). */
    const val ANTHROPIC_DEFAULT_MODEL = "claude-opus-5-5"
}

/**
 * Checks a custom endpoint URL. HTTPS is always allowed; plain HTTP only to
 * hosts on the local network (home PC, Tailscale), never to the internet,
 * because the API key and chats would travel unencrypted.
 */
object EndpointPolicy {
    sealed interface Result {
        data class Ok(val normalized: String) : Result
        data class Rejected(val reason: String) : Result
    }

    fun check(raw: String): Result {
        val url = raw.trim().trimEnd('/')
        val uri = runCatching { URI(url) }.getOrNull() ?: return Result.Rejected("Not a valid URL")
        val host = uri.host ?: return Result.Rejected("The URL needs a host, e.g. http://192.168.1.20:11434/v1")
        return when (uri.scheme?.lowercase()) {
            "https" -> Result.Ok(url)
            "http" -> if (isLocalHost(host)) Result.Ok(url)
            else Result.Rejected("Plain http:// is only allowed on your local network. Use https:// for internet servers.")
            else -> Result.Rejected("Use an http:// or https:// URL")
        }
    }

    fun isLocalHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".ts.net")) return true
        val parts = h.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4 && h.count { it == '.' } == 3) {
            val (a, b) = parts
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
                (a == 100 && b in 64..127) || (a == 169 && b == 254)
        }
        if (h.contains(':')) return runCatching { InetAddress.getByName(h).let { it.isSiteLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress } }.getOrDefault(false) || h.startsWith("fd")
        return false
    }
}
