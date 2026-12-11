/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.theme.custom

import android.app.Activity
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import me.zhanghai.android.files.compat.getColorCompat
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

object DynamicColorHelper {
    /**
     * Generates and applies an accurate Material 3 Expressive tonal palette directly from the
     * user's selected accent @ColorInt (Settings.THEME_COLOR), avoiding 1x1 Bitmap quantization
     * drift.
     */
    fun applyIfEnabled(activity: Activity) {
        val accentColor = activity.getColorCompat(Settings.THEME_COLOR.valueCompat.resourceId)
        val options = DynamicColorsOptions.Builder()
            .setContentBasedSource(accentColor)
            .build()
        DynamicColors.applyToActivityIfAvailable(activity, options)
    }
}
