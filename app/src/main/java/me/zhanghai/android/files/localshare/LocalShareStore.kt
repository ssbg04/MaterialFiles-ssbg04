/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import me.zhanghai.android.files.app.application
import java.io.File
import java.util.UUID

/**
 * Pure-Kotlin TSV store for local share links and comments (zero Android stubs, JVM testable).
 */
class LocalShareStore(private val rootDir: File) {
    private val linksFile: File
        get() = File(rootDir, "links.tsv")
    private val commentsDir: File
        get() = File(rootDir, "comments")

    @Synchronized
    fun listLinks(nowMillis: Long = System.currentTimeMillis()): List<LocalShareLink> {
        val all = readLinks()
        val active = all.filter { !LocalShareSecurity.isExpired(it, nowMillis) }
        if (active.size != all.size) {
            writeLinks(active)
        }
        return active.sortedByDescending { it.createdAtMillis }
    }

    @Synchronized
    fun getByToken(token: String, nowMillis: Long = System.currentTimeMillis()): LocalShareLink? =
        readLinks().firstOrNull { it.token == token }?.takeIf {
            !LocalShareSecurity.isExpired(it, nowMillis)
        }

    @Synchronized
    fun getByTargetPath(targetPath: String, nowMillis: Long = System.currentTimeMillis()): LocalShareLink? =
        listLinks(nowMillis).firstOrNull { it.targetPath == targetPath }

    @Synchronized
    fun upsert(link: LocalShareLink) {
        val updated = readLinks().filterNot { it.token == link.token } + link
        writeLinks(updated)
    }

    @Synchronized
    fun recordView(token: String) {
        val all = readLinks()
        val target = all.firstOrNull { it.token == token } ?: return
        writeLinks(all.map { if (it.token == token) target.copy(viewCount = target.viewCount + 1) else it })
    }

    @Synchronized
    fun recordDownload(token: String) {
        val all = readLinks()
        val target = all.firstOrNull { it.token == token } ?: return
        writeLinks(all.map { if (it.token == token) target.copy(downloadCount = target.downloadCount + 1) else it })
    }

    @Synchronized
    fun revoke(token: String): Boolean {
        val all = readLinks()
        val remaining = all.filterNot { it.token == token }
        if (remaining.size == all.size) return false
        writeLinks(remaining)
        File(commentsDir, "$token.tsv").delete()
        return true
    }

    @Synchronized
    fun listComments(token: String): List<LocalShareComment> {
        val file = File(commentsDir, "$token.tsv")
        if (!file.exists()) return emptyList()
        return try {
            file.readLines()
                .asSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val p = line.split('\t')
                    if (p.size < 4) return@mapNotNull null
                    LocalShareComment(
                        id = unescape(p[0]),
                        author = unescape(p[1]),
                        text = unescape(p[2]),
                        createdAtMillis = p[3].toLongOrNull() ?: 0L
                    )
                }
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun addComment(token: String, author: String, text: String): LocalShareComment {
        val comment = LocalShareComment(
            id = UUID.randomUUID().toString(),
            author = author.trim().ifEmpty { "Guest" }.take(40),
            text = text.trim().take(500),
            createdAtMillis = System.currentTimeMillis()
        )
        commentsDir.mkdirs()
        val file = File(commentsDir, "$token.tsv")
        val existing = listComments(token) + comment
        val content = buildString {
            for (c in existing) {
                append(escape(c.id)).append('\t')
                append(escape(c.author)).append('\t')
                append(escape(c.text)).append('\t')
                append(c.createdAtMillis).append('\n')
            }
        }
        file.writeText(content)
        return comment
    }

    private fun readLinks(): List<LocalShareLink> {
        if (!linksFile.exists()) return emptyList()
        return try {
            linksFile.readLines()
                .asSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val p = line.split('\t')
                    if (p.size < 11) return@mapNotNull null
                    LocalShareLink(
                        token = unescape(p[0]),
                        hostKey = unescape(p[1]),
                        targetPath = unescape(p[2]),
                        displayName = unescape(p[3]),
                        isDirectory = p[4] == "1",
                        role = LocalShareRole.entries.firstOrNull { it.name == p[5] }
                            ?: LocalShareRole.VIEWER,
                        access = LocalShareAccess.entries.firstOrNull { it.name == p[6] }
                            ?: LocalShareAccess.ANYONE_WITH_LINK,
                        pin = unescape(p[7]),
                        expiresAtMillis = p[8].toLongOrNull() ?: 0L,
                        createdAtMillis = p[9].toLongOrNull() ?: 0L,
                        publicRelayEnabled = p[10] == "1",
                        viewCount = p.getOrNull(11)?.toIntOrNull() ?: 0,
                        downloadCount = p.getOrNull(12)?.toIntOrNull() ?: 0,
                        maxDownloads = p.getOrNull(13)?.toIntOrNull() ?: 0
                    )
                }
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeLinks(links: List<LocalShareLink>) {
        rootDir.mkdirs()
        val content = buildString {
            for (l in links) {
                append(escape(l.token)).append('\t')
                append(escape(l.hostKey)).append('\t')
                append(escape(l.targetPath)).append('\t')
                append(escape(l.displayName)).append('\t')
                append(if (l.isDirectory) "1" else "0").append('\t')
                append(l.role.name).append('\t')
                append(l.access.name).append('\t')
                append(escape(l.pin)).append('\t')
                append(l.expiresAtMillis).append('\t')
                append(l.createdAtMillis).append('\t')
                append(if (l.publicRelayEnabled) "1" else "0").append('\t')
                append(l.viewCount).append('\t')
                append(l.downloadCount).append('\t')
                append(l.maxDownloads).append('\n')
            }
        }
        val tmp = File(rootDir, "links.tsv.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(linksFile)) {
            linksFile.writeText(content)
            tmp.delete()
        }
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    '\\' -> sb.append('\\')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString()
    }
}

object LocalShareManager {
    private val store: LocalShareStore by lazy {
        LocalShareStore(File(application.filesDir, "local_shares"))
    }

    private val _linksLiveData = MutableLiveData<List<LocalShareLink>>(emptyList())
    val linksLiveData: LiveData<List<LocalShareLink>> = _linksLiveData

    fun listLinks(): List<LocalShareLink> = store.listLinks().also { _linksLiveData.postValue(it) }

    fun getByToken(token: String): LocalShareLink? = store.getByToken(token)

    fun getOrCreateDefaultLink(file: File): LocalShareLink {
        store.getByTargetPath(file.absolutePath)?.let { return it }
        val now = System.currentTimeMillis()
        val link = LocalShareLink(
            token = LocalShareSecurity.generateToken(),
            hostKey = LocalShareSecurity.generateToken(24),
            targetPath = file.absolutePath,
            displayName = file.name.ifEmpty { file.absolutePath },
            isDirectory = file.isDirectory,
            role = LocalShareRole.VIEWER,
            access = LocalShareAccess.ANYONE_WITH_LINK,
            pin = LocalShareSecurity.generatePin(),
            expiresAtMillis = now + 24L * 60L * 60L * 1000L,
            createdAtMillis = now,
            publicRelayEnabled = LocalShareService.getRelayBaseUrl().isNotEmpty()
        )
        store.upsert(link)
        _linksLiveData.postValue(store.listLinks())
        return link
    }

    fun saveLink(link: LocalShareLink) {
        store.upsert(link)
        _linksLiveData.postValue(store.listLinks())
    }

    fun revoke(token: String) {
        store.revoke(token)
        _linksLiveData.postValue(store.listLinks())
    }

    fun listComments(token: String): List<LocalShareComment> = store.listComments(token)

    fun addComment(token: String, author: String, text: String): LocalShareComment =
        store.addComment(token, author, text)

    fun revokeAll() {
        for (link in store.listLinks()) {
            store.revoke(link.token)
        }
        _linksLiveData.postValue(emptyList())
    }

    fun getSummaryCount(context: android.content.Context): String {
        val count = _linksLiveData.value?.size ?: store.listLinks().size
        return context.resources.getQuantityString(
            me.zhanghai.android.files.R.plurals.shared_links_count_format,
            count,
            count
        )
    }

    internal fun getStore(): LocalShareStore = store
}
