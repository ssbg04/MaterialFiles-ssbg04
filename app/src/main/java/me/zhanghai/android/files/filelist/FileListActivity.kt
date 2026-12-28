/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * Copyright (c) 2026 Filetalino
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.view.isVisible
import androidx.fragment.app.commit
import com.google.android.material.button.MaterialButton
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.GitHubUpdater
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.fileautomation.AutoSortJobService
import me.zhanghai.android.files.filejob.ACTION_SHOW_TRANSFER_MODAL
import me.zhanghai.android.files.filejob.FileJobProgressBus
import me.zhanghai.android.files.localshare.LocalShareManager
import me.zhanghai.android.files.localshare.LocalShareService
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.showToast

class FileListActivity : AppActivity() {
    private lateinit var splitRootLayout: LinearLayout
    private lateinit var primaryContainer: FrameLayout
    private lateinit var secondaryContainer: FrameLayout
    private lateinit var dividerBar: LinearLayout
    private lateinit var fragment: FileListFragment
    private var secondaryFragment: FileListFragment? = null

    private var isSplitOpen = false
    private var isSwapped = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        isSplitOpen = savedInstanceState?.getBoolean(STATE_SPLIT_OPEN, false) ?: false
        isSwapped = savedInstanceState?.getBoolean(STATE_SPLIT_SWAPPED, false) ?: false

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        splitRootLayout = LinearLayout(this).apply {
            orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        primaryContainer = FrameLayout(this).apply {
            id = R.id.split_pane_primary
        }
        secondaryContainer = FrameLayout(this).apply {
            id = R.id.split_pane_secondary
            isVisible = isSplitOpen
        }
        dividerBar = buildDividerBar(isLandscape).apply {
            isVisible = isSplitOpen
        }

        arrangeSplitChildren(isLandscape, reorder = true)
        setContentView(splitRootLayout)

        if (savedInstanceState == null) {
            fragment = FileListFragment().putArgs(FileListFragment.Args(intent, isSecondarySplitPane = false))
            supportFragmentManager.commit {
                add(R.id.split_pane_primary, fragment, TAG_PRIMARY)
            }
        } else {
            fragment = (supportFragmentManager.findFragmentByTag(TAG_PRIMARY)
                ?: supportFragmentManager.findFragmentById(R.id.split_pane_primary)) as FileListFragment
            secondaryFragment = (supportFragmentManager.findFragmentByTag(TAG_SECONDARY)
                ?: supportFragmentManager.findFragmentById(R.id.split_pane_secondary)) as? FileListFragment
            if (isSplitOpen && secondaryFragment == null) {
                isSplitOpen = false
                secondaryContainer.isVisible = false
                dividerBar.isVisible = false
            }
        }

        GitHubUpdater.checkForUpdates(this, manual = false)
        RecycleBinManager.purgeExpiredIfNeeded()
        AutoSortJobService.syncSchedule(this)
        if (LocalShareManager.listLinks().isNotEmpty()) {
            LocalShareService.sync(this)
        }
        if (intent?.action == ACTION_SHOW_TRANSFER_MODAL) {
            FileJobProgressBus.unhideAll()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SPLIT_OPEN, isSplitOpen)
        outState.putBoolean(STATE_SPLIT_SWAPPED, isSwapped)
    }

    private fun buildDividerBar(isLandscape: Boolean): LinearLayout {
        val pad = dpToDimensionPixelSize(4)
        return LinearLayout(this).apply {
            orientation = if (isLandscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@FileListActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 225,
                strokeAlpha = 36
            )

            if (!isLandscape) {
                val badge = TextView(this@FileListActivity).apply {
                    text = getString(R.string.split_window_synced_badge)
                    textSize = 11f
                    setTextColor(getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply { marginStart = dpToDimensionPixelSize(10) }
                }
                addView(badge)
            }

            val swapBtn = MaterialButton(
                this@FileListActivity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = if (isLandscape) "⇄" else "⇅ ${getString(R.string.split_window_swap)}"
                textSize = 11f
                minHeight = dpToDimensionPixelSize(30)
                minimumHeight = dpToDimensionPixelSize(30)
                minWidth = dpToDimensionPixelSize(34)
                minimumWidth = dpToDimensionPixelSize(34)
                insetTop = 0
                insetBottom = 0
                setPadding(dpToDimensionPixelSize(8), 0, dpToDimensionPixelSize(8), 0)
                contentDescription = getString(R.string.split_window_swap)
                setOnClickListener { swapSplitPanes() }
            }
            addView(swapBtn)

            val closeBtn = MaterialButton(
                this@FileListActivity,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "✕"
                textSize = 11f
                minHeight = dpToDimensionPixelSize(30)
                minimumHeight = dpToDimensionPixelSize(30)
                minWidth = dpToDimensionPixelSize(34)
                minimumWidth = dpToDimensionPixelSize(34)
                insetTop = 0
                insetBottom = 0
                setPadding(0, 0, 0, 0)
                contentDescription = getString(R.string.split_window_close)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (isLandscape) topMargin = dpToDimensionPixelSize(6)
                    else marginStart = dpToDimensionPixelSize(6)
                }
                setOnClickListener { closeSplitPane() }
            }
            addView(closeBtn)
        }
    }

    private fun arrangeSplitChildren(isLandscape: Boolean, reorder: Boolean) {
        val paneLp1 = if (isLandscape) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val paneLp2 = if (isLandscape) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val dividerLp = if (isLandscape) {
            LinearLayout.LayoutParams(dpToDimensionPixelSize(42), ViewGroup.LayoutParams.MATCH_PARENT)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpToDimensionPixelSize(38))
        }

        primaryContainer.layoutParams = paneLp1
        secondaryContainer.layoutParams = paneLp2
        dividerBar.layoutParams = dividerLp

        if (reorder || splitRootLayout.childCount == 0) {
            splitRootLayout.removeAllViews()
            if (isSwapped && isSplitOpen) {
                splitRootLayout.addView(secondaryContainer)
                splitRootLayout.addView(dividerBar)
                splitRootLayout.addView(primaryContainer)
            } else {
                splitRootLayout.addView(primaryContainer)
                splitRootLayout.addView(dividerBar)
                splitRootLayout.addView(secondaryContainer)
            }
        }
    }

    fun openSplitPane(initialPath: Path) {
        if (isFinishing || isDestroyed) return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!isSplitOpen) {
            isSplitOpen = true
            isSwapped = false
            secondaryContainer.isVisible = true
            dividerBar.isVisible = true
            arrangeSplitChildren(isLandscape, reorder = false)
            val sec = FileListFragment().putArgs(
                FileListFragment.Args(createViewIntent(initialPath), isSecondarySplitPane = true)
            )
            secondaryFragment = sec
            supportFragmentManager.commit(allowStateLoss = true) {
                replace(R.id.split_pane_secondary, sec, TAG_SECONDARY)
            }
            showToast(R.string.split_window_opened)
        } else {
            secondaryFragment?.navigateToRoot(initialPath)
        }
    }

    fun swapSplitPanes() {
        if (!isSplitOpen || isFinishing || isDestroyed) return
        isSwapped = !isSwapped
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        arrangeSplitChildren(isLandscape, reorder = true)
    }

    fun closeSplitPane() {
        if (!isSplitOpen || isFinishing || isDestroyed) return
        val wasSwapped = isSwapped
        isSplitOpen = false
        isSwapped = false
        val sec = secondaryFragment
        secondaryFragment = null
        if (sec != null) {
            supportFragmentManager.commit(allowStateLoss = true) { remove(sec) }
        }
        secondaryContainer.isVisible = false
        dividerBar.isVisible = false
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        arrangeSplitChildren(isLandscape, reorder = wasSwapped)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_SHOW_TRANSFER_MODAL) {
            FileJobProgressBus.unhideAll()
        }
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (fragment.onKeyShortcut(keyCode, event)) {
            return true
        }
        if (secondaryFragment?.onKeyShortcut(keyCode, event) == true) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    companion object {
        private const val TAG_PRIMARY = "split_primary"
        private const val TAG_SECONDARY = "split_secondary"
        private const val STATE_SPLIT_OPEN = "state_split_open"
        private const val STATE_SPLIT_SWAPPED = "state_split_swapped"

        fun createViewIntent(path: Path): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply { extraPath = path }
    }

    class OpenFileContract : ActivityResultContract<List<MimeType>, Path?>() {
        override fun createIntent(context: Context, input: List<MimeType>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, input.map { it.value }.toTypedArray())

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class CreateFileContract : ActivityResultContract<Triple<MimeType, String?, Path?>, Path?>() {
        override fun createIntent(
            context: Context,
            input: Triple<MimeType, String?, Path?>
        ): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(input.first.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .apply {
                    input.second?.let { putExtra(Intent.EXTRA_TITLE, it) }
                    input.third?.let { extraPath = it }
                }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class OpenDirectoryContract : ActivityResultContract<Path?, Path?>() {
        override fun createIntent(context: Context, input: Path?): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .apply { input?.let { extraPath = it } }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }
}
