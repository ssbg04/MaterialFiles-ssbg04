/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.recyclebin

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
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
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import java.util.Locale

class RecycleBinActivity : AppActivity() {
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var adapter: RecycleBinAdapter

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
            title = getString(R.string.recycle_bin_title)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@RecycleBinActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 200,
                strokeAlpha = 24
            )
        }
        root.addView(toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@RecycleBinActivity)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        adapter = RecycleBinAdapter(
            onItemClick = { item -> showItemActionsSheet(item) },
            onRestore = { item -> restoreItem(item) },
            onDelete = { item -> deleteItem(item) }
        )
        recyclerView.adapter = adapter
        contentFrame.addView(recyclerView)

        emptyView = TextView(this).apply {
            text = getString(R.string.recycle_bin_empty)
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
        loadItems()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_AUTO_EXPIRE_ID, 0, R.string.recycle_bin_auto_expire)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, MENU_EMPTY_ID, 1, R.string.recycle_bin_empty_action)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            MENU_EMPTY_ID -> {
                confirmEmptyTrash()
                true
            }
            MENU_AUTO_EXPIRE_ID -> {
                showAutoExpireDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun loadItems() {
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { RecycleBinManager.listItems() }
            adapter.submit(items)
            emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun showItemActionsSheet(item: RecycleBinItem) {
        val sheet = BottomSheetDialog(this)
        val pad = dpToDimensionPixelSize(20)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@RecycleBinActivity,
                cornerRadiusDp = 28f,
                fillAlpha = 195,
                strokeAlpha = 56
            )
        }
        val title = TextView(this).apply {
            text = item.displayName
            textSize = 17f
            setTextColor(getColorByAttr(android.R.attr.textColorPrimary))
        }
        val pathInfo = TextView(this).apply {
            val sizeStr = Formatter.formatShortFileSize(this@RecycleBinActivity, item.sizeBytes)
            val dateStr = DateUtils.getRelativeTimeSpanString(item.deletedAtMillis)
            text = "$sizeStr • $dateStr\n${item.originalPath}"
            textSize = 13f
            setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, dpToDimensionPixelSize(6), 0, dpToDimensionPixelSize(18))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val btnHeight = dpToDimensionPixelSize(52)
        val btnCorner = dpToDimensionPixelSize(24)

        val restoreBtn = MaterialButton(this).apply {
            text = getString(R.string.recycle_bin_restore)
            minHeight = btnHeight
            cornerRadius = btnCorner
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginEnd = dpToDimensionPixelSize(8) }
            setOnClickListener {
                sheet.dismiss()
                restoreItem(item)
            }
        }
        val deleteBtn = MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = getString(R.string.recycle_bin_delete_permanently)
            minHeight = btnHeight
            cornerRadius = btnCorner
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dpToDimensionPixelSize(8) }
            setOnClickListener {
                sheet.dismiss()
                deleteItem(item)
            }
        }
        row.addView(restoreBtn)
        row.addView(deleteBtn)
        container.addView(title)
        container.addView(pathInfo)
        container.addView(row)
        sheet.setContentView(container)
        FrostedGlassHelper.applyBottomSheetBlur(sheet)
        sheet.show()
    }

    private fun restoreItem(item: RecycleBinItem) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { RecycleBinManager.restore(item) }
            if (ok) {
                showToast(getString(R.string.recycle_bin_restored_toast, item.displayName))
            }
            loadItems()
        }
    }

    private fun deleteItem(item: RecycleBinItem) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { RecycleBinManager.deletePermanently(item) }
            showToast(R.string.recycle_bin_deleted_toast)
            loadItems()
        }
    }

    private fun confirmEmptyTrash() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recycle_bin_empty_confirm_title)
            .setMessage(R.string.recycle_bin_empty_confirm_message)
            .setPositiveButton(R.string.recycle_bin_empty_action) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { RecycleBinManager.emptyTrash() }
                    loadItems()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private class RecycleBinAdapter(
        private val onItemClick: (RecycleBinItem) -> Unit,
        private val onRestore: (RecycleBinItem) -> Unit,
        private val onDelete: (RecycleBinItem) -> Unit
    ) : RecyclerView.Adapter<RecycleBinAdapter.Holder>() {
        private var items: List<RecycleBinItem> = emptyList()

        fun submit(newItems: List<RecycleBinItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val binding = FileItemListBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return Holder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val binding = holder.binding
            val context = binding.root.context

            binding.nameText.text = item.displayName
            val sizeStr = Formatter.formatShortFileSize(context, item.sizeBytes)
            val dateStr = DateUtils.getRelativeTimeSpanString(item.deletedAtMillis)
            val sep = context.getString(R.string.file_item_description_separator)
            binding.descriptionText.text = "$dateStr$sep$sizeStr"

            binding.appIconBadgeImage.isVisible = false
            binding.badgeImage.isVisible = false

            val iconRes = if (item.isDirectory) {
                R.drawable.directory_icon_white_24dp
            } else {
                R.drawable.file_icon_white_24dp
            }
            binding.iconImage.isVisible = true
            binding.iconImage.setImageResource(iconRes)

            val trashedFile = RecycleBinManager.getTrashedFile(item)
            val isImage = !item.isDirectory && isImageFileName(item.displayName)
            binding.thumbnailImage.dispose()
            binding.thumbnailImage.setImageDrawable(null)
            binding.thumbnailImage.isVisible = isImage
            if (isImage && trashedFile.exists()) {
                binding.thumbnailImage.load(trashedFile) {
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
            binding.itemLayout.setOnClickListener { onItemClick(item) }
            binding.menuButton.setOnClickListener { anchor ->
                PopupMenu(context, anchor).apply {
                    menu.add(0, ACTION_RESTORE, 0, R.string.recycle_bin_restore)
                    menu.add(0, ACTION_DELETE, 1, R.string.recycle_bin_delete_permanently)
                    setOnMenuItemClickListener { menuItem ->
                        when (menuItem.itemId) {
                            ACTION_RESTORE -> {
                                onRestore(item)
                                true
                            }
                            ACTION_DELETE -> {
                                onDelete(item)
                                true
                            }
                            else -> false
                        }
                    }
                    show()
                }
            }
        }

        private fun isImageFileName(name: String): Boolean {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in IMAGE_EXTENSIONS
        }

        class Holder(val binding: FileItemListBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private const val ACTION_RESTORE = 1
            private const val ACTION_DELETE = 2
            private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        }
    }

    private fun showAutoExpireDialog() {
        val options = arrayOf("7 days", "30 days (Default)", "Never")
        val values = intArrayOf(7, 30, 0)
        val current = RecycleBinManager.getAutoExpireDays()
        val checked = values.indexOfFirst { it == current }.let { if (it >= 0) it else 1 }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recycle_bin_auto_expire_title)
            .setSingleChoiceItems(options, checked) { dlg, which ->
                RecycleBinManager.setAutoExpireDays(values[which])
                loadItems()
                dlg.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val MENU_EMPTY_ID = 1001
        private const val MENU_AUTO_EXPIRE_ID = 1002
    }
}
