/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.theme.custom

import android.app.Activity
import android.graphics.Bitmap
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import me.zhanghai.android.files.compat.getColorCompat
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

object DynamicColorHelper {
    /**
     * Generates and applies a full Material 3 Expressive tonal palette from the user's selected
     * accent color (Settings.THEME_COLOR).
     */
    fun applyIfEnabled(activity: Activity) {
        val accentColor = activity.getColorCompat(Settings.THEME_COLOR.valueCompat.resourceId)
        val seedBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
            eraseColor(accentColor)
        }
        val options = DynamicColorsOptions.Builder()
            .setContentBasedSource(seedBitmap)
            .build()
        DynamicColors.applyToActivityIfAvailable(activity, options)
        seedBitmap.recycle()
    }
}
