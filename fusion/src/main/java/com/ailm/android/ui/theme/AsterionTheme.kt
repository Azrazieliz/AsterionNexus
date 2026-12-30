package com.ailm.android.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A single Compose contract for the application and its embedded Organising views.
 * The legacy names are aliases only. XML and Files' neutral renderer mirror the roles. */
object AsterionColors {
    val Canvas = Color(0xFF14181D)
    val Panel = Color(0xFF20262D)
    val Raised = Color(0xFF29343E)
    val Divider = Color(0xFF37424D)
    val Text = Color(0xFFE9EFF4)
    val TextMuted = Color(0xFF9EAEBB)
    val Silver = Color(0xFF8DA7BA)
    val Accent = Color(0xFF91B3CE)
    val Selected = Color(0xFF334D61)
    val Outline = Color(0xFF728B9F)
    val Error = Color(0xFFFFB4AB)
    val Amber = Color(0xFFEAC083)

    val MatteBlack = Canvas
    val DeepOnyx = Canvas
    val Charcoal = Panel
    val SurfaceMuted = Raised
    val SurfaceElevated = Panel
    val Gold = Accent
    val GoldLight = Silver
    val GoldDark = Selected
    val GoldMuted = Outline
}

val AsterionColorScheme = with(AsterionColors) {
    darkColorScheme(
        primary = Accent, onPrimary = Canvas,
        primaryContainer = Selected, onPrimaryContainer = Text,
        secondary = Silver, onSecondary = Canvas,
        secondaryContainer = Raised, onSecondaryContainer = Text,
        tertiary = Silver, onTertiary = Canvas,
        tertiaryContainer = Panel, onTertiaryContainer = Text,
        background = Canvas, onBackground = Text,
        surface = Canvas, onSurface = Text,
        surfaceVariant = Panel, onSurfaceVariant = TextMuted,
        surfaceContainerLowest = Canvas, surfaceContainerLow = Panel,
        surfaceContainer = Panel, surfaceContainerHigh = Raised, surfaceContainerHighest = Divider,
        surfaceBright = Raised, surfaceDim = Canvas, surfaceTint = Accent,
        inverseSurface = Text, inverseOnSurface = Canvas, inversePrimary = Selected,
        outline = Outline, outlineVariant = Divider,
        error = Error, onError = Canvas,
        errorContainer = Color(0xFF522E33), onErrorContainer = Color(0xFFFFDAD6),
        scrim = Color.Black
    )
}

val AsterionTypography = Typography(
    headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-1.1).sp),
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
)

val AsterionShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun AsterionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AsterionColorScheme,
        typography = AsterionTypography,
        shapes = AsterionShapes,
        content = content
    )
}
