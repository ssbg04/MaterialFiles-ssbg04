/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.text.format.Formatter
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.setPadding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.divider.MaterialDivider
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.cloud.client.CloudQuotaCache
import me.zhanghai.android.files.storage.CloudServer
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.getResourceIdByAttr

object CloudStoragePickerBottomSheet {
    fun show(
        context: Context,
        cloudServers: List<CloudServer>,
        onSelectServer: (CloudServer) -> Unit,
        onAddCloud: () -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = context.dpToDimensionPixelSize(20)
            val padV = context.dpToDimensionPixelSize(16)
            setPadding(padH, padV, padH, padV)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                context,
                cornerRadiusDp = 28f,
                fillAlpha = 195,
                strokeAlpha = 56
            )
        }

        val titleView = TextView(context).apply {
            text = context.getString(R.string.cloud_picker_title)
            textSize = 18f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
            setPadding(0, 0, 0, context.dpToDimensionPixelSize(12))
        }
        container.addView(titleView)

        if (cloudServers.isEmpty()) {
            val emptyView = TextView(context).apply {
                text = context.getString(R.string.cloud_picker_empty)
                textSize = 14f
                setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
                setPadding(0, context.dpToDimensionPixelSize(8), 0, context.dpToDimensionPixelSize(16))
            }
            container.addView(emptyView)
        } else {
            val selectableBg = context.getResourceIdByAttr(android.R.attr.selectableItemBackground)
            for (server in cloudServers) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = context.dpToDimensionPixelSize(56)
                    setPadding(context.dpToDimensionPixelSize(8))
                    setBackgroundResource(selectableBg)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        onSelectServer(server)
                    }
                }
                val icon = ImageView(context).apply {
                    setImageResource(server.iconRes)
                    val size = context.dpToDimensionPixelSize(24)
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        marginEnd = context.dpToDimensionPixelSize(16)
                    }
                }
                row.addView(icon)

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }
                val nameText = TextView(context).apply {
                    text = server.getName(context)
                    textSize = 16f
                    setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
                }
                textCol.addView(nameText)

                val quota = CloudQuotaCache.getCached(server.authority)
                val subtitle = when {
                    quota != null && quota.usedBytes >= 0L && quota.totalBytes > 0L -> {
                        val used = Formatter.formatShortFileSize(context, quota.usedBytes)
                        val total = Formatter.formatShortFileSize(context, quota.totalBytes)
                        context.getString(R.string.cloud_storage_quota_format, used, total)
                    }
                    quota != null && quota.usedBytes >= 0L -> {
                        val used = Formatter.formatShortFileSize(context, quota.usedBytes)
                        context.getString(R.string.cloud_storage_quota_used_only_format, used)
                    }
                    else -> server.authority.provider.name
                }
                val subtitleText = TextView(context).apply {
                    text = subtitle
                    textSize = 13f
                    setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
                }
                textCol.addView(subtitleText)
                row.addView(textCol)
                container.addView(row)
            }
        }

        container.addView(
            MaterialDivider(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = context.dpToDimensionPixelSize(8)
                    bottomMargin = context.dpToDimensionPixelSize(12)
                }
            }
        )

        val addButton = MaterialButton(context).apply {
            text = context.getString(R.string.cloud_picker_add_cloud)
            minimumHeight = context.dpToDimensionPixelSize(48)
            setOnClickListener {
                dialog.dismiss()
                onAddCloud()
            }
        }
        container.addView(addButton)

        dialog.setContentView(container)
        FrostedGlassHelper.applyBottomSheetBlur(dialog)
        dialog.show()
    }
}
