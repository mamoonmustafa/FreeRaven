package app.freeraven.ui.chat

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.model.chat.ModelRef
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.theme.Raven
import app.freeraven.inference.cloud.CloudRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

data class ModelOption(val ref: String, val label: String, val detail: String)

/** Everything the user can pick right now: installed on-device chat models and enabled cloud models. */
@Singleton
class ModelOptions @Inject constructor(models: ModelRepository, cloud: CloudRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val options: StateFlow<List<ModelOption>> = combine(models.installedChatModels, cloud.modelOptions) { local, remote ->
        local.map { ModelOption(ModelRef.local(it.id), it.name, "On this phone") } +
            remote.map { ModelOption(it.ref, it.model, it.providerName) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())
}

@Composable
fun ModelPickerSheet(
    options: List<ModelOption>,
    current: String?,
    allowDefault: Boolean,
    onDismiss: () -> Unit,
    onManage: (() -> Unit)? = null,
    onPick: (String?) -> Unit,
) {
    RavenSheet(onDismiss = onDismiss, title = "Choose a model",
        body = if (options.isEmpty()) "Nothing is installed yet. Download a model or connect a cloud provider." else "Only installed models and connected providers are listed.") {
        RavenCard {
            if (allowDefault) {
                ListRow("App default", subtitle = "Use whatever is set as default", onClick = { onPick(null) },
                    trailing = { if (current == null) Icon(RavenIcons.Check, null, tint = Raven.colors.accent) })
            }
            options.forEachIndexed { i, o ->
                if (i > 0 || allowDefault) RowDivider()
                ListRow(o.label, subtitle = o.detail, onClick = { onPick(o.ref) },
                    trailing = { if (o.ref == current) Icon(RavenIcons.Check, null, tint = Raven.colors.accent) })
            }
        }
        if (onManage != null) RavenButton("Get more models", onManage, style = ButtonStyle.Secondary)
    }
}
