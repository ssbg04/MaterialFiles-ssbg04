/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import android.content.Context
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
 * One UI-style smooth Blur & responsive M3 Expressive surface helpers.
 */
object FrostedGlassHelper {
    fun applySoftBlur(view: View?, radiusPx: Float = 26f) {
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
        blurRadius: Float = 22f,
        overlayAlpha: Int = 165
    ) {
        val context = blurView.context
        val tintColor = getOneUiBlurTintColor(context, overlayAlpha)
        blurView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
            }
        }
        blurView.clipToOutline = true
        if (MotionHelper.isReducedMotionEnabled(context)) {
            blurView.setBlurEnabled(false)
            blurView.setBackgroundColor(ColorUtils.setAlphaComponent(tintColor, 235))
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

    fun getOneUiBlurTintColor(context: Context, alpha: Int = 165): Int {
        val baseSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            Color.parseColor("#1D212B")
        )
        val accentTint = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorPrimaryContainer,
            baseSurface
        )
        val blended = ColorUtils.blendARGB(baseSurface, accentTint, 0.16f)
        return ColorUtils.setAlphaComponent(blended, alpha.coerceIn(0, 255))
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
        cornerRadiusDp: Float = -1f,
        fillAlpha: Int = 205,
        strokeAlpha: Int = 20
    ): GradientDrawable {
        val fill = getOneUiBlurTintColor(context, fillAlpha)
        val onSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorOnSurface,
            Color.WHITE
        )
        val stroke = ColorUtils.setAlphaComponent(onSurface, strokeAlpha.coerceIn(0, 255))
        val radiusPx = if (cornerRadiusDp >= 0f) {
            context.dpToDimension(cornerRadiusDp)
        } else {
            context.resources.getDimension(R.dimen.corner_large)
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fill)
            if (strokeAlpha > 0) {
                setStroke(context.dpToDimensionPixelSize(1).coerceAtLeast(1), stroke)
            }
        }
    }

    fun createFrostedDrawerDrawable(context: Context): GradientDrawable {
        val radius = context.resources.getDimension(R.dimen.corner_large)
        return createFrostedGlassDrawable(
            context = context,
            cornerRadiusDp = 0f,
            fillAlpha = 212,
            strokeAlpha = 18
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
