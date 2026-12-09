package app.freeraven.ui.main

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.model.chat.ModelRef
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.Avatar
import app.freeraven.core.ui.components.LargeTitle
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.rememberTick
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.ui.Tab
import app.freeraven.ui.agents.AgentEditScreen
import app.freeraven.ui.agents.AgentsScreen
import app.freeraven.ui.agents.TaskScreen
import app.freeraven.ui.approvals.EmergencyStopBar
import app.freeraven.ui.bots.BotEditScreen
import app.freeraven.ui.bots.BotsScreen
import app.freeraven.ui.chat.ChatScreen
import app.freeraven.ui.chat.ChatsScreen
import app.freeraven.ui.cloud.CloudProvidersScreen
import app.freeraven.ui.cloud.ProviderScreen
import app.freeraven.ui.enginetest.EngineTestScreen
import app.freeraven.ui.models.ModelsScreen
import app.freeraven.ui.rules.RulesScreen
import app.freeraven.ui.rules.SkillsScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

object Routes {
    const val ENGINE_TEST = "settings/engine-test"
    const val MODELS = "settings/models"
    const val CLOUD = "settings/cloud"
    const val PHONE = "settings/phone"
    const val FREEBIRD = "settings/freebird"
    fun freebirdChat(threadId: String, name: String) = "settings/freebird/chat/${android.net.Uri.encode(threadId)}/${android.net.Uri.encode(name)}"
    fun provider(id: String) = "settings/cloud/$id"
    fun chat(id: String) = "chat/c/$id"
    fun call(id: String) = "chat/call/$id"
    fun bot(id: String) = "bots/edit/$id"
    fun task(id: String) = "agents/task/$id"
    fun agent(id: String) = "agents/edit/$id"
    const val RULES = "settings/rules"
    const val SKILLS = "settings/skills"
    const val CONTEXT = "settings/context"
    const val WEB = "settings/web"
    const val PRIVACY = "settings/privacy"
    const val CRASH = "settings/crash"
    const val LOGS = "settings/logs"
    const val SELF_TEST = "settings/self-test"
    const val CONNECTORS = "settings/connectors"
    const val FEATURES = "settings/features"
    const val IMAGES = "settings/images"
}

/** Chats | Bots | Agents | Settings. Phone access lives in Settings. */
@Composable
fun MainShell(startTab: Tab, openOnce: String? = null, onOpened: () -> Unit = {}) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    // Wait until the NavHost has its graph (entry != null) before navigating.
    LaunchedEffect(openOnce, entry != null) {
        if (openOnce != null && entry != null) {
            nav.navigate(openOnce)
            onOpened()
        }
    }
    val dest = entry?.destination
    val inConversation = dest?.route == "chat/c/{id}" || dest?.route == "chat/call/{id}"
    Scaffold(
        containerColor = Raven.colors.background,
        // Like Messages: the tab bar steps aside inside a conversation, so the composer has room.
        bottomBar = { if (!inConversation) TabBar(selected = Tab.entries.firstOrNull { t -> dest?.hierarchy?.any { it.route == t.graph } == true }) { nav.switchTab(it) } },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                EmergencyStopBar()
                NavHost(nav, startDestination = startTab.graph, modifier = Modifier.weight(1f)) {
                    navigation(route = Tab.Chat.graph, startDestination = Tab.Chat.route) {
                        composable(Tab.Chat.route) {
                            ChatsScreen(onOpen = { nav.navigate(Routes.chat(it)) }, onModels = { nav.navigate(Routes.MODELS) },
                                onBots = { nav.switchTab(Tab.Bots) })
                        }
                        composable("chat/c/{id}") { e ->
                            ChatScreen(onBack = { nav.popBackStack() }, onModels = { nav.navigate(Routes.MODELS) },
                                onCall = { nav.navigate(Routes.call(e.arguments?.getString("id").orEmpty())) })
                        }
                        composable("chat/call/{id}") { app.freeraven.ui.voice.VoiceCallScreen(onBack = { nav.popBackStack() }) }
                    }
                    navigation(route = Tab.Bots.graph, startDestination = Tab.Bots.route) {
                        composable(Tab.Bots.route) {
                            BotsScreen(onOpen = { nav.navigate(Routes.bot(it)) }, onNew = { nav.navigate(Routes.bot("new")) })
                        }
                        composable("bots/edit/{id}") {
                            BotEditScreen(onBack = { nav.popBackStack() }, onOpenChat = { nav.navigate(Routes.chat(it)) })
                        }
                    }
                    navigation(route = Tab.Agents.graph, startDestination = Tab.Agents.route) {
                        composable(Tab.Agents.route) {
                            AgentsScreen(onTask = { nav.navigate(Routes.task(it)) }, onEdit = { nav.navigate(Routes.agent(it)) })
                        }
                        composable("agents/task/{id}") { TaskScreen(onBack = { nav.popBackStack() }) }
                        composable("agents/edit/{id}") { AgentEditScreen(onBack = { nav.popBackStack() }) }
                    }
                    navigation(route = Tab.Settings.graph, startDestination = Tab.Settings.route) {
                        composable(Tab.Settings.route) { SettingsScreen(onOpen = { nav.navigate(it) }) }
                        composable(Routes.MODELS) { ModelsScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.FREEBIRD) {
                            app.freeraven.ui.freebird.FreeBirdScreen(onBack = { nav.popBackStack() },
                                onOpenBot = { thread, name -> nav.navigate(Routes.freebirdChat(thread, name)) })
                        }
                        composable("settings/freebird/chat/{threadId}/{name}") { entry ->
                            app.freeraven.ui.freebird.FreeBirdChatScreen(entry.arguments?.getString("name").orEmpty(), onBack = { nav.popBackStack() })
                        }
                        composable(Routes.PHONE) { app.freeraven.ui.phone.PhoneScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.CLOUD) { CloudProvidersScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.provider(it)) }) }
                        composable("settings/cloud/{id}") { ProviderScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.ENGINE_TEST) { EngineTestScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.RULES) { RulesScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.SKILLS) { SkillsScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.WEB) { app.freeraven.ui.settings.WebSearchSettingsScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.CONNECTORS) { app.freeraven.ui.connectors.ConnectorsScreen(onBack = { nav.popBackStack() },
                            onPhoneAccess = { nav.navigate(Routes.PHONE) }) }
                        composable(Routes.FEATURES) { FeaturesScreen(onBack = { nav.popBackStack() }, onOpen = { go ->
                            when (go) {
                                "tab:chat" -> nav.switchTab(Tab.Chat)
                                "tab:bots" -> nav.switchTab(Tab.Bots)
                                "tab:agents" -> nav.switchTab(Tab.Agents)
                                "tab:settings" -> nav.popBackStack()
                                else -> nav.navigate(go)
                            }
                        }) }
                        composable(Routes.SELF_TEST) { app.freeraven.ui.selftest.SelfTestScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.IMAGES) { app.freeraven.ui.images.ImageStudioScreen(onBack = { nav.popBackStack() }, onModels = { nav.navigate(Routes.MODELS) }) }
                        composable(Routes.LOGS) { app.freeraven.ui.settings.LogScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.CRASH) { app.freeraven.crash.CrashReportScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.PRIVACY) { app.freeraven.ui.settings.PrivacyScreen(onBack = { nav.popBackStack() }) }
                        composable(Routes.CONTEXT) { app.freeraven.ui.settings.ContextSettingsScreen(onBack = { nav.popBackStack() }) }
                    }
                }
            }
            // Chats and task screens show approvals next to the work; elsewhere they float over the
            // top of the screen instead of pushing it down.
            if (dest?.route !in setOf("chat/c/{id}", "chat/call/{id}", "agents/task/{id}")) {
                app.freeraven.ui.approvals.ApprovalList(Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp))
            }
        }
    }
}

/** iOS-style tab bar: tinted icon and label for the selected tab, no pill, hairline on top. */
@Composable
private fun TabBar(selected: Tab?, onTab: (Tab) -> Unit) {
    val c = Raven.colors
    val tick = rememberTick()
    Column(Modifier.fillMaxWidth().background(c.bar)) {
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.line))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 5.dp, bottom = 3.dp)) {
            Tab.entries.forEach { tab ->
                val on = tab == selected
                val tint = if (on) c.accent else c.muted
                Column(
                    Modifier.weight(1f).heightIn(min = 52.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { tick(); onTab(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(27.dp))
                    Text(tab.label, color = tint, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

private fun NavHostController.switchTab(tab: Tab) = navigate(tab.graph) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

/**
 * Top of a screen. A tab's main screen (no [onBack]) gets a large bold title with its
 * [actions] above it; a detail screen gets "‹ [backLabel]", a centred title and its actions.
 */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backLabel: String = "Back",
    actions: @Composable RowScope.() -> Unit = {},
) {
    val c = Raven.colors
    if (onBack == null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically, content = actions)
            LargeTitle(title)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        }
        return
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp)) {
        Row(Modifier.align(Alignment.CenterStart).minimumInteractiveComponentSize().clip(MaterialTheme.shapes.small).clickable(onClick = onBack)
            .padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(RavenIcons.Back, contentDescription = "Back", tint = c.accent, modifier = Modifier.size(26.dp))
            Text(backLabel, color = c.accent, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 104.dp))
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
    // A description goes under the bar (the bar itself only holds the title, as in iOS).
    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.muted, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp))
}

@HiltViewModel
class SettingsHomeViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val settings: SettingsRepository,
    models: ModelRepository,
    capabilities: app.freeraven.capabilities.CapabilityRegistry,
) : ViewModel() {
    val appearance = settings.appearance.stateIn(viewModelScope, SharingStarted.Eagerly, "system")
    val developer = settings.developerOptions.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val installed = models.items.map { l -> l.count { it.installed } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val phoneOn = capabilities.items.map { l -> l.count { it.enabled } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val model = combine(settings.defaultModel, models.installedChatModels) { ref, list ->
        when {
            ref?.startsWith("cloud:") == true -> ref.removePrefix("cloud:").substringAfter('/')
            ref != null -> ModelRef.localId(ref)?.let { id -> list.firstOrNull { it.id == id }?.name } ?: list.firstOrNull()?.name
            else -> list.firstOrNull()?.name
        } ?: "No model yet"
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")
    val ramGb = app.freeraven.device.DeviceInfo.read(context).ramTierGb
    val version: String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

    fun setAppearance(v: String) = viewModelScope.launch { settings.setAppearance(v) }
    fun showDeveloper() = viewModelScope.launch { settings.setDeveloperOptions(true) }
}

@Composable
private fun SettingsScreen(onOpen: (String) -> Unit, vm: SettingsHomeViewModel = hiltViewModel()) {
    val appearance by vm.appearance.collectAsStateWithLifecycle()
    val developer by vm.developer.collectAsStateWithLifecycle()
    val installed by vm.installed.collectAsStateWithLifecycle()
    val phoneOn by vm.phoneOn.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    var pickLook by remember { mutableStateOf(false) }
    var assistantGuide by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var isAssistant by remember { mutableStateOf(app.freeraven.assist.isDefaultAssistant(context)) }
    // Coming back from Android's settings: read it again.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { isAssistant = app.freeraven.assist.isDefaultAssistant(context); onPauseOrDispose { } }
    var taps by remember { mutableIntStateOf(0) }
    val tick = rememberTick()
    val lookName = mapOf("system" to "System", "light" to "Light", "dark" to "Dark")[appearance] ?: "System"

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Settings")
        Column(Modifier.padding(PaddingValues(horizontal = 16.dp))) {
            RavenCard {
                ListRow("FreeRaven", subtitle = "On this phone · $model · ${vm.ramGb} GB", titleWeight = FontWeight.SemiBold,
                    leading = { Avatar("F", Raven.colors.accent, icon = RavenIcons.Raven, size = 56.dp) },
                    onClick = { onOpen(Routes.MODELS) }, chevron = true)
            }
            Spacer(Modifier.height(12.dp))
            RavenCard {
                ListRow("Features", subtitle = "Everything FreeRaven can do and where to find it", icon = RavenIcons.Spark, iconColor = TileColors.Brand,
                    chevron = true, onClick = { onOpen(Routes.FEATURES) })
                RowDivider()
                ListRow("Image studio", subtitle = "Draw pictures from a description, on the phone", icon = RavenIcons.Image, iconColor = TileColors.Pink,
                    chevron = true, onClick = { onOpen(Routes.IMAGES) })
            }
            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("Models", icon = RavenIcons.Cpu, iconColor = TileColors.Indigo, value = "$installed installed", chevron = true, onClick = { onOpen(Routes.MODELS) })
                RowDivider()
                ListRow("Cloud providers", icon = RavenIcons.Cloud, iconColor = TileColors.Blue, chevron = true, onClick = { onOpen(Routes.CLOUD) })
                RowDivider()
                ListRow("FreeBird", icon = RavenIcons.Phone, iconColor = TileColors.Indigo, chevron = true, onClick = { onOpen(Routes.FREEBIRD) })
                RowDivider()
                ListRow("Appearance", icon = RavenIcons.Moon, iconColor = TileColors.Indigo, value = lookName, chevron = true, onClick = { pickLook = true })
            }
            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("Phone access", subtitle = "Alarms, contacts, photos, Shizuku and more", icon = RavenIcons.Phone, iconColor = TileColors.Green,
                    value = "$phoneOn on", chevron = true, onClick = { onOpen(Routes.PHONE) })
                RowDivider()
                ListRow("Connectors", subtitle = "WhatsApp, Telegram, YouTube, Spotify, MCP servers", icon = RavenIcons.Box, iconColor = TileColors.Indigo,
                    chevron = true, onClick = { onOpen(Routes.CONNECTORS) })
                RowDivider()
                ListRow("Default assistant", subtitle = "Hold the power button to talk to Raven", icon = RavenIcons.Raven, iconColor = TileColors.Brand,
                    value = if (isAssistant) "On" else "Off", chevron = true, onClick = { assistantGuide = true })
            }
            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("Rules", icon = RavenIcons.Book, iconColor = TileColors.Orange, chevron = true, onClick = { onOpen(Routes.RULES) })
                RowDivider()
                ListRow("Skills", icon = RavenIcons.Spark, iconColor = TileColors.Purple, chevron = true, onClick = { onOpen(Routes.SKILLS) })
                RowDivider()
                ListRow("Web search", icon = RavenIcons.Globe, iconColor = TileColors.Blue, chevron = true, onClick = { onOpen(Routes.WEB) })
                RowDivider()
                ListRow("Context and tools", icon = RavenIcons.Sliders, iconColor = TileColors.Gray, chevron = true, onClick = { onOpen(Routes.CONTEXT) })
            }
            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("Privacy and security", icon = RavenIcons.Shield, iconColor = TileColors.Blue, chevron = true, onClick = { onOpen(Routes.PRIVACY) })
                RowDivider()
                ListRow("Logs", icon = RavenIcons.Doc, iconColor = TileColors.Gray, chevron = true, onClick = { onOpen(Routes.LOGS) })
                RowDivider()
                ListRow("Self-test", subtitle = "Check everything and share a report", icon = RavenIcons.Check, iconColor = TileColors.Green,
                    chevron = true, onClick = { onOpen(Routes.SELF_TEST) })
            }
            if (developer) {
                SectionLabel("Developer")
                RavenCard {
                    ListRow("Engine test", subtitle = "Load a GGUF file and stream a reply", icon = RavenIcons.Gauge, iconColor = TileColors.Dark,
                        chevron = true, onClick = { onOpen(Routes.ENGINE_TEST) })
                    RowDivider()
                    ListRow("Last crash report", icon = RavenIcons.Bug, iconColor = TileColors.Red, chevron = true, onClick = { onOpen(Routes.CRASH) })
                }
            }
            Spacer(Modifier.height(24.dp))
            RavenCard { ExitRow() }
            // Tap the version 7 times to show the developer tools.
            Text("FreeRaven ${vm.version}", style = MaterialTheme.typography.bodySmall, color = Raven.colors.muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 24.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        taps++; tick(); if (taps >= 7 && !developer) vm.showDeveloper()
                    }.padding(8.dp))
        }
    }

    if (assistantGuide) {
        RavenSheet(onDismiss = { assistantGuide = false }, title = "Raven as your assistant",
            body = if (isAssistant) "FreeRaven is your digital assistant. Hold the power button (or use your assist gesture) to talk to Raven over any app."
            else "Make FreeRaven the phone's digital assistant, then hold the power button to talk to Raven over any app. Everything runs on the phone.") {
            RavenCard {
                ListRow("1. Choose FreeRaven", subtitle = "Settings → Apps → Default apps → Digital assistant app → FreeRaven",
                    icon = RavenIcons.Settings, iconColor = TileColors.Gray)
                RowDivider()
                ListRow("2. Set the power button", subtitle = "OnePlus: Settings → Additional settings → Buttons & gestures → Power button → " +
                    "Press and hold: Voice assistant", icon = RavenIcons.Power, iconColor = TileColors.Red)
                RowDivider()
                ListRow("3. Allow the microphone", subtitle = "Asked the first time Raven listens", icon = RavenIcons.Mic, iconColor = TileColors.Orange)
            }
            RavenButton("Open default apps", {
                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
                    .onFailure { runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) } }
            }, icon = RavenIcons.Settings)
            RavenButton("Try it now", {
                assistantGuide = false
                context.startActivity(android.content.Intent(context, app.freeraven.assist.AssistActivity::class.java))
            }, style = app.freeraven.core.ui.components.ButtonStyle.Secondary, icon = RavenIcons.Mic)
        }
    }

    if (pickLook) {
        RavenSheet(onDismiss = { pickLook = false }, title = "Appearance") {
            RavenCard {
                listOf(Triple("system", "System", "Follows Android's dark theme setting"), Triple("light", "Light", null),
                    Triple("dark", "Dark", "True black, easy on the AMOLED screen")).forEachIndexed { i, (k, n, d) ->
                    if (i > 0) RowDivider()
                    ListRow(n, subtitle = d, icon = when (k) { "light" -> RavenIcons.Sun; "dark" -> RavenIcons.Moon; else -> RavenIcons.Phone },
                        iconColor = when (k) { "light" -> TileColors.Orange; "dark" -> TileColors.Indigo; else -> TileColors.Gray },
                        onClick = { vm.setAppearance(k); pickLook = false },
                        trailing = { if (appearance == k) Icon(RavenIcons.Check, null, tint = Raven.colors.accent, modifier = Modifier.size(22.dp)) })
                }
            }
        }
    }
}
