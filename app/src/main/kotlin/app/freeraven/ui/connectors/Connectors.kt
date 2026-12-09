package app.freeraven.ui.connectors

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RavenSwitch
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.orchestrator.agent.McpRegistry
import app.freeraven.orchestrator.agent.McpServer
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectorsViewModel @Inject constructor(@ApplicationContext private val context: Context, val mcp: McpRegistry) : ViewModel() {
    val servers = mcp.servers
    fun installed(vararg pkgs: String) = pkgs.any { runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }

    /** Connects, lists the tools and returns a one-line result for the sheet. */
    suspend fun test(server: McpServer): String = runCatching { mcp.tools(server, refresh = true) }
        .fold({ list -> "Connected · ${list.size} tools" + if (list.isNotEmpty()) ": " + list.take(6).joinToString { it.spec.name.substringAfter('_').substringAfter('_') } else "" },
            { "Could not connect: ${it.message}" })
}

/** Settings → Connectors (Phase 4): apps FreeRaven can open with a message or search ready, MCP servers, and Google. */
@Composable
fun ConnectorsScreen(onBack: () -> Unit, onPhoneAccess: () -> Unit, vm: ConnectorsViewModel = hiltViewModel()) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<McpServer?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Connectors", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            SectionLabel("Apps")
            RavenCard {
                AppRow("WhatsApp", "Opens a chat with the message ready; you tap Send", RavenIcons.Sms, TileColors.Green, vm.installed("com.whatsapp", "com.whatsapp.w4b"), onPhoneAccess)
                RowDivider()
                AppRow("Telegram", "Opens Telegram with the message ready; you pick the chat", RavenIcons.Send, TileColors.Blue,
                    vm.installed("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"), onPhoneAccess)
                RowDivider()
                AppRow("YouTube", "Searches videos", RavenIcons.Play, TileColors.Red, true, onPhoneAccess)
                RowDivider()
                AppRow("Spotify", "Searches music; you tap to play", RavenIcons.Music, TileColors.Green, vm.installed("com.spotify.music"), onPhoneAccess)
                RowDivider()
                AppRow("Browser", "Opens web pages", RavenIcons.Globe, TileColors.Blue, true, onPhoneAccess)
            }
            Hint("These need nothing to set up. Turn them on or off for each bot in its tool list, or for every bot in Phone access.")

            SectionLabel("MCP servers")
            RavenCard {
                servers.forEach { s ->
                    ListRow(s.name, subtitle = s.url, icon = RavenIcons.Box, iconColor = TileColors.Indigo, chevron = true, onClick = { editing = s })
                    RowDivider()
                }
                ListRow("Add an MCP server", icon = RavenIcons.Plus, iconColor = TileColors.Brand, titleColor = Raven.colors.accent,
                    onClick = { editing = McpServer(name = "", url = "https://") })
            }
            Hint("Model Context Protocol servers (Notion, GitHub, your own…) over HTTPS. Their tools appear in each bot's tool list once you " +
                "turn the server on there. Every call that can change something asks you first.")

            SectionLabel("Google")
            RavenCard {
                ListRow("Google Calendar", subtitle = "Works already: Raven reads and adds events in the calendars synced to this phone",
                    icon = RavenIcons.Calendar, iconColor = TileColors.Red, value = "On")
                RowDivider()
                ListRow("Gmail and Drive", subtitle = "Need a Google sign-in set up for FreeRaven first (a Google Cloud project with your account as a test user). Not yet available.",
                    icon = RavenIcons.Mail, iconColor = TileColors.Gray)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    editing?.let { s -> McpEditor(s, vm, isNew = servers.none { it.id == s.id }, onDone = { editing = null }) }
}

@Composable
private fun AppRow(name: String, what: String, icon: androidx.compose.ui.graphics.vector.ImageVector, color: androidx.compose.ui.graphics.Color,
                   installed: Boolean, onPhoneAccess: () -> Unit) {
    ListRow(name, subtitle = if (installed) what else "Not installed on this phone", icon = icon, iconColor = color,
        value = if (installed) "Ready" else null, chevron = true, onClick = onPhoneAccess)
}

@Composable
private fun McpEditor(start: McpServer, vm: ConnectorsViewModel, isNew: Boolean, onDone: () -> Unit) {
    var s by remember { mutableStateOf(start) }
    var token by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    RavenSheet(onDismiss = onDone, title = if (isNew) "Add an MCP server" else s.name) {
        RavenCard {
            Field("Name", s.name, "Notion") { s = s.copy(name = it.take(40)) }
            RowDivider(inset = 14.dp)
            Field("Server address", s.url, "https://mcp.example.com/mcp") { s = s.copy(url = it.trim()) }
            RowDivider(inset = 14.dp)
            Field(if (isNew) "Access token (optional)" else "New access token (leave empty to keep)", token, "Bearer token", secret = true) { token = it.trim() }
            RowDivider()
            ListRow("On", subtitle = "Off hides its tools from every bot", icon = RavenIcons.Power, iconColor = TileColors.Green,
                trailing = { RavenSwitch(s.enabled, { s = s.copy(enabled = it) }) })
        }
        result?.let { Hint(it) }
        val ok = s.name.isNotBlank() && s.url.startsWith("https://") && s.url.length > 10
        RavenButton(if (testing) "Connecting…" else "Save and test connection", {
            vm.mcp.save(s, if (token.isEmpty() && !isNew) null else token)
            testing = true
            scope.launch { result = vm.test(s); testing = false }
        }, enabled = ok && !testing, icon = RavenIcons.Check)
        if (!isNew) RavenButton("Remove server", { vm.mcp.remove(s); onDone() }, style = ButtonStyle.Danger)
        Text("Only https:// addresses. The token is kept encrypted on this phone.", style = MaterialTheme.typography.bodySmall,
            color = Raven.colors.muted, modifier = Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun Field(label: String, value: String, placeholder: String, secret: Boolean = false, onChange: (String) -> Unit) {
    val c = Raven.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.muted)
        Box(Modifier.padding(top = 3.dp)) {
            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = c.faint)
            BasicTextField(value, onChange, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
        }
    }
}
