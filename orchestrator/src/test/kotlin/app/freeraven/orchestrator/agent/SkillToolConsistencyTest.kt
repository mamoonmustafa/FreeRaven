package app.freeraven.orchestrator.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Before a phase's skills switch on (SkillLibrary.availablePhase), every tool they name must
 * exist. Keep [SHIPPED] in step with AgentModule (built-ins) and CapabilitiesModule (phone tools).
 */
class SkillToolConsistencyTest {
    private val SHIPPED = setOf(
        // Built-ins (AgentModule)
        "time_now", "calculator", "web_search", "web_read", "web_screenshot", "memory_save", "memory_search", "agent_delegate", "ask_bot",
        "image_generate",
        // Phone (CapabilitiesModule)
        "alarm_set", "timer_start", "flashlight_toggle", "device_status", "apps_launch", "settings_open", "maps_navigate",
        "contacts_search", "phone_call", "sms_send", "sms_read", "whatsapp_send_message", "telegram_share", "youtube_search", "spotify_search", "web_open", "calendar_read", "calendar_create_event", "location_get", "camera_capture",
        "files_search", "notifications_read", "media_control", "gallery_search",
        "wifi_set", "bluetooth_set", "mobile_data_set", "settings_write", "apps_manage", "input_inject", "shell_run", "screen_read", "screen_act",
    )

    private val skills by lazy { SkillPackParser.parse(File("src/main/assets/skills.json").readText()) }

    @Test fun everySkillThatIsOnHasItsTools() {
        val phase = 3 // SkillLibrary.availablePhase
        val missing = skills.filter { it.phase <= phase }.flatMap { s -> s.tools.filter { it !in SHIPPED }.map { "${s.id}: $it" } }
        assertEquals("skills naming tools that do not exist", emptyList<String>(), missing)
    }

    @Test fun phaseThreeSkillsExist() {
        val p3 = skills.filter { it.phase == 3 }.map { it.id }
        assertTrue("phone skills", p3.containsAll(listOf("alarm-timer", "call-or-text", "find-photos", "system-toggles")))
    }
}
