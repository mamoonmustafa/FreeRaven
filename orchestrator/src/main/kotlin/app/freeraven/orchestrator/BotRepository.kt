package app.freeraven.orchestrator

import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.db.BotDao
import app.freeraven.core.data.db.BotEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Portable bot definition for import/export. Holds no keys or chat history. */
@Serializable
data class BotExport(
    val format: String = FORMAT,
    val version: Int = 1,
    val name: String,
    val personality: String,
    val systemPrompt: String,
    val avatarColor: Long,
    val modelId: String? = null,
    val voiceId: String? = null,
    val toolIds: List<String> = emptyList(),
) {
    companion object {
        const val FORMAT = "freeraven-bot"
    }
}

object BotJson {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    fun export(bot: BotEntity): String = json.encodeToString(
        BotExport.serializer(),
        BotExport(name = bot.name, personality = bot.personality, systemPrompt = bot.systemPrompt,
            avatarColor = bot.avatarColor, modelId = bot.modelId, voiceId = bot.voiceId, toolIds = bot.toolIds),
    )

    /** Parses an exported bot into a new bot with a fresh id. */
    fun import(text: String, now: Long = System.currentTimeMillis()): BotEntity {
        val e = runCatching { json.decodeFromString(BotExport.serializer(), text) }
            .getOrElse { throw IllegalArgumentException("This is not a FreeRaven bot file") }
        require(e.format == BotExport.FORMAT) { "This is not a FreeRaven bot file" }
        require(e.version <= 1) { "This bot file was made by a newer version of FreeRaven" }
        require(e.name.isNotBlank()) { "The bot has no name" }
        return BotEntity(
            id = UUID.randomUUID().toString(), name = e.name.take(60), avatarColor = e.avatarColor,
            personality = e.personality.take(200), systemPrompt = e.systemPrompt.take(20_000),
            modelId = e.modelId, voiceId = e.voiceId, toolIds = e.toolIds, createdAt = now, updatedAt = now,
        )
    }
}

@Singleton
class BotRepository @Inject constructor(
    private val dao: BotDao,
    private val settings: SettingsRepository,
) {
    val bots: Flow<List<BotEntity>> = dao.observeActive()

    suspend fun get(id: String) = dao.get(id)

    suspend fun save(bot: BotEntity) = dao.upsert(bot.copy(updatedAt = System.currentTimeMillis()))

    suspend fun delete(bot: BotEntity) = dao.delete(bot)

    suspend fun search(query: String) = dao.search(query)

    fun newBot(): BotEntity {
        val now = System.currentTimeMillis()
        return BotEntity(UUID.randomUUID().toString(), "", PALETTE.random(), "", "", null, null, DEFAULT_TOOLS,
            createdAt = now, updatedAt = now)
    }

    /** Creates Raven, the default assistant, the first time the app runs. */
    suspend fun ensureDefaults() {
        if (settings.seededDefaults()) {
            upgradeRavenTools()
            return
        }
        val now = System.currentTimeMillis()
        if (dao.get(RAVEN_ID) == null) dao.upsert(
            BotEntity(
                id = RAVEN_ID, name = "Raven", avatarColor = 0xFF3EE0C5, personality = "Calm, direct, a little dry",
                systemPrompt = "You are Raven, the user's personal assistant on their phone. Be brief and clear. " +
                    "Ask before doing anything that cannot be undone.",
                modelId = null, voiceId = null, toolIds = DEFAULT_TOOLS, pinned = true, createdAt = now, updatedAt = now, avatarIcon = "raven",
            ),
        )
        settings.markSeeded()
        settings.setDefaultToolsVersion(DEFAULT_TOOLS_VERSION)
    }

    /** Adds the tools introduced after the user's version to Raven, without re-adding ones they removed. */
    private suspend fun upgradeRavenTools() {
        val have = settings.defaultToolsVersion()
        if (have >= DEFAULT_TOOLS_VERSION) return
        dao.get(RAVEN_ID)?.let { raven ->
            val added = TOOLS_ADDED.filterKeys { it > have }.values.flatten().filter { it !in raven.toolIds }
            if (added.isNotEmpty()) dao.upsert(raven.copy(toolIds = raven.toolIds + added, updatedAt = System.currentTimeMillis()))
        }
        settings.setDefaultToolsVersion(DEFAULT_TOOLS_VERSION)
    }

    companion object {
        const val RAVEN_ID = "raven"
        /** Bump when DEFAULT_TOOLS grows, and list the new tools in TOOLS_ADDED. */
        const val DEFAULT_TOOLS_VERSION = 6
        /** version -> tools that joined the defaults in it (v1 = 0.3.0, before the Phase 3 tools). */
        val TOOLS_ADDED = mapOf(2 to listOf("device_status", "alarm_set", "timer_start", "flashlight_toggle", "apps_launch",
            "settings_open", "maps_navigate", "contacts_search", "calendar_read", "calendar_create_event", "location_get",
            "camera_capture", "files_search", "notifications_read", "media_control", "gallery_search",
            "wifi_set", "bluetooth_set", "mobile_data_set", "settings_write"),
            3 to listOf("sms_read"),
            4 to listOf("whatsapp_send_message", "telegram_share", "youtube_search", "spotify_search", "web_open"),
            5 to listOf("screen_read", "screen_act"),
            6 to listOf("image_generate"))
        /** Tools a new bot may use. */
        val DEFAULT_TOOLS = listOf("web_search", "web_read", "calculator", "time_now", "memory_save", "memory_search", "agent_delegate",
            // Phone tools that read, or that ask before doing anything. Personal data (contacts, calendar,
            // location, files) is only sent to a cloud model after the user approves. Calls and texts are opt-in per bot.
            "device_status", "alarm_set", "timer_start", "flashlight_toggle", "apps_launch", "settings_open", "maps_navigate",
            "contacts_search", "calendar_read", "calendar_create_event", "location_get", "camera_capture", "files_search",
            "notifications_read", "media_control", "gallery_search", "sms_read",
            // App connectors: open the app with the message or search ready; the user finishes there.
            "whatsapp_send_message", "telegram_share", "youtube_search", "spotify_search", "web_open",
            // Screen: offered only once the user turns on Screen access; every tap or typed text asks first.
            "screen_read", "screen_act",
            // System switches: with Shizuku they switch directly, otherwise they open Settings. Both ask first.
            "wifi_set", "bluetooth_set", "mobile_data_set", "settings_write",
            // Pictures with Jeveration, on the phone: offered only once the image model is downloaded.
            "image_generate")
        val PALETTE = listOf(0xFF3EE0C5, 0xFF8AB4FF, 0xFFFFB454, 0xFFC9A8FF, 0xFFFF8FA3, 0xFF9BE37A)
    }
}
