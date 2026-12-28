/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.storage.analyzer

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.text.format.Formatter
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.filejob.SegmentedPillProgressView
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.viewer.BuiltInViewerRouter
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

object StorageAnalyzerEngine {
    enum class Category(val label: String) {
        VIDEOS("Videos"),
        PHOTOS("Photos"),
        AUDIO("Audio"),
        DOCUMENTS("Documents"),
        APPS("Apps (APKs)"),
        ARCHIVES("Archives"),
        OTHER("Other")
    }

    data class CategoryStat(val category: Category, val bytes: Long, val count: Int)
    data class DuplicateGroup(val hash: String, val sizeBytes: Long, val files: List<File>)
    data class Report(
        val totalDiskBytes: Long,
        val freeDiskBytes: Long,
        val scannedBytes: Long,
        val categories: List<CategoryStat>,
        val largeFiles: List<File>,
        val duplicates: List<DuplicateGroup>
    )

    private val PHOTO_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "raw", "dng")
    private val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts")
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus")
    private val DOC_EXT = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "epub")
    private val APP_EXT = setOf("apk", "apks", "xapk", "aab")
    private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")

    fun classify(fileName: String): Category {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            in VIDEO_EXT -> Category.VIDEOS
            in PHOTO_EXT -> Category.PHOTOS
            in AUDIO_EXT -> Category.AUDIO
            in DOC_EXT -> Category.DOCUMENTS
            in APP_EXT -> Category.APPS
            in ARCHIVE_EXT -> Category.ARCHIVES
            else -> Category.OTHER
        }
    }

    fun analyze(rootDir: File, largeFileThresholdBytes: Long = 50L * 1024L * 1024L): Report {
        val bytesByCat = LongArray(Category.entries.size)
        val countByCat = IntArray(Category.entries.size)
        val largeCandidates = ArrayList<File>()
        val sizeBuckets = HashMap<Long, MutableList<File>>()

        fun walk(dir: File) {
            val children = dir.listFiles() ?: return
            for (child in children) {
                val name = child.name
                if (name == "Android" && dir == rootDir) continue
                if (name == "recycle_bin") continue
                if (child.isDirectory) {
                    walk(child)
                } else if (child.isFile) {
                    val len = child.length()
                    val cat = classify(name)
                    bytesByCat[cat.ordinal] += len
                    countByCat[cat.ordinal] += 1
                    if (len >= largeFileThresholdBytes) {
                        largeCandidates.add(child)
                    }
                    if (len >= 4096L) {
                        sizeBuckets.getOrPut(len) { ArrayList() }.add(child)
                    }
                }
            }
        }

        if (rootDir.exists()) {
            walk(rootDir)
        }

        largeCandidates.sortByDescending { it.length() }
        val topLarge = largeCandidates.take(60)

        val duplicateGroups = ArrayList<DuplicateGroup>()
        val candidateBuckets = sizeBuckets.entries
            .filter { it.value.size > 1 }
            .sortedByDescending { it.key * (it.value.size - 1) }
            .take(120)

        for ((size, sameSizeFiles) in candidateBuckets) {
            val byHash = HashMap<String, MutableList<File>>()
            for (f in sameSizeFiles) {
                val h = fastPartialAndFullSha256(f) ?: continue
                byHash.getOrPut(h) { ArrayList() }.add(f)
            }
            for ((hash, dupes) in byHash) {
                if (dupes.size > 1) {
                    duplicateGroups.add(DuplicateGroup(hash, size, dupes.sortedBy { it.absolutePath }))
                }
            }
        }
        duplicateGroups.sortByDescending { it.sizeBytes * (it.files.size - 1) }

        val stats = Category.entries.map { cat ->
            CategoryStat(cat, bytesByCat[cat.ordinal], countByCat[cat.ordinal])
        }.sortedByDescending { it.bytes }

        return Report(
            totalDiskBytes = rootDir.totalSpace,
            freeDiskBytes = rootDir.freeSpace,
            scannedBytes = bytesByCat.sum(),
            categories = stats,
            largeFiles = topLarge,
            duplicates = duplicateGroups
        )
    }

    private fun fastPartialAndFullSha256(file: File): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(64 * 1024)
                var totalRead = 0L
                val cap = 4L * 1024L * 1024L // Hash first 4 MB + length for fast responsive grouping
                while (totalRead < cap) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    totalRead += n
                }
            }
            md.update(file.length().toString().toByteArray(Charsets.UTF_8))
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }
}

class StorageAnalyzerActivity : AppActivity() {
    private enum class Tab { OVERVIEW, LARGE, DUPLICATES }

    private lateinit var contentContainer: FrameLayout
    private lateinit var loadingBar: ProgressBar
    private var currentReport: StorageAnalyzerEngine.Report? = null
    private var activeTab = Tab.OVERVIEW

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
            title = getString(R.string.storage_analyzer_title)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@StorageAnalyzerActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 210,
                strokeAlpha = 24
            )
        }
        root.addView(toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val pad = dpToDimensionPixelSize(12)
            setPadding(pad, dpToDimensionPixelSize(8), pad, dpToDimensionPixelSize(8))
        }
        val tabBtns = mutableMapOf<Tab, MaterialButton>()
        fun selectTab(tab: Tab) {
            activeTab = tab
            for ((t, b) in tabBtns) {
                b.alpha = if (t == tab) 1f else 0.62f
            }
            renderActiveTab()
        }
        listOf(
            Tab.OVERVIEW to "Categories",
            Tab.LARGE to "Large (≥50MB)",
            Tab.DUPLICATES to "Duplicates"
        ).forEachIndexed { idx, (tab, label) ->
            val btn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = label
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dpToDimensionPixelSize(6)
                }
                setOnClickListener { selectTab(tab) }
            }
            tabBtns[tab] = btn
            tabRow.addView(btn)
        }
        root.addView(tabRow)

        contentContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        loadingBar = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        contentContainer.addView(loadingBar)
        root.addView(contentContainer)
        setContentView(root)

        selectTab(Tab.OVERVIEW)
        runScan()
    }

    private fun runScan() {
        loadingBar.isVisible = true
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                StorageAnalyzerEngine.analyze(Environment.getExternalStorageDirectory())
            }
            currentReport = report
            loadingBar.isVisible = false
            renderActiveTab()
        }
    }

    private fun renderActiveTab() {
        val report = currentReport ?: return
        contentContainer.removeAllViews()
        when (activeTab) {
            Tab.OVERVIEW -> contentContainer.addView(buildOverviewView(report))
            Tab.LARGE -> contentContainer.addView(buildFilesListView(report.largeFiles, isDuplicateView = false))
            Tab.DUPLICATES -> {
                val dupeFiles = report.duplicates.flatMap { group -> group.files.drop(1) }
                contentContainer.addView(buildFilesListView(dupeFiles, isDuplicateView = true))
            }
        }
    }

    private fun buildOverviewView(report: StorageAnalyzerEngine.Report): View {
        val pad = dpToDimensionPixelSize(16)
        val scroll = android.widget.ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }

        val usedBytes = (report.totalDiskBytes - report.freeDiskBytes).coerceAtLeast(0L)
        val usedRatio = if (report.totalDiskBytes > 0L) {
            (usedBytes.toFloat() / report.totalDiskBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@StorageAnalyzerActivity,
                cornerRadiusDp = 20f,
                fillAlpha = 200,
                strokeAlpha = 32
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = pad }

            addView(TextView(this@StorageAnalyzerActivity).apply {
                text = "${Formatter.formatFileSize(this@StorageAnalyzerActivity, usedBytes)} used of ${
                    Formatter.formatFileSize(this@StorageAnalyzerActivity, report.totalDiskBytes)
                }"
                textSize = 16f
                setTextColor(getColorByAttr(android.R.attr.textColorPrimary))
            })
            addView(TextView(this@StorageAnalyzerActivity).apply {
                text = "${Formatter.formatFileSize(this@StorageAnalyzerActivity, report.freeDiskBytes)} free • ${report.largeFiles.size} large files • ${report.duplicates.size} duplicate sets"
                textSize = 12f
                setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
                setPadding(0, dpToDimensionPixelSize(4), 0, dpToDimensionPixelSize(10))
            })
            addView(SegmentedPillProgressView(this@StorageAnalyzerActivity).apply {
                progressFraction = usedRatio
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToDimensionPixelSize(28)
                )
            })
        }
        col.addView(headerCard)

        val totalScanned = report.scannedBytes.coerceAtLeast(1L)
        fun categoryColor(cat: StorageAnalyzerEngine.Category): Int = when (cat) {
            StorageAnalyzerEngine.Category.VIDEOS -> 0xFF42A5F5.toInt()
            StorageAnalyzerEngine.Category.PHOTOS -> 0xFF66BB6A.toInt()
            StorageAnalyzerEngine.Category.AUDIO -> 0xFFAB47BC.toInt()
            StorageAnalyzerEngine.Category.DOCUMENTS -> 0xFFFFA726.toInt()
            StorageAnalyzerEngine.Category.APPS -> 0xFFEF5350.toInt()
            StorageAnalyzerEngine.Category.ARCHIVES -> 0xFF26C6DA.toInt()
            StorageAnalyzerEngine.Category.OTHER -> 0xFF78909C.toInt()
        }

        // Stacked visual category breakdown bar inside header card
        val nonEmptyCats = report.categories.filter { it.bytes > 0L }
        if (nonEmptyCats.isNotEmpty()) {
            val stackedBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToDimensionPixelSize(12)
                ).apply { topMargin = dpToDimensionPixelSize(12) }
                clipToOutline = true
                background = GradientDrawable().apply {
                    cornerRadius = dpToDimensionPixelSize(6).toFloat()
                    setColor(0x22FFFFFF)
                }
            }
            for (stat in nonEmptyCats) {
                val weight = (stat.bytes.toFloat() / totalScanned.toFloat()).coerceAtLeast(0.02f)
                stackedBar.addView(View(this).apply {
                    setBackgroundColor(categoryColor(stat.category))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
                })
            }
            headerCard.addView(stackedBar)

            val legendRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dpToDimensionPixelSize(8) }
            }
            for (stat in nonEmptyCats.take(4)) {
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dpToDimensionPixelSize(10) }
                }
                val dotSz = dpToDimensionPixelSize(8)
                chip.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dotSz, dotSz).apply {
                        marginEnd = dpToDimensionPixelSize(4)
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(categoryColor(stat.category))
                    }
                })
                chip.addView(TextView(this).apply {
                    text = stat.category.label
                    textSize = 11f
                    setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
                })
                legendRow.addView(chip)
            }
            headerCard.addView(legendRow)
        }

        for (stat in report.categories) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, dpToDimensionPixelSize(12), pad, dpToDimensionPixelSize(12))
                background = FrostedGlassHelper.createFrostedGlassDrawable(
                    this@StorageAnalyzerActivity,
                    cornerRadiusDp = 16f,
                    fillAlpha = 175,
                    strokeAlpha = 22
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToDimensionPixelSize(8) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val dotSz = dpToDimensionPixelSize(10)
            top.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dotSz, dotSz).apply {
                    marginEnd = dpToDimensionPixelSize(8)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(categoryColor(stat.category))
                }
            })
            top.addView(TextView(this).apply {
                text = "${stat.category.label} (${stat.count})"
                textSize = 14f
                setTextColor(getColorByAttr(android.R.attr.textColorPrimary))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(TextView(this).apply {
                text = Formatter.formatFileSize(this@StorageAnalyzerActivity, stat.bytes)
                textSize = 13f
                setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
            })
            row.addView(top)
            row.addView(SegmentedPillProgressView(this).apply {
                progressFraction = (stat.bytes.toFloat() / totalScanned.toFloat()).coerceIn(0f, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToDimensionPixelSize(18)
                ).apply { topMargin = dpToDimensionPixelSize(8) }
            })
            col.addView(row)
        }

        scroll.addView(col)
        return scroll
    }

    private fun buildFilesListView(files: List<File>, isDuplicateView: Boolean): View {
        if (files.isEmpty()) {
            return TextView(this).apply {
                text = if (isDuplicateView) "No duplicate files found" else "No files ≥ 50 MB found"
                gravity = Gravity.CENTER
                setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
            }
        }
        return RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@StorageAnalyzerActivity)
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val b = FileItemListBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                    return object : RecyclerView.ViewHolder(b.root) {}
                }

                override fun getItemCount(): Int = files.size

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val file = files[position]
                    val b = FileItemListBinding.bind(holder.itemView)
                    b.nameText.text = file.name
                    val tag = if (isDuplicateView) "Duplicate copy • " else ""
                    b.descriptionText.text = "$tag${Formatter.formatFileSize(this@StorageAnalyzerActivity, file.length())} • ${file.parentFile?.name.orEmpty()}"
                    b.iconImage.setImageResource(R.drawable.file_icon_white_24dp)
                    b.thumbnailImage.isVisible = false
                    b.badgeImage.isVisible = false
                    b.appIconBadgeImage.isVisible = false
                    b.itemLayout.background = FrostedGlassHelper.createExpressiveListRowDrawable(
                        this@StorageAnalyzerActivity,
                        isFirst = position == 0,
                        isLast = position == files.size - 1,
                        isSelected = false
                    )
                    b.itemLayout.setOnClickListener {
                        val p = Paths.get(file.absolutePath)
                        val mime = MimeType.guessFromPath(p.toString())
                        val builtIn = BuiltInViewerRouter.createBuiltInIntent(p, mime)
                        if (builtIn != null) startActivitySafe(builtIn)
                    }
                    b.menuButton.setOnClickListener { anchor ->
                        androidx.appcompat.widget.PopupMenu(this@StorageAnalyzerActivity, anchor).apply {
                            menu.add(0, 1, 0, R.string.delete)
                            setOnMenuItemClickListener {
                                RecycleBinManager.moveToTrash(listOf(Paths.get(file.absolutePath)))
                                showToast(R.string.recycle_bin_title)
                                runScan()
                                true
                            }
                            show()
                        }
                    }
                }
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
}
