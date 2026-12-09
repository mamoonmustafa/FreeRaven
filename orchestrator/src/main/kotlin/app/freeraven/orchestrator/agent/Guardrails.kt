package app.freeraven.orchestrator.agent

import app.freeraven.core.data.db.RuleDao
import app.freeraven.core.data.db.RuleEntity
import app.freeraven.core.data.db.RuleKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class GuardrailEffect { BLOCK, ASK }

/**
 * The code-enforced form of a guardrail, stored in RuleEntity.enforcedJson.
 * Applies to [tools]; optionally only inside a daily time window and/or only for some numbers.
 */
@Serializable
data class EnforcedRule(
    val tools: List<String>,
    val effect: GuardrailEffect = GuardrailEffect.BLOCK,
    /** Minutes after midnight; the window may wrap past midnight (22:00–07:00). */
    val fromMinute: Int? = null,
    val toMinute: Int? = null,
    /** Only calls/texts to these numbers (digits only). Empty: everyone. */
    val numbers: List<String> = emptyList(),
) {
    fun inWindow(now: LocalTime): Boolean {
        val from = fromMinute ?: return true
        val to = toMinute ?: return true
        val m = now.hour * 60 + now.minute
        return if (from <= to) m in from until to else m >= from || m < to
    }

    fun coversNumber(args: JsonObject): Boolean {
        if (numbers.isEmpty()) return true
        val n = (args["number"] as? JsonPrimitive)?.contentOrNull?.filter { it.isDigit() } ?: return true // unknown target: apply
        return numbers.any { it.takeLast(9) == n.takeLast(9) }
    }
}

/** How the app read a guardrail; shown to the user before it is enforced. */
data class GuardrailInterpretation(
    val rule: EnforcedRule?,
    /** Plain-language summary, e.g. "Blocks phone calls between 22:00 and 07:00". */
    val description: String,
    /** Words the parser could not account for; if any, enforcement is off unless the user turns it on. */
    val unclear: List<String>,
) {
    val confident get() = rule != null && unclear.isEmpty()
}

/**
 * Deterministic guardrail parser: no model involved, so the same words always give the same
 * rule. It only claims what it understood; anything else stays a prompt-only rule.
 */
object GuardrailParser {
    private enum class Act { CALL, SEND, READ, WRITE, DELETE, OPEN, CAPTURE, BUY, RUN, USE }

    private class ToolEntry(val tool: String, val label: String, val topics: List<String>, val acts: Set<Act>)

    // Includes tools that arrive later (Shizuku, gallery, connectors) so rules written now keep working.
    private val TOOLS = listOf(
        ToolEntry("phone_call", "phone calls", listOf("call", "calls", "calling", "phone", "ring", "dial"), setOf(Act.CALL, Act.USE)),
        ToolEntry("sms_send", "text messages", listOf("text", "texts", "texting", "sms", "message", "messages", "messaging"), setOf(Act.SEND, Act.USE)),
        ToolEntry("sms_read", "reading your text messages", listOf("text", "texts", "sms", "message", "messages", "inbox"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("telegram_share", "Telegram messages", listOf("telegram"), setOf(Act.SEND, Act.USE)),
        ToolEntry("youtube_search", "YouTube", listOf("youtube", "video", "videos"), setOf(Act.OPEN, Act.USE)),
        ToolEntry("spotify_search", "Spotify", listOf("spotify", "music", "song", "songs"), setOf(Act.OPEN, Act.USE)),
        ToolEntry("web_open", "opening web pages", listOf("website", "websites", "web page", "browser", "link", "links"), setOf(Act.OPEN, Act.USE)),
        ToolEntry("whatsapp_send_message", "WhatsApp messages", listOf("whatsapp", "message", "messages"), setOf(Act.SEND, Act.USE)),
        ToolEntry("gmail_draft", "emails", listOf("email", "emails", "e-mail", "e-mails", "mail"), setOf(Act.SEND, Act.WRITE, Act.USE)),
        ToolEntry("location_get", "your location", listOf("location", "whereabouts", "where i am"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("maps_navigate", "directions", listOf("directions", "navigate", "navigation", "maps"), setOf(Act.OPEN, Act.USE)),
        ToolEntry("contacts_search", "your contacts", listOf("contact", "contacts", "address book"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("calendar_read", "reading your calendar", listOf("calendar", "event", "events", "meeting", "meetings", "appointment", "appointments"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("calendar_create_event", "adding calendar events", listOf("calendar", "event", "events", "meeting", "meetings", "appointment", "appointments"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("gallery_search", "searching your photos", listOf("photo", "photos", "picture", "pictures", "gallery", "image", "images"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("camera_capture", "the camera", listOf("camera", "photo", "photos", "picture", "pictures", "selfie", "selfies"), setOf(Act.CAPTURE, Act.USE)),
        // Made pictures are not photos: "never take photos" stays the camera only.
        ToolEntry("image_generate", "drawing pictures", listOf("image", "images", "picture", "pictures", "drawing", "drawings", "art",
            "artwork", "illustration", "illustrations"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("files_search", "your files", listOf("file", "files", "document", "documents", "folder", "folders"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("notifications_read", "reading notifications", listOf("notification", "notifications"), setOf(Act.READ, Act.SEND, Act.USE)),
        ToolEntry("apps_launch", "opening apps", listOf("app", "apps", "application", "applications"), setOf(Act.OPEN, Act.USE)),
        ToolEntry("apps_manage", "uninstalling, disabling or closing apps", listOf("app", "apps", "application", "applications"), setOf(Act.DELETE, Act.WRITE, Act.USE)),
        ToolEntry("wifi_set", "switching Wi-Fi", listOf("wifi", "wi-fi"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("bluetooth_set", "switching Bluetooth", listOf("bluetooth"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("mobile_data_set", "switching mobile data", listOf("mobile data", "cellular", "cellular data"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("settings_write", "changing settings", listOf("setting", "settings", "brightness", "dark mode", "night mode"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("screen_read", "reading your screen", listOf("screen", "screens", "what's on screen"), setOf(Act.READ, Act.CAPTURE, Act.SEND, Act.USE)),
        ToolEntry("screen_act", "tapping and typing on the screen", listOf("screen", "tap", "taps", "tapping", "typing", "touch"), setOf(Act.USE, Act.WRITE, Act.OPEN)),
        ToolEntry("input_inject", "tapping and typing on the screen", listOf("screen", "tap", "taps", "tapping", "typing", "input", "touch"), setOf(Act.USE, Act.WRITE, Act.OPEN)),
        ToolEntry("shell_run", "shell commands", listOf("shell", "command", "commands", "adb", "terminal"), setOf(Act.RUN, Act.USE)),
        ToolEntry("web_search", "web searches", listOf("web", "internet", "online", "google"), setOf(Act.READ, Act.OPEN, Act.USE)),
        ToolEntry("web_read", "opening web pages", listOf("web", "internet", "link", "links", "website", "websites", "page", "pages", "url", "urls", "site", "sites"), setOf(Act.OPEN, Act.READ, Act.USE)),
        ToolEntry("web_screenshot", "web page screenshots", listOf("link", "links", "website", "websites", "page", "pages", "url", "urls", "site", "sites", "screenshot", "screenshots"), setOf(Act.OPEN, Act.CAPTURE, Act.USE)),
        ToolEntry("alarm_set", "setting alarms", listOf("alarm", "alarms"), setOf(Act.WRITE, Act.USE)),
        ToolEntry("timer_start", "starting timers", listOf("timer", "timers"), setOf(Act.WRITE, Act.OPEN, Act.USE)),
        ToolEntry("flashlight_toggle", "the flashlight", listOf("flashlight", "torch"), setOf(Act.WRITE, Act.OPEN, Act.USE)),
        ToolEntry("media_control", "music and media", listOf("music", "media", "song", "songs", "video", "videos", "playback"), setOf(Act.OPEN, Act.WRITE, Act.USE)),
    )

    private val VERBS: Map<String, Act> = buildMap {
        listOf("call", "calls", "calling", "ring", "dial", "phone").forEach { put(it, Act.CALL) }
        listOf("send", "sending", "text", "texting", "message", "email", "reply", "forward", "share", "sharing", "post", "tell").forEach { put(it, Act.SEND) }
        listOf("read", "reading", "see", "look", "check", "access", "get", "find", "search", "searching", "know", "show").forEach { put(it, Act.READ) }
        listOf("add", "adding", "create", "book", "schedule", "set", "change", "changing", "edit", "move", "turn", "toggle",
            "switch", "enable", "disable", "modify", "alter", "draw", "drawing", "paint", "painting", "generate", "generating").forEach { put(it, Act.WRITE) }
        listOf("delete", "deleting", "remove", "removing", "uninstall", "uninstalling", "erase", "wipe", "clear", "close",
            "kill", "stop", "install", "installing").forEach { put(it, Act.DELETE) }
        listOf("open", "opening", "launch", "start", "visit", "browse", "click", "follow", "play", "navigate").forEach { put(it, Act.OPEN) }
        listOf("take", "taking", "capture", "photograph", "record").forEach { put(it, Act.CAPTURE) }
        listOf("buy", "pay", "purchase", "spend", "order", "subscribe").forEach { put(it, Act.BUY) }
        listOf("run", "execute").forEach { put(it, Act.RUN) }
        listOf("use", "using", "control", "touch").forEach { put(it, Act.USE) }
    }

    private val STOP = setOf(
        "never", "dont", "don't", "do", "not", "no", "must", "should", "shall", "can", "cannot", "can't", "may", "ever", "please",
        "my", "me", "i", "i'm", "mine", "you", "your", "anyone", "anybody", "someone", "somebody", "anything", "something", "any",
        "a", "an", "the", "to", "or", "and", "of", "on", "in", "at", "for", "with", "it", "its", "them", "they", "about", "all",
        "from", "by", "be", "is", "are", "this", "that", "these", "those", "up", "out", "off", "into", "over", "without",
        "first", "before", "after", "between", "until", "till", "am", "pm", "a.m.", "p.m.", "night", "nights", "o'clock",
        "always", "ask", "asking", "showing", "confirm", "confirming", "checking", "approval", "permission", "agents", "bots", "agent", "bot",
        "people", "person", "number", "numbers", "phone's", "the", "also", "either", "neither", "nor", "time", "times",
    )

    private val ASK = Regex("""without (asking|showing|checking|telling|confirming|my (ok|okay|approval|permission))|ask(ing)? (me )?(first|before)|always ask|check with me|confirm with me|my (ok|okay|approval|permission) first""", RegexOption.IGNORE_CASE)
    private val CLOCK = """(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?"""
    private val BETWEEN = Regex("""(?:between|from)\s+$CLOCK\s+(?:and|to|-|until|till)\s+$CLOCK""", RegexOption.IGNORE_CASE)
    private val AFTER = Regex("""after\s+$CLOCK""", RegexOption.IGNORE_CASE)
    private val BEFORE = Regex("""before\s+$CLOCK""", RegexOption.IGNORE_CASE)
    private val AT_NIGHT = Regex("""\b(at|during the)\s+night\b|\bovernight\b""", RegexOption.IGNORE_CASE)
    private val NUMBER = Regex("""\+?\d[\d\s().\-]{5,}\d""")

    fun parse(text: String): GuardrailInterpretation {
        var rest = " " + text.lowercase().replace('’', '\'') + " "
        val effect = if (ASK.containsMatchIn(rest)) GuardrailEffect.ASK else GuardrailEffect.BLOCK
        rest = ASK.replace(rest, " ")

        // Numbers first, so their digits are not read as times.
        val numbers = NUMBER.findAll(rest).map { it.value.filter(Char::isDigit) }.filter { it.length >= 6 }.toList()
        rest = NUMBER.replace(rest, " ")

        var window: Pair<Int, Int>? = null
        BETWEEN.find(rest)?.let { m ->
            val a = minutes(m.groupValues[1], m.groupValues[2], m.groupValues[3])
            val b = minutes(m.groupValues[4], m.groupValues[5], m.groupValues[6])
            if (a != null && b != null) { window = a to b; rest = rest.replace(m.value, " ") }
        }
        if (window == null) AFTER.find(rest)?.let { m ->
            minutes(m.groupValues[1], m.groupValues[2], m.groupValues[3])?.let { a ->
                // "after 10 pm" means overnight, until the morning.
                window = a to if (a >= 18 * 60) 7 * 60 else 24 * 60
                rest = rest.replace(m.value, " ")
            }
        }
        if (window == null) BEFORE.find(rest)?.let { m ->
            minutes(m.groupValues[1], m.groupValues[2], m.groupValues[3])?.let { b -> window = 0 to b; rest = rest.replace(m.value, " ") }
        }
        if (window == null && AT_NIGHT.containsMatchIn(rest)) { window = 22 * 60 to 7 * 60; rest = AT_NIGHT.replace(rest, " ") }

        val words = Regex("""[a-z][a-z'\-]*""").findAll(rest).map { it.value.trim('\'', '-') }.filter { it.isNotEmpty() }.toList()
        val phrase = " " + words.joinToString(" ") + " "
        val acts = words.mapNotNull { VERBS[it] }.toSet()
        val matched = TOOLS.filter { e ->
            e.topics.any { " $it " in phrase } && (acts.isEmpty() || acts.any { it in e.acts } || Act.USE in acts)
        }
        val known = TOOLS.flatMap { it.topics }.flatMap { it.split(' ') }.toSet() + VERBS.keys + STOP
        val unclear = words.filter { it !in known && it.length > 2 }.distinct()

        if (matched.isEmpty()) {
            val why = if (Act.BUY in acts) "No FreeRaven tool can spend money, so the model is told never to."
            else "Code can't check this one, so it stays in every prompt and the model follows it."
            return GuardrailInterpretation(null, why, unclear)
        }
        val rule = EnforcedRule(matched.map { it.tool }.distinct(), effect, window?.first, window?.second, numbers)
        return GuardrailInterpretation(rule, describe(rule, matched.map { it.label }.distinct()), unclear)
    }

    fun describe(rule: EnforcedRule, labels: List<String>? = null): String {
        val what = (labels ?: rule.tools.map { t -> TOOLS.firstOrNull { it.tool == t }?.label ?: t }).joinToString(", ")
        val verb = if (rule.effect == GuardrailEffect.ASK) "Always asks you before" else "Blocks"
        val window = if (rule.fromMinute != null && rule.toMinute != null) " between ${hhmm(rule.fromMinute)} and ${hhmm(rule.toMinute)}" else ""
        val who = if (rule.numbers.isNotEmpty()) " to ${rule.numbers.joinToString()}" else ""
        return "$verb $what$who$window"
    }

    // Plain digits whatever the phone's language: this text goes to the model.
    private fun hhmm(m: Int) = String.format(java.util.Locale.US, "%02d:%02d", m / 60 % 24, m % 60)

    private fun minutes(h: String, m: String, suffix: String): Int? {
        var hour = h.toIntOrNull() ?: return null
        val minute = m.ifEmpty { "0" }.toInt()
        if (minute > 59) return null
        when (suffix.replace(".", "")) {
            "am" -> { if (hour !in 1..12) return null; if (hour == 12) hour = 0 }
            "pm" -> { if (hour !in 1..12) return null; if (hour != 12) hour += 12 }
            else -> if (hour > 24) return null
        }
        return (hour % 24) * 60 + minute
    }
}

/** Checks the user's enforced guardrails before every tool call, in code. */
@Singleton
class RuleGuardrails(private val rules: suspend () -> List<RuleEntity>, private val now: () -> LocalTime) : GuardrailEnforcer {
    @Inject constructor(dao: RuleDao) : this({ dao.enabled() }, { LocalTime.now() })

    override suspend fun blocks(toolName: String, args: JsonObject, ctx: ToolContext): String? = find(toolName, args, ctx, GuardrailEffect.BLOCK)
    override suspend fun asks(toolName: String, args: JsonObject, ctx: ToolContext): String? = find(toolName, args, ctx, GuardrailEffect.ASK)

    private suspend fun find(toolName: String, args: JsonObject, ctx: ToolContext, effect: GuardrailEffect): String? {
        val owner = ctx.agentId ?: ctx.botId
        val t = now()
        for (r in rules()) {
            if (r.kind != RuleKind.GUARDRAIL || r.enforcedJson == null || !RuleSet.appliesTo(r, owner)) continue
            val rule = runCatching { JSON.decodeFromString(EnforcedRule.serializer(), r.enforcedJson!!) }.getOrNull()
                // Fails closed: a guardrail that cannot be read blocks every tool until it is fixed.
                ?: return if (effect == GuardrailEffect.BLOCK) "${r.text} (this guardrail could not be read; fix it in Settings → Rules)" else null
            if (rule.effect == effect && toolName in rule.tools && rule.inWindow(t) && rule.coversNumber(args)) return r.text
        }
        return null
    }

    companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        fun encode(rule: EnforcedRule) = JSON.encodeToString(EnforcedRule.serializer(), rule)
    }
}
