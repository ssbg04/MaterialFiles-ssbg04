/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors

/**
 * Android 17-style frosted glass utilities: live hardware blur behind windows/drawers and
 * wallpaper-tinted translucent glass surfaces derived from Material You dynamic colors.
 */
object FrostedGlassHelper {
    fun applySoftBlur(view: View?, radiusPx: Float = 24f) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return
        }
        if (radiusPx < 1f || MotionHelper.isReducedMotionEnabled(view.context)) {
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

    fun applyWindowBlur(
        window: Window?,
        backgroundBlurRadiusPx: Int = 64,
        blurBehindRadiusPx: Int = 36
    ) {
        if (window == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return
        }
        if (MotionHelper.isReducedMotionEnabled(window.context)) {
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.apply {
            this.blurBehindRadius = blurBehindRadiusPx
        }
        window.setBackgroundBlurRadius(backgroundBlurRadiusPx)
    }

    fun applyBottomSheetBlur(dialog: BottomSheetDialog) {
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)
        applyWindowBlur(dialog.window)
    }

    fun createFrostedGlassDrawable(
        context: Context,
        cornerRadiusDp: Float = 28f,
        fillAlpha: Int = 185,
        strokeAlpha: Int = 52
    ): GradientDrawable {
        val baseSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            Color.parseColor("#1F2430")
        )
        val accentTint = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorPrimaryContainer,
            baseSurface
        )
        val blended = ColorUtils.blendARGB(baseSurface, accentTint, 0.22f)
        val fill = ColorUtils.setAlphaComponent(blended, fillAlpha.coerceIn(0, 255))
        val onSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnSurface,
            Color.WHITE
        )
        val stroke = ColorUtils.setAlphaComponent(onSurface, strokeAlpha.coerceIn(0, 255))
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dpToDimension(cornerRadiusDp)
            setColor(fill)
            setStroke(context.dpToDimensionPixelSize(1).coerceAtLeast(1), stroke)
        }
    }

    fun createFrostedDrawerDrawable(context: Context): GradientDrawable {
        val radius = context.dpToDimension(28f)
        return createFrostedGlassDrawable(
            context = context,
            cornerRadiusDp = 0f,
            fillAlpha = 198,
            strokeAlpha = 46
        ).apply {
            cornerRadii = floatArrayOf(
                0f, 0f,
                radius, radius,
                radius, radius,
                0f, 0f
            )
        }
    }
}
