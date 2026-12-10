/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.compat.setTintCompat
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.util.asColor
import me.zhanghai.android.files.util.dpToDimension
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.performSelectionHaptic
import me.zhanghai.android.files.util.withModulatedAlpha
import kotlin.math.abs

/**
 * End-to-start (swipe-left in LTR) only helper so right-swipe never conflicts with opening the
 * side navigation drawer. Reveals both Share and Delete frosted pills simultaneously.
 */
class FileItemSwipeHelper(
    private val isSwipeEnabled: () -> Boolean,
    private val getFileAt: (Int) -> FileItem?,
    private val onSwipeLeftActions: (FileItem) -> Unit
) : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START) {
    private val sharePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val deletePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shareRect = RectF()
    private val deleteRect = RectF()
    private var deleteIcon: Drawable? = null
    private var shareIcon: Drawable? = null

    override fun getSwipeDirs(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder
    ): Int {
        if (!isSwipeEnabled()) {
            return 0
        }
        val position = viewHolder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION || getFileAt(position) == null) {
            return 0
        }
        return super.getSwipeDirs(recyclerView, viewHolder)
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder
    ): Boolean = false

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val position = viewHolder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION) {
            return
        }
        viewHolder.bindingAdapter?.notifyItemChanged(position)
        val file = getFileAt(position) ?: return
        viewHolder.itemView.performSelectionHaptic()
        if (direction == ItemTouchHelper.START) {
            onSwipeLeftActions(file)
        }
    }

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean
    ) {
        if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX != 0f) {
            drawDualActionPills(c, recyclerView.context, viewHolder, dX)
        }
        super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
    }

    private fun drawDualActionPills(
        canvas: Canvas,
        context: Context,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float
    ) {
        val itemView = viewHolder.itemView
        val isRtl = ViewCompat.getLayoutDirection(itemView) == ViewCompat.LAYOUT_DIRECTION_RTL
        val revealWidth = abs(dX)
        val gap = context.dpToDimension(6f)
        val verticalInset = context.dpToDimension(4f)
        val cornerRadius = context.dpToDimension(18f)
        val top = itemView.top + verticalInset
        val bottom = itemView.bottom - verticalInset
        if (bottom <= top || revealWidth <= gap * 3f) {
            return
        }

        val shareColor = MaterialColors.getColor(
            itemView,
            androidx.appcompat.R.attr.colorPrimary,
            DEFAULT_SHARE_COLOR
        )
        val deleteColor = MaterialColors.getColor(
            itemView,
            androidx.appcompat.R.attr.colorError,
            DEFAULT_DELETE_COLOR
        )
        sharePaint.color = shareColor.asColor().withModulatedAlpha(BACKGROUND_ALPHA).value
        deletePaint.color = deleteColor.asColor().withModulatedAlpha(BACKGROUND_ALPHA).value

        val usableWidth = (revealWidth - gap * 3f).coerceAtLeast(0f)
        val pillWidth = (usableWidth / 2f).coerceAtMost(context.dpToDimension(76f))
        if (pillWidth <= 0f) {
            return
        }

        if (!isRtl) {
            val deleteRight = itemView.right - gap
            val deleteLeft = deleteRight - pillWidth
            val shareRight = deleteLeft - gap
            val shareLeft = shareRight - pillWidth
            deleteRect.set(deleteLeft, top, deleteRight, bottom)
            shareRect.set(shareLeft, top, shareRight, bottom)
        } else {
            val deleteLeft = itemView.left + gap
            val deleteRight = deleteLeft + pillWidth
            val shareLeft = deleteRight + gap
            val shareRight = shareLeft + pillWidth
            deleteRect.set(deleteLeft, top, deleteRight, bottom)
            shareRect.set(shareLeft, top, shareRight, bottom)
        }

        val alpha = ((revealWidth / context.dpToDimension(120f)).coerceIn(0f, 1f) * 255).toInt()
        canvas.drawRoundRect(shareRect, cornerRadius, cornerRadius, sharePaint)
        canvas.drawRoundRect(deleteRect, cornerRadius, cornerRadius, deletePaint)

        drawCenteredIcon(canvas, context, getShareIcon(context), shareRect, alpha)
        drawCenteredIcon(canvas, context, getDeleteIcon(context), deleteRect, alpha)
    }

    private fun drawCenteredIcon(
        canvas: Canvas,
        context: Context,
        icon: Drawable,
        rect: RectF,
        alpha: Int
    ) {
        val defaultSize = context.dpToDimensionPixelSize(22)
        val width = icon.intrinsicWidth.takeIf { it > 0 } ?: defaultSize
        val height = icon.intrinsicHeight.takeIf { it > 0 } ?: defaultSize
        val left = (rect.centerX() - width / 2f).toInt()
        val top = (rect.centerY() - height / 2f).toInt()
        icon.alpha = alpha
        icon.setBounds(left, top, left + width, top + height)
        val saveCount = canvas.save()
        canvas.clipRect(rect)
        icon.draw(canvas)
        canvas.restoreToCount(saveCount)
    }

    private fun getDeleteIcon(context: Context): Drawable =
        deleteIcon ?: context.getDrawableCompat(R.drawable.delete_icon_control_normal_24dp)
            .mutate()
            .apply { setTintCompat(Color.WHITE) }
            .also { deleteIcon = it }

    private fun getShareIcon(context: Context): Drawable =
        shareIcon ?: context.getDrawableCompat(R.drawable.arrow_end_icon_white_24dp)
            .mutate()
            .apply { setTintCompat(Color.WHITE) }
            .also { shareIcon = it }

    companion object {
        private const val BACKGROUND_ALPHA = 0.88f
        private val DEFAULT_DELETE_COLOR = 0xFFB3261E.toInt()
        private val DEFAULT_SHARE_COLOR = 0xFF1976D2.toInt()
    }
}
