package com.hanzidictionary.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.hanzidictionary.app.R
import com.hanzidictionary.app.audio.MandarinTts

val PanelShape = RoundedCornerShape(4.dp)
val ControlShape = RoundedCornerShape(6.dp)

/** A full-screen surface on paper, clear of the system bars and any display cut-out. */
@Composable
fun InkScreen(
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    insetBottom: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    // The empty pointer input keeps taps off whatever this screen lies over.
    Box(modifier.fillMaxSize().background(Ink.colors.paper).pointerInput(Unit) {}) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .then(if (insetBottom) Modifier.navigationBarsPadding() else Modifier),
        ) {
            header()
            Box(Modifier.weight(1f).fillMaxWidth()) {
                content()
                if (snackbar != null) Box(Modifier.align(Alignment.BottomCenter)) { AppSnackbarHost(snackbar) }
            }
            bottomBar?.invoke()
        }
    }
}

@Composable
fun ScreenHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp).padding(start = if (onBack == null) 14.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconAction(R.drawable.ic_arrow_left, "Back", onBack)
        Text(
            withCjk(title),
            Modifier.weight(1f).semantics { heading() },
            style = if (onBack == null) Type.screen else Type.page,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

/** A quiet word beside a title: "9 found", "3 of 5 added". */
@Composable
fun HeaderNote(text: String) = Text(text, Modifier.padding(horizontal = 14.dp), style = Type.caption, color = Ink.colors.muted)

@Composable
fun LineIcon(@DrawableRes icon: Int, label: String?, size: Dp = 17.dp, tint: Color = Ink.colors.ink) =
    Icon(painterResource(icon), label, Modifier.size(size), tint = tint)

@Composable
fun IconAction(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Ink.colors.ink,
    enabled: Boolean = true,
    iconSize: Dp = 19.dp,
) {
    Box(
        modifier.size(40.dp).clip(ControlShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED),
        contentAlignment = Alignment.Center,
    ) { LineIcon(icon, label, iconSize, tint) }
}

private const val DISABLED = 0.45f

/** [primary] is the one thing a screen is for; every other button is quiet. */
@Composable
fun InkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
    @DrawableRes trailingIcon: Int? = null,
    tint: Color = if (primary) Ink.colors.onAccent else Ink.colors.ink,
    iconTint: Color = tint,
    height: Dp = 32.dp,
    onClickLabel: String? = null,
) {
    val colors = Ink.colors
    Row(
        modifier.heightIn(min = height).clip(ControlShape)
            .background(if (primary) colors.accent else colors.control)
            .clickable(enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { LineIcon(it, null, 14.dp, iconTint) }
        Text(
            withCjk(text),
            Modifier.weight(1f, fill = false),
            style = if (primary) Type.rowStrong.copy(fontWeight = FontWeight.Bold) else Type.button,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailingIcon?.let { LineIcon(it, null, 14.dp, iconTint) }
    }
}

/** Text that opens a choice, such as a sort order: accent words and a caret, no box. */
@Composable
fun ChoiceText(text: String, onClick: () -> Unit, onClickLabel: String, modifier: Modifier = Modifier) {
    Row(
        modifier.heightIn(min = 40.dp).clickable(onClickLabel = onClickLabel, role = Role.DropdownList, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.button, color = Ink.colors.accent, maxLines = 1)
        LineIcon(R.drawable.ic_chevron_down, null, 13.dp, Ink.colors.accent)
    }
}

@Composable
fun SpeakButton(tts: MandarinTts, text: String, modifier: Modifier = Modifier) {
    if (!tts.available) return
    Box(
        modifier.size(width = 36.dp, height = 30.dp).clip(PanelShape).background(Ink.colors.control)
            .clickable(role = Role.Button) { tts.speak(text) },
        contentAlignment = Alignment.Center,
    ) { LineIcon(R.drawable.ic_volume_2, "Hear it") }
}

@Composable
fun Modifier.topRule(): Modifier {
    val line = Ink.colors.line
    return drawBehind { drawLine(line, Offset(0f, 0.5.dp.toPx()), Offset(size.width, 0.5.dp.toPx()), 1.dp.toPx()) }
}

/** A bordered group of rows. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = Ink.colors
    Column(
        modifier.fillMaxWidth().clip(PanelShape).background(colors.panel).border(1.dp, colors.line, PanelShape),
        content = content,
    )
}

/** The heading over a band of rows, with what the band counts at its far end. */
@Composable
fun BandTitle(
    text: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    inset: Dp = 14.dp,
    rule: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().then(if (rule) Modifier.topRule() else Modifier)
            .heightIn(min = 28.dp).padding(horizontal = inset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(withCjk(text), Modifier.weight(1f).semantics { heading() }, style = Type.section)
        trailing?.let { Text(it, style = Type.section) }
    }
}

/** What a screen says when it has nothing to list, is still working, or needs something. */
@Composable
fun StateRow(
    @DrawableRes icon: Int,
    title: String,
    modifier: Modifier = Modifier,
    caption: String? = null,
    tint: Color = Ink.colors.muted,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Panel(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineIcon(icon, null, tint = tint)
            Column(Modifier.weight(1f)) {
                Text(withCjk(title), style = Type.rowStrong)
                caption?.let { Text(withCjk(it), style = Type.caption, color = Ink.colors.muted) }
            }
            action?.let { InkButton(it, onAction) }
        }
    }
}

@Composable
fun Loading(text: String = "Loading") {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = Type.row, color = Ink.colors.muted)
    }
}

@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    val colors = Ink.colors
    Row(Modifier.clip(ControlShape).background(colors.control).padding(2.dp).selectableGroup()) {
        for ((value, label) in options) {
            val on = value == selected
            Box(
                Modifier.heightIn(min = 28.dp).widthIn(min = 34.dp).clip(ControlShape)
                    .background(if (on) colors.accent else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { onSelect(value) }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label, style = Type.button, color = if (on) colors.onAccent else colors.muted, maxLines = 1) }
        }
    }
}

/** The mark alone: the whole settings row is the switch. */
@Composable
fun SwitchMark(on: Boolean) {
    val colors = Ink.colors
    Box(
        Modifier.size(width = 40.dp, height = 22.dp).clip(CircleShape).background(if (on) colors.accent else colors.control),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.padding(3.dp).size(16.dp).clip(CircleShape).background(if (on) colors.onAccent else colors.muted))
    }
}

/** The mark alone: the row or tile it sits on carries the tap and the state. */
@Composable
fun CheckMark(checked: Boolean, modifier: Modifier = Modifier) {
    val colors = Ink.colors
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier.size(18.dp).clip(shape)
            .then(if (checked) Modifier.background(colors.accent) else Modifier.border(2.dp, colors.faint, shape)),
        contentAlignment = Alignment.Center,
    ) { if (checked) LineIcon(R.drawable.ic_check, null, 13.dp, colors.onAccent) }
}

@Composable
fun Modifier.checkable(checked: Boolean, enabled: Boolean = true, onToggle: () -> Unit): Modifier =
    toggleable(checked, enabled = enabled, role = Role.Checkbox) { onToggle() }

@Composable
fun InkField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 8,
    @DrawableRes icon: Int? = null,
    onClear: (() -> Unit)? = null,
    minHeight: Dp = 42.dp,
) {
    val colors = Ink.colors
    val style = Type.sans(15, 20).copy(color = colors.ink)
    BasicTextField(
        value, onValueChange, modifier,
        textStyle = style,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        cursorBrush = SolidColor(colors.accent),
        decorationBox = { field ->
            Row(
                Modifier.heightIn(min = minHeight).clip(ControlShape).background(colors.control)
                    .padding(start = 10.dp, end = if (onClear != null && value.isNotEmpty()) 0.dp else 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
            ) {
                icon?.let { LineIcon(it, null, tint = colors.muted) }
                Box(Modifier.weight(1f).padding(vertical = if (singleLine) 0.dp else 10.dp)) {
                    if (value.isEmpty()) {
                        Text(placeholder, style = style, color = colors.muted, maxLines = if (singleLine) 1 else 3, overflow = TextOverflow.Ellipsis)
                    }
                    field()
                }
                if (onClear != null && value.isNotEmpty()) {
                    IconAction(R.drawable.ic_x, "Clear", onClear, tint = colors.muted, iconSize = 16.dp)
                }
            }
        },
    )
}

@Composable
fun InkMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded, onDismiss,
        Modifier.border(1.dp, Ink.colors.line, ControlShape).widthIn(min = 180.dp),
        content = content,
    )
}

@Composable
fun InkMenuItem(
    text: String,
    onClick: () -> Unit,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    val colors = Ink.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { LineIcon(it, null, tint = colors.muted) }
        Text(
            withCjk(text),
            Modifier.weight(1f, fill = false),
            style = Type.sans(15, 20, if (selected) FontWeight.Bold else FontWeight.Medium),
            color = if (selected) colors.accent else colors.ink,
        )
        if (selected) LineIcon(R.drawable.ic_check, "chosen", 15.dp, colors.accent)
    }
}

@Composable
fun InkDialog(
    title: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
    cancel: String? = "Cancel",
    body: @Composable ColumnScope.() -> Unit,
) {
    val colors = Ink.colors
    Dialog(onDismiss) {
        Column(
            Modifier.widthIn(max = 420.dp).clip(ControlShape).background(colors.menu)
                .border(1.dp, colors.line, ControlShape).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(withCjk(title), Modifier.semantics { heading() }, style = Type.page, color = colors.ink)
            Column(Modifier.weight(1f, fill = false), content = body)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                cancel?.let { InkButton(it, onDismiss, height = 40.dp) }
                InkButton(confirm, onConfirm, primary = true, enabled = confirmEnabled, height = 40.dp)
            }
        }
    }
}

/** Asks for a list's name, for a new one and for a rename alike. */
@Composable
fun ListNameDialog(title: String, confirm: String, initial: String = "", onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    InkDialog(title, confirm, { onName(name.trim()) }, onDismiss, confirmEnabled = name.isNotBlank()) {
        InkField(name, { name = it }, "Name", Modifier.fillMaxWidth())
    }
}

@Composable
fun DeleteListDialog(name: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    InkDialog("Delete “$name”?", "Delete", onDelete, onDismiss) {
        Text("Archived characters stay archived. Its words leave this list only.", style = Type.row, color = Ink.colors.muted)
    }
}

@Composable
fun BulkBar(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().topRule().padding(horizontal = 10.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    content = content,
)

@Composable
fun RowScope.BulkButton(action: SwipeAction, label: String, count: Int, onClick: () -> Unit) = InkButton(
    if (count > 0) "$label $count" else label, onClick, Modifier.weight(1f),
    enabled = count > 0, icon = action.icon, tint = action.color, height = 42.dp,
)

@Composable
fun AppSnackbarHost(state: SnackbarHostState) {
    SnackbarHost(state) { data ->
        val colors = Ink.colors
        Row(
            Modifier.padding(10.dp).fillMaxWidth().widthIn(max = 560.dp).heightIn(min = 42.dp)
                .clip(ControlShape).background(colors.ink).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                withCjk(data.visuals.message),
                Modifier.weight(1f).padding(vertical = 8.dp),
                style = Type.sans(14, 18, FontWeight.Medium),
                color = colors.paper,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            data.visuals.actionLabel?.let { label ->
                Box(
                    Modifier.heightIn(min = 42.dp).clickable(role = Role.Button) { data.performAction() }.padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = Type.sans(14, 18, FontWeight.Bold), color = colors.paper) }
            }
        }
    }
}

/**
 * Show [message], optionally offering [action]; returns true when the action was tapped.
 *
 * Always short: `showSnackbar` with an action defaults to staying up for good, which left an Undo
 * bar sitting over the tiles still being triaged. The newest message replaces the one showing, so
 * a run of swipes never leaves the bar naming a card several swipes back.
 */
suspend fun SnackbarHostState.snack(message: String, action: String? = null): Boolean {
    currentSnackbarData?.dismiss()
    return showSnackbar(message, actionLabel = action, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed
}

fun cjkStyle(family: FontFamily, size: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = (size * 1.2f).sp, fontWeight = weight)

@Composable
fun Hanzi(
    text: String,
    size: Int,
    modifier: Modifier = Modifier,
    color: Color = Ink.colors.ink,
    maxLines: Int = 1,
) = Text(
    text, modifier,
    style = cjkStyle(LocalCjk.current, size),
    color = color,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
fun Pinyin(text: String, size: Int, modifier: Modifier = Modifier, maxLines: Int = 1) = Text(
    text, modifier,
    style = Type.heading(size, size + 3),
    color = Ink.colors.pinyin,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

/** [text] with its Chinese runs in the Chinese face; every occurrence of a character in [marked] is red. */
@Composable
fun withCjk(text: String, marked: String = ""): AnnotatedString {
    val family = LocalCjk.current
    val red = Ink.colors.meaning
    return buildAnnotatedString {
        for (char in codePointStrings(text)) {
            when {
                char in marked && marked.isNotEmpty() -> withStyle(SpanStyle(color = red, fontFamily = family)) { append(char) }
                isHan(char) -> withStyle(SpanStyle(fontFamily = family)) { append(char) }
                else -> append(char)
            }
        }
    }
}

private fun codePointStrings(text: String): List<String> = buildList {
    var at = 0
    while (at < text.length) {
        val count = Character.charCount(text.codePointAt(at))
        add(text.substring(at, at + count))
        at += count
    }
}

fun isHan(char: String): Boolean = char.isNotEmpty() && Character.isIdeographic(char.codePointAt(0))

fun isSingleHan(text: String): Boolean = text.codePointCount(0, text.length) == 1 && isHan(text)
