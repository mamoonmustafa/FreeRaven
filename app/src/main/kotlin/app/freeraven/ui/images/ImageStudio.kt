package app.freeraven.ui.images

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.EmptyState
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.theme.Raven
import app.freeraven.imagegen.ImageGenException
import app.freeraven.imagegen.ImageGenState
import app.freeraven.imagegen.ImageGenerator
import app.freeraven.imagegen.ImageTimings
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ImageStudioViewModel @Inject constructor(private val images: ImageGenerator, models: ModelRepository) : ViewModel() {
    /** A picture on screen: the file and, when known, how it was made. */
    data class Shown(val file: File, val prompt: String?, val seed: Long?, val timings: ImageTimings? = null)

    val installed: StateFlow<Boolean?> = models.items.map { list -> list.any { it.id == ImageGenerator.MODEL_ID && it.installed } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val state: StateFlow<ImageGenState> = images.state
    val current = MutableStateFlow<Shown?>(null)
    val recent = MutableStateFlow<List<File>>(emptyList())
    val error = MutableStateFlow<String?>(null)
    private var job: Job? = null

    init { refresh() }

    fun generate(prompt: String, seed: Long?) {
        if (job?.isActive == true || prompt.isBlank()) return
        error.value = null
        job = viewModelScope.launch {
            try {
                val img = images.generate(prompt, seed)
                current.value = Shown(img.file, img.prompt, img.seed, img.timings)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ImageGenException) {
                error.value = e.message
            } catch (e: Throwable) {
                error.value = e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun stop() { job?.cancel() }

    fun show(file: File) {
        val info = images.info(file)
        current.value = Shown(file, info?.prompt, info?.seed)
    }

    fun delete(file: File) = viewModelScope.launch(Dispatchers.IO) {
        images.delete(file)
        if (current.value?.file == file) current.value = null
        refresh()
    }

    private fun refresh() { viewModelScope.launch(Dispatchers.IO) { recent.value = images.saved() } }
}

/**
 * Image studio: make pictures on the phone with Jeveration. Type a description, pick or keep a seed, Draw.
 * The same description and seed give the same picture; a small change of the description with the same seed
 * changes the picture a little (the seed fixes the random state, see JeverationPipeline).
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ImageStudioScreen(onBack: () -> Unit, onModels: () -> Unit, vm: ImageStudioViewModel = hiltViewModel()) {
    val c = Raven.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed by vm.installed.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf("") }
    var seedText by rememberSaveable { mutableStateOf("") }
    var keepSeed by rememberSaveable { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val working = state as? ImageGenState.Working

    // A new picture: its seed is shown, so "Keep seed" can vary the description of the same picture.
    LaunchedEffect(current) { current?.seed?.let { seedText = it.toString() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Image studio", subtitle = "Jeveration · on this phone", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (installed == false) {
                EmptyState(RavenIcons.Image, "Get the image model",
                    "Jeveration draws a 512 × 512 picture from an English description, entirely on the phone. It is a 4.6 GB download.",
                    action = "Open Models", onAction = onModels)
                return@Column
            }
            RavenCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text("Describe the picture (English)", style = MaterialTheme.typography.bodySmall, color = c.muted)
                    Box(Modifier.padding(top = 3.dp)) {
                        if (prompt.isEmpty()) Text("A red fox sitting in fresh snow, golden hour, photo", style = MaterialTheme.typography.bodyLarge, color = c.faint)
                        BasicTextField(prompt, { prompt = it }, minLines = 3, maxLines = 8,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Seed", style = MaterialTheme.typography.bodyMedium, color = c.muted)
                    Box(Modifier.weight(1f)) {
                        if (seedText.isEmpty()) Text("random", style = MaterialTheme.typography.bodyLarge, color = c.faint)
                        BasicTextField(seedText, { t -> seedText = t.filter { it.isDigit() }.take(10) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
                    }
                    Text(if (keepSeed) "Keep seed: on" else "Keep seed: off", style = MaterialTheme.typography.bodyMedium,
                        color = if (keepSeed) c.accent else c.muted,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { keepSeed = !keepSeed }).padding(6.dp))
                }
            }
            Hint("Same description and seed give the same picture. Keep the seed and edit the words to change details; turn it off for a new picture each time.")
            if (working != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = c.accent, strokeWidth = 2.dp)
                    Text(working.stage + "…", style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.weight(1f))
                }
                RavenButton("Stop", { vm.stop() }, style = ButtonStyle.Danger, icon = RavenIcons.Stop)
            } else {
                RavenButton("Draw", {
                    val seed = if (keepSeed) seedText.toLongOrNull() else null
                    vm.generate(prompt, seed)
                }, enabled = prompt.isNotBlank() && installed == true, icon = RavenIcons.Image)
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.danger) }
            current?.let { shown ->
                FileImage(shown.file, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(c.surface1))
                shown.prompt?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted) }
                Text(listOfNotNull(shown.seed?.let { "Seed $it" }, shown.timings?.let { "made in %.1f s".format(it.totalMs / 1000.0) }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = c.faint)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RavenButton("Save to gallery", {
                        scope.launch { note = if (ImageActions.saveToGallery(context, shown.file)) "Saved to Pictures/FreeRaven" else "Could not save" }
                    }, compact = true, style = ButtonStyle.Secondary, icon = RavenIcons.Download)
                    RavenButton("Share", { if (!ImageActions.share(context, shown.file)) note = "Could not share" },
                        compact = true, style = ButtonStyle.Secondary, icon = RavenIcons.Share)
                    if (shown.prompt != null) RavenButton("Use again", {
                        prompt = shown.prompt
                        shown.seed?.let { seedText = it.toString(); keepSeed = true }
                    }, compact = true, style = ButtonStyle.Secondary, icon = RavenIcons.Refresh)
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted) }
                shown.timings?.let { Text(it.toString(), style = MaterialTheme.typography.labelSmall, color = c.faint) }
            }
            if (recent.isNotEmpty()) {
                SectionLabel("Made on this phone")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (f in recent.take(60)) {
                        var menu by remember(f) { mutableStateOf(false) }
                        Box {
                            FileImage(f, Modifier.size(84.dp).clip(RoundedCornerShape(8.dp)).background(c.surface2)
                                .combinedClickable(onClick = { vm.show(f) }, onLongClick = { menu = true }), thumb = true)
                            androidx.compose.material3.DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = c.menu) {
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Delete", color = c.danger) }, onClick = { menu = false; vm.delete(f) })
                            }
                        }
                    }
                }
                Hint("Long-press a picture to delete it. Pictures stay in FreeRaven until you save them to the gallery.")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** A picture from app storage, decoded off the main thread ([thumb]: small, for grids). */
@Composable
fun FileImage(file: File, modifier: Modifier, thumb: Boolean = false) {
    val bitmap by produceState<ImageBitmap?>(null, file, file.lastModified()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                android.graphics.BitmapFactory.decodeFile(file.absolutePath, android.graphics.BitmapFactory.Options().apply { if (thumb) inSampleSize = 4 })
                    ?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, contentDescription = "Picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}
