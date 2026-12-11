/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filejob

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimension
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr

/**
 * Android 17 Frosted Glass segmented-pill progress indicator: active accent fill, gap + thin
 * vertical bar handle, and recessed dark/light inactive track.
 */
private class SegmentedPillProgressView(context: Context) : View(context) {
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val cornerRadius = context.dpToDimension(10f)
    private val gapPx = context.dpToDimension(6f)
    private val handleWidth = context.dpToDimension(3f)

    var progressFraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    init {
        activePaint.color = MaterialColors.getColor(
            context,
            androidx.appcompat.R.attr.colorPrimary,
            0xFFB4C5E4.toInt()
        )
        inactivePaint.color = FrostedGlassHelper.recessedTrackColor(context)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val handleX = (w * progressFraction).coerceIn(handleWidth / 2f, w - handleWidth / 2f)
        val activeRight = (handleX - gapPx / 2f - handleWidth / 2f).coerceAtLeast(0f)
        val inactiveLeft = (handleX + gapPx / 2f + handleWidth / 2f).coerceAtMost(w)

        if (activeRight > 2f) {
            rect.set(0f, 0f, activeRight, h)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, activePaint)
        }

        // Thin vertical handle bar
        val handleInsetY = h * 0.12f
        rect.set(
            handleX - handleWidth / 2f,
            handleInsetY,
            handleX + handleWidth / 2f,
            h - handleInsetY
        )
        canvas.drawRoundRect(rect, handleWidth, handleWidth, activePaint)

        if (w - inactiveLeft > 2f) {
            rect.set(inactiveLeft, 0f, w, h)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, inactivePaint)
        }
    }
}

/**
 * Android 17 Frosted Glass in-app progress modal for active copy/move/transfer jobs with Hide & Cancel.
 */
class TransferProgressModalController(
    private val context: Context,
    private val backdropViewProvider: () -> View?
) {
    private var dialog: Dialog? = null
    private var titleText: TextView? = null
    private var progressView: SegmentedPillProgressView? = null
    private var filesText: TextView? = null
    private var speedEtaText: TextView? = null
    private var bytesText: TextView? = null
    private var currentJobId: Int = -1

    fun render(states: List<TransferProgressState>) {
        val visibleJob = states.firstOrNull { !it.isHidden }
        if (visibleJob == null) {
            dismiss()
            return
        }
        currentJobId = visibleJob.jobId
        val activeDialog = dialog ?: createDialog().also { dialog = it }
        if (!activeDialog.isShowing) {
            FrostedGlassHelper.applySoftBlur(backdropViewProvider(), 28f)
            activeDialog.show()
        }
        titleText?.text = visibleJob.title
        val fraction = when {
            visibleJob.indeterminate -> 0.25f
            visibleJob.totalBytes > 0L ->
                (visibleJob.transferredBytes.toFloat() / visibleJob.totalBytes.toFloat()).coerceIn(0f, 1f)
            visibleJob.totalFiles > 0 ->
                (visibleJob.completedFiles.toFloat() / visibleJob.totalFiles.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        progressView?.progressFraction = fraction

        val currentFileNum = (visibleJob.completedFiles + 1)
            .coerceAtMost(visibleJob.totalFiles.coerceAtLeast(1))
        filesText?.text = context.getString(
            R.string.transfer_modal_files_format,
            currentFileNum,
            visibleJob.totalFiles.coerceAtLeast(1)
        )
        val speedStr = if (visibleJob.bytesPerSecond > 0L) {
            Formatter.formatShortFileSize(context, visibleJob.bytesPerSecond)
        } else {
            null
        }
        val etaStr = if (visibleJob.etaSeconds >= 0L) {
            context.getString(
                R.string.transfer_modal_eta_remaining,
                TransferSpeedEstimator.formatEtaShort(visibleJob.etaSeconds)
            )
        } else {
            context.getString(R.string.transfer_modal_eta_calculating)
        }
        speedEtaText?.text = if (speedStr != null) {
            context.getString(R.string.transfer_modal_speed_eta_format, speedStr, etaStr)
        } else {
            etaStr
        }
        if (visibleJob.totalBytes > 0L) {
            val doneStr = Formatter.formatShortFileSize(context, visibleJob.transferredBytes)
            val totalStr = Formatter.formatShortFileSize(context, visibleJob.totalBytes)
            bytesText?.text = "$doneStr / $totalStr"
            bytesText?.visibility = View.VISIBLE
        } else {
            bytesText?.visibility = View.GONE
        }
    }

    fun dismiss() {
        FrostedGlassHelper.clearBlur(backdropViewProvider())
        dialog?.dismiss()
        dialog = null
    }

    private fun createDialog(): Dialog {
        val pad = context.dpToDimensionPixelSize(22)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(context)
        }
        val title = TextView(context).apply {
            textSize = 17f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
        }.also { titleText = it }
        container.addView(title)

        val progress = SegmentedPillProgressView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.dpToDimensionPixelSize(24)
            ).apply {
                topMargin = context.dpToDimensionPixelSize(16)
                bottomMargin = context.dpToDimensionPixelSize(14)
            }
        }.also { progressView = it }
        container.addView(progress)

        val files = TextView(context).apply {
            textSize = 14f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
        }.also { filesText = it }
        container.addView(files)

        val speedEta = TextView(context).apply {
            textSize = 13f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpToDimensionPixelSize(4)
            }
        }.also { speedEtaText = it }
        container.addView(speedEta)

        val bytes = TextView(context).apply {
            textSize = 13f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpToDimensionPixelSize(2)
            }
        }.also { bytesText = it }
        container.addView(bytes)

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpToDimensionPixelSize(20)
            }
        }
        val btnHeight = context.dpToDimensionPixelSize(48)
        val btnCorner = context.resources.getDimensionPixelSize(R.dimen.corner_medium)

        val cancelBtn = MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = context.getString(R.string.transfer_modal_cancel)
            minHeight = btnHeight
            cornerRadius = btnCorner
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginEnd = context.dpToDimensionPixelSize(8)
            }
            setOnClickListener {
                val id = currentJobId
                if (id != -1) {
                    FileJobService.cancelJob(id)
                }
                dismiss()
            }
        }

        val hideBtn = MaterialButton(context).apply {
            text = context.getString(R.string.transfer_modal_hide)
            minHeight = btnHeight
            cornerRadius = btnCorner
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = context.dpToDimensionPixelSize(8)
            }
            setOnClickListener {
                val id = currentJobId
                if (id != -1) {
                    FileJobProgressBus.hide(id)
                }
                dismiss()
            }
        }

        buttonRow.addView(cancelBtn)
        buttonRow.addView(hideBtn)
        container.addView(buttonRow)

        return Dialog(context).apply {
            setContentView(container)
            setCancelable(false)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            FrostedGlassHelper.applyWindowBlur(window, backgroundBlurRadiusPx = 80, blurBehindRadiusPx = 40)
            window?.setLayout(
                (context.resources.displayMetrics.widthPixels * 0.90f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnDismissListener {
                FrostedGlassHelper.clearBlur(backdropViewProvider())
            }
        }
    }
}
