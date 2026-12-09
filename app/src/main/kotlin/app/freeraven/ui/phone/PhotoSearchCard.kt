package app.freeraven.ui.phone

import app.freeraven.core.ui.components.RavenSwitch
import android.Manifest
import android.content.Context
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.db.PhotoDao
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.gallery.GalleryPrefs
import app.freeraven.gallery.GalleryScheduler
import app.freeraven.gallery.SiglipModel
import app.freeraven.gallery.canReadPhotos
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class PhotoSearchViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: GalleryPrefs,
    private val scheduler: GalleryScheduler,
    private val photos: PhotoDao,
    private val models: ModelRepository,
) : ViewModel() {
    val enabled = prefs.enabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val chargingOnly = prefs.chargingOnly.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val indexed = photos.observeIndexed(SiglipModel.MODEL_ID).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val failed = photos.observeFailed(SiglipModel.MODEL_ID).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val running = scheduler.running.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val nowState = scheduler.nowState.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val lastRun = prefs.lastRun.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val total = MutableStateFlow<Int?>(null)
    val modelReady = MutableStateFlow(false)
    val canRead = MutableStateFlow(context.canReadPhotos())

    fun refresh() = viewModelScope.launch {
        canRead.value = context.canReadPhotos()
        modelReady.value = models.installedDir(SiglipModel.MODEL_ID) != null
        total.value = if (canRead.value) withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), null, null, null)
                    ?.use { it.count }
            }.getOrNull()
        } else null
    }

    /** Called after Android's photo-access dialog. */
    fun turnOn() = viewModelScope.launch {
        refresh().join()
        if (!canRead.value) return@launch
        prefs.setEnabled(true)
        scheduler.start()
    }

    fun turnOff() = viewModelScope.launch {
        prefs.setEnabled(false)
        scheduler.stop()
    }

    fun setChargingOnly(v: Boolean) = viewModelScope.launch {
        prefs.setChargingOnly(v)
        if (enabled.value) scheduler.start()
    }

    fun indexNow() = scheduler.indexNow()
    fun pause() = scheduler.pause()
    fun deleteIndex() = viewModelScope.launch { turnOff().join(); photos.clear() }
}

/** Settings → Phone access → Photo search. Off until the user turns it on. */
@Composable
fun PhotoSearchCard(vm: PhotoSearchViewModel = hiltViewModel()) {
    val enabled by vm.enabled.collectAsStateWithLifecycle()
    val chargingOnly by vm.chargingOnly.collectAsStateWithLifecycle()
    val indexed by vm.indexed.collectAsStateWithLifecycle()
    val failed by vm.failed.collectAsStateWithLifecycle()
    val total by vm.total.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val modelReady by vm.modelReady.collectAsStateWithLifecycle()
    val canRead by vm.canRead.collectAsStateWithLifecycle()
    val nowState by vm.nowState.collectAsStateWithLifecycle()
    val lastRun by vm.lastRun.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) { vm.refresh(); onPauseOrDispose { } }

    val askAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.turnOn() }
    val switchColors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent)

    SectionLabel("Photo search")
    RavenCard {
        ListRow("Search my photos", icon = app.freeraven.core.ui.RavenIcons.Image, iconColor = app.freeraven.core.ui.theme.TileColors.Pink, subtitle = "By description, by an example photo, or by text in the photo. Everything stays on the phone.",
            trailing = {
                RavenSwitch(enabled, { on ->
                    if (!on) vm.turnOff()
                    else askAccess.launch(arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.ACCESS_MEDIA_LOCATION))
                }, colors = switchColors)
            })
        if (enabled || indexed > 0) {
            RowDivider()
            val status = when {
                !modelReady -> "Download “SigLIP base (photo search)” in Settings → Models → Helpers (213 MB) to start."
                !canRead -> "FreeRaven can't see your photos. Allow photo access in App info."
                total != null -> "%,d of %,d photos indexed".format(minOf(indexed, total!!), total) + if (running) " · indexing now" else ""
                else -> "%,d photos indexed".format(indexed)
            } + (if (failed > 0) "\n%,d photos could not be read (they are skipped; see Settings → Logs)".format(failed) else "") +
                (nowState?.let { "\nIndex now: $it" } ?: "") + (lastRun?.let { "\nLast run: $it" } ?: "")
            ListRow("Index", icon = app.freeraven.core.ui.RavenIcons.Refresh, iconColor = app.freeraven.core.ui.theme.TileColors.Blue, subtitle = status, trailing = {
                if (enabled && modelReady && canRead) {
                    if (running) StatusChip("Pause", ChipTone.Neutral, onClick = vm::pause)
                    else StatusChip("Index now", ChipTone.Ok, onClick = vm::indexNow)
                }
            })
            RowDivider()
            ListRow("Only index the backlog while charging", icon = app.freeraven.core.ui.RavenIcons.Battery, iconColor = app.freeraven.core.ui.theme.TileColors.Green, subtitle = "New photos and screenshots are always added within a few minutes",
                trailing = { RavenSwitch(chargingOnly, vm::setChargingOnly, colors = switchColors) })
            RowDivider()
            ListRow("Delete the index", icon = app.freeraven.core.ui.RavenIcons.Trash, iconColor = app.freeraven.core.ui.theme.TileColors.Red, subtitle = "Turns photo search off and removes what it learned. Your photos are not touched.",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusChip("Delete", ChipTone.Danger, onClick = vm::deleteIndex)
                    }
                })
        }
    }
    if (enabled) Hint("The first index of a big gallery takes a while (roughly half a second to a second per photo, so a few hours " +
        "for 15,000), so by default it runs while the phone charges and pauses if it gets hot. The index takes about 3 KB per photo. " +
        "If you shared only some photos with FreeRaven, only those are searched.")
}
