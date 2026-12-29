package com.hanzidictionary.app.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import android.Manifest
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hanzidictionary.app.R
import com.hanzidictionary.app.audio.MandarinTts
import com.hanzidictionary.core.SentenceExample
import com.hanzidictionary.core.isMeaningBearing
import com.hanzidictionary.core.isSoundBearing
import com.hanzidictionary.core.radicalNameOf

/** The runtime permission the photo-library features need on this OS version (shared by
 * the search screen's photo panel and the full Photos screen). */
val photoPermission: String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_IMAGES
    else Manifest.permission.READ_EXTERNAL_STORAGE

/** A character and its reading and sense on one line: search results, the photo list, a lesson. */
@Composable
fun ItemRow(
    text: String,
    pinyin: String?,
    gloss: String?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    secondaryText: String? = null,
    dimmed: Boolean = false,
    minHeight: Dp = 46.dp,
    trailing: @Composable (() -> Unit)? = null,
) {
    val single = isSingleHan(text)
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = minHeight).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.weight(1f).alpha(if (dimmed) 0.55f else 1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.widthIn(min = if (single) 32.dp else 62.dp, max = 150.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Hanzi(text, if (single) 28 else 18, Modifier.weight(1f, fill = false))
                secondaryText?.let { Hanzi(it, if (single) 17 else 14, color = Ink.colors.muted) }
            }
            pinyin?.let { Pinyin(it, if (single) 16 else 15, Modifier.widthIn(min = if (single) 44.dp else 78.dp, max = 130.dp)) }
            Text(gloss.orEmpty(), Modifier.weight(1f), style = if (single) Type.row else Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** One word in a band: the word, its reading, its first sense. */
@Composable
fun WordRow(
    text: String,
    pinyin: String?,
    gloss: String?,
    modifier: Modifier = Modifier,
    minHeight: Dp = 34.dp,
    inset: Dp = 12.dp,
    onClick: (() -> Unit)? = null,
    otherForm: String? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().topRule()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = minHeight).padding(start = inset, end = if (trailing == null) inset else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Hanzi(text, 18, Modifier.widthIn(min = 62.dp, max = 160.dp))
        otherForm?.let { Hanzi(it, 14, color = Ink.colors.muted) }
        pinyin?.let { Pinyin(it, 15, Modifier.widthIn(min = 78.dp, max = 140.dp)) }
        Text(gloss.orEmpty(), Modifier.weight(1f), style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
    }
}

/** An example sentence with [marked]'s characters picked out in red. */
@Composable
fun SentenceRow(sentence: SentenceExample, marked: String, tts: MandarinTts, inset: Dp = 12.dp) {
    Row(Modifier.fillMaxWidth().topRule().padding(start = inset), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(withCjk(sentence.zh, marked), style = cjkStyle(LocalCjk.current, 16))
            sentence.en?.let { Text(it, style = Type.caption, color = Ink.colors.muted) }
        }
        if (tts.available) {
            IconAction(R.drawable.ic_volume_2, "Hear the sentence", { tts.speak(sentence.zh) }, tint = Ink.colors.muted, iconSize = 15.dp)
        }
    }
}

/** One part of a character, flattened for display: the shape, its role, and what it contributes. */
data class CharacterPart(val char: String, val function: String, val label: ComponentLabel?, val gloss: String?)

/** The parts side by side; four go two by two, since a quarter of a phone's width holds no gloss. */
@Composable
fun PartTiles(
    parts: List<CharacterPart>,
    modifier: Modifier = Modifier,
    columns: Int = if (parts.size == 4) 2 else 3,
    onOpen: ((Int) -> Unit)? = null,
) {
    val rows = parts.withIndex().chunked(columns)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in rows) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((index, part) in row) {
                    PartTile(part, Modifier.weight(1f).fillMaxHeight(), onOpen?.let { open -> { open(index) } })
                }
            }
        }
    }
}

@Composable
private fun PartTile(part: CharacterPart, modifier: Modifier, onOpen: (() -> Unit)?) {
    val colors = Ink.colors
    val sound = isSoundBearing(part.function)
    val meaning = !sound && isMeaningBearing(part.function)
    val tint = if (meaning) colors.meaning else colors.ink
    Row(
        modifier.clip(ControlShape)
            .background(if (meaning) colors.meaningSoft else if (sound) colors.soundSoft else colors.panel)
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .heightIn(min = 58.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrushGlyph(part.char, 36.dp, color = tint)
        Column(Modifier.weight(1f)) {
            part.label?.let {
                if (it.isReading) {
                    Text(it.text, style = Type.heading(16, 18), maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(withCjk(it.text), style = Type.caption, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            part.gloss?.let { Text(it, style = Type.caption, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            functionLabel(part.function).takeIf { it.isNotEmpty() }?.let {
                Text(it, style = Type.small, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A character's or word's answer: reading, the other script's form, the sense. */
@Composable
fun AnswerHead(
    text: String,
    pinyin: String?,
    gloss: String?,
    tts: MandarinTts?,
    modifier: Modifier = Modifier,
    note: String? = null,
    extra: @Composable () -> Unit = {},
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            pinyin?.let { Pinyin(it, if (it.length > 14) 20 else 30, Modifier.weight(1f, fill = false), maxLines = 2) }
            tts?.let { SpeakButton(it, text) }
        }
        extra()
        gloss?.let { Text(it, style = Type.sans(if (it.length > 60) 14 else 17, if (it.length > 60) 18 else 22, FontWeight.SemiBold)) }
        note?.let { Text(it, style = Type.caption, color = Ink.colors.muted) }
    }
}

/** Filed or not, for a row that can add its item to the active list. */
@Composable
fun AddMark(added: Boolean, text: String, onAdd: () -> Unit) {
    if (added) {
        Box(Modifier.padding(horizontal = 12.dp)) { LineIcon(R.drawable.ic_check, "Saved", 16.dp, Ink.colors.faint) }
    } else {
        IconAction(R.drawable.ic_plus, "Add $text", onAdd, tint = Ink.colors.accent, iconSize = 17.dp)
    }
}

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier) =
    Box(modifier.padding(1.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color).padding(3.dp))

/** First sense only — a component chip or card wants a hint ("words, speech"), not the
 * full semicolon-separated Unihan gloss. */
fun shortGloss(definition: String): String = definition.split(";").first().trim()

/**
 * What goes on a component's sound line: either a reading or a radical's name, never both.
 *
 * [isReading] is what callers style on — only a real reading is ever set at full size or
 * given a speaker, because only a reading is a claim about how something is pronounced. A
 * radical's name is a label, so it always reads as a quiet aside.
 */
data class ComponentLabel(val text: String, val isReading: Boolean)

/** A combining form is *called* something (氵 = 三点水) but isn't pronounced on its own, so
 * its name displaces the reading Unihan lists for it; anything that stands as a character in
 * its own right keeps its reading. */
fun componentLabel(displayChar: String?, pinyin: String?): ComponentLabel? {
    displayChar?.let { radicalNameOf(it) }?.let { return ComponentLabel(it, isReading = false) }
    return pinyin?.let { ComponentLabel(it, isReading = true) }
}

/** Empty string means "no useful classification" (the pack stores "unknown" for
 * associative compounds like 好 = 女+子 where neither part is meaning- or sound-bearing).
 * Callers skip rendering a label in that case rather than showing a distracting "unknown". */
fun functionLabel(function: String): String = when (function) {
    "semantic" -> "meaning"
    "phonetic" -> "sound"
    "both" -> "sound + meaning"
    else -> ""
}

/**
 * "traditional 輕": the item's form in the other script. [traditional] says which way it points (a
 * traditional character shows its simplified form). With [onOpen] a form steps to its own page.
 */
@Composable
fun ScriptFormsLine(traditional: Boolean, forms: List<String>, onOpen: ((Int) -> Unit)? = null) {
    if (forms.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (traditional) "traditional" else "simplified", style = Type.caption, color = Ink.colors.muted)
        forms.forEachIndexed { i, form ->
            Hanzi(form, 20, if (onOpen != null) Modifier.clickable { onOpen(i) } else Modifier)
        }
    }
}

/**
 * Asks for [permission], or — when Android will no longer show the dialog (denied twice, or
 * "don't ask again") — opens the app's system settings, where it can still be granted.
 * Without this the Allow button and the reminders switch silently did nothing after two
 * denials. "Asked before" is remembered because a never-asked permission also reports no
 * rationale.
 */
fun requestOrOpenSettings(
    context: android.content.Context,
    permission: String,
    launch: (String) -> Unit,
) {
    val activity = context.findActivity()
    val prefs = context.getSharedPreferences("permissions", android.content.Context.MODE_PRIVATE)
    val askedBefore = prefs.getBoolean(permission, false)
    val canAsk = activity == null || !askedBefore ||
        androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    if (canAsk) {
        prefs.edit().putBoolean(permission, true).apply()
        launch(permission)
    } else {
        context.startActivity(
            android.content.Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", context.packageName, null),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Shown while the first launch copies the content pack into place. */
@Composable
fun PackInstalling() {
    Box(Modifier.fillMaxSize().background(Ink.colors.paper), contentAlignment = Alignment.Center) {
        Text("Setting up the dictionary", style = Type.section)
    }
}
