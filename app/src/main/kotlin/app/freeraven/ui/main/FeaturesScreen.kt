package app.freeraven.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.theme.TileColors

/** One thing FreeRaven can do: what it is, where to find it, and where a tap takes you ([go]: a route, or "tab:<name>"). */
internal class Feature(val title: String, val what: String, val where: String, val icon: ImageVector, val color: Color, val go: String? = null)

internal val FEATURES: List<Pair<String, List<Feature>>> = listOf(
    "Chat" to listOf(
        Feature("Private chat on the phone", "Talk to AI models that run on this phone, even offline", "Chats", RavenIcons.Chat, TileColors.Brand, "tab:chat"),
        Feature("FreeBird", "Control FreeBird on your PC from this phone", "Settings → FreeBird", RavenIcons.Phone, TileColors.Blue, Routes.FREEBIRD),
        Feature("Cloud models", "Optional: use your own keys for bigger cloud models", "Settings → Cloud providers", RavenIcons.Cloud, TileColors.Blue, Routes.CLOUD),
        Feature("Group chats", "Several bots in one conversation", "Chats → New group chat", RavenIcons.People, TileColors.Brand, "tab:chat"),
        Feature("Photos and screenshots", "Send a photo or screenshot; its text is read and vision models see it", "+ in a chat", RavenIcons.Image, TileColors.Pink, "tab:chat"),
        Feature("Text files", "Attach a text file to a message", "+ in a chat", RavenIcons.Attach, TileColors.Gray, "tab:chat"),
        Feature("Thinking", "Let the model think before answering, per chat", "Thinking in a chat's header", RavenIcons.Bulb, TileColors.Yellow, "tab:chat"),
        Feature("Web search and pages", "Search the web, read pages and take page screenshots", "Settings → Web search", RavenIcons.Globe, TileColors.Blue, Routes.WEB),
    ),
    "Images" to listOf(
        Feature("Image studio", "Draw a 512 × 512 picture from a description, on the phone (Jeveration)", "Settings → Image studio",
            RavenIcons.Image, TileColors.Pink, Routes.IMAGES),
        Feature("Pictures in chat", "Ask any bot to draw something, or use Create image; save or share the result", "+ in a chat",
            RavenIcons.Image, TileColors.Brand, "tab:chat"),
    ),
    "Voice" to listOf(
        Feature("Voice typing", "Speak instead of typing; recognised on the phone", "Mic button in a chat", RavenIcons.Mic, TileColors.Red, "tab:chat"),
        Feature("Read replies aloud", "Hear replies in the bot's voice", "Speaker icon in a chat's header", RavenIcons.Speaker, TileColors.Orange, "tab:chat"),
        Feature("Voice conversation", "Hands-free back-and-forth talk; approvals by yes or no", "Phone icon in a chat's header", RavenIcons.Call, TileColors.Green, "tab:chat"),
        Feature("Default assistant", "Hold the power button to talk to Raven over any app", "Settings → Default assistant", RavenIcons.Raven, TileColors.Brand, "tab:settings"),
        Feature("What's on my screen", "From the power-button panel: Raven explains, reads or translates the screen", "Power-button panel", RavenIcons.Eye, TileColors.Indigo, "tab:settings"),
    ),
    "Bots and agents" to listOf(
        Feature("Bots", "Your own assistants: name, look, model, voice and tools", "Bots", RavenIcons.Bots, TileColors.Brand, "tab:bots"),
        Feature("Agents", "Background tasks with live steps and a report", "Agents", RavenIcons.Agents, TileColors.Indigo, "tab:agents"),
        Feature("Routines", "Run an agent at set times, e.g. a morning briefing", "Agents → Routines", RavenIcons.Clock, TileColors.Orange, "tab:agents"),
        Feature("Skills", "Ready-made know-how bots use; write your own", "Settings → Skills", RavenIcons.Book, TileColors.Purple, Routes.SKILLS),
        Feature("Rules", "Things every bot must never do, or always do", "Settings → Rules", RavenIcons.Shield, TileColors.Red, Routes.RULES),
        Feature("Memory", "Bots remember what you ask them to and find it later", "Bot tools: Remember", RavenIcons.Spark, TileColors.Purple, "tab:bots"),
        Feature("Approvals", "Calls, texts, taps and changes always ask you first", "Shown in chat and as a notification", RavenIcons.Check, TileColors.Green),
    ),
    "Phone" to listOf(
        Feature("Phone functions", "Alarms, timers, contacts, calls, texts, calendar, location, directions, camera, files, notifications, music, flashlight",
            "Settings → Phone access", RavenIcons.Phone, TileColors.Green, Routes.PHONE),
        Feature("Photo search", "Find photos by description, by example or by the text in them", "Settings → Phone access", RavenIcons.Search, TileColors.Pink, Routes.PHONE),
        Feature("System switches", "Wi-Fi, Bluetooth, mobile data, brightness and apps, with Shizuku", "Settings → Phone access", RavenIcons.Wifi, TileColors.Blue, Routes.PHONE),
        Feature("Screen access", "Bots read the app on screen and tap or type for you (asks first)", "Settings → Phone access", RavenIcons.Tap, TileColors.Indigo, Routes.PHONE),
        Feature("Connectors", "WhatsApp, Telegram, YouTube, Spotify, browser and MCP servers", "Settings → Connectors", RavenIcons.Box, TileColors.Indigo, Routes.CONNECTORS),
    ),
    "Models and speed" to listOf(
        Feature("Models", "Download chat models up to 8B, vision add-ons and voice models", "Settings → Models", RavenIcons.Cpu, TileColors.Indigo, Routes.MODELS),
        Feature("Speed test", "Finds the fastest setting for each model", "Models → long-press a model", RavenIcons.Gauge, TileColors.Green, Routes.MODELS),
        Feature("Heat guard", "Slows down or pauses replies when the phone gets hot", "Automatic", RavenIcons.Sun, TileColors.Orange),
        Feature("Context and tools", "How much a chat remembers, and when the model unloads to free memory", "Settings → Context and tools", RavenIcons.Sliders, TileColors.Gray, Routes.CONTEXT),
    ),
    "Privacy and help" to listOf(
        Feature("Privacy", "What stays on the phone and what may go to a cloud model", "Settings → Privacy and security", RavenIcons.Lock, TileColors.Gray, Routes.PRIVACY),
        Feature("Exit button", "Stops everything, frees the model's memory and closes the app", "Red power icon in Chats", RavenIcons.Power, TileColors.Red, "tab:chat"),
        Feature("Self-test", "Checks every part of the app and makes a report to share", "Settings → Self-test", RavenIcons.Check, TileColors.Green, Routes.SELF_TEST),
        Feature("Logs and crash reports", "What happened, for fixing problems", "Settings → Logs", RavenIcons.Bug, TileColors.Gray, Routes.LOGS),
        Feature("Light and dark", "Follows the phone, or pick one", "Settings → Appearance", RavenIcons.Moon, TileColors.Indigo, "tab:settings"),
    ),
)

/** Settings → Features: everything FreeRaven can do and where to find it. Tapping a row goes there. */
@Composable
fun FeaturesScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Features", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Hint("Everything FreeRaven can do. Tap a row to go there.")
            FEATURES.forEach { (group, list) ->
                SectionLabel(group)
                RavenCard {
                    list.forEachIndexed { i, f ->
                        if (i > 0) RowDivider()
                        ListRow(f.title, subtitle = "${f.what}\n${f.where}", icon = f.icon, iconColor = f.color,
                            chevron = f.go != null, onClick = f.go?.let { g -> { onOpen(g) } })
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
