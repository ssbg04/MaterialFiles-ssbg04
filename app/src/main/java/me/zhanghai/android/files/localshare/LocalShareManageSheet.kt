/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.localshare

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Observer
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import java.io.File

object LocalShareManageSheet {
    fun show(context: Context, file: FileItem) {
        try {
            showForFile(context, file.path.toFile(), file.name)
        } catch (e: Exception) {
            e.printStackTrace()
            context.showToast(
                context.getString(R.string.cloud_access_failed, e.message ?: e.javaClass.simpleName)
            )
        }
    }

    fun showForFile(context: Context, javaFile: File, displayName: String) {
        try {
            showForFileInternal(context, javaFile, displayName)
        } catch (e: Exception) {
            e.printStackTrace()
            context.showToast(
                context.getString(R.string.cloud_access_failed, e.message ?: e.javaClass.simpleName)
            )
        }
    }

    private fun showForFileInternal(context: Context, javaFile: File, displayName: String) {
        var currentLink = LocalShareManager.getOrCreateDefaultLink(javaFile)
        LocalShareService.sync(context)

        val dialog = BottomSheetDialog(context)
        val pad = context.dpToDimensionPixelSize(18)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                context,
                cornerRadiusDp = -1f,
                fillAlpha = 228,
                strokeAlpha = 36
            )
        }

        // Top drag handle pill
        val handle = View(context).apply {
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                context,
                cornerRadiusDp = 4f,
                fillAlpha = 90,
                strokeAlpha = 0
            )
            layoutParams = LinearLayout.LayoutParams(
                context.dpToDimensionPixelSize(36),
                context.dpToDimensionPixelSize(4)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = context.dpToDimensionPixelSize(12)
            }
        }
        root.addView(handle)

        // Hero header card: file title + live status + immediate Copy / LAN / QR pills
        val titleView = TextView(context).apply {
            text = displayName
            textSize = 17f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
            maxLines = 1
        }
        root.addView(titleView)

        val statusView = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
            setPadding(0, context.dpToDimensionPixelSize(2), 0, context.dpToDimensionPixelSize(4))
        }
        root.addView(statusView)

        val urlPreview = TextView(context).apply {
            textSize = 11.5f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, 0, 0, context.dpToDimensionPixelSize(10))
        }
        root.addView(urlPreview)

        // Immediate top action bar (zero scrolling to copy or show QR)
        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dpToDimensionPixelSize(10) }
        }

        lateinit var relayEdit: TextInputEditText
        lateinit var copyLanBtn: MaterialButton

        val copyPrimaryBtn = MaterialButton(context).apply {
            text = context.getString(R.string.cloud_action_copy_link)
            minHeight = context.dpToDimensionPixelSize(44)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f
            ).apply { marginEnd = context.dpToDimensionPixelSize(6) }
            setOnClickListener {
                val urlInput = relayEdit.text?.toString()?.trim().orEmpty()
                if (urlInput.isNotEmpty()) {
                    Settings.LOCAL_SHARE_RELAY_URL.putValue(urlInput)
                }
                LocalShareService.sync(context)
                val linkToCopy = if (currentLink.publicRelayEnabled) {
                    LocalShareService.getPublicShareUrl(currentLink.token)
                        ?: LocalShareService.getLanShareUrl(currentLink.token)
                } else {
                    LocalShareService.getLanShareUrl(currentLink.token)
                }
                clipboardManager.copyText(linkToCopy, context)
                context.showToast(R.string.cloud_link_copied)
            }
        }
        copyLanBtn = MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "LAN"
            minHeight = context.dpToDimensionPixelSize(44)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f
            ).apply { marginEnd = context.dpToDimensionPixelSize(6) }
            setOnClickListener {
                LocalShareService.sync(context)
                clipboardManager.copyText(LocalShareService.getLanShareUrl(currentLink.token), context)
                context.showToast(R.string.cloud_link_copied)
            }
        }
        val qrBtn = MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = context.getString(R.string.local_share_qr_code)
            minHeight = context.dpToDimensionPixelSize(44)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f
            )
            setOnClickListener {
                val activeUrl = if (currentLink.publicRelayEnabled) {
                    LocalShareService.getPublicShareUrl(currentLink.token)
                        ?: LocalShareService.getLanShareUrl(currentLink.token)
                } else {
                    LocalShareService.getLanShareUrl(currentLink.token)
                }
                QrCodeGenerator.showQrDialog(context, displayName, activeUrl)
            }
        }
        quickRow.addView(copyPrimaryBtn)
        quickRow.addView(copyLanBtn)
        quickRow.addView(qrBtn)
        root.addView(quickRow)

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(content)
        }
        root.addView(scroll)

        // PIN bar (copyable 6-digit PIN + Regenerate PIN)
        val pinRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                context.dpToDimensionPixelSize(12),
                context.dpToDimensionPixelSize(6),
                context.dpToDimensionPixelSize(8),
                context.dpToDimensionPixelSize(6)
            )
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                context,
                cornerRadiusDp = 14f,
                fillAlpha = 140,
                strokeAlpha = 26
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpToDimensionPixelSize(6) }
        }
        val pinText = TextView(context).apply {
            textSize = 14f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                clipboardManager.copyText(currentLink.pin, context)
                context.showToast("PIN copied")
            }
        }
        val regenPinBtn = MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "New PIN"
            textSize = 11f
            minHeight = context.dpToDimensionPixelSize(34)
            minimumHeight = context.dpToDimensionPixelSize(34)
        }
        pinRow.addView(pinText)
        pinRow.addView(regenPinBtn)

        fun updatePreview() {
            val lan = LocalShareService.getLanShareUrl(currentLink.token)
            val pub = if (currentLink.publicRelayEnabled) {
                LocalShareService.getPublicShareUrl(currentLink.token)
            } else {
                null
            }
            val lanRunning = LocalShareService.lanRunningLiveData.value == true
            val lanStateText = if (lanRunning) "LAN Active" else "LAN Starting…"
            val relayStateText = if (!currentLink.publicRelayEnabled) {
                "Worker Off"
            } else {
                when (LocalShareService.relayStatesLiveData.value?.get(currentLink.token)) {
                    RelayConnectionState.CONNECTED -> "Worker Connected"
                    RelayConnectionState.CONNECTING -> "Worker Connecting…"
                    RelayConnectionState.ERROR -> "Worker Retrying…"
                    else -> "Worker Starting…"
                }
            }
            val stats = if (currentLink.maxDownloads > 0) {
                "${currentLink.viewCount}v • ${currentLink.downloadCount}/${currentLink.maxDownloads} dl"
            } else {
                "${currentLink.viewCount}v • ${currentLink.downloadCount} dl"
            }
            statusView.text = "$lanStateText • $relayStateText • $stats"
            urlPreview.text = pub ?: lan
            copyLanBtn.visibility = if (pub != null) View.VISIBLE else View.GONE
            pinText.text = context.getString(R.string.local_share_pin_format, currentLink.pin)
            pinRow.visibility = if (currentLink.access == LocalShareAccess.RESTRICTED) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }

        fun persistAndSync(updated: LocalShareLink) {
            currentLink = updated
            LocalShareManager.saveLink(updated)
            LocalShareService.sync(context)
            updatePreview()
        }

        regenPinBtn.setOnClickListener {
            persistAndSync(currentLink.copy(pin = LocalShareSecurity.generatePin()))
        }

        // 1. General Access (Horizontal Chips)
        content.addView(sectionHeader(context, R.string.cloud_access_general_label))
        content.addView(
            chipRow(
                context,
                listOf(
                    "Anyone" to LocalShareAccess.ANYONE_WITH_LINK,
                    "Restricted (PIN)" to LocalShareAccess.RESTRICTED
                ),
                selected = currentLink.access
            ) { access -> persistAndSync(currentLink.copy(access = access)) }
        )
        content.addView(pinRow)

        // 2. Role (Horizontal Chips)
        content.addView(sectionHeader(context, R.string.local_share_role_label))
        content.addView(
            chipRow(
                context,
                listOf(
                    context.getString(R.string.local_share_role_viewer) to LocalShareRole.VIEWER,
                    context.getString(R.string.local_share_role_commenter) to LocalShareRole.COMMENTER,
                    context.getString(R.string.local_share_role_editor) to LocalShareRole.EDITOR
                ),
                selected = currentLink.role
            ) { role -> persistAndSync(currentLink.copy(role = role)) }
        )

        // 3. Expiration (Horizontal Chips)
        content.addView(sectionHeader(context, R.string.local_share_expiry_label))
        val expiryOptions = listOf(
            context.getString(R.string.local_share_expiry_15m) to 15L * 60_000L,
            context.getString(R.string.local_share_expiry_1h) to 60L * 60_000L,
            context.getString(R.string.local_share_expiry_24h) to 24L * 60L * 60_000L,
            context.getString(R.string.local_share_expiry_7d) to 7L * 24L * 60L * 60_000L,
            context.getString(R.string.local_share_expiry_never) to 0L
        )
        val initialExpiry = if (currentLink.expiresAtMillis == 0L) 0L else 24L * 60L * 60_000L
        content.addView(
            chipRow(context, expiryOptions, selected = initialExpiry) { dur ->
                val exp = if (dur == 0L) 0L else System.currentTimeMillis() + dur
                persistAndSync(currentLink.copy(expiresAtMillis = exp))
            }
        )

        // 4. Download Limit (Horizontal Chips)
        content.addView(sectionHeader(context, R.string.local_share_max_downloads_label))
        val limitOptions = listOf(
            "Unlimited" to 0,
            "Burn 1x" to 1,
            "5x" to 5,
            "25x" to 25
        )
        content.addView(
            chipRow(context, limitOptions, selected = currentLink.maxDownloads) { maxDl ->
                persistAndSync(currentLink.copy(maxDownloads = maxDl))
            }
        )

        // 5. Outside Network (Cloudflare Worker) + collapsible URL input
        content.addView(divider(context))
        val relaySwitch = MaterialSwitch(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            text = context.getString(R.string.local_share_relay_toggle)
            isChecked = currentLink.publicRelayEnabled
        }
        val relayLayout = TextInputLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpToDimensionPixelSize(6) }
            hint = context.getString(R.string.local_share_relay_url_hint)
            visibility = View.GONE
        }
        relayEdit = TextInputEditText(relayLayout.context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setSingleLine(true)
            setText(LocalShareService.getRelayBaseUrl())
        }
        relayLayout.addView(relayEdit)

        val editUrlToggle = TextView(context).apply {
            text = "Edit Worker URL"
            textSize = 12f
            setTextColor(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
            setPadding(0, context.dpToDimensionPixelSize(4), 0, context.dpToDimensionPixelSize(4))
            visibility = if (currentLink.publicRelayEnabled) View.VISIBLE else View.GONE
            setOnClickListener {
                relayLayout.visibility = if (relayLayout.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }

        relaySwitch.setOnCheckedChangeListener { _, checked ->
            editUrlToggle.visibility = if (checked) View.VISIBLE else View.GONE
            if (!checked) relayLayout.visibility = View.GONE
            val url = relayEdit.text?.toString()?.trim().orEmpty()
            if (url.isNotEmpty()) {
                Settings.LOCAL_SHARE_RELAY_URL.putValue(url)
            }
            persistAndSync(currentLink.copy(publicRelayEnabled = checked))
        }
        content.addView(relaySwitch)
        content.addView(editUrlToggle)
        content.addView(relayLayout)

        // Revoke footer button
        content.addView(divider(context))
        val revokeBtn = MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = context.getString(R.string.local_share_revoke)
            minHeight = context.dpToDimensionPixelSize(44)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                LocalShareManager.revoke(currentLink.token)
                LocalShareService.sync(context)
                context.showToast(R.string.local_share_revoked_toast)
                dialog.dismiss()
            }
        }
        content.addView(revokeBtn)

        val lanObserver = Observer<Boolean> { updatePreview() }
        val relayObserver = Observer<Map<String, RelayConnectionState>> { updatePreview() }
        LocalShareService.lanRunningLiveData.observeForever(lanObserver)
        LocalShareService.relayStatesLiveData.observeForever(relayObserver)
        dialog.setOnDismissListener {
            LocalShareService.lanRunningLiveData.removeObserver(lanObserver)
            LocalShareService.relayStatesLiveData.removeObserver(relayObserver)
            val urlInput = relayEdit.text?.toString()?.trim().orEmpty()
            if (urlInput.isNotEmpty() && urlInput != LocalShareService.getRelayBaseUrl()) {
                Settings.LOCAL_SHARE_RELAY_URL.putValue(urlInput)
                LocalShareService.sync(context)
            }
        }

        updatePreview()
        dialog.setContentView(root)
        FrostedGlassHelper.applyBottomSheetBlur(dialog)
        dialog.show()
    }

    private fun <T> chipRow(
        context: Context,
        options: List<Pair<String, T>>,
        selected: T,
        onSelected: (T) -> Unit
    ): HorizontalScrollView {
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        for ((label, value) in options) {
            val chip = Chip(context).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = value == selected
                setOnClickListener { onSelected(value) }
            }
            group.addView(chip)
        }
        return HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(group)
        }
    }

    private fun sectionHeader(context: Context, textRes: Int): TextView =
        TextView(context).apply {
            text = context.getString(textRes)
            textSize = 12f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, context.dpToDimensionPixelSize(10), 0, context.dpToDimensionPixelSize(2))
        }

    private fun divider(context: Context): View =
        MaterialDivider(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpToDimensionPixelSize(10)
                bottomMargin = context.dpToDimensionPixelSize(8)
            }
        }
}
