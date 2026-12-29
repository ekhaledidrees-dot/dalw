// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.khaled.dalw.R

// تباعد Material الافتراضي بين الحروف يفكّ اتصال الحروف العربية، فنصفّره في كل الأنماط.
private val Plex = FontFamily(
    Font(R.font.plex_regular, FontWeight.Normal),
    Font(R.font.plex_medium, FontWeight.Medium),
    Font(R.font.plex_semibold, FontWeight.SemiBold),
)

private fun TextStyle.joined() = copy(letterSpacing = 0.sp, fontFamily = Plex)

private val ArabicTypography = Typography().run {
    copy(
        displayLarge = displayLarge.joined(), displayMedium = displayMedium.joined(), displaySmall = displaySmall.joined(),
        headlineLarge = headlineLarge.joined(), headlineMedium = headlineMedium.joined(), headlineSmall = headlineSmall.joined(),
        titleLarge = titleLarge.joined(), titleMedium = titleMedium.joined(), titleSmall = titleSmall.joined(),
        bodyLarge = bodyLarge.joined(), bodyMedium = bodyMedium.joined(), bodySmall = bodySmall.joined(),
        labelLarge = labelLarge.joined(), labelMedium = labelMedium.joined(), labelSmall = labelSmall.joined(),
    )
}

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    val brand = colorResource(R.color.brand)
    val onBrand = colorResource(R.color.on_brand)
    val soft = Color(0xFF7CCBDD)
    val scheme = if (dark) {
        darkColorScheme(
            primary = soft,
            onPrimary = Color(0xFF062A33),
            primaryContainer = Color(0xFF16444F),
            onPrimaryContainer = Color(0xFFD3F0F7),
            secondary = soft,
            secondaryContainer = Color(0xFF1D3A42),
            onSecondaryContainer = Color(0xFFD3E9EF),
            tertiary = Color(0xFFF0B45C),
            background = Color(0xFF0C1518),
            surface = Color(0xFF0C1518),
            onSurface = Color(0xFFE4EDEF),
            onBackground = Color(0xFFE4EDEF),
            onSurfaceVariant = Color(0xFF9DB0B6),
            surfaceVariant = Color(0xFF223239),
            surfaceContainerLowest = Color(0xFF091114),
            surfaceContainerLow = Color(0xFF122026),
            surfaceContainer = Color(0xFF15252B),
            surfaceContainerHigh = Color(0xFF1C2E35),
            surfaceContainerHighest = Color(0xFF263A42),
            outlineVariant = Color(0xFF2B3F47),
            error = Color(0xFFFFB4A2),
        )
    } else {
        lightColorScheme(
            primary = brand,
            onPrimary = onBrand,
            primaryContainer = Color(0xFFCDEAF1),
            onPrimaryContainer = Color(0xFF06333E),
            secondary = brand,
            secondaryContainer = Color(0xFFDDEEF2),
            onSecondaryContainer = Color(0xFF0B3A46),
            tertiary = Color(0xFFB66A0B),
            background = Color(0xFFF4F8F9),
            surface = Color(0xFFF4F8F9),
            onSurface = Color(0xFF12262C),
            onBackground = Color(0xFF12262C),
            onSurfaceVariant = Color(0xFF52676E),
            surfaceVariant = Color(0xFFDFE9EC),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFEAF1F3),
            surfaceContainerHigh = Color(0xFFE2EBEE),
            surfaceContainerHighest = Color(0xFFD9E5E9),
            outlineVariant = Color(0xFFCFDCE0),
            error = Color(0xFFB3401F),
        )
    }
    val direction = if (booleanResource(R.bool.is_rtl)) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        MaterialTheme(colorScheme = scheme, typography = ArabicTypography, content = content)
    }
}
