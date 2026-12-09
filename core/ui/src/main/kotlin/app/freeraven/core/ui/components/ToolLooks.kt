package app.freeraven.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.theme.TileColors

/** How a tool appears to people: a friendly name, an icon and a tile colour (never "sms_send"). */
data class ToolLook(val name: String, val icon: ImageVector, val color: Color)

object ToolLooks {
    private val looks = mapOf(
        "alarm_set" to ToolLook("Set alarm", RavenIcons.Alarm, TileColors.Orange),
        "timer_start" to ToolLook("Timer", RavenIcons.Timer, TileColors.Orange),
        "contacts_search" to ToolLook("Contacts", RavenIcons.Person, TileColors.Gray),
        "phone_call" to ToolLook("Call", RavenIcons.Call, TileColors.Green),
        "sms_send" to ToolLook("Text message", RavenIcons.Sms, TileColors.Green),
        "sms_read" to ToolLook("Read texts", RavenIcons.Sms, TileColors.Green),
        "notifications_read" to ToolLook("Notifications", RavenIcons.Bell, TileColors.Red),
        "calendar_read" to ToolLook("Calendar", RavenIcons.Calendar, TileColors.Red),
        "calendar_create_event" to ToolLook("Add event", RavenIcons.CalendarAdd, TileColors.Red),
        "location_get" to ToolLook("Location", RavenIcons.Location, TileColors.Blue),
        "maps_navigate" to ToolLook("Directions", RavenIcons.MapPin, TileColors.Green),
        "gallery_search" to ToolLook("Photos", RavenIcons.Image, TileColors.Pink),
        "camera_capture" to ToolLook("Camera", RavenIcons.Camera, TileColors.Dark),
        "files_search" to ToolLook("Files", RavenIcons.Folder, TileColors.Blue),
        "media_control" to ToolLook("Music", RavenIcons.Music, TileColors.Pink),
        "flashlight_toggle" to ToolLook("Flashlight", RavenIcons.Flash, TileColors.Yellow),
        "device_status" to ToolLook("Phone status", RavenIcons.Battery, TileColors.Green),
        "apps_launch" to ToolLook("Open apps", RavenIcons.Grid, TileColors.Indigo),
        "settings_open" to ToolLook("Settings pages", RavenIcons.Settings, TileColors.Gray),
        "wifi_set" to ToolLook("Wi-Fi", RavenIcons.Wifi, TileColors.Blue),
        "bluetooth_set" to ToolLook("Bluetooth", RavenIcons.Bluetooth, TileColors.Blue),
        "mobile_data_set" to ToolLook("Mobile data", RavenIcons.Signal, TileColors.Green),
        "settings_write" to ToolLook("Display and brightness", RavenIcons.Sun, TileColors.Blue),
        "apps_manage" to ToolLook("Manage apps", RavenIcons.Box, TileColors.Gray),
        "input_inject" to ToolLook("Tap and type", RavenIcons.Tap, TileColors.Indigo),
        "shell_run" to ToolLook("Shell commands", RavenIcons.Terminal, TileColors.Dark),
        "web_search" to ToolLook("Web search", RavenIcons.Globe, TileColors.Blue),
        "web_read" to ToolLook("Read web pages", RavenIcons.Doc, TileColors.Blue),
        "web_screenshot" to ToolLook("Web screenshot", RavenIcons.Camera, TileColors.Blue),
        "memory_save" to ToolLook("Remember", RavenIcons.Spark, TileColors.Purple),
        "memory_search" to ToolLook("Search memory", RavenIcons.Search, TileColors.Purple),
        "calculator" to ToolLook("Calculator", RavenIcons.Calculator, TileColors.Orange),
        "time_now" to ToolLook("Date and time", RavenIcons.Clock, TileColors.Orange),
        "agent_delegate" to ToolLook("Hand to an agent", RavenIcons.Agents, TileColors.Brand),
        "ask_bot" to ToolLook("Ask another bot", RavenIcons.Bots, TileColors.Brand),
        "whatsapp_send_message" to ToolLook("WhatsApp", RavenIcons.Sms, TileColors.Green),
        "gmail_search" to ToolLook("Gmail", RavenIcons.Mail, TileColors.Red),
        "telegram_share" to ToolLook("Telegram", RavenIcons.Send, TileColors.Blue),
        "youtube_search" to ToolLook("YouTube", RavenIcons.Play, TileColors.Red),
        "spotify_search" to ToolLook("Spotify", RavenIcons.Music, TileColors.Green),
        "web_open" to ToolLook("Open web page", RavenIcons.Globe, TileColors.Blue),
        "screen_read" to ToolLook("Read the screen", RavenIcons.Eye, TileColors.Indigo),
        "screen_act" to ToolLook("Tap and type on screen", RavenIcons.Tap, TileColors.Indigo),
    )

    /** Look for a tool name; unknown tools get a readable version of their name. */
    fun of(tool: String): ToolLook = looks[tool.trim()] ?: ToolLook(
        tool.trim().replace('_', ' ').replaceFirstChar { it.uppercase() }, RavenIcons.Spark, TileColors.Gray)
}
