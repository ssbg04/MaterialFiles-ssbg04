/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View

/**
 * Applies soft frosted background blur on Android 12+ (API 31+) while respecting reduced motion.
 */
object FrostedGlassHelper {
    fun applySoftBlur(view: View?, radiusPx: Float = 24f) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return
        }
        if (MotionHelper.isReducedMotionEnabled(view.context)) {
            view.setRenderEffect(null)
            return
        }
        view.setRenderEffect(
            RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
        )
    }

    fun clearBlur(view: View?) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return
        }
        view.setRenderEffect(null)
    }
}
