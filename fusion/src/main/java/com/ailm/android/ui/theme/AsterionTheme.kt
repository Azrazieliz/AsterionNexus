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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.ailm.android.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A single Compose contract for the application and its embedded Organising views.
 * The legacy names are aliases only. XML and Files' neutral renderer mirror the roles. */
object AsterionColors {
    val Canvas = Color(0xFF0E1013)
    val Panel = Color(0xFF171B20)
    val Raised = Color(0xFF222A31)
    val Divider = Color(0xFF343E47)
    val Text = Color(0xFFF3F5F6)
    val TextMuted = Color(0xFFBDC8D0)
    val Silver = Color(0xFFBDC8D0)
    val Accent = Color(0xFFC2DFEF)
    val Selected = Color(0xFF30434E)
    val Outline = Color(0xFF7F939F)
    val Error = Color(0xFFDDA5AE)
    val Amber = Color(0xFFCDB78C)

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

/** Bundled OFL fonts, kept in the common module so native Gallery and the
 * later system redesigns share a single stable typography contract. */
val AsterionHeadingFamily = FontFamily(
    Font(R.font.nexus_manrope_regular, FontWeight.Normal),
    Font(R.font.nexus_manrope_bold, FontWeight.Bold)
)
val AsterionLabelFamily = FontFamily(
    Font(R.font.nexus_inter_regular, FontWeight.Normal),
    Font(R.font.nexus_inter_bold, FontWeight.Bold)
)

val AsterionTypography = Typography(
    headlineLarge = TextStyle(fontFamily = AsterionHeadingFamily, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-1.1).sp),
    headlineMedium = TextStyle(fontFamily = AsterionHeadingFamily, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    headlineSmall = TextStyle(fontFamily = AsterionHeadingFamily, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontFamily = AsterionHeadingFamily, fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    titleMedium = TextStyle(fontFamily = AsterionHeadingFamily, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontFamily = AsterionHeadingFamily, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontFamily = AsterionLabelFamily, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = AsterionLabelFamily, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = AsterionLabelFamily, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = AsterionLabelFamily, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontFamily = AsterionLabelFamily, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = AsterionLabelFamily, fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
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
