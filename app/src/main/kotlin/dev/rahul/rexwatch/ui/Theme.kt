@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalTextApi::class)

package dev.rahul.rexwatch.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.rahul.rexwatch.R

/** Google Sans Flex, the face of Pixel's own apps (OFL), as one variable file. */
private fun sans(weight: Int) = Font(
    R.font.google_sans_flex, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val GoogleSans = FontFamily((300..800 step 100).map(::sans) + listOf(sans(450), sans(550)))

/** For the terminal and the lines of a diff only: they show real code. */
val GoogleSansCode = FontFamily(
    listOf(400, 500, 700).map { w -> Font(R.font.google_sans_code, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w))) },
)

private fun TextStyle.sans() = copy(fontFamily = GoogleSans)

private val Type = Typography().run {
    Typography(
        displayLarge = displayLarge.sans(), displayMedium = displayMedium.sans(), displaySmall = displaySmall.sans(),
        headlineLarge = headlineLarge.sans(), headlineMedium = headlineMedium.sans(), headlineSmall = headlineSmall.sans(),
        titleLarge = titleLarge.sans(), titleMedium = titleMedium.sans(), titleSmall = titleSmall.sans(),
        bodyLarge = bodyLarge.sans(), bodyMedium = bodyMedium.sans(), bodySmall = bodySmall.sans(),
        labelLarge = labelLarge.sans(), labelMedium = labelMedium.sans(), labelSmall = labelSmall.sans(),
        displayLargeEmphasized = displayLargeEmphasized.sans(), displayMediumEmphasized = displayMediumEmphasized.sans(), displaySmallEmphasized = displaySmallEmphasized.sans(),
        headlineLargeEmphasized = headlineLargeEmphasized.sans(), headlineMediumEmphasized = headlineMediumEmphasized.sans(), headlineSmallEmphasized = headlineSmallEmphasized.sans(),
        titleLargeEmphasized = titleLargeEmphasized.sans(), titleMediumEmphasized = titleMediumEmphasized.sans(), titleSmallEmphasized = titleSmallEmphasized.sans(),
        bodyLargeEmphasized = bodyLargeEmphasized.sans(), bodyMediumEmphasized = bodyMediumEmphasized.sans(), bodySmallEmphasized = bodySmallEmphasized.sans(),
        labelLargeEmphasized = labelLargeEmphasized.sans(), labelMediumEmphasized = labelMediumEmphasized.sans(), labelSmallEmphasized = labelSmallEmphasized.sans(),
    )
}

/**
 * The fallback when the wallpaper gives no colours: a calm blue-green laid out on Material's
 * tone steps, so screenshots and phones without dynamic colour still look deliberate.
 */
val LightFallback = lightColorScheme(
    primary = Color(0xFF316A6E), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFBCEBEF), onPrimaryContainer = Color(0xFF002022),
    secondary = Color(0xFF4A6365), onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFCCE8EA), onSecondaryContainer = Color(0xFF051F21),
    tertiary = Color(0xFF8B4E2E), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFFFDBCB), onTertiaryContainer = Color(0xFF341000),
    error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF), errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF5FAFB), onBackground = Color(0xFF171D1D), surface = Color(0xFFF5FAFB), onSurface = Color(0xFF171D1D),
    surfaceVariant = Color(0xFFDAE4E5), onSurfaceVariant = Color(0xFF3F4949), outline = Color(0xFF6F7979), outlineVariant = Color(0xFFBEC8C9),
    surfaceDim = Color(0xFFD5DBDC), surfaceBright = Color(0xFFF5FAFB), surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFEFF5F5),
    surfaceContainer = Color(0xFFE9EFEF), surfaceContainerHigh = Color(0xFFE3E9EA), surfaceContainerHighest = Color(0xFFDEE4E4),
    inverseSurface = Color(0xFF2B3232), inverseOnSurface = Color(0xFFECF2F2), inversePrimary = Color(0xFFA0CFD3),
)

val DarkFallback = darkColorScheme(
    primary = Color(0xFFA0CFD3), onPrimary = Color(0xFF00373A), primaryContainer = Color(0xFF134E52), onPrimaryContainer = Color(0xFFBCEBEF),
    secondary = Color(0xFFB0CBCE), onSecondary = Color(0xFF1B3436), secondaryContainer = Color(0xFF324B4D), onSecondaryContainer = Color(0xFFCCE8EA),
    tertiary = Color(0xFFFFB691), onTertiary = Color(0xFF532206), tertiaryContainer = Color(0xFF6E3719), onTertiaryContainer = Color(0xFFFFDBCB),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E1415), onBackground = Color(0xFFDEE4E4), surface = Color(0xFF0E1415), onSurface = Color(0xFFDEE4E4),
    surfaceVariant = Color(0xFF3F4949), onSurfaceVariant = Color(0xFFBEC8C9), outline = Color(0xFF889393), outlineVariant = Color(0xFF3F4949),
    surfaceDim = Color(0xFF0E1415), surfaceBright = Color(0xFF343A3B), surfaceContainerLowest = Color(0xFF090F10), surfaceContainerLow = Color(0xFF171D1D),
    surfaceContainer = Color(0xFF1B2121), surfaceContainerHigh = Color(0xFF252B2C), surfaceContainerHighest = Color(0xFF303636),
    inverseSurface = Color(0xFFDEE4E4), inverseOnSurface = Color(0xFF2B3232), inversePrimary = Color(0xFF316A6E),
)

@Composable
fun RexTheme(dark: Boolean = isSystemInDarkTheme(), dynamic: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme: ColorScheme = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkFallback
        else -> LightFallback
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = Type, content = content)
}

/** The grounds and inks of changed lines. */
class DiffTints(val added: Color, val addedInk: Color, val removed: Color, val removedInk: Color)

/**
 * Green for added, since a wallpaper's own colours could make it look like anything, even removed.
 * Material has no role for it. Removed is the error role, softened to sit behind code.
 */
@Composable
fun diffTints(): DiffTints {
    val c = MaterialTheme.colorScheme
    val dark = c.surface.luminance() < 0.5f
    val green = if (dark) Color(0xFF8FD89B) else Color(0xFF1B6B32)
    return DiffTints(
        green.copy(alpha = if (dark) 0.18f else 0.16f).compositeOver(c.surfaceBright), green,
        c.error.copy(alpha = if (dark) 0.20f else 0.12f).compositeOver(c.surfaceBright), c.error,
    )
}

/** A bar over a page that scrolls: the page's own colour at rest, and a stronger one once content goes under it. */
@Composable
fun scrollingBarColors() = MaterialTheme.colorScheme.let { TopAppBarDefaults.topAppBarColors(containerColor = it.surfaceContainer, scrolledContainerColor = it.surfaceContainerHighest) }
