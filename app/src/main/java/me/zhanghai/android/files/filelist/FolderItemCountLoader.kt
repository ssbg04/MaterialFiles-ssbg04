/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filelist

import android.util.LruCache
import android.widget.TextView
import java8.nio.file.Files
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.provider.cloud.CloudPath
import me.zhanghai.android.files.provider.linux.isLinuxPath

object FolderItemCountLoader {
    private const val CACHE_MAX_ENTRIES = 512
    private const val SENTINEL_UNAVAILABLE = -1

    private val cache = LruCache<String, Int>(CACHE_MAX_ENTRIES)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cloudCountSemaphore = Semaphore(3)

    /** Pure entry counter for deterministic JVM tests and consistent hidden-file rules. */
    fun countEntryNames(entryNames: Sequence<String>, showHiddenFiles: Boolean): Int =
        entryNames.count { name -> showHiddenFiles || !name.startsWith(".") }

    fun clear(textView: TextView) {
        (textView.getTag(R.id.folder_count_job_tag) as? Job)?.cancel()
        textView.setTag(R.id.folder_count_job_tag, null)
        textView.setTag(R.id.folder_count_key_tag, null)
    }

    fun bind(textView: TextView, file: FileItem, showHiddenFiles: Boolean) {
        val previousJob = textView.getTag(R.id.folder_count_job_tag) as? Job
        val isSupportedPath = file.path.isLinuxPath || file.path is CloudPath
        if (!file.attributes.isDirectory || !isSupportedPath) {
            previousJob?.cancel()
            textView.setTag(R.id.folder_count_job_tag, null)
            textView.setTag(R.id.folder_count_key_tag, null)
            textView.text = null
            return
        }

        val cacheKey = "${file.path}|$showHiddenFiles|${file.attributes.lastModifiedTime().toMillis()}"
        val cached = cache.get(cacheKey)
        if (cached != null) {
            previousJob?.cancel()
            textView.setTag(R.id.folder_count_job_tag, null)
            textView.setTag(R.id.folder_count_key_tag, cacheKey)
            applyCount(textView, cached)
            return
        }

        if (textView.getTag(R.id.folder_count_key_tag) == cacheKey && previousJob?.isActive == true) {
            return
        }

        previousJob?.cancel()
        textView.setTag(R.id.folder_count_key_tag, cacheKey)
        textView.text = null

        val path = file.path
        val isCloud = path is CloudPath
        val job = scope.launch {
            val count = if (isCloud) {
                cloudCountSemaphore.withPermit { countDirectoryItems(path, showHiddenFiles) }
            } else {
                countDirectoryItems(path, showHiddenFiles)
            }
            if (count >= 0) {
                cache.put(cacheKey, count)
            }
            val currentJob = coroutineContext[Job]
            withContext(Dispatchers.Main) {
                if (textView.getTag(R.id.folder_count_job_tag) == currentJob) {
                    textView.setTag(R.id.folder_count_job_tag, null)
                }
                if (isActive && textView.getTag(R.id.folder_count_key_tag) == cacheKey) {
                    applyCount(textView, count)
                }
            }
        }
        textView.setTag(R.id.folder_count_job_tag, job)
    }

    private fun applyCount(textView: TextView, count: Int) {
        if (count < 0) {
            textView.text = null
            return
        }
        textView.text = textView.resources.getQuantityString(
            R.plurals.file_item_directory_item_count_format,
            count,
            count
        )
    }

    private fun countDirectoryItems(path: Path, showHiddenFiles: Boolean): Int =
        try {
            if (path.isLinuxPath) {
                val names = path.toFile().list()
                if (names != null) {
                    return countEntryNames(names.asSequence(), showHiddenFiles)
                }
            }
            Files.newDirectoryStream(path).use { stream ->
                countEntryNames(
                    stream.asSequence().map { it.fileName?.toString().orEmpty() },
                    showHiddenFiles
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            SENTINEL_UNAVAILABLE
        }
}
