/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.recyclebin

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast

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
            setBackgroundColor(getColor(R.color.frosted_surface))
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
            val pad = dpToDimensionPixelSize(12)
            setPadding(pad, pad, pad, pad)
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        adapter = RecycleBinAdapter(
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
        menu.add(0, MENU_EMPTY_ID, 0, R.string.recycle_bin_empty_action)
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
            else -> super.onOptionsItemSelected(item)
        }

    private fun loadItems() {
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { RecycleBinManager.listItems() }
            adapter.submit(items)
            emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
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
        private val onRestore: (RecycleBinItem) -> Unit,
        private val onDelete: (RecycleBinItem) -> Unit
    ) : RecyclerView.Adapter<RecycleBinAdapter.Holder>() {
        private var items: List<RecycleBinItem> = emptyList()

        fun submit(newItems: List<RecycleBinItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val context = parent.context
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.frosted_glass_card)
                val pad = context.dpToDimensionPixelSize(16)
                setPadding(pad, pad, pad, pad)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = context.dpToDimensionPixelSize(10)
                }
            }
            val title = TextView(context).apply {
                textSize = 16f
                setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
            }
            val subtitle = TextView(context).apply {
                textSize = 12f
                setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = context.dpToDimensionPixelSize(4)
                }
            }
            val actions = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = context.dpToDimensionPixelSize(12)
                }
            }
            val corner = context.dpToDimensionPixelSize(22)
            val restoreBtn = MaterialButton(context).apply {
                text = context.getString(R.string.recycle_bin_restore)
                cornerRadius = corner
                minHeight = context.dpToDimensionPixelSize(48)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginEnd = context.dpToDimensionPixelSize(8) }
            }
            val deleteBtn = MaterialButton(
                context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = context.getString(R.string.recycle_bin_delete_permanently)
                cornerRadius = corner
                minHeight = context.dpToDimensionPixelSize(48)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = context.dpToDimensionPixelSize(8) }
            }
            actions.addView(restoreBtn)
            actions.addView(deleteBtn)
            card.addView(title)
            card.addView(subtitle)
            card.addView(actions)
            return Holder(card, title, subtitle, restoreBtn, deleteBtn)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val context = holder.itemView.context
            holder.title.text = item.displayName
            val sizeStr = Formatter.formatShortFileSize(context, item.sizeBytes)
            val dateStr = DateUtils.getRelativeTimeSpanString(item.deletedAtMillis)
            holder.subtitle.text = "$sizeStr • $dateStr\n${item.originalPath}"
            holder.restoreBtn.setOnClickListener { onRestore(item) }
            holder.deleteBtn.setOnClickListener { onDelete(item) }
        }

        class Holder(
            view: View,
            val title: TextView,
            val subtitle: TextView,
            val restoreBtn: MaterialButton,
            val deleteBtn: MaterialButton
        ) : RecyclerView.ViewHolder(view)
    }

    companion object {
        private const val MENU_EMPTY_ID = 1001
    }
}
