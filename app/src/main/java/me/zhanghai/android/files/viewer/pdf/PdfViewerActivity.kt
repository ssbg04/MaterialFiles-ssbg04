/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.chrisbanes.photoview.PhotoView
import com.google.android.material.appbar.MaterialToolbar
import java8.nio.file.Files
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import java.io.File
import java.io.FileOutputStream

class PdfViewerActivity : AppActivity() {
    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var tempPdfFile: File? = null
    private val renderMutex = Mutex()
    private val pageCache = object : LruCache<Int, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val toolbar = MaterialToolbar(this).apply {
            title = path.fileName?.toString() ?: "PDF"
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@PdfViewerActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 210,
                strokeAlpha = 26
            )
        }
        root.addView(toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val progress = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        frame.addView(progress)

        val recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@PdfViewerActivity)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        frame.addView(recyclerView)
        root.addView(frame)
        setContentView(root)

        lifecycleScope.launch {
            try {
                val localFile = withContext(Dispatchers.IO) {
                    if (path.isLinuxPath) {
                        path.toFile()
                    } else {
                        val tmp = File(cacheDir, "pdf_preview_${System.currentTimeMillis()}.pdf")
                        Files.newInputStream(path).use { input ->
                            FileOutputStream(tmp).use { output -> input.copyTo(output) }
                        }
                        tempPdfFile = tmp
                        tmp
                    }
                }
                val descriptor = withContext(Dispatchers.IO) {
                    ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                val renderer = withContext(Dispatchers.IO) { PdfRenderer(descriptor) }
                pfd = descriptor
                pdfRenderer = renderer
                progress.visibility = View.GONE
                toolbar.subtitle = "${renderer.pageCount} pages"
                recyclerView.adapter = PdfPagesAdapter(renderer.pageCount)
                recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                        val first = (rv.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
                        if (first >= 0) {
                            toolbar.subtitle = "Page ${first + 1} / ${renderer.pageCount}"
                        }
                    }
                })
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.message ?: "Unable to open PDF")
                finish()
            }
        }
    }

    private suspend fun renderPage(index: Int, targetWidthPx: Int): Bitmap? {
        pageCache.get(index)?.let { if (!it.isRecycled) return it }
        val renderer = pdfRenderer ?: return null
        return renderMutex.withLock {
            pageCache.get(index)?.let { if (!it.isRecycled) return@withLock it }
            withContext(Dispatchers.IO) {
                try {
                    renderer.openPage(index).use { page ->
                        val width = targetWidthPx.coerceIn(720, 2160)
                        val height = (width.toFloat() * page.height / page.width.coerceAtLeast(1))
                            .toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        pageCache.put(index, bmp)
                        bmp
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    private inner class PdfPagesAdapter(private val count: Int) :
        RecyclerView.Adapter<PdfPagesAdapter.PageHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val pad = dpToDimensionPixelSize(10)
            val container = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val photoView = PhotoView(parent.context).apply {
                adjustViewBounds = true
                minimumScale = 1f
                maximumScale = 4f
                setBackgroundColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val label = TextView(parent.context).apply {
                textSize = 11f
                gravity = Gravity.END
                setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
                setPadding(0, dpToDimensionPixelSize(4), dpToDimensionPixelSize(4), 0)
            }
            container.addView(photoView)
            container.addView(label)
            return PageHolder(container, photoView, label)
        }

        override fun getItemCount(): Int = count

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.boundPage = position
            holder.label.text = "Page ${position + 1} of $count"
            val cached = pageCache.get(position)
            if (cached != null && !cached.isRecycled) {
                holder.photoView.setImageBitmap(cached)
                return
            }
            holder.photoView.setImageDrawable(null)
            val screenWidth = resources.displayMetrics.widthPixels
            lifecycleScope.launch {
                val bmp = renderPage(position, screenWidth)
                if (holder.boundPage == position && bmp != null) {
                    holder.photoView.setImageBitmap(bmp)
                }
            }
        }

        inner class PageHolder(
            root: View,
            val photoView: PhotoView,
            val label: TextView
        ) : RecyclerView.ViewHolder(root) {
            var boundPage: Int = -1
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

    override fun onDestroy() {
        try {
            pdfRenderer?.close()
        } catch (_: Exception) {
        }
        try {
            pfd?.close()
        } catch (_: Exception) {
        }
        tempPdfFile?.delete()
        pageCache.evictAll()
        super.onDestroy()
    }

    companion object {
        fun createIntent(path: Path): Intent =
            PdfViewerActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply { extraPath = path }
    }
}
