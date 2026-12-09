package app.freeraven.capabilities.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.freeraven.capabilities.Parsing
import app.freeraven.capabilities.error
import app.freeraven.capabilities.open
import app.freeraven.capabilities.params
import app.freeraven.capabilities.text
import app.freeraven.core.data.db.CapabilityMethod
import app.freeraven.orchestrator.agent.CapabilitySpec
import app.freeraven.orchestrator.agent.ForegroundBridge
import app.freeraven.orchestrator.agent.PhoneTool
import app.freeraven.orchestrator.agent.ToolContext
import app.freeraven.orchestrator.agent.ToolResult
import app.freeraven.orchestrator.agent.ToolRisk
import app.freeraven.orchestrator.agent.ToolSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject

private const val APPS = "Apps"

/** Which of these apps is installed, first match wins (e.g. WhatsApp or WhatsApp Business). */
private fun Context.installed(vararg packages: String): String? = packages.firstOrNull { p ->
    runCatching { packageManager.getPackageInfo(p, 0) }.isSuccess
}

/**
 * WhatsApp (Phase 4 connector): opens the chat with the message typed in. The user taps Send in
 * WhatsApp, so nothing is sent by FreeRaven itself; it still asks first because it names a person.
 */
class WhatsAppMessageTool @Inject constructor(@ApplicationContext private val context: Context, private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("whatsapp_send_message",
        "Open WhatsApp with a message ready to send to a phone number; the user taps Send. Use contacts_search first to get the number.", params {
            string("number", "Phone number with country code, e.g. +92 300 1234567")
            string("text", "The message")
        })
    override val risk = ToolRisk.SENSITIVE
    override val capability = CapabilitySpec("WhatsApp", APPS, CapabilityMethod.INTENT, how = "Opens WhatsApp with the message ready; you tap Send")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val raw = args.text("number") ?: return error("Missing number")
        val number = Parsing.phoneNumber(raw) ?: return error("\"$raw\" is not a phone number. Look it up with contacts_search.")
        val text = args.text("text") ?: return error("Missing text")
        val pkg = context.installed("com.whatsapp", "com.whatsapp.w4b") ?: return error("WhatsApp is not installed on this phone.")
        // wa.me needs the number without "+" or spaces.
        val uri = Uri.parse("https://wa.me/${number.removePrefix("+")}").buildUpon().appendQueryParameter("text", text.take(2000)).build()
        return bridge.open(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg), "open WhatsApp")
            ?: ToolResult("WhatsApp is open with the message to $number ready. The user taps Send to send it.")
    }
}

/** Telegram: opens Telegram's share screen with the text, so the user picks the chat and sends it. */
class TelegramShareTool @Inject constructor(@ApplicationContext private val context: Context, private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("telegram_share", "Open Telegram with a message ready; the user picks the chat and taps Send.", params {
        string("text", "The message")
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Telegram", APPS, CapabilityMethod.INTENT, how = "Opens Telegram with the message ready; you pick the chat")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val text = args.text("text") ?: return error("Missing text")
        val pkg = context.installed("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram")
            ?: return error("Telegram is not installed on this phone.")
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.take(4000)).setPackage(pkg)
        return bridge.open(send, "open Telegram") ?: ToolResult("Telegram is open with the message ready. The user picks the chat and taps Send.")
    }
}

/** YouTube: opens a search in the YouTube app (or the browser). */
class YouTubeSearchTool @Inject constructor(private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("youtube_search", "Search YouTube and show the results in the YouTube app.", params {
        string("query", "What to search for")
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("YouTube", APPS, CapabilityMethod.INTENT, how = "Opens a search in YouTube")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val q = args.text("query") ?: return error("Missing query")
        val uri = Uri.parse("https://www.youtube.com/results").buildUpon().appendQueryParameter("search_query", q).build()
        return bridge.open(Intent(Intent.ACTION_VIEW, uri), "open YouTube") ?: ToolResult("YouTube is showing results for \"$q\".")
    }
}

/** Spotify: opens a search in Spotify (playing directly would need Spotify's web API and an account link). */
class SpotifySearchTool @Inject constructor(@ApplicationContext private val context: Context, private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("spotify_search", "Search Spotify for a song, artist, album or playlist and show the results.", params {
        string("query", "What to search for, e.g. \"lofi beats\" or an artist")
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Spotify", APPS, CapabilityMethod.INTENT, how = "Opens a search in Spotify; tap to play")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val q = args.text("query") ?: return error("Missing query")
        context.installed("com.spotify.music") ?: return error("Spotify is not installed on this phone.")
        return bridge.open(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(q)}")).setPackage("com.spotify.music"), "open Spotify")
            ?: ToolResult("Spotify is showing results for \"$q\". The user taps one to play it (media_control can pause or skip later).")
    }
}

/** Opens a web page in the user's browser (Chrome or the default). */
class WebOpenTool @Inject constructor(private val bridge: ForegroundBridge) : PhoneTool {
    override val spec = ToolSpec("web_open", "Open a web page in the phone's browser for the user to see.", params {
        string("url", "The address, starting with https://")
    })
    override val risk = ToolRisk.REVERSIBLE
    override val capability = CapabilitySpec("Open web pages", APPS, CapabilityMethod.INTENT, how = "Opens the page in your browser")

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val raw = args.text("url") ?: return error("Missing url")
        val url = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        val uri = Uri.parse(url)
        // Only web pages: never intent:, file: or app-internal links a page or message could slip in.
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return error("Only http(s) web addresses can be opened.")
        return bridge.open(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE), "open web pages")
            ?: ToolResult("Opened ${uri.host} in the browser.")
    }
}

