package com.hanzidictionary.app.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.SystemFonts
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import com.hanzidictionary.app.R
import com.hanzidictionary.app.ThemeMode
import java.util.Locale

/** Screen, sheet and section titles, and all pinyin. */
val Piazzolla = FontFamily(Font(R.font.piazzolla_semibold, FontWeight.SemiBold))

/** Everything else in Latin script: rows, buttons, labels, numbers. */
@OptIn(ExperimentalTextApi::class)
val InstrumentSans = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(
            R.font.instrument_sans,
            weight,
            variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)),
        )
    },
)

/**
 * Chinese text. The phone's own serif face suits the paper look and costs the APK nothing; the
 * bundled Noto Sans CJK stands behind it for the rare characters it lacks, and in front of it on
 * phones older than Android 10, which cannot build a fallback chain.
 */
object CjkTypeface {
    @Volatile private var cached: Typeface? = null

    fun get(context: Context): Typeface = cached ?: synchronized(this) {
        cached ?: load(context.applicationContext).also { cached = it }
    }

    private fun load(context: Context): Typeface {
        val bundled = requireNotNull(ResourcesCompat.getFont(context, R.font.noto_sans_cjk_sc))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return bundled
        return runCatching { serifOverBundled(context) }.getOrNull() ?: bundled
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun serifOverBundled(context: Context): Typeface? {
        val serif = SystemFonts.getAvailableFonts()
            .filter { it.file?.name.orEmpty().let { n -> "Serif" in n && "CJK" in n } }
            .filter { font -> (0 until font.localeList.size()).any { font.localeList[it].isSimplifiedChinese() } }
            .minByOrNull { kotlin.math.abs(it.style.weight - 500) } ?: return null
        val bundled = android.graphics.fonts.Font.Builder(context.resources, R.font.noto_sans_cjk_sc).build()
        return Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(serif).build())
            .addCustomFallback(android.graphics.fonts.FontFamily.Builder(bundled).build())
            .build()
    }

    private fun Locale.isSimplifiedChinese() = language == "zh" && (script == "Hans" || script.isEmpty() && country !in setOf("TW", "HK", "MO"))
}

val LocalCjk = staticCompositionLocalOf<FontFamily> { FontFamily.Serif }

/** Ink on scroll paper. Red is meaning, plain ink is sound, brown is pinyin. */
@Immutable
data class InkColors(
    val paper: Color,
    val ink: Color,
    val muted: Color,
    /** Icons and outlines only: it falls short of text contrast on the lighter panels. */
    val faint: Color,
    val panel: Color,
    val control: Color,
    val line: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val meaning: Color,
    val meaningSoft: Color,
    val soundSoft: Color,
    val pinyin: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val sheet: Color,
    val menu: Color,
    val scrim: Color,
    val isDark: Boolean,
)

private val DarkInk = InkColors(
    paper = Color(0xFF0E0D0C),
    ink = Color(0xFFEEE8DC),
    muted = Color(0xFFB3ABA0),
    faint = Color(0xFF87817A),
    panel = Color(0x0DFFF6E8),
    control = Color(0x1AFFF6E8),
    line = Color(0xFF302D2A),
    accent = Color(0xFFE8795A),
    onAccent = Color(0xFF260B04),
    accentSoft = Color(0x2BE8795A),
    meaning = Color(0xFFEC7A5C),
    meaningSoft = Color(0x24E8795A),
    soundSoft = Color(0x1AEEE8DC),
    pinyin = Color(0xFFD9B27C),
    ok = Color(0xFF85C97E),
    okSoft = Color(0x2685C97E),
    warn = Color(0xFFDDA94A),
    sheet = Color(0xFF171615),
    menu = Color(0xFF211F1D),
    scrim = Color(0x99050505),
    isDark = true,
)

private val LightInk = InkColors(
    paper = Color(0xFFE9DBBD),
    ink = Color(0xFF231A12),
    muted = Color(0xFF64503A),
    faint = Color(0xFF7D684E),
    panel = Color(0x75FFFAEA),
    control = Color(0x215C401C),
    line = Color(0xFFCDB98F),
    accent = Color(0xFFA62C1B),
    onAccent = Color(0xFFFFF5E2),
    accentSoft = Color(0x1AA62C1B),
    meaning = Color(0xFFA62C1B),
    meaningSoft = Color(0x14A62C1B),
    soundSoft = Color(0x14231A12),
    pinyin = Color(0xFF7A4A17),
    ok = Color(0xFF245F26),
    okSoft = Color(0x1F245F26),
    warn = Color(0xFF80500C),
    sheet = Color(0xFFF3E8CF),
    menu = Color(0xFFF6ECD6),
    scrim = Color(0x66231A12),
    isDark = false,
)

private val LocalInk = staticCompositionLocalOf { LightInk }

object Ink {
    val colors: InkColors
        @Composable @ReadOnlyComposable get() = LocalInk.current
}

private fun InkColors.asMaterial() = (if (isDark) darkColorScheme() else lightColorScheme()).copy(
    primary = accent,
    onPrimary = onAccent,
    primaryContainer = menu,
    onPrimaryContainer = accent,
    secondary = muted,
    onSecondary = paper,
    secondaryContainer = menu,
    onSecondaryContainer = ink,
    tertiary = pinyin,
    onTertiary = paper,
    tertiaryContainer = menu,
    onTertiaryContainer = pinyin,
    background = paper,
    onBackground = ink,
    surface = menu,
    onSurface = ink,
    surfaceVariant = sheet,
    onSurfaceVariant = muted,
    surfaceTint = menu,
    surfaceContainer = menu,
    surfaceContainerLow = menu,
    surfaceContainerHigh = menu,
    surfaceContainerHighest = sheet,
    inverseSurface = ink,
    inverseOnSurface = paper,
    outline = faint,
    outlineVariant = line,
    error = accent,
    onError = onAccent,
    scrim = scrim,
)

/** The app's text sizes. A name says where the style belongs, so two screens cannot drift apart. */
object Type {
    val screen = heading(22, 26)
    val page = heading(20, 24)
    val section = heading(15, 18)

    val row = sans(14, 18)
    val rowStrong = sans(14, 18, FontWeight.SemiBold)
    val button = sans(13, 16, FontWeight.SemiBold)
    val body = sans(13, 17)
    val caption = sans(12, 15)
    val small = sans(11, 14)

    fun sans(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
        TextStyle(fontFamily = InstrumentSans, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp)

    fun heading(size: Int, line: Int) =
        TextStyle(fontFamily = Piazzolla, fontWeight = FontWeight.SemiBold, fontSize = size.sp, lineHeight = line.sp)
}

/** The effective light or dark choice for a [ThemeMode] against the system setting. */
@Composable
fun ThemeMode.isDark(): Boolean = when (this) {
    ThemeMode.AUTO -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun AppTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val ink = if (darkTheme) DarkInk else LightInk
    val material = remember(ink) { ink.asMaterial() }
    val context = LocalContext.current
    val cjk = remember { FontFamily(CjkTypeface.get(context)) }
    val typography = remember {
        Typography(
            headlineSmall = Type.page,
            titleLarge = Type.page,
            titleMedium = Type.rowStrong,
            titleSmall = Type.button,
            bodyLarge = Type.row,
            bodyMedium = Type.body,
            bodySmall = Type.caption,
            labelLarge = Type.button,
            labelMedium = Type.caption,
            labelSmall = Type.small,
        )
    }
    MaterialTheme(colorScheme = material, typography = typography) {
        CompositionLocalProvider(
            LocalInk provides ink,
            LocalCjk provides cjk,
            LocalContentColor provides ink.ink,
            LocalTextStyle provides Type.row,
            LocalTextSelectionColors provides TextSelectionColors(ink.accent, ink.accent.copy(alpha = 0.35f)),
            content = content,
        )
    }
}
