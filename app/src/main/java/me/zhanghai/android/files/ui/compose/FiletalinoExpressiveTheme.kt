/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.ui.compose

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.AttrRes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.material.color.MaterialColors

/**
 * Bridges Filetalino's active XML Material 3 theme (including custom accent color & dark/black
 * mode) directly into Jetpack Compose's Material 3 Expressive theme with physics-based
 * [MotionScheme.expressive] spring animations and expressive corner tokens.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FiletalinoExpressiveTheme(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    val colorScheme = remember(context, isDark) {
        buildColorSchemeFromAndroidTheme(context, isDark)
    }

    val expressiveShapes = remember {
        Shapes(
            extraSmall = RoundedCornerShape(10.dp),
            small = RoundedCornerShape(14.dp),
            medium = RoundedCornerShape(20.dp),
            large = RoundedCornerShape(28.dp),
            extraLarge = RoundedCornerShape(32.dp)
        )
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = expressiveShapes,
        content = content
    )
}

private fun buildColorSchemeFromAndroidTheme(context: Context, isDark: Boolean): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()

    fun resolve(@AttrRes attr: Int, fallback: Color): Color {
        val intColor = MaterialColors.getColor(context, attr, Int.MIN_VALUE)
        return if (intColor != Int.MIN_VALUE) Color(intColor) else fallback
    }

    return base.copy(
        primary = resolve(androidx.appcompat.R.attr.colorPrimary, base.primary),
        onPrimary = resolve(com.google.android.material.R.attr.colorOnPrimary, base.onPrimary),
        primaryContainer = resolve(
            com.google.android.material.R.attr.colorPrimaryContainer,
            base.primaryContainer
        ),
        onPrimaryContainer = resolve(
            com.google.android.material.R.attr.colorOnPrimaryContainer,
            base.onPrimaryContainer
        ),
        secondary = resolve(com.google.android.material.R.attr.colorSecondary, base.secondary),
        onSecondary = resolve(com.google.android.material.R.attr.colorOnSecondary, base.onSecondary),
        secondaryContainer = resolve(
            com.google.android.material.R.attr.colorSecondaryContainer,
            base.secondaryContainer
        ),
        onSecondaryContainer = resolve(
            com.google.android.material.R.attr.colorOnSecondaryContainer,
            base.onSecondaryContainer
        ),
        tertiary = resolve(com.google.android.material.R.attr.colorTertiary, base.tertiary),
        onTertiary = resolve(com.google.android.material.R.attr.colorOnTertiary, base.onTertiary),
        tertiaryContainer = resolve(
            com.google.android.material.R.attr.colorTertiaryContainer,
            base.tertiaryContainer
        ),
        onTertiaryContainer = resolve(
            com.google.android.material.R.attr.colorOnTertiaryContainer,
            base.onTertiaryContainer
        ),
        background = resolve(android.R.attr.colorBackground, base.background),
        onBackground = resolve(com.google.android.material.R.attr.colorOnBackground, base.onBackground),
        surface = resolve(com.google.android.material.R.attr.colorSurface, base.surface),
        onSurface = resolve(com.google.android.material.R.attr.colorOnSurface, base.onSurface),
        surfaceVariant = resolve(
            com.google.android.material.R.attr.colorSurfaceVariant,
            base.surfaceVariant
        ),
        onSurfaceVariant = resolve(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            base.onSurfaceVariant
        ),
        surfaceContainerLowest = resolve(
            com.google.android.material.R.attr.colorSurfaceContainerLowest,
            base.surfaceContainerLowest
        ),
        surfaceContainerLow = resolve(
            com.google.android.material.R.attr.colorSurfaceContainerLow,
            base.surfaceContainerLow
        ),
        surfaceContainer = resolve(
            com.google.android.material.R.attr.colorSurfaceContainer,
            base.surfaceContainer
        ),
        surfaceContainerHigh = resolve(
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            base.surfaceContainerHigh
        ),
        surfaceContainerHighest = resolve(
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
            base.surfaceContainerHighest
        ),
        outline = resolve(com.google.android.material.R.attr.colorOutline, base.outline),
        outlineVariant = resolve(
            com.google.android.material.R.attr.colorOutlineVariant,
            base.outlineVariant
        ),
        error = resolve(androidx.appcompat.R.attr.colorError, base.error),
        onError = resolve(com.google.android.material.R.attr.colorOnError, base.onError)
    )
}
