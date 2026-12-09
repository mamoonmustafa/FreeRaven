package app.freeraven.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors

/** Light tap feedback for toggles, sends and approvals. */
@Composable
fun rememberTick(): () -> Unit {
    val h = LocalHapticFeedback.current
    return { h.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
}

/** Grey sentence-case heading above a group of rows. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = Raven.colors.muted,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 7.dp),
    )
}

/** A group of rows: one rounded cell that separates from the background by tone, no border. */
@Composable
fun RavenCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(Raven.colors.surface1),
        content = content,
    )
}

/** Hairline between rows; starts after the icon tile ([inset]) as in iOS lists. */
@Composable
fun RowDivider(inset: Dp = 57.dp) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(0.5.dp).background(Raven.colors.line))
}

/** A rounded coloured square with a white glyph: the leading icon of settings-style rows. */
@Composable
fun IconTile(icon: ImageVector, color: Color, modifier: Modifier = Modifier, size: Dp = 30.dp) {
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.27f)).background(color), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.63f))
    }
}

@Composable
fun Chevron() = Icon(RavenIcons.Right, contentDescription = null, tint = Raven.colors.faint, modifier = Modifier.size(15.dp))

/**
 * Standard list row: optional icon tile (or any [leading]), title and subtitle, then an
 * optional [value], [trailing] content and a [chevron] (a chevron always means "opens a page").
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    icon: ImageVector? = null,
    iconColor: Color = TileColors.Gray,
    value: String? = null,
    chevron: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    titleColor: Color? = null,
    subtitleColor: Color? = null,
    titleWeight: FontWeight = FontWeight.Normal,
) {
    val click = when {
        onClick != null || onLongClick != null -> Modifier.combinedClickable(onClick = onClick ?: {}, onLongClick = onLongClick)
        else -> Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .then(click)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        if (icon != null) IconTile(icon, iconColor)
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = titleWeight, color = titleColor ?: Raven.colors.text,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor ?: Raven.colors.muted)
            }
        }
        if (value != null) Text(value, style = MaterialTheme.typography.bodyLarge, color = Raven.colors.muted, maxLines = 1)
        trailing?.invoke(this)
        if (chevron) Chevron()
    }
}

/** Round avatar: a bot's icon (or its first letter) on its colour. */
@Composable
fun Avatar(letter: String, color: Color, modifier: Modifier = Modifier, square: Boolean = false, icon: ImageVector? = null, size: Dp = 44.dp) {
    Box(
        modifier = modifier
            .size(size)
            .clip(if (square) RoundedCornerShape(size * 0.27f) else CircleShape)
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        val ink = Color(0xFF062A24)
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(size * 0.55f))
        else Text(letter.take(1).uppercase(), color = ink, fontWeight = FontWeight.Bold,
            style = if (size >= 60.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium)
    }
}

enum class ChipTone { Ok, Warn, Danger, Neutral }

/** Small pill. Use sparingly: prefer icons, values and switches. Tappable ones get a full-size touch target. */
@Composable
fun StatusChip(text: String, tone: ChipTone, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = Raven.colors
    val (bg, fg) = when (tone) {
        ChipTone.Ok -> c.accentDim to c.accent
        ChipTone.Warn -> c.warnDim to c.warn
        ChipTone.Danger -> c.dangerDim to c.danger
        ChipTone.Neutral -> c.surface2 to c.muted
    }
    Box(modifier.then(if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            modifier = Modifier
                .clip(CircleShape)
                .background(bg)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }
}

enum class ButtonStyle { Primary, Secondary, Danger }

@Composable
fun RavenButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.Primary,
    enabled: Boolean = true,
    compact: Boolean = false,
    icon: ImageVector? = null,
) {
    val c = Raven.colors
    val (bg, fg) = when (style) {
        ButtonStyle.Primary -> c.accent to c.onAccent
        ButtonStyle.Secondary -> c.surface2 to c.accent
        ButtonStyle.Danger -> c.dangerDim to c.danger
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = (if (compact) modifier.defaultMinSize(minHeight = 36.dp) else modifier.fillMaxWidth().heightIn(min = 50.dp)),
        shape = RoundedCornerShape(if (compact) 10.dp else 13.dp),
        colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = fg,
            disabledContainerColor = c.surface2, disabledContentColor = c.faint),
        contentPadding = if (compact) PaddingValues(horizontal = 14.dp, vertical = 6.dp) else PaddingValues(13.dp),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(if (compact) 16.dp else 20.dp)); Spacer(Modifier.width(7.dp)) }
        Text(text, style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge)
    }
}

/** iOS-style switch: green when on. [colors] is ignored (kept so it drops in for Material's Switch). */
@Composable
fun RavenSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @Suppress("UNUSED_PARAMETER") colors: SwitchColors? = null,
) {
    val c = Raven.colors
    val tick = rememberTick()
    val track by animateColorAsState(if (checked) c.ok else c.surface3, label = "track")
    val x by animateDpAsState(if (checked) 22.dp else 2.dp, label = "thumb")
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .size(51.dp, 31.dp)
            .clip(CircleShape)
            .background(if (enabled) track else track.copy(alpha = 0.4f))
            .then(if (onCheckedChange != null) Modifier.toggleable(checked, enabled = enabled, role = Role.Switch) { tick(); onCheckedChange(it) } else Modifier),
    ) {
        Box(Modifier.offset(x = x, y = 2.dp).size(27.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(Color.White))
    }
}

/** Rounded search field. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String = "Search", modifier: Modifier = Modifier) {
    val c = Raven.colors
    Row(
        modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(11.dp)).background(c.surface2).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(RavenIcons.Search, null, tint = c.muted, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(placeholder, color = c.muted, style = MaterialTheme.typography.bodyLarge)
            BasicTextField(value, onChange, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
        }
        if (value.isNotEmpty()) Icon(RavenIcons.Close, "Clear", tint = c.muted, modifier = Modifier.size(18.dp).clickable { onChange("") })
    }
}

/** Large bold title at the top of a tab's main screen. */
@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.headlineLarge, modifier = modifier.padding(start = 4.dp, top = 2.dp, bottom = 10.dp))
}

/** One icon, one sentence, one button: shown when a list is empty. */
@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, action: String? = null, onAction: (() -> Unit)? = null,
               secondary: String? = null, onSecondary: (() -> Unit)? = null) {
    val c = Raven.colors
    Column(Modifier.fillMaxWidth().padding(start = 26.dp, end = 26.dp, top = 56.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).clip(RoundedCornerShape(22.dp)).background(c.accentDim), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c.accent, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = c.muted, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            RavenButton(action, onAction, Modifier.padding(horizontal = 30.dp))
        }
        if (secondary != null && onSecondary != null) {
            Text(secondary, color = c.accent, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 4.dp).minimumInteractiveComponentSize().clickable(onClick = onSecondary).padding(8.dp))
        }
    }
}

/** iOS-style segmented control. */
@Composable
fun SegmentedControl(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Raven.colors
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(c.surface2).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (on) (if (c.isLight) Color.White else c.surface3) else Color.Transparent)
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) { Text(o, style = MaterialTheme.typography.labelMedium, color = c.text, maxLines = 1) }
        }
    }
}

/** Small round icon button in the accent colour (top bars, message actions). */
@Composable
fun IconAction(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
               tint: Color = Raven.colors.accent, size: Dp = 24.dp) {
    Box(modifier.size(44.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, tint = tint, modifier = Modifier.size(size))
    }
}

/**
 * Asks the user before an action runs: the action's icon and name, a plain question, the
 * details in large text, and two clear buttons. Destructive actions use a red button.
 */
@Composable
fun ApprovalCard(
    toolName: String,
    title: String,
    details: List<Pair<String, String>>,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    modifier: Modifier = Modifier,
    approveLabel: String = "Allow",
    danger: Boolean = false,
    note: String? = null,
    who: String = "Raven",
) {
    val c = Raven.colors
    val look = ToolLooks.of(toolName)
    val tick = rememberTick()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(if (c.isLight) 3.dp else 0.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(c.surface1)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            IconTile(look.icon, look.color, size = 26.dp)
            Text("$who wants to use ${look.name}", style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
        Spacer(Modifier.height(9.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize * 1.1f))
        if (details.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface2).padding(horizontal = 12.dp)) {
                details.forEachIndexed { i, (k, v) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.line))
                    Row(Modifier.padding(vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(k, style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.width(78.dp))
                        Text(v, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { tick(); onDeny() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.surface2, contentColor = c.text)) {
                Text("Don’t allow", style = MaterialTheme.typography.labelLarge)
            }
            Button(onClick = { tick(); onApprove() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (danger) c.danger else c.accent, contentColor = if (danger) Color.White else c.onAccent)) {
                Text(approveLabel, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        if (note != null) {
            Row(Modifier.padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(RavenIcons.Lock, null, tint = c.muted, modifier = Modifier.size(14.dp))
                Text(note, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
    }
}

/** Bottom sheet with FreeRaven styling. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RavenSheet(onDismiss: () -> Unit, title: String, body: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = Raven.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = if (c.isLight) c.background else c.surface1,
    ) {
        // Scrolls, and stays above the keyboard, so long forms never hide their Save button.
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium, color = c.muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            // Cells inside a dark sheet need a lighter tone to stand out.
            CompositionLocalProviderSheet { content() }
        }
    }
}

@Composable
private fun CompositionLocalProviderSheet(content: @Composable () -> Unit) {
    val c = Raven.colors
    if (c.isLight) content()
    else androidx.compose.runtime.CompositionLocalProvider(
        app.freeraven.core.ui.theme.LocalRavenColors provides c.copy(surface1 = c.surface2, surface2 = c.surface3), content = content)
}

/** Grey helper text under a group (footer). */
@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Raven.colors.muted,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}
