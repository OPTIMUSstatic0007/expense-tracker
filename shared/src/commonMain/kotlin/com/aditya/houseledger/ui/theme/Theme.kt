package com.aditya.houseledger.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.aditya.houseledger.platform.PlatformUi
import com.aditya.houseledger.platform.ThemeMode
import com.aditya.houseledger.ui.res.inter_bold
import com.aditya.houseledger.ui.res.inter_medium
import com.aditya.houseledger.ui.res.inter_regular
import com.aditya.houseledger.ui.res.inter_semibold
import com.aditya.houseledger.ui.res.Res
import org.jetbrains.compose.resources.Font

val LocalHlColors = staticCompositionLocalOf { Tokens.Light }

@Composable
fun interFontFamily(): FontFamily = FontFamily(
    Font(Res.font.inter_regular, FontWeight.Normal),
    Font(Res.font.inter_medium, FontWeight.Medium),
    Font(Res.font.inter_semibold, FontWeight.SemiBold),
    Font(Res.font.inter_bold, FontWeight.Bold),
)

@Composable
fun HouseLedgerTheme(
    mode: ThemeMode,
    platform: PlatformUi,
    systemDark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
    val base = if (dark) Tokens.Dark else Tokens.Light
    // Dynamic colour may tint only the light theme's accent.
    val tint = if (dark) null else platform.dynamicLightAccent()
    val colors = if (tint != null) base.copy(accent = tint, balanceGradientStart = tint) else base
    val motion = remember(platform.reducedMotion) { Motion(platform.reducedMotion) }
    val family = interFontFamily()
    // Every surface and outline slot is mapped from the tokens, so nothing falls back to the baseline purple-grey.
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.accent, onPrimary = colors.background,
            secondaryContainer = colors.budgetTrack, onSecondaryContainer = colors.textPrimary,
            background = colors.background, onBackground = colors.textPrimary,
            surface = colors.surface, onSurface = colors.textPrimary,
            surfaceVariant = colors.card, onSurfaceVariant = colors.textSecondary,
            surfaceContainerLowest = colors.background, surfaceContainerLow = colors.surface,
            surfaceContainer = colors.card, surfaceContainerHigh = colors.card, surfaceContainerHighest = colors.budgetTrack,
            outline = colors.textSecondary, outlineVariant = colors.budgetTrack,
            error = colors.expense, onError = colors.background,
        )
    } else {
        lightColorScheme(
            primary = colors.accent, onPrimary = colors.card,
            secondaryContainer = colors.budgetTrack, onSecondaryContainer = colors.textPrimary,
            background = colors.background, onBackground = colors.textPrimary,
            surface = colors.surface, onSurface = colors.textPrimary,
            surfaceVariant = colors.card, onSurfaceVariant = colors.textSecondary,
            surfaceContainerLowest = colors.card, surfaceContainerLow = colors.surface,
            surfaceContainer = colors.card, surfaceContainerHigh = colors.card, surfaceContainerHighest = colors.budgetTrack,
            outline = colors.textSecondary, outlineVariant = colors.budgetTrack,
            error = colors.expense, onError = colors.card,
        )
    }
    val typography = remember(family) {
        val d = Typography()
        Typography(
            displayLarge = d.displayLarge.copy(fontFamily = family),
            displayMedium = d.displayMedium.copy(fontFamily = family),
            displaySmall = d.displaySmall.copy(fontFamily = family),
            headlineLarge = d.headlineLarge.copy(fontFamily = family),
            headlineMedium = d.headlineMedium.copy(fontFamily = family),
            headlineSmall = d.headlineSmall.copy(fontFamily = family),
            titleLarge = d.titleLarge.copy(fontFamily = family),
            titleMedium = d.titleMedium.copy(fontFamily = family),
            titleSmall = d.titleSmall.copy(fontFamily = family),
            bodyLarge = d.bodyLarge.copy(fontFamily = family),
            bodyMedium = d.bodyMedium.copy(fontFamily = family),
            bodySmall = d.bodySmall.copy(fontFamily = family),
            labelLarge = d.labelLarge.copy(fontFamily = family),
            labelMedium = d.labelMedium.copy(fontFamily = family),
            labelSmall = d.labelSmall.copy(fontFamily = family),
        )
    }
    CompositionLocalProvider(LocalHlColors provides colors, LocalMotion provides motion) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
