package app.xo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.platform.Font

object Xo {
    val Bg = Color(0xFF0C0C0E)
    val Card = Color(0xFF151518)
    val Card2 = Color(0xFF1C1C20)
    val Line = Color(0xFF2A2A30)
    val Ink = Color(0xFFEDE9E1)
    val Soft = Color(0xFF9A968E)
    val Dim = Color(0xFF5E5B56)
    val Gold = Color(0xFFD4B37A)
    val GoldDeep = Color(0xFF8C6E3C)
    val Teal = Color(0xFF2DD4BF)
    val TealDeep = Color(0xFF0F766E)
    val Violet = Color(0xFFB79CFF)
    val VioletDeep = Color(0xFF6D3FD8)
    val Good = Color(0xFF7FC4A4)
    val Live = Color(0xFF4ADE80)
    val LiveDeep = Color(0xFF15803D)
    val Bad = Color(0xFFE08A7A)
}

// Vazirmatn from the jar's resources (src/main/resources/font), same files as the Android app
val Vazir = FontFamily(
    Font("font/vazirmatn_light.ttf", FontWeight.Light),
    Font("font/vazirmatn_regular.ttf", FontWeight.Normal),
    Font("font/vazirmatn_medium.ttf", FontWeight.Medium),
    Font("font/vazirmatn_bold.ttf", FontWeight.Bold),
)

@Composable
fun XoTheme(content: @Composable () -> Unit) {
    val base = Typography()
    // the whole UI reads right to left, even a line that starts with a Latin word (DNS, TCP)
    fun TextStyle.v() = copy(fontFamily = Vazir, textDirection = androidx.compose.ui.text.style.TextDirection.Rtl)
    val typo = Typography(
        displayLarge = base.displayLarge.v(), displayMedium = base.displayMedium.v(), displaySmall = base.displaySmall.v(),
        headlineLarge = base.headlineLarge.v(), headlineMedium = base.headlineMedium.v(), headlineSmall = base.headlineSmall.v(),
        titleLarge = base.titleLarge.v(), titleMedium = base.titleMedium.v(), titleSmall = base.titleSmall.v(),
        bodyLarge = base.bodyLarge.v(), bodyMedium = base.bodyMedium.v(), bodySmall = base.bodySmall.v(),
        labelLarge = base.labelLarge.v(), labelMedium = base.labelMedium.v(), labelSmall = base.labelSmall.v(),
    )
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Xo.Gold, onPrimary = Color(0xFF1A1408), secondary = Xo.Gold,
            background = Xo.Bg, surface = Xo.Card, surfaceVariant = Xo.Card2, onSurface = Xo.Ink, onBackground = Xo.Ink,
            onSurfaceVariant = Xo.Soft, outline = Xo.Line, error = Xo.Bad, surfaceContainerHigh = Xo.Card2,
            surfaceContainer = Xo.Card, surfaceContainerLow = Xo.Card, surfaceContainerHighest = Xo.Card2,
        ),
        typography = typo,
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { content() }
    }
}

val sp13 = 13.sp

/** The colour of the tab a control sits on: gold (DNS), teal (VPN), violet (WireGuard). */
data class Accent(val color: Color, val deep: Color)

val LocalAccent = androidx.compose.runtime.staticCompositionLocalOf { Accent(Xo.Gold, Xo.GoldDeep) }

/** The accent of tab [tab] (0 DNS, 1 VPN, 2 WireGuard). */
fun accentOf(tab: Int): Accent = when (tab) {
    1 -> Accent(Xo.Teal, Xo.TealDeep)
    2 -> Accent(Xo.Violet, Xo.VioletDeep)
    else -> Accent(Xo.Gold, Xo.GoldDeep)
}

/** Gives [content] the accent of [tab], for our own controls and for Material's primary colour. */
@Composable
fun TabAccent(tab: Int, content: @Composable () -> Unit) {
    val a = accentOf(tab)
    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = a.color, secondary = a.color), typography = MaterialTheme.typography) {
        CompositionLocalProvider(LocalAccent provides a) { content() }
    }
}
