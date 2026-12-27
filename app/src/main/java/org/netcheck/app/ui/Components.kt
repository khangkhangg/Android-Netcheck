package org.netcheck.app.ui

import android.content.pm.PackageManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Risk
import org.netcheck.app.ui.theme.Net

private val Round = RoundedCornerShape(8.dp)

/** Top bar. [back] false shows the menu icon. */
@Composable
fun TopBar(title: String, back: Boolean, onNav: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(Net.c.bar).statusBarsPadding().heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(if (back) Icons.Back else Icons.Menu, if (back) "Back" else "Open menu", onNav)
        Text(title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, Net.c.text, style = Net.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp)) { Icon(icon, label, tint = Net.c.text) }
}

@Composable
fun Section(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).heightIn(min = 36.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(title, Modifier.semantics { heading() }, Net.c.accent, style = Net.label)
        if (action != null) Text(action, Modifier.clip(Round).clickable(role = Role.Button, onClick = onAction).heightIn(min = 48.dp).padding(vertical = 14.dp), Net.c.accent, style = Net.label)
    }
}

/** Standard list row: [left], title, up to 2 lines under it, then [right]. */
@Composable
fun Line(
    title: String, modifier: Modifier = Modifier, sub: String? = null, meta: String? = null, metaColor: Color = Net.c.mute, risk: Risk? = null,
    divider: Boolean = true, onClick: (() -> Unit)? = null, left: (@Composable () -> Unit)? = null, right: (@Composable () -> Unit)? = null,
) {
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            left?.invoke()
            Column(Modifier.weight(1f)) {
                Text(title, color = Net.c.text, style = Net.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (sub != null) Text(sub, color = Net.c.mute, style = Net.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (meta != null) Text(meta, color = metaColor, style = Net.small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (risk != null) RiskTag(risk, Modifier.padding(top = 4.dp))
            }
            right?.invoke()
        }
        if (divider) HorizontalDivider(color = Net.c.line)
    }
}

/** Whole row toggles, so the touch area is large. */
@Composable
fun SwitchLine(title: String, checked: Boolean, sub: String? = null, left: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    Line(title, Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange), sub, left = left, right = {
        Switch(checked, null, colors = SwitchDefaults.colors(
            checkedTrackColor = Net.c.accent, checkedThumbColor = Net.c.onAccent, uncheckedTrackColor = Net.c.bg, uncheckedThumbColor = Net.c.mute, uncheckedBorderColor = Net.c.mute,
        ))
    })
}

@Composable
fun RiskTag(risk: Risk, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(4.dp)
    when (risk) {
        Risk.HIGH -> Text("High risk", modifier.background(Net.c.high, shape).padding(horizontal = 8.dp, vertical = 2.dp), Net.c.onHigh, style = Net.tiny)
        Risk.WATCH -> Text("Watch", modifier.border(1.dp, Net.c.watch, shape).padding(horizontal = 8.dp, vertical = 2.dp), Net.c.watch, style = Net.tiny)
        Risk.NONE -> Text("No warnings", modifier, Net.c.ok, style = Net.tiny)
    }
}

enum class Btn { PRIMARY, OUTLINE, DANGER, DANGER_OUTLINE }

@Composable
fun NetButton(text: String, modifier: Modifier = Modifier, kind: Btn = Btn.OUTLINE, icon: ImageVector? = null, describe: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Net.c
    val (bg, fg, line) = when (kind) {
        Btn.PRIMARY -> Triple(c.accent, c.onAccent, c.accent)
        Btn.OUTLINE -> Triple(Color.Transparent, c.text, c.mute)
        Btn.DANGER -> Triple(c.high, c.onHigh, c.high)
        Btn.DANGER_OUTLINE -> Triple(Color.Transparent, c.high, c.high)
    }
    Button(onClick, modifier.widthIn(min = 84.dp).heightIn(min = 48.dp).then(if (describe != null) Modifier.semantics { contentDescription = describe } else Modifier),
        enabled, Round, ButtonDefaults.buttonColors(bg, fg), null, BorderStroke(1.dp, line), PaddingValues(horizontal = 12.dp)) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, style = Net.label, maxLines = 1)
    }
}

/** Shows Block, or a filled Blocked that unblocks. */
@Composable
fun BlockButton(name: String, blocked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) =
    NetButton(if (blocked) "Blocked" else "Block", modifier, if (blocked) Btn.DANGER else Btn.OUTLINE, describe = if (blocked) "Unblock $name" else "Block $name") { onChange(!blocked) }

@Composable
fun <T> Chips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) {
            val on = value == selected
            NetButton(label, Modifier.semantics { this.selected = on }, if (on) Btn.PRIMARY else Btn.OUTLINE) { onSelect(value) }
        }
    }
}

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 8.dp).background(Net.c.tile, Round).heightIn(min = 48.dp).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon(Icons.Search, null, Modifier.size(20.dp), Net.c.mute)
        BasicTextField(value, onChange, Modifier.weight(1f).semantics { contentDescription = hint }, textStyle = Net.body.copy(color = Net.c.text), singleLine = true, cursorBrush = SolidColor(Net.c.accent)) { field ->
            Box(contentAlignment = Alignment.CenterStart) { if (value.isEmpty()) Text(hint, color = Net.c.mute, style = Net.body); field() }
        }
    }
}

/** Two-letter tile for countries, or a fallback for apps without an icon. */
@Composable
fun Tile(text: String, flagged: Boolean = false) {
    Box(Modifier.size(40.dp).background(Net.c.tile, Round), Alignment.Center) { Text(text, color = if (flagged) Net.c.high else Net.c.text, style = Net.label) }
}

@Composable
fun AppIcon(pkg: String, name: String, flagged: Boolean = false) {
    val pm = LocalContext.current.packageManager
    val image by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) { try { pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() } catch (_: PackageManager.NameNotFoundException) { null } }
    }
    val icon = image
    if (icon != null) Image(icon, null, Modifier.size(40.dp).clip(Round)) else Tile(name.take(2), flagged)
}

/** For lists with nothing in them yet. */
@Composable
fun Empty(title: String, detail: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(32.dp, 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(title, color = Net.c.text, style = Net.title)
        Text(detail, color = Net.c.mute, style = Net.small)
        if (action != null) NetButton(action, Modifier.padding(top = 8.dp), Btn.PRIMARY, onClick = onAction)
    }
}
