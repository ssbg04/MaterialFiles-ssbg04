/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import eightbitlab.com.blurview.BlurView
import eightbitlab.com.blurview.RenderEffectBlur
import eightbitlab.com.blurview.RenderScriptBlur
import me.zhanghai.android.files.R

/**
 * Android 17 Frosted Glass / Material 3 Expressive surface utilities:
 * - High-contrast light/dark tinting blended with the user's active accent color
 * - Crisp 1dp translucent inner glass border (0x33FFFFFF dark / 0x66FFFFFF light)
 * - Native API 31+ window blur (80px) + live BlurView (26dp) behind floating chrome
 */
object FrostedGlassHelper {
    private fun isDarkMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun glassBorderColor(context: Context): Int =
        if (isDarkMode(context)) 0x33FFFFFF else 0x66FFFFFF

    fun recessedTrackColor(context: Context): Int =
        if (isDarkMode(context)) 0xFF141820.toInt() else 0xFFF1F5F9.toInt()

    fun applySoftBlur(view: View?, radiusPx: Float = 28f) {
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

    fun setupOneUiBlur(
        blurView: BlurView,
        blurRoot: ViewGroup,
        cornerRadiusPx: Float,
        blurRadius: Float = 26f,
        overlayAlpha: Int = -1
    ) {
        val context = blurView.context
        val resolvedAlpha = if (overlayAlpha >= 0) {
            overlayAlpha
        } else if (isDarkMode(context)) {
            0xCC
        } else {
            0xB8
        }
        val tintColor = getOneUiBlurTintColor(context, resolvedAlpha)
        blurView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
            }
        }
        blurView.clipToOutline = true
        blurView.foreground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(Color.TRANSPARENT)
            setStroke(context.dpToDimensionPixelSize(1).coerceAtLeast(1), glassBorderColor(context))
        }
        if (MotionHelper.isReducedMotionEnabled(context)) {
            blurView.setBlurEnabled(false)
            blurView.setBackgroundColor(ColorUtils.setAlphaComponent(tintColor, 240))
            return
        }
        val algorithm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            RenderEffectBlur()
        } else {
            @Suppress("DEPRECATION")
            RenderScriptBlur(context)
        }
        blurView.setupWith(blurRoot, algorithm)
            .setBlurRadius(blurRadius)
            .setBlurAutoUpdate(true)
            .setOverlayColor(tintColor)
    }

    fun getOneUiBlurTintColor(context: Context, alpha: Int = -1): Int {
        val dark = isDarkMode(context)
        val defaultAlpha = if (dark) 0xCC else 0xB8
        val resolvedAlpha = (if (alpha >= 0) alpha else defaultAlpha).coerceIn(0, 255)
        val fallbackBase = if (dark) 0xFF1E2430.toInt() else 0xFFCBD5E1.toInt()
        val baseSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            fallbackBase
        )
        val accentTint = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorPrimaryContainer,
            baseSurface
        )
        val blended = ColorUtils.blendARGB(baseSurface, accentTint, 0.24f)
        return ColorUtils.setAlphaComponent(blended, resolvedAlpha)
    }

    fun applyWindowBlur(
        window: Window?,
        backgroundBlurRadiusPx: Int = 80,
        blurBehindRadiusPx: Int = 40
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
        cornerRadiusDp: Float = -1f,
        fillAlpha: Int = -1,
        strokeAlpha: Int = -1
    ): GradientDrawable {
        val fill = getOneUiBlurTintColor(context, fillAlpha)
        val borderColor = if (strokeAlpha >= 0) {
            ColorUtils.setAlphaComponent(Color.WHITE, strokeAlpha.coerceIn(0, 255))
        } else {
            glassBorderColor(context)
        }
        val radiusPx = if (cornerRadiusDp >= 0f) {
            context.dpToDimension(cornerRadiusDp)
        } else {
            context.resources.getDimension(R.dimen.corner_large)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            setStroke(context.dpToDimensionPixelSize(1).coerceAtLeast(1), borderColor)
        }
    }

    fun createFrostedDrawerDrawable(context: Context): GradientDrawable {
        val radius = context.resources.getDimension(R.dimen.corner_large)
        return createFrostedGlassDrawable(
            context = context,
            cornerRadiusDp = 0f,
            fillAlpha = if (isDarkMode(context)) 0xD4 else 0xC4
        ).apply {
            cornerRadii = floatArrayOf(
                0f, 0f,
                radius, radius,
                radius, radius,
                0f, 0f
            )
        }
    }

    /**
     * Responsive M3 Expressive segmented list row container (not overly rounded):
     * 14dp outer (16dp on sw600dp) and 6dp inner (8dp on sw600dp).
     */
    fun createExpressiveListRowDrawable(
        context: Context,
        isFirst: Boolean,
        isLast: Boolean,
        isSelected: Boolean
    ): GradientDrawable {
        val outer = context.resources.getDimension(R.dimen.corner_row_outer)
        val inner = context.resources.getDimension(R.dimen.corner_row_inner)
        val topRadius = if (isSelected || isFirst) outer else inner
        val bottomRadius = if (isSelected || isLast) outer else inner
        val fillColor = if (isSelected) {
            MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorSecondaryContainer,
                Color.parseColor("#2A3548")
            )
        } else {
            MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorSurfaceContainerLow,
                Color.parseColor("#181C24")
            )
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadii = floatArrayOf(
                topRadius, topRadius,
                topRadius, topRadius,
                bottomRadius, bottomRadius,
                bottomRadius, bottomRadius
            )
        }
    }
}
