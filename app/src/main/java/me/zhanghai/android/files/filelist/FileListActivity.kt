/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * Copyright (c) 2026 Filetalino
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.DragEvent
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.view.isVisible
import androidx.fragment.app.commit
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.GitHubUpdater
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.fileautomation.AutoSortJobService
import me.zhanghai.android.files.filejob.ACTION_SHOW_TRANSFER_MODAL
import me.zhanghai.android.files.filejob.FileJobProgressBus
import me.zhanghai.android.files.filejob.FileJobService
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
    private lateinit var primaryContainer: TouchTrackingFrameLayout
    private lateinit var secondaryContainer: TouchTrackingFrameLayout
    private lateinit var dividerBar: FrameLayout
    private var focusToggleLabel: TextView? = null
    private lateinit var fragment: FileListFragment
    private var secondaryFragment: FileListFragment? = null

    private var isSplitOpen = false
    private var isSwapped = false
    private var isFocusSinglePane = false
    private var activeIsSecondary = false
    private var splitWeight = 0.5f

    private inner class TouchTrackingFrameLayout(
        context: Context,
        private val isSecondary: Boolean
    ) : FrameLayout(context) {
        override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean {
            if (ev?.action == MotionEvent.ACTION_DOWN && isSplitOpen) {
                setActivePane(isSecondary)
            }
            return super.onInterceptTouchEvent(ev)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        isSplitOpen = savedInstanceState?.getBoolean(STATE_SPLIT_OPEN, false) ?: false
        isSwapped = savedInstanceState?.getBoolean(STATE_SPLIT_SWAPPED, false) ?: false
        isFocusSinglePane = savedInstanceState?.getBoolean(STATE_SPLIT_FOCUS, false) ?: false
        activeIsSecondary = savedInstanceState?.getBoolean(STATE_ACTIVE_SECONDARY, false) ?: false
        splitWeight = savedInstanceState?.getFloat(STATE_SPLIT_WEIGHT, 0.5f) ?: 0.5f

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        splitRootLayout = LinearLayout(this).apply {
            orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        primaryContainer = TouchTrackingFrameLayout(this, isSecondary = false).apply {
            id = R.id.split_pane_primary
        }
        secondaryContainer = TouchTrackingFrameLayout(this, isSecondary = true).apply {
            id = R.id.split_pane_secondary
            isVisible = isSplitOpen
        }
        setupPaneDropTarget(primaryContainer, isSecondary = false)
        setupPaneDropTarget(secondaryContainer, isSecondary = true)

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
                isFocusSinglePane = false
                secondaryContainer.isVisible = false
                dividerBar.isVisible = false
            }
        }

        DualWindowCoordinator.setSplitOpen(isSplitOpen)
        DualWindowCoordinator.setActivePane(activeIsSecondary)
        updateActivePaneVisuals()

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
        outState.putBoolean(STATE_SPLIT_FOCUS, isFocusSinglePane)
        outState.putBoolean(STATE_ACTIVE_SECONDARY, activeIsSecondary)
        outState.putFloat(STATE_SPLIT_WEIGHT, splitWeight)
    }

    override fun onDestroy() {
        if (isFinishing) {
            DualWindowCoordinator.setSplitOpen(false)
        }
        super.onDestroy()
    }

    private fun setActivePane(isSecondary: Boolean) {
        if (activeIsSecondary == isSecondary) return
        activeIsSecondary = isSecondary
        DualWindowCoordinator.setActivePane(isSecondary)
        updateActivePaneVisuals()
    }

    private fun updateActivePaneVisuals() {
        val primaryColor = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val strokePx = dpToDimensionPixelSize(2)
        val activeBorder = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(strokePx, (primaryColor and 0x00FFFFFF) or 0xAA000000.toInt())
        }
        if (!isSplitOpen || isFocusSinglePane) {
            primaryContainer.foreground = null
            secondaryContainer.foreground = null
        } else {
            primaryContainer.foreground = if (!activeIsSecondary) activeBorder else null
            secondaryContainer.foreground = if (activeIsSecondary) activeBorder else null
        }
    }

    private fun setupPaneDropTarget(container: FrameLayout, isSecondary: Boolean) {
        val primaryColor = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val dropHighlight = GradientDrawable().apply {
            setColor((primaryColor and 0x00FFFFFF) or 0x26000000)
            setStroke(dpToDimensionPixelSize(2), primaryColor)
        }
        container.setOnDragListener { _, event ->
            val payload = DualWindowCoordinator.pendingDrag ?: return@setOnDragListener false
            if (payload.sourceIsSecondary == isSecondary) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    container.foreground = dropHighlight
                    true
                }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                    updateActivePaneVisuals()
                    if (event.action == DragEvent.ACTION_DRAG_ENDED) {
                        DualWindowCoordinator.pendingDrag = null
                    }
                    true
                }
                DragEvent.ACTION_DROP -> {
                    updateActivePaneVisuals()
                    DualWindowCoordinator.pendingDrag = null
                    val targetFragment = if (isSecondary) secondaryFragment else fragment
                    val targetDir = targetFragment?.currentPath ?: return@setOnDragListener true
                    showDropActionDialog(payload.path, payload.displayName, targetDir)
                    true
                }
                else -> true
            }
        }
    }

    private fun showDropActionDialog(sourcePath: Path, fileName: String, targetDir: Path) {
        if (isFinishing || isDestroyed) return
        val destLabel = targetDir.fileName?.toString()?.takeIf { it.isNotBlank() } ?: targetDir.toString()
        MaterialAlertDialogBuilder(this)
            .setTitle(fileName)
            .setMessage("Drop into $destLabel")
            .setPositiveButton("Move here") { _, _ ->
                FileJobService.move(listOf(sourcePath), targetDir, this)
                splitRootLayout.postDelayed({ DualWindowCoordinator.reloadAll() }, 650L)
            }
            .setNeutralButton("Copy here") { _, _ ->
                FileJobService.copy(listOf(sourcePath), targetDir, this)
                splitRootLayout.postDelayed({ DualWindowCoordinator.reloadAll() }, 650L)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildDividerBar(isLandscape: Boolean): FrameLayout {
        val primaryColor = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val bar = FrameLayout(this).apply {
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@FileListActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 215,
                strokeAlpha = 32
            )
            contentDescription = "Drag to resize split panes"
        }

        // Visible centered pill grip handle (28dp touch target)
        val handle = View(this).apply {
            val w = dpToDimensionPixelSize(if (isLandscape) 4 else 44)
            val h = dpToDimensionPixelSize(if (isLandscape) 44 else 4)
            layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
            background = GradientDrawable().apply {
                cornerRadius = dpToDimensionPixelSize(3).toFloat()
                setColor((primaryColor and 0x00FFFFFF) or 0xCC000000.toInt())
            }
        }
        bar.addView(handle)

        // Narrow-phone fallback: compact 1-tap Flip / Split toggle on portrait phones
        if (!isLandscape && resources.configuration.screenWidthDp < 500) {
            val toggle = TextView(this).apply {
                text = if (isFocusSinglePane) "Split 50/50" else "Focus pane"
                textSize = 11f
                setTextColor(primaryColor)
                val padH = dpToDimensionPixelSize(10)
                setPadding(padH, 0, padH, 0)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.END or Gravity.CENTER_VERTICAL
                )
                setOnClickListener { toggleNarrowFocusMode() }
            }
            focusToggleLabel = toggle
            bar.addView(toggle)
        }

        // Drag to resize split ratio; double-tap to reset to 50/50
        var lastTapTime = 0L
        var isDragging = false
        var startCoord = 0f
        var startWeight = 0.5f
        bar.setOnTouchListener { _, ev ->
            if (isFocusSinglePane) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startCoord = if (isLandscape) ev.rawX else ev.rawY
                    startWeight = splitWeight
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val totalSize = if (isLandscape) splitRootLayout.width else splitRootLayout.height
                    if (totalSize > 0) {
                        val delta = (if (isLandscape) ev.rawX else ev.rawY) - startCoord
                        if (kotlin.math.abs(delta) > dpToDimensionPixelSize(4)) {
                            isDragging = true
                        }
                        if (isDragging) {
                            val dir = if (isSwapped) -1f else 1f
                            splitWeight = (startWeight + (delta * dir / totalSize.toFloat()))
                                .coerceIn(0.25f, 0.75f)
                            arrangeSplitChildren(isLandscape, reorder = false)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 320L) {
                            splitWeight = 0.5f
                            arrangeSplitChildren(isLandscape, reorder = false)
                        }
                        lastTapTime = now
                    }
                    true
                }
                else -> false
            }
        }
        return bar
    }

    private fun toggleNarrowFocusMode() {
        if (!isSplitOpen) return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (!isFocusSinglePane) {
            isFocusSinglePane = true
        } else {
            // Flip active pane or return to 50/50
            isFocusSinglePane = false
        }
        focusToggleLabel?.text = if (isFocusSinglePane) "Split 50/50" else "Focus pane"
        arrangeSplitChildren(isLandscape, reorder = false)
        updateActivePaneVisuals()
    }

    private fun arrangeSplitChildren(isLandscape: Boolean, reorder: Boolean) {
        val w1 = when {
            !isSplitOpen -> 1f
            isFocusSinglePane -> if (activeIsSecondary) 0f else 1f
            else -> splitWeight
        }
        val w2 = when {
            !isSplitOpen -> 0f
            isFocusSinglePane -> if (activeIsSecondary) 1f else 0f
            else -> (1f - splitWeight)
        }

        primaryContainer.isVisible = !isSplitOpen || !isFocusSinglePane || !activeIsSecondary
        secondaryContainer.isVisible = isSplitOpen && (!isFocusSinglePane || activeIsSecondary)

        val paneLp1 = if (isLandscape) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w1)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, w1)
        }
        val paneLp2 = if (isLandscape) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w2)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, w2)
        }
        val gripSize = dpToDimensionPixelSize(28)
        val dividerLp = if (isLandscape) {
            LinearLayout.LayoutParams(gripSize, ViewGroup.LayoutParams.MATCH_PARENT)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, gripSize)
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
            isFocusSinglePane = false
            splitWeight = 0.5f
            activeIsSecondary = true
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
            DualWindowCoordinator.setSplitOpen(true)
            DualWindowCoordinator.setActivePane(true)
            updateActivePaneVisuals()
            Snackbar.make(
                splitRootLayout,
                "Windows synced • Drag divider to resize",
                Snackbar.LENGTH_SHORT
            ).show()
        } else {
            secondaryFragment?.navigateToRoot(initialPath)
            setActivePane(true)
        }
    }

    fun swapSplitPanes() {
        if (!isSplitOpen || isFinishing || isDestroyed) return
        if (isFocusSinglePane) {
            setActivePane(!activeIsSecondary)
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            arrangeSplitChildren(isLandscape, reorder = false)
            return
        }
        isSwapped = !isSwapped
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        arrangeSplitChildren(isLandscape, reorder = true)
    }

    fun closeSplitPane() {
        if (!isSplitOpen || isFinishing || isDestroyed) return
        val wasSwapped = isSwapped
        isSplitOpen = false
        isSwapped = false
        isFocusSinglePane = false
        activeIsSecondary = false
        val sec = secondaryFragment
        secondaryFragment = null
        if (sec != null) {
            supportFragmentManager.commit(allowStateLoss = true) { remove(sec) }
        }
        secondaryContainer.isVisible = false
        dividerBar.isVisible = false
        DualWindowCoordinator.setSplitOpen(false)
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        arrangeSplitChildren(isLandscape, reorder = wasSwapped)
        updateActivePaneVisuals()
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
        private const val STATE_SPLIT_FOCUS = "state_split_focus"
        private const val STATE_ACTIVE_SECONDARY = "state_active_secondary"
        private const val STATE_SPLIT_WEIGHT = "state_split_weight"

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
                .apply {
                    if (input != null) {
                        extraPath = input
                    }
                }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }
}
