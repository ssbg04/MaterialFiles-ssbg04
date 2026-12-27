/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Observer
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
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
        val pad = context.dpToDimensionPixelSize(20)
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
                fillAlpha = 220,
                strokeAlpha = 28
            )
        }

        val titleView = TextView(context).apply {
            text = "${context.getString(R.string.cloud_access_title)} • $displayName"
            textSize = 17f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
        }
        root.addView(titleView)

        val statusView = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
            setPadding(0, context.dpToDimensionPixelSize(4), 0, context.dpToDimensionPixelSize(2))
        }
        root.addView(statusView)

        val urlPreview = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, context.dpToDimensionPixelSize(2), 0, context.dpToDimensionPixelSize(12))
        }
        root.addView(urlPreview)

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

        val pinText = TextView(context).apply {
            textSize = 14f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
            setPadding(0, context.dpToDimensionPixelSize(4), 0, context.dpToDimensionPixelSize(8))
        }

        var copyLanBtn: MaterialButton? = null

        fun updatePreview() {
            val lan = LocalShareService.getLanShareUrl(currentLink.token)
            val pub = if (currentLink.publicRelayEnabled) {
                LocalShareService.getPublicShareUrl(currentLink.token)
            } else {
                null
            }
            val lanRunning = LocalShareService.lanRunningLiveData.value == true
            val lanStateText = if (lanRunning) "LAN: Active" else "LAN: Starting…"
            val relayStateText = if (!currentLink.publicRelayEnabled) {
                "Worker: Off"
            } else {
                when (LocalShareService.relayStatesLiveData.value?.get(currentLink.token)) {
                    RelayConnectionState.CONNECTED -> "Worker: Connected"
                    RelayConnectionState.CONNECTING -> "Worker: Connecting…"
                    RelayConnectionState.ERROR -> "Worker: Retrying…"
                    else -> "Worker: Starting…"
                }
            }
            statusView.text = "$lanStateText • $relayStateText"
            urlPreview.text = if (pub != null) "Public: $pub\nLAN: $lan" else "LAN: $lan"
            copyLanBtn?.visibility = if (pub != null) View.VISIBLE else View.GONE
            pinText.text = context.getString(R.string.local_share_pin_format, currentLink.pin)
            pinText.visibility = if (currentLink.access == LocalShareAccess.RESTRICTED) {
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

        // General access (Anyone vs Restricted PIN)
        content.addView(sectionHeader(context, R.string.cloud_access_general_label))
        val accessGroup = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val rbAnyone = RadioButton(context).apply {
            id = View.generateViewId()
            text = context.getString(R.string.local_share_access_anyone)
        }
        val rbRestricted = RadioButton(context).apply {
            id = View.generateViewId()
            text = context.getString(R.string.local_share_access_restricted)
        }
        accessGroup.addView(rbAnyone)
        accessGroup.addView(rbRestricted)
        accessGroup.check(
            if (currentLink.access == LocalShareAccess.RESTRICTED) rbRestricted.id else rbAnyone.id
        )
        accessGroup.setOnCheckedChangeListener { _, checkedId ->
            val access = if (checkedId == rbRestricted.id) {
                LocalShareAccess.RESTRICTED
            } else {
                LocalShareAccess.ANYONE_WITH_LINK
            }
            persistAndSync(currentLink.copy(access = access))
        }
        content.addView(accessGroup)
        content.addView(pinText)

        // Role (Viewer / Commenter / Editor)
        content.addView(divider(context))
        content.addView(sectionHeader(context, R.string.local_share_role_label))
        val roleGroup = RadioGroup(context).apply { orientation = RadioGroup.HORIZONTAL }
        val rbViewer = RadioButton(context).apply {
            id = View.generateViewId()
            text = context.getString(R.string.local_share_role_viewer)
        }
        val rbCommenter = RadioButton(context).apply {
            id = View.generateViewId()
            text = context.getString(R.string.local_share_role_commenter)
        }
        val rbEditor = RadioButton(context).apply {
            id = View.generateViewId()
            text = context.getString(R.string.local_share_role_editor)
        }
        roleGroup.addView(rbViewer)
        roleGroup.addView(rbCommenter)
        roleGroup.addView(rbEditor)
        roleGroup.check(
            when (currentLink.role) {
                LocalShareRole.VIEWER -> rbViewer.id
                LocalShareRole.COMMENTER -> rbCommenter.id
                LocalShareRole.EDITOR -> rbEditor.id
            }
        )
        roleGroup.setOnCheckedChangeListener { _, checkedId ->
            val role = when (checkedId) {
                rbCommenter.id -> LocalShareRole.COMMENTER
                rbEditor.id -> LocalShareRole.EDITOR
                else -> LocalShareRole.VIEWER
            }
            persistAndSync(currentLink.copy(role = role))
        }
        content.addView(roleGroup)

        // Expiration presets
        content.addView(divider(context))
        content.addView(sectionHeader(context, R.string.local_share_expiry_label))
        val expiryGroup = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val expiryOptions = listOf(
            R.string.local_share_expiry_15m to 15L * 60_000L,
            R.string.local_share_expiry_1h to 60L * 60_000L,
            R.string.local_share_expiry_24h to 24L * 60L * 60_000L,
            R.string.local_share_expiry_7d to 7L * 24L * 60L * 60_000L,
            R.string.local_share_expiry_never to 0L
        )
        val expiryIdMap = mutableMapOf<Int, Long>()
        for ((resId, durationMs) in expiryOptions) {
            val rb = RadioButton(context).apply {
                id = View.generateViewId()
                text = context.getString(resId)
            }
            expiryIdMap[rb.id] = durationMs
            expiryGroup.addView(rb)
            if (durationMs == 0L && currentLink.expiresAtMillis == 0L) {
                expiryGroup.check(rb.id)
            }
        }
        if (expiryGroup.checkedRadioButtonId == -1) {
            expiryGroup.check(expiryGroup.getChildAt(2).id)
        }
        expiryGroup.setOnCheckedChangeListener { _, checkedId ->
            val dur = expiryIdMap[checkedId] ?: return@setOnCheckedChangeListener
            val exp = if (dur == 0L) 0L else System.currentTimeMillis() + dur
            persistAndSync(currentLink.copy(expiresAtMillis = exp))
        }
        content.addView(expiryGroup)

        // Download limit (Unlimited / Burn after 1 / 5 / 25)
        content.addView(divider(context))
        content.addView(sectionHeader(context, R.string.local_share_max_downloads_label))
        val dlLimitGroup = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val dlOptions = listOf(
            R.string.local_share_max_downloads_unlimited to 0,
            R.string.local_share_max_downloads_1 to 1,
            R.string.local_share_max_downloads_5 to 5,
            R.string.local_share_max_downloads_25 to 25
        )
        val dlIdMap = mutableMapOf<Int, Int>()
        for ((resId, maxDl) in dlOptions) {
            val rb = RadioButton(context).apply {
                id = View.generateViewId()
                text = context.getString(resId)
            }
            dlIdMap[rb.id] = maxDl
            dlLimitGroup.addView(rb)
            if (currentLink.maxDownloads == maxDl) {
                dlLimitGroup.check(rb.id)
            }
        }
        if (dlLimitGroup.checkedRadioButtonId == -1) {
            dlLimitGroup.check(dlLimitGroup.getChildAt(0).id)
        }
        dlLimitGroup.setOnCheckedChangeListener { _, checkedId ->
            val limit = dlIdMap[checkedId] ?: return@setOnCheckedChangeListener
            persistAndSync(currentLink.copy(maxDownloads = limit))
        }
        content.addView(dlLimitGroup)

        // Outside network (Cloudflare Worker relay)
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
            visibility = if (currentLink.publicRelayEnabled) View.VISIBLE else View.GONE
        }
        val relayEdit = TextInputEditText(relayLayout.context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setSingleLine(true)
            setText(LocalShareService.getRelayBaseUrl())
        }
        relayLayout.addView(relayEdit)
        relaySwitch.setOnCheckedChangeListener { _, checked ->
            relayLayout.visibility = if (checked) View.VISIBLE else View.GONE
            val url = relayEdit.text?.toString()?.trim().orEmpty()
            if (url.isNotEmpty()) {
                Settings.LOCAL_SHARE_RELAY_URL.putValue(url)
            }
            persistAndSync(currentLink.copy(publicRelayEnabled = checked))
        }
        content.addView(relaySwitch)
        content.addView(relayLayout)

        // Action buttons
        content.addView(divider(context))
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val copyBtn = MaterialButton(context).apply {
            text = context.getString(R.string.cloud_action_copy_link)
            minHeight = context.dpToDimensionPixelSize(48)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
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
                updatePreview()
            }
        }
        val revokeBtn = MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = context.getString(R.string.local_share_revoke)
            minHeight = context.dpToDimensionPixelSize(48)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = context.dpToDimensionPixelSize(6) }
            setOnClickListener {
                LocalShareManager.revoke(currentLink.token)
                LocalShareService.sync(context)
                context.showToast(R.string.local_share_revoked_toast)
                dialog.dismiss()
            }
        }
        btnRow.addView(copyBtn)
        btnRow.addView(revokeBtn)
        content.addView(btnRow)

        copyLanBtn = MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = context.getString(R.string.local_share_copy_lan)
            minHeight = context.dpToDimensionPixelSize(44)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpToDimensionPixelSize(8) }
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
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dpToDimensionPixelSize(8) }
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
        content.addView(qrBtn)
        content.addView(copyLanBtn)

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

    private fun sectionHeader(context: Context, textRes: Int): TextView =
        TextView(context).apply {
            text = context.getString(textRes)
            textSize = 13f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, context.dpToDimensionPixelSize(4), 0, context.dpToDimensionPixelSize(4))
        }

    private fun divider(context: Context): View =
        MaterialDivider(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpToDimensionPixelSize(10)
                bottomMargin = context.dpToDimensionPixelSize(10)
            }
        }
}
