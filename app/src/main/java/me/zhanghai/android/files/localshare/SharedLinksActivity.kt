/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import java.io.File
import java.util.Locale

class SharedLinksActivity : AppActivity() {
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var adapter: SharedLinksAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.shared_links_title)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@SharedLinksActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 210,
                strokeAlpha = 24
            )
        }
        root.addView(toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val statusBanner = TextView(this).apply {
            textSize = 12.5f
            setTextColor(getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
            val padH = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            val padV = (10 * resources.displayMetrics.density).toInt()
            setPadding(padH, padV, padH, padV)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@SharedLinksActivity,
                cornerRadiusDp = 16f,
                fillAlpha = 180,
                strokeAlpha = 26
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val m = (12 * resources.displayMetrics.density).toInt()
                setMargins(m, m / 2, m, m / 2)
            }
        }
        root.addView(statusBanner)

        fun updateStatusBanner() {
            val links = LocalShareManager.linksLiveData.value.orEmpty()
            val lanUp = LocalShareService.lanRunningLiveData.value == true
            val states = LocalShareService.relayStatesLiveData.value.orEmpty()
            val connectedCount = states.values.count { it == RelayConnectionState.CONNECTED }
            val lanLabel = if (lanUp) "LAN :${LocalShareService.DEFAULT_PORT} Active" else "LAN Idle"
            val workerLabel = if (connectedCount > 0) "Worker Connected ($connectedCount)" else "Worker Standby"
            statusBanner.text = "${links.size} active link(s) • $lanLabel • $workerLabel"
            statusBanner.isVisible = links.isNotEmpty()
        }

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@SharedLinksActivity)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        adapter = SharedLinksAdapter(
            onManage = { link ->
                LocalShareManageSheet.showForFile(
                    this@SharedLinksActivity,
                    File(link.targetPath),
                    link.displayName
                )
            },
            onCopy = { link -> copyLink(link) },
            onRevoke = { link ->
                LocalShareManager.revoke(link.token)
                LocalShareService.sync(this@SharedLinksActivity)
                showToast(R.string.local_share_revoked_toast)
            }
        )
        recyclerView.adapter = adapter
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !rv.canScrollVertically(1)) {
                    adapter.loadNextPage()
                }
            }
        })
        contentFrame.addView(recyclerView)

        emptyView = TextView(this).apply {
            text = getString(R.string.shared_links_empty)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        contentFrame.addView(emptyView)
        root.addView(contentFrame)

        setContentView(root)

        LocalShareManager.linksLiveData.observe(this) { links ->
            adapter.submit(links)
            emptyView.visibility = if (links.isEmpty()) View.VISIBLE else View.GONE
            updateStatusBanner()
        }
        LocalShareService.lanRunningLiveData.observe(this) { updateStatusBanner() }
        LocalShareService.relayStatesLiveData.observe(this) { updateStatusBanner() }
        LocalShareManager.listLinks()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_REVOKE_ALL_ID, 0, R.string.shared_links_revoke_all)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_REVOKE_ALL_ID -> {
                confirmRevokeAll()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun copyLink(link: LocalShareLink) {
        LocalShareService.sync(this)
        val url = if (link.publicRelayEnabled) {
            LocalShareService.getPublicShareUrl(link.token)
                ?: LocalShareService.getLanShareUrl(link.token)
        } else {
            LocalShareService.getLanShareUrl(link.token)
        }
        clipboardManager.copyText(url, this)
        showToast(R.string.cloud_link_copied)
    }

    private fun confirmRevokeAll() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.shared_links_revoke_all_title)
            .setMessage(R.string.shared_links_revoke_all_message)
            .setPositiveButton(R.string.shared_links_revoke_all) { _, _ ->
                LocalShareManager.revokeAll()
                LocalShareService.sync(this)
                showToast(R.string.local_share_revoked_toast)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private class SharedLinksAdapter(
        private val onManage: (LocalShareLink) -> Unit,
        private val onCopy: (LocalShareLink) -> Unit,
        private val onRevoke: (LocalShareLink) -> Unit
    ) : RecyclerView.Adapter<SharedLinksAdapter.Holder>() {
        private var allItems: List<LocalShareLink> = emptyList()
        private var visibleCount: Int = PAGE_SIZE

        fun submit(newItems: List<LocalShareLink>) {
            allItems = newItems
            visibleCount = minOf(newItems.size, maxOf(PAGE_SIZE, visibleCount))
            notifyDataSetChanged()
        }

        fun loadNextPage() {
            if (visibleCount >= allItems.size) return
            val oldCount = visibleCount
            visibleCount = minOf(allItems.size, visibleCount + PAGE_SIZE)
            notifyItemRangeInserted(oldCount, visibleCount - oldCount)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = FileItemListBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return Holder(binding)
        }

        override fun getItemCount(): Int = minOf(visibleCount, allItems.size)

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val link = allItems[position]
            val binding = holder.binding
            val context = binding.root.context

            binding.nameText.text = link.displayName
            val roleLabel = when (link.role) {
                LocalShareRole.VIEWER -> context.getString(R.string.local_share_role_viewer)
                LocalShareRole.COMMENTER -> context.getString(R.string.local_share_role_commenter)
                LocalShareRole.EDITOR -> context.getString(R.string.local_share_role_editor)
            }
            val accessLabel = if (link.access == LocalShareAccess.RESTRICTED) {
                "PIN ${link.pin}"
            } else {
                "Anyone"
            }
            val scopeLabel = if (link.publicRelayEnabled) "Public" else "LAN"
            val expiryLabel = formatRemaining(link.expiresAtMillis)
            val statsLabel = if (link.maxDownloads > 0) {
                "${link.viewCount}v • ${link.downloadCount}/${link.maxDownloads} dl"
            } else {
                "${link.viewCount}v • ${link.downloadCount} dl"
            }
            binding.descriptionText.text = "$roleLabel • $accessLabel • $scopeLabel • $statsLabel • $expiryLabel"

            binding.appIconBadgeImage.isVisible = false
            binding.badgeImage.isVisible = false

            val iconRes = resolveFileIconRes(link.displayName, link.isDirectory)
            binding.iconImage.isVisible = true
            binding.iconImage.setImageResource(iconRes)

            val targetFile = File(link.targetPath)
            val supportsThumb = !link.isDirectory && (isImageFileName(link.displayName) || isVideoFileName(link.displayName))
            binding.thumbnailImage.dispose()
            binding.thumbnailImage.setImageDrawable(null)
            binding.thumbnailImage.isVisible = supportsThumb
            if (supportsThumb && targetFile.exists()) {
                binding.thumbnailImage.load(targetFile) {
                    listener(onSuccess = { _, _ ->
                        binding.iconImage.isVisible = false
                    })
                }
            }

            binding.itemLayout.background = FrostedGlassHelper.createExpressiveListRowDrawable(
                context,
                isFirst = position == 0,
                isLast = position == itemCount - 1,
                isSelected = false
            )
            binding.itemLayout.clipToOutline = true
            binding.itemLayout.setOnClickListener { onManage(link) }
            binding.menuButton.setOnClickListener { anchor ->
                PopupMenu(context, anchor).apply {
                    menu.add(0, ACTION_COPY, 0, R.string.cloud_action_copy_link)
                    menu.add(0, ACTION_QR, 1, R.string.local_share_qr_code)
                    menu.add(0, ACTION_MANAGE, 2, R.string.cloud_action_manage_access)
                    menu.add(0, ACTION_REVOKE, 3, R.string.local_share_revoke)
                    setOnMenuItemClickListener { menuItem ->
                        when (menuItem.itemId) {
                            ACTION_COPY -> {
                                onCopy(link)
                                true
                            }
                            ACTION_QR -> {
                                val url = if (link.publicRelayEnabled) {
                                    LocalShareService.getPublicShareUrl(link.token)
                                        ?: LocalShareService.getLanShareUrl(link.token)
                                } else {
                                    LocalShareService.getLanShareUrl(link.token)
                                }
                                QrCodeGenerator.showQrDialog(context, link.displayName, url)
                                true
                            }
                            ACTION_MANAGE -> {
                                onManage(link)
                                true
                            }
                            ACTION_REVOKE -> {
                                onRevoke(link)
                                true
                            }
                            else -> false
                        }
                    }
                    show()
                }
            }
        }

        private fun formatRemaining(expiresAtMillis: Long): String {
            if (expiresAtMillis <= 0L) return "No expiry"
            val remMs = (expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0L)
            val mins = remMs / 60_000L
            return when {
                mins < 60L -> "${mins.coerceAtLeast(1)}m left"
                mins < 24L * 60L -> "${mins / 60L}h left"
                else -> "${mins / (24L * 60L)}d left"
            }
        }

        private fun resolveFileIconRes(name: String, isDirectory: Boolean): Int {
            if (isDirectory) return R.drawable.directory_icon_white_24dp
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                in IMAGE_EXTENSIONS -> R.drawable.image_icon_white_24dp
                in VIDEO_EXTENSIONS -> R.drawable.video_icon_white_24dp
                in AUDIO_EXTENSIONS -> R.drawable.audio_icon_white_24dp
                in DOCUMENT_EXTENSIONS -> R.drawable.document_icon_white_24dp
                in TEXT_EXTENSIONS -> R.drawable.text_file_icon_white_24dp
                else -> R.drawable.file_icon_white_24dp
            }
        }

        private fun isImageFileName(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in IMAGE_EXTENSIONS
        }

        private fun isVideoFileName(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in VIDEO_EXTENSIONS
        }

        class Holder(val binding: FileItemListBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private const val PAGE_SIZE = 20
            private const val ACTION_COPY = 1
            private const val ACTION_MANAGE = 2
            private const val ACTION_REVOKE = 3
            private const val ACTION_QR = 4
            private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
            private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "webm", "mkv", "mov", "3gp", "avi")
            private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac")
            private val DOCUMENT_EXTENSIONS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "rtf")
            private val TEXT_EXTENSIONS = setOf("txt", "md", "log", "csv", "json", "xml", "kt", "java", "py", "js", "ts", "html", "css", "yml", "yaml")
        }
    }

    companion object {
        private const val MENU_REVOKE_ALL_ID = 2001
    }
}
