package app.freeraven.ui

import androidx.compose.ui.graphics.vector.ImageVector
import app.freeraven.core.ui.RavenIcons

enum class Tab(val label: String, val icon: ImageVector) {
    Chat("Chats", RavenIcons.Chat),
    Bots("Bots", RavenIcons.Bots),
    Agents("Agents", RavenIcons.Agents),
    Settings("Settings", RavenIcons.Settings);

    /** Nested graph per tab, so each tab keeps its own back stack. */
    val graph: String get() = "tab/${name.lowercase()}"
    val route: String get() = "${name.lowercase()}/home"
}
