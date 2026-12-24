package com.ikykalok.notype.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.ikykalok.notype.R

object NotypeColors {
    val DeepGreen = Color(0xFF034F46)
    val DarkMintGreen = Color(0xFF4FB3A2)
    val Cream = Color(0xFFECE7DC)
    val WarmOffWhite = Color(0xFFF4F3EF)
    val Panel = Color(0xFFE2DCCF)
    val Card = Color(0xFFF6F2EA)
    val Field = Color(0xFFFDFBF6)
    val Line = Color(0xFFD6CFC1)
    val Ink = Color(0xFF2A2825)
    val Soft = Color(0xFF655E52)
    val Red = Color(0xFFC95A50)
    val Amber = Color(0xFFF0AE39)
    val Plum = Color(0xFF5E224A)
    val Blush = Color(0xFFF4DCE2)

    val DarkBg = Color(0xFF171614)
    val DarkSurface = Color(0xFF22201D)
    val DarkPanel = Color(0xFF2A2723)
    val DarkLine = Color(0xFF3E3A33)
    val DarkSoft = Color(0xFFA8A095)
}

val NotypeAmber = NotypeColors.Amber

val SpecialEliteFontFamily = FontFamily(
    Font(R.font.special_elite_regular, FontWeight.Normal)
)

val FigtreeFontFamily = FontFamily(
    Font(R.font.figtree, FontWeight.Normal),
    Font(R.font.figtree, FontWeight.Medium),
    Font(R.font.figtree, FontWeight.SemiBold),
    Font(R.font.figtree, FontWeight.Bold)
)

val EbGaramondFontFamily = FontFamily(
    Font(R.font.eb_garamond, FontWeight.Normal),
    Font(R.font.eb_garamond_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.eb_garamond, FontWeight.Bold)
)

private val LightColors = lightColorScheme(
    primary = NotypeColors.DeepGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5ECE7),
    onPrimaryContainer = NotypeColors.DeepGreen,
    secondary = NotypeColors.Plum,
    onSecondary = Color.White,
    tertiary = NotypeColors.Amber,
    onTertiary = NotypeColors.Ink,
    background = NotypeColors.Cream,
    onBackground = NotypeColors.Ink,
    surface = NotypeColors.Card,
    onSurface = NotypeColors.Ink,
    surfaceVariant = NotypeColors.Panel,
    onSurfaceVariant = NotypeColors.Soft,
    outline = NotypeColors.Line,
    outlineVariant = NotypeColors.Line,
    error = NotypeColors.Red,
    onError = Color.White
)

private val DarkColors = darkColorScheme(
    primary = NotypeColors.DarkMintGreen,
    onPrimary = Color(0xFF062924),
    primaryContainer = Color(0xFF0C3B34),
    onPrimaryContainer = Color(0xFFB5EAE0),
    secondary = Color(0xFFD7A0C4),
    onSecondary = Color(0xFF3A112C),
    tertiary = NotypeColors.Amber,
    onTertiary = NotypeColors.Ink,
    background = NotypeColors.DarkBg,
    onBackground = NotypeColors.WarmOffWhite,
    surface = NotypeColors.DarkSurface,
    onSurface = NotypeColors.WarmOffWhite,
    surfaceVariant = NotypeColors.DarkPanel,
    onSurfaceVariant = NotypeColors.DarkSoft,
    outline = NotypeColors.DarkLine,
    outlineVariant = NotypeColors.DarkLine,
    error = Color(0xFFE57B72),
    onError = Color(0xFF3E0F0B)
)

private val NotypeTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = EbGaramondFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = EbGaramondFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp
    ),
    titleLarge = TextStyle(
        fontFamily = EbGaramondFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FigtreeFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FigtreeFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FigtreeFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FigtreeFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FigtreeFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FigtreeFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun NotypeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = NotypeTypography,
        content = content
    )
}
