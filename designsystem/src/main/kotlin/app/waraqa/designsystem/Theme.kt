package app.waraqa.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * "Paper and seal": warm paper surfaces, near-black ink, and one vermilion accent taken from a
 * document stamp. The accent is reserved for the primary action and the locked scan state, so it
 * always means "this is the thing to look at".
 */
object WaraqaColors {
    // Slightly deeper than the first swatch so white text on it clears WCAG AA (4.9:1).
    val Seal = Color(0xFFD03A1A)
    val SealBright = Color(0xFFFF6A47)
    val Paper = Color(0xFFF6F2EA)
    val PaperRaised = Color(0xFFFFFDF8)
    val PaperSunken = Color(0xFFECE6DA)
    val Ink = Color(0xFF17181C)
    val InkMuted = Color(0xFF65635C)
    val Rule = Color(0xFFD9D2C3)

    // Warm charcoal, like carbon paper, so dark mode belongs to the same stationery cupboard.
    val Night = Color(0xFF141210)
    val NightRaised = Color(0xFF201D1A)
    val NightSunken = Color(0xFF0C0B09)
    val Moon = Color(0xFFF2EDE2)
    val MoonMuted = Color(0xFFA39E92)
    val NightRule = Color(0xFF35312B)

    /** Camera chrome stays dark in both themes so the viewfinder keeps its contrast. */
    val CameraScrim = Color(0xB3000000)
    val OverlaySearching = Color(0xCCFFFFFF)
    val OverlayLocked = SealBright
}

private val LightScheme: ColorScheme = lightColorScheme(
    primary = WaraqaColors.Seal,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBD1),
    onPrimaryContainer = Color(0xFF5A1405),
    secondary = WaraqaColors.Ink,
    onSecondary = WaraqaColors.Paper,
    secondaryContainer = WaraqaColors.PaperSunken,
    onSecondaryContainer = WaraqaColors.Ink,
    background = WaraqaColors.Paper,
    onBackground = WaraqaColors.Ink,
    surface = WaraqaColors.Paper,
    onSurface = WaraqaColors.Ink,
    surfaceVariant = WaraqaColors.PaperSunken,
    onSurfaceVariant = WaraqaColors.InkMuted,
    surfaceContainerLowest = WaraqaColors.PaperRaised,
    surfaceContainerLow = WaraqaColors.PaperRaised,
    surfaceContainer = WaraqaColors.PaperRaised,
    surfaceContainerHigh = WaraqaColors.PaperSunken,
    surfaceContainerHighest = WaraqaColors.PaperSunken,
    outline = WaraqaColors.InkMuted,
    outlineVariant = WaraqaColors.Rule,
    error = Color(0xFFB3261E),
)

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = WaraqaColors.SealBright,
    onPrimary = Color(0xFF2B0700),
    primaryContainer = Color(0xFF6E1F0C),
    onPrimaryContainer = Color(0xFFFFDBD1),
    secondary = WaraqaColors.Moon,
    onSecondary = WaraqaColors.Night,
    secondaryContainer = WaraqaColors.NightRaised,
    onSecondaryContainer = WaraqaColors.Moon,
    background = WaraqaColors.Night,
    onBackground = WaraqaColors.Moon,
    surface = WaraqaColors.Night,
    onSurface = WaraqaColors.Moon,
    surfaceVariant = WaraqaColors.NightRaised,
    onSurfaceVariant = WaraqaColors.MoonMuted,
    surfaceContainerLowest = WaraqaColors.NightSunken,
    surfaceContainerLow = WaraqaColors.NightRaised,
    surfaceContainer = WaraqaColors.NightRaised,
    surfaceContainerHigh = WaraqaColors.NightRule,
    surfaceContainerHighest = WaraqaColors.NightRule,
    outline = WaraqaColors.MoonMuted,
    outlineVariant = WaraqaColors.NightRule,
    error = Color(0xFFF2B8B5),
)

/** Spacing scale. Use these rather than ad-hoc values. */
@Immutable
object Space {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp

    /** The margin between the screen edge and content on every paper screen. */
    val edge = 20.dp

    /** The minimum touch target. Primary actions on capture and review screens are larger. */
    val touch = 48.dp
}

private val WaraqaShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(22.dp),
)

// System fonts on purpose: they have good Arabic glyphs and add nothing to the APK. Serif carries
// the editorial voice (masthead, titles) and sans carries the controls.
private fun waraqaTypography(rtl: Boolean): Typography {
    // Tracking pulls cursive Arabic letters apart, so it only applies to Latin layouts.
    fun track(value: Float) = if (rtl) 0.sp else value.sp
    val serif = FontFamily.Serif
    return Typography(
        displayLarge = TextStyle(fontFamily = serif, fontWeight = FontWeight.Bold, fontSize = 58.sp, lineHeight = if (rtl) 76.sp else 62.sp, letterSpacing = track(-2f)),
        displaySmall = TextStyle(fontFamily = serif, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = if (rtl) 48.sp else 40.sp, letterSpacing = track(-0.75f)),
        headlineMedium = TextStyle(fontFamily = serif, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = if (rtl) 38.sp else 32.sp, letterSpacing = track(-0.4f)),
        titleLarge = TextStyle(fontFamily = serif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = if (rtl) 30.sp else 26.sp),
        titleMedium = TextStyle(fontFamily = serif, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = if (rtl) 24.sp else 20.sp),
        titleSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
        bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = if (rtl) 28.sp else 24.sp),
        bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = if (rtl) 24.sp else 20.sp),
        bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = if (rtl) 20.sp else 16.sp),
        labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
        labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
        labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = track(0.3f)),
    )
}

/** Paper-specific colours that have no slot in the Material scheme. */
@Immutable
class WaraqaExtras(
    /** The surface behind a page in review: darker than paper so that a white page lifts off it. */
    val desk: Color,
    /** The blank colour of a sheet while its image loads. */
    val sheet: Color,
    /** The hairline around a sheet. */
    val sheetEdge: Color,
    /** The contact shadow under a sheet. */
    val sheetShadow: Color,
    /** The specks of the background grain. */
    val grain: Color,
)

private val LightExtras = WaraqaExtras(
    desk = Color(0xFFE6DFD0),
    sheet = WaraqaColors.PaperRaised,
    sheetEdge = Color(0x1F17181C),
    sheetShadow = Color(0x2E3A2A14),
    grain = Color(0xFF3A2A14),
)

private val DarkExtras = WaraqaExtras(
    desk = WaraqaColors.NightSunken,
    sheet = Color(0xFFE9E4D9),
    // Light, so that a dark page still shows its edge against the dark desk.
    sheetEdge = Color(0x40FFFFFF),
    sheetShadow = Color(0x99000000),
    grain = Color(0xFFFFF6E5),
)

private val LocalWaraqaExtras = staticCompositionLocalOf { LightExtras }

object WaraqaTheme {
    val extras: WaraqaExtras
        @Composable @ReadOnlyComposable get() = LocalWaraqaExtras.current
}

@Composable
fun WaraqaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val typography = remember(rtl) { waraqaTypography(rtl) }
    CompositionLocalProvider(LocalWaraqaExtras provides if (darkTheme) DarkExtras else LightExtras) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            shapes = WaraqaShapes,
            typography = typography,
        ) {
            // Nothing here uses Surface, which is what normally sets this. Its default is black.
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content)
        }
    }
}
