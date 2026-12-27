/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.recyclebin

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.provider.linux.isLinuxPath
import java.io.File
import java.util.UUID

data class RecycleBinItem(
    val id: String,
    val originalPath: String,
    val trashedName: String,
    val displayName: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val deletedAtMillis: Long
)

/**
 * Lightweight, zero-dependency Recycle Bin using atomic same-filesystem renameTo() for O(1)
 * instant trashing and restoring, backed by an atomic JSON index.
 */
class RecycleBinStore(private val rootDir: File) {
    private val itemsDir: File
        get() = File(rootDir, "items")
    private val indexFile: File
        get() = File(rootDir, "index.tsv")

    fun getTrashedFile(item: RecycleBinItem): File = File(itemsDir, item.trashedName)

    @Synchronized
    fun listItems(): List<RecycleBinItem> {
        val entries = readIndex().filter { File(itemsDir, it.trashedName).exists() }
        if (entries.size != readIndexRawCount()) {
            writeIndex(entries)
        }
        return entries.sortedByDescending { it.deletedAtMillis }
    }

    @Synchronized
    fun moveFileToTrash(source: File): RecycleBinItem? {
        if (!source.exists()) {
            return null
        }
        itemsDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val trashedName = "${id}_${source.name}"
        val dest = File(itemsDir, trashedName)
        val sizeBytes = computeSize(source)
        val isDir = source.isDirectory
        val moved = moveAtomicallyOrCopy(source, dest)
        if (!moved) {
            return null
        }
        val item = RecycleBinItem(
            id = id,
            originalPath = source.absolutePath,
            trashedName = trashedName,
            displayName = source.name,
            isDirectory = isDir,
            sizeBytes = sizeBytes,
            deletedAtMillis = System.currentTimeMillis()
        )
        val updated = readIndex() + item
        writeIndex(updated)
        return item
    }

    @Synchronized
    fun restore(item: RecycleBinItem): Boolean {
        val trashedFile = File(itemsDir, item.trashedName)
        if (!trashedFile.exists()) {
            writeIndex(readIndex().filterNot { it.id == item.id })
            return false
        }
        val target = resolveUniqueTarget(File(item.originalPath))
        target.parentFile?.mkdirs()
        val restored = moveAtomicallyOrCopy(trashedFile, target)
        if (restored) {
            writeIndex(readIndex().filterNot { it.id == item.id })
        }
        return restored
    }

    @Synchronized
    fun deletePermanently(item: RecycleBinItem): Boolean {
        val trashedFile = File(itemsDir, item.trashedName)
        val deleted = !trashedFile.exists() || trashedFile.deleteRecursively()
        if (deleted) {
            writeIndex(readIndex().filterNot { it.id == item.id })
        }
        return deleted
    }

    @Synchronized
    fun emptyTrash(): Int {
        val current = readIndex()
        var count = 0
        for (item in current) {
            val f = File(itemsDir, item.trashedName)
            if (!f.exists() || f.deleteRecursively()) {
                count++
            }
        }
        writeIndex(emptyList())
        return count
    }

    @Synchronized
    fun purgeOlderThan(maxAgeMillis: Long, nowMillis: Long = System.currentTimeMillis()): Int {
        if (maxAgeMillis <= 0L) return 0
        val current = readIndex()
        val keep = ArrayList<RecycleBinItem>(current.size)
        var purged = 0
        for (item in current) {
            if (nowMillis - item.deletedAtMillis >= maxAgeMillis) {
                val f = File(itemsDir, item.trashedName)
                if (!f.exists() || f.deleteRecursively()) {
                    purged++
                }
            } else {
                keep.add(item)
            }
        }
        if (purged > 0) {
            writeIndex(keep)
        }
        return purged
    }

    private fun resolveUniqueTarget(desired: File): File {
        if (!desired.exists()) return desired
        val parent = desired.parentFile ?: return desired
        val name = desired.name
        val dotIndex = name.lastIndexOf('.')
        val base = if (dotIndex > 0) name.substring(0, dotIndex) else name
        val ext = if (dotIndex > 0) name.substring(dotIndex) else ""
        var counter = 1
        while (true) {
            val candidate = File(parent, "$base ($counter)$ext")
            if (!candidate.exists()) return candidate
            counter++
        }
    }

    private fun moveAtomicallyOrCopy(source: File, dest: File): Boolean {
        if (source.renameTo(dest)) {
            return true
        }
        return try {
            if (source.isDirectory) {
                source.copyRecursively(dest, overwrite = true) && source.deleteRecursively()
            } else {
                source.copyTo(dest, overwrite = true)
                source.delete()
            }
        } catch (_: Exception) {
            dest.deleteRecursively()
            false
        }
    }

    private fun computeSize(file: File): Long =
        if (file.isFile) {
            file.length()
        } else {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }

    private fun readIndexRawCount(): Int {
        if (!indexFile.exists()) return 0
        return try {
            indexFile.readLines().count { it.isNotBlank() }
        } catch (_: Exception) {
            0
        }
    }

    private fun readIndex(): List<RecycleBinItem> {
        if (!indexFile.exists()) return emptyList()
        return try {
            indexFile.readLines()
                .asSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 7) return@mapNotNull null
                    RecycleBinItem(
                        id = unescape(parts[0]),
                        originalPath = unescape(parts[1]),
                        trashedName = unescape(parts[2]),
                        displayName = unescape(parts[3]),
                        isDirectory = parts[4] == "1",
                        sizeBytes = parts[5].toLongOrNull() ?: 0L,
                        deletedAtMillis = parts[6].toLongOrNull() ?: 0L
                    )
                }
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeIndex(items: List<RecycleBinItem>) {
        rootDir.mkdirs()
        val content = buildString {
            for (item in items) {
                append(escape(item.id)).append('\t')
                append(escape(item.originalPath)).append('\t')
                append(escape(item.trashedName)).append('\t')
                append(escape(item.displayName)).append('\t')
                append(if (item.isDirectory) "1" else "0").append('\t')
                append(item.sizeBytes).append('\t')
                append(item.deletedAtMillis).append('\n')
            }
        }
        val tmp = File(rootDir, "index.tsv.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(content)
            tmp.delete()
        }
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unescape(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (value[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    '\\' -> sb.append('\\')
                    else -> sb.append(value[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}

object RecycleBinManager {
    private val store: RecycleBinStore by lazy {
        val baseDir = application.getExternalFilesDir(null) ?: application.filesDir
        RecycleBinStore(File(baseDir, "recycle_bin"))
    }

    private val _itemCountLiveData = MutableLiveData<Int>(0)
    val itemCountLiveData: LiveData<Int> = _itemCountLiveData

    fun refreshCount() {
        _itemCountLiveData.postValue(store.listItems().size)
    }

    fun getTrashedFile(item: RecycleBinItem): File = store.getTrashedFile(item)

    fun listItems(): List<RecycleBinItem> {
        val items = store.listItems()
        _itemCountLiveData.postValue(items.size)
        return items
    }

    /**
     * Moves local paths into the Recycle Bin. Returns any paths that could not be trashed locally
     * (e.g. remote SMB/Cloud paths) so the caller can permanently delete them via FileJobService.
     */
    fun moveToTrash(paths: List<Path>): List<Path> {
        val fallbackPaths = mutableListOf<Path>()
        for (path in paths) {
            if (!path.isLinuxPath) {
                fallbackPaths.add(path)
                continue
            }
            val trashed = store.moveFileToTrash(path.toFile())
            if (trashed == null) {
                fallbackPaths.add(path)
            }
        }
        refreshCount()
        return fallbackPaths
    }

    fun restore(item: RecycleBinItem): Boolean {
        val ok = store.restore(item)
        refreshCount()
        return ok
    }

    fun deletePermanently(item: RecycleBinItem): Boolean {
        val ok = store.deletePermanently(item)
        refreshCount()
        return ok
    }

    fun emptyTrash(): Int {
        val count = store.emptyTrash()
        refreshCount()
        return count
    }

    fun getAutoExpireDays(): Int =
        try {
            defaultSharedPreferences.getInt(PREF_AUTO_EXPIRE_DAYS, 30)
        } catch (_: Exception) {
            30
        }

    fun setAutoExpireDays(days: Int) {
        defaultSharedPreferences.edit().putInt(PREF_AUTO_EXPIRE_DAYS, days).apply()
        purgeExpiredIfNeeded()
    }

    fun purgeExpiredIfNeeded() {
        val days = getAutoExpireDays()
        if (days > 0) {
            store.purgeOlderThan(days * 24L * 60L * 60L * 1000L)
        }
        refreshCount()
    }

    private const val PREF_AUTO_EXPIRE_DAYS = "pref_recycle_bin_auto_expire_days"

    fun getSummaryCount(context: Context): String {
        val count = _itemCountLiveData.value ?: 0
        return context.resources.getQuantityString(
            me.zhanghai.android.files.R.plurals.recycle_bin_item_count_format,
            count,
            count
        )
    }
}
