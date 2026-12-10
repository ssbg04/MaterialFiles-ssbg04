/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * Material 3 Motion tokens and Android Reduced Motion helpers aligned with cross-plat-design.
 */
object MotionHelper {
    const val MOTION_INSTANT_MS = 0L
    const val MOTION_MICRO_MS = 120L
    const val MOTION_SHORT_MS = 200L
    const val MOTION_MEDIUM_MS = 300L
    const val LOADER_DELAY_MS = 150L
    const val REDUCED_MOTION_FADE_MS = 120L

    val EMPHASIZED_DECELERATE: Interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f)
    val EMPHASIZED_ACCELERATE: Interpolator = PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f)
    val STANDARD: Interpolator = PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f)

    fun isReducedMotionEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
            return true
        }
        val scale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        } catch (_: Exception) {
            1f
        }
        return scale == 0f
    }

    fun resolveDuration(context: Context, normalDurationMs: Long, allowSubtleFade: Boolean = false): Long =
        if (isReducedMotionEnabled(context)) {
            if (allowSubtleFade) minOf(normalDurationMs, REDUCED_MOTION_FADE_MS) else MOTION_INSTANT_MS
        } else {
            normalDurationMs
        }

    /** M3 Expressive Spatial Spring bounce (slight overshoot) for tactile control feedback. */
    fun animateExpressiveSpringPop(view: View, startScale: Float = 0.92f) {
        if (isReducedMotionEnabled(view.context)) {
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.scaleX = startScale
        view.scaleY = startScale
        val spring = SpringForce(1f).apply {
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY
            stiffness = SpringForce.STIFFNESS_MEDIUM
        }
        SpringAnimation(view, DynamicAnimation.SCALE_X).setSpring(spring).start()
        SpringAnimation(view, DynamicAnimation.SCALE_Y).setSpring(spring).start()
    }
}
