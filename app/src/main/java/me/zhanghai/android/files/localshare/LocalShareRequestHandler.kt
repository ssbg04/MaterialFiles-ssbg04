/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.localshare

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class SimpleHttpRequest(
    val method: String,
    val path: String,
    val query: String,
    val headers: Map<String, String>,
    val body: ByteArray
)

data class SimpleHttpResponse(
    val status: Int,
    val headers: Map<String, String> = mapOf("Content-Type" to "text/html; charset=utf-8"),
    val body: ByteArray,
    val bodyFile: File? = null,
    val bodyRange: LongRange? = null
) {
    companion object {
        fun html(status: Int, html: String, extraHeaders: Map<String, String> = emptyMap()): SimpleHttpResponse =
            SimpleHttpResponse(
                status = status,
                headers = mapOf("Content-Type" to "text/html; charset=utf-8") + extraHeaders,
                body = html.toByteArray(Charsets.UTF_8)
            )

        fun redirect(location: String, extraHeaders: Map<String, String> = emptyMap()): SimpleHttpResponse =
            SimpleHttpResponse(
                status = 303,
                headers = mapOf("Location" to location) + extraHeaders,
                body = ByteArray(0)
            )

        fun text(status: Int, text: String): SimpleHttpResponse =
            SimpleHttpResponse(
                status = status,
                headers = mapOf("Content-Type" to "text/plain; charset=utf-8"),
                body = text.toByteArray(Charsets.UTF_8)
            )
    }
}

fun interface ThumbnailProvider {
    fun getThumbnailJpeg(file: File, isVideo: Boolean): ByteArray?
}

/**
 * Shared HTTP request router used identically by both the LAN ServerSocket and the Cloudflare
 * Worker Durable Object WebSocket tunnel. Enforces expiry, Restricted PIN, roles, path jail,
 * pagination, thumbnails, photo/video/music/document/text viewers, and HTTP Range (206).
 */
class LocalShareRequestHandler(
    private val store: LocalShareStore,
    private val thumbnailProvider: ThumbnailProvider? = null
) {
    fun handle(
        request: SimpleHttpRequest,
        nowMillis: Long = System.currentTimeMillis(),
        maxRangeChunkBytes: Long = Long.MAX_VALUE
    ): SimpleHttpResponse {
        return try {
            handleInternal(request, nowMillis, maxRangeChunkBytes)
        } catch (e: Exception) {
            SimpleHttpResponse.text(500, "Internal error: ${e.message ?: "unknown"}")
        }
    }

    private fun handleInternal(
        request: SimpleHttpRequest,
        nowMillis: Long,
        maxRangeChunkBytes: Long
    ): SimpleHttpResponse {
        val segments = request.path.trim('/').split('/')
        if (segments.size < 2 || segments[0] != "s") {
            return SimpleHttpResponse.text(404, "Not found")
        }
        val token = segments[1]
        val action = segments.getOrNull(2).orEmpty()
        val link = store.getByToken(token, nowMillis)
            ?: return SimpleHttpResponse.html(
                410,
                pageShell("Link Expired", "<div class='card'><h2>This share link has expired or been revoked.</h2></div>")
            )

        val rootFile = File(link.targetPath)
        if (!rootFile.exists()) {
            return SimpleHttpResponse.text(404, "Shared item no longer exists")
        }

        val queryParams = parseQuery(request.query)

        // Handle PIN unlock endpoint for Restricted links.
        if (action == "unlock" && request.method.equals("POST", ignoreCase = true)) {
            val form = parseQuery(request.body.toString(Charsets.UTF_8))
            val enteredPin = form["pin"].orEmpty().trim()
            return if (enteredPin == link.pin) {
                val cookieVal = LocalShareSecurity.computeSessionToken(link.token, link.pin)
                SimpleHttpResponse.redirect(
                    "/s/$token",
                    mapOf("Set-Cookie" to "mf_share_$token=$cookieVal; Path=/s/$token; HttpOnly; SameSite=Lax")
                )
            } else {
                SimpleHttpResponse.html(401, renderPinPage(link, invalid = true))
            }
        }

        // Enforce Restricted access gate.
        if (link.access == LocalShareAccess.RESTRICTED && !hasValidPinCookie(request.headers, link)) {
            return SimpleHttpResponse.html(401, renderPinPage(link, invalid = false))
        }

        val relPath = queryParams["p"].orEmpty()
        val page = (queryParams["page"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
        return when (action) {
            "" -> {
                store.recordView(link.token)
                renderMainPage(link, rootFile, relPath, page)
            }
            "raw" -> {
                if (isInitialDownloadRequest(request.headers)) {
                    store.recordDownload(link.token)
                }
                handleFileResponse(request, rootFile, relPath, inline = false, maxRangeChunkBytes)
            }
            "zip" -> {
                if (isInitialDownloadRequest(request.headers)) {
                    store.recordDownload(link.token)
                }
                handleFolderZip(request, link, rootFile, relPath, maxRangeChunkBytes)
            }
            "view" -> handleFileResponse(request, rootFile, relPath, inline = true, maxRangeChunkBytes)
            "text" -> handleTextPreview(rootFile, relPath)
            "thumb" -> handleThumbnail(rootFile, relPath)
            "comment" -> handleComment(request, link)
            "upload" -> handleUpload(request, link, rootFile, relPath)
            "delete" -> handleDelete(request, link, rootFile)
            else -> SimpleHttpResponse.text(404, "Unknown action")
        }
    }

    private fun hasValidPinCookie(headers: Map<String, String>, link: LocalShareLink): Boolean {
        val cookieHeader = headers.entries.firstOrNull { it.key.equals("cookie", ignoreCase = true) }?.value
            ?: return false
        val expected = "mf_share_${link.token}=${LocalShareSecurity.computeSessionToken(link.token, link.pin)}"
        return cookieHeader.split(';').any { it.trim() == expected }
    }

    private fun handleTextPreview(rootFile: File, relPath: String): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists() || !target.isFile) {
            return SimpleHttpResponse.text(404, "File not found")
        }
        val total = target.length()
        val toRead = total.coerceAtMost(MAX_TEXT_PREVIEW_BYTES.toLong()).toInt()
        val buf = ByteArray(toRead)
        var read = 0
        FileInputStream(target).use { fis ->
            while (read < toRead) {
                val n = fis.read(buf, read, toRead - read)
                if (n <= 0) break
                read += n
            }
        }
        val text = String(buf, 0, read, Charsets.UTF_8) +
            if (total > MAX_TEXT_PREVIEW_BYTES) {
                "\n\n… [Truncated at ${MAX_TEXT_PREVIEW_BYTES / 1024} KB — Download for full file]"
            } else {
                ""
            }
        return SimpleHttpResponse.text(200, text)
    }

    private fun isInitialDownloadRequest(headers: Map<String, String>): Boolean {
        val range = headers.entries.firstOrNull { it.key.equals("range", ignoreCase = true) }?.value?.trim()
            ?: return true
        return range.startsWith("bytes=0-", ignoreCase = true)
    }

    private fun handleFolderZip(
        request: SimpleHttpRequest,
        link: LocalShareLink,
        rootFile: File,
        relPath: String,
        maxRangeChunkBytes: Long
    ): SimpleHttpResponse {
        val target = if (rootFile.isDirectory) {
            LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        } else {
            null
        }
        if (target == null || !target.exists() || !target.isDirectory) {
            return SimpleHttpResponse.text(400, "Target is not a directory")
        }
        val zipCacheDir = File(System.getProperty("java.io.tmpdir"), "filetalino_share_zips").apply { mkdirs() }
        val safeBase = target.name.ifEmpty { link.displayName }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val zipFile = File(zipCacheDir, "${link.token}_${safeBase}.zip")
        val latestMod = target.lastModified()
        if (!zipFile.exists() || zipFile.lastModified() < latestMod) {
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                addDirToZip(target, target, zos)
            }
        }
        return handleFileResponse(
            request = request,
            rootFile = zipFile,
            relPath = "",
            inline = false,
            maxRangeChunkBytes = maxRangeChunkBytes,
            overrideDownloadName = "$safeBase.zip"
        )
    }

    private fun addDirToZip(baseDir: File, current: File, zos: ZipOutputStream) {
        val children = current.listFiles().orEmpty()
        val buf = ByteArray(32 * 1024)
        for (child in children) {
            val rel = child.relativeTo(baseDir).invariantSeparatorsPath
            if (child.isDirectory) {
                addDirToZip(baseDir, child, zos)
            } else if (child.isFile) {
                zos.putNextEntry(ZipEntry(rel))
                FileInputStream(child).use { fis ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        zos.write(buf, 0, n)
                    }
                }
                zos.closeEntry()
            }
        }
    }

    private fun handleFileResponse(
        request: SimpleHttpRequest,
        rootFile: File,
        relPath: String,
        inline: Boolean,
        maxRangeChunkBytes: Long,
        overrideDownloadName: String? = null
    ): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists() || !target.isFile) {
            return SimpleHttpResponse.text(404, "File not found")
        }
        val totalLength = target.length()
        val downloadName = overrideDownloadName ?: target.name
        val mime = guessMimeType(downloadName)
        val safeName = downloadName.replace("\"", "_")
        val disposition = if (inline) "inline; filename=\"$safeName\"" else "attachment; filename=\"$safeName\""

        val rangeHeader = request.headers.entries
            .firstOrNull { it.key.equals("range", ignoreCase = true) }
            ?.value?.trim()

        if (rangeHeader != null && totalLength > 0L) {
            val parsed = parseByteRange(rangeHeader, totalLength, maxRangeChunkBytes)
                ?: return SimpleHttpResponse(
                    status = 416,
                    headers = mapOf(
                        "Content-Type" to "text/plain; charset=utf-8",
                        "Content-Range" to "bytes */$totalLength"
                    ),
                    body = "Requested Range Not Satisfiable".toByteArray(Charsets.UTF_8)
                )
            val chunkLength = parsed.last - parsed.first + 1L
            return SimpleHttpResponse(
                status = 206,
                headers = mapOf(
                    "Content-Type" to mime,
                    "Content-Disposition" to disposition,
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes ${parsed.first}-${parsed.last}/$totalLength",
                    "Content-Length" to chunkLength.toString()
                ),
                body = ByteArray(0),
                bodyFile = target,
                bodyRange = parsed
            )
        }

        // For any file larger than a chunk-capped relay without a Range header, return initial 206 slice
        // so both browser media players and the Cloudflare Worker streaming downloader can fetch chunks.
        if (totalLength > maxRangeChunkBytes && maxRangeChunkBytes in 1L until Long.MAX_VALUE) {
            val end = (maxRangeChunkBytes - 1L).coerceAtMost(totalLength - 1L)
            return SimpleHttpResponse(
                status = 206,
                headers = mapOf(
                    "Content-Type" to mime,
                    "Content-Disposition" to disposition,
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes 0-$end/$totalLength",
                    "Content-Length" to (end + 1L).toString()
                ),
                body = ByteArray(0),
                bodyFile = target,
                bodyRange = 0L..end
            )
        }

        return SimpleHttpResponse(
            status = 200,
            headers = mapOf(
                "Content-Type" to mime,
                "Content-Disposition" to disposition,
                "Accept-Ranges" to "bytes",
                "Content-Length" to totalLength.toString()
            ),
            body = ByteArray(0),
            bodyFile = target
        )
    }

    private fun handleThumbnail(rootFile: File, relPath: String): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists() || !target.isFile) {
            return SimpleHttpResponse.text(404, "File not found")
        }
        val isImage = isImageFile(target.name)
        val isVideo = isVideoFile(target.name)
        if (!isImage && !isVideo) {
            return SimpleHttpResponse.text(404, "No thumbnail available")
        }
        val thumbBytes = try {
            thumbnailProvider?.getThumbnailJpeg(target, isVideo)
        } catch (_: Exception) {
            null
        }
        if (thumbBytes != null && thumbBytes.isNotEmpty()) {
            return SimpleHttpResponse(
                status = 200,
                headers = mapOf(
                    "Content-Type" to "image/jpeg",
                    "Cache-Control" to "private, max-age=300",
                    "Content-Length" to thumbBytes.size.toString()
                ),
                body = thumbBytes
            )
        }
        if (isImage && target.length() <= 2 * 1024 * 1024L) {
            return SimpleHttpResponse(
                status = 200,
                headers = mapOf(
                    "Content-Type" to guessMimeType(target.name),
                    "Cache-Control" to "private, max-age=300",
                    "Content-Length" to target.length().toString()
                ),
                body = ByteArray(0),
                bodyFile = target
            )
        }
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="160" height="120" viewBox="0 0 160 120"><rect width="160" height="120" rx="12" fill="#1e293b"/><polygon points="66,42 106,60 66,78" fill="#93c5fd"/></svg>"""
        val svgBytes = svg.toByteArray(Charsets.UTF_8)
        return SimpleHttpResponse(
            status = 200,
            headers = mapOf(
                "Content-Type" to "image/svg+xml",
                "Cache-Control" to "private, max-age=60",
                "Content-Length" to svgBytes.size.toString()
            ),
            body = svgBytes
        )
    }

    private fun parseByteRange(header: String, totalLength: Long, maxChunkBytes: Long): LongRange? {
        if (!header.startsWith("bytes=", ignoreCase = true) || totalLength <= 0L) return null
        val spec = header.substringAfter('=').substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        val start: Long
        var end: Long
        if (startPart.isEmpty()) {
            val suffix = endPart.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            start = (totalLength - suffix).coerceAtLeast(0L)
            end = totalLength - 1L
        } else {
            start = startPart.toLongOrNull() ?: return null
            if (start < 0L || start >= totalLength) return null
            end = if (endPart.isEmpty()) {
                totalLength - 1L
            } else {
                (endPart.toLongOrNull() ?: return null).coerceAtMost(totalLength - 1L)
            }
            if (end < start) return null
        }
        if (maxChunkBytes in 1L until Long.MAX_VALUE) {
            val maxEnd = start + maxChunkBytes - 1L
            if (end > maxEnd) {
                end = maxEnd.coerceAtMost(totalLength - 1L)
            }
        }
        return start..end
    }

    private fun handleComment(request: SimpleHttpRequest, link: LocalShareLink): SimpleHttpResponse {
        if (!request.method.equals("POST", ignoreCase = true)) {
            return SimpleHttpResponse.text(405, "Method not allowed")
        }
        if (!LocalShareSecurity.canPerform(link.role, ShareAction.COMMENT)) {
            return SimpleHttpResponse.text(403, "Viewer role cannot comment")
        }
        val form = parseQuery(request.body.toString(Charsets.UTF_8))
        val text = form["text"].orEmpty().trim()
        val author = form["author"].orEmpty().trim().ifEmpty { "Guest" }
        if (text.isNotEmpty()) {
            store.addComment(link.token, author, text)
        }
        return SimpleHttpResponse.redirect("/s/${link.token}")
    }

    private fun handleUpload(
        request: SimpleHttpRequest,
        link: LocalShareLink,
        rootFile: File,
        relDir: String
    ): SimpleHttpResponse {
        if (!request.method.equals("POST", ignoreCase = true)) {
            return SimpleHttpResponse.text(405, "Method not allowed")
        }
        if (!LocalShareSecurity.canPerform(link.role, ShareAction.EDIT)) {
            return SimpleHttpResponse.text(403, "Editor role required to upload")
        }
        if (!rootFile.isDirectory) {
            return SimpleHttpResponse.text(400, "Target is not a directory")
        }
        val dir = LocalShareSecurity.resolveSafeChild(rootFile, relDir)
            ?: return SimpleHttpResponse.text(403, "Invalid path")
        val rawName = request.headers.entries
            .firstOrNull { it.key.equals("x-filename", ignoreCase = true) }
            ?.value?.trim().orEmpty()
        val safeFileName = File(rawName).name.ifEmpty { "upload_${System.currentTimeMillis()}.bin" }
        val dest = LocalShareSecurity.resolveSafeChild(dir, safeFileName)
            ?: return SimpleHttpResponse.text(403, "Invalid filename")
        dest.writeBytes(request.body)
        return SimpleHttpResponse.text(200, "Uploaded $safeFileName")
    }

    private fun handleDelete(
        request: SimpleHttpRequest,
        link: LocalShareLink,
        rootFile: File
    ): SimpleHttpResponse {
        if (!request.method.equals("POST", ignoreCase = true)) {
            return SimpleHttpResponse.text(405, "Method not allowed")
        }
        if (!LocalShareSecurity.canPerform(link.role, ShareAction.EDIT)) {
            return SimpleHttpResponse.text(403, "Editor role required to delete")
        }
        val form = parseQuery(request.body.toString(Charsets.UTF_8))
        val relPath = form["p"].orEmpty()
        if (relPath.isBlank()) {
            return SimpleHttpResponse.text(400, "Cannot delete root")
        }
        val target = LocalShareSecurity.resolveSafeChild(rootFile, relPath)
            ?: return SimpleHttpResponse.text(403, "Invalid path")
        if (target.canonicalPath != rootFile.canonicalPath) {
            target.deleteRecursively()
        }
        return SimpleHttpResponse.redirect("/s/${link.token}")
    }

    private fun renderPinPage(link: LocalShareLink, invalid: Boolean): String {
        val err = if (invalid) "<p style='color:#f87171;font-size:13px;margin:8px 0'>Incorrect PIN. Try again.</p>" else ""
        return pageShell(
            "Restricted Share",
            """
            <div class='card pin-card'>
              <span class='badge'>Restricted • PIN Required</span>
              <h2 style='margin:10px 0 6px'>${escapeHtml(link.displayName)}</h2>
              <p class='meta'>Enter the 6-digit PIN from the host phone to unlock this link.</p>
              $err
              <form method='POST' action='/s/${link.token}/unlock' class='pin-form'>
                <input name='pin' type='password' inputmode='numeric' maxlength='6' placeholder='••••••' class='pin-input' required autofocus />
                <button type='submit' class='btn'>Unlock</button>
              </form>
            </div>
            """.trimIndent()
        )
    }

    private fun renderMainPage(
        link: LocalShareLink,
        rootFile: File,
        relPath: String,
        requestedPage: Int
    ): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists()) {
            return SimpleHttpResponse.text(404, "Path not found")
        }
        val canComment = LocalShareSecurity.canPerform(link.role, ShareAction.COMMENT)
        val canEdit = LocalShareSecurity.canPerform(link.role, ShareAction.EDIT)

        val body = buildString {
            append("<div class='card'>")
            append("<div class='title-row'><h2>").append(escapeHtml(link.displayName)).append("</h2>")
            append("<div><span class='badge'>").append(link.role.name).append("</span>")
            if (target.isDirectory) {
                val zipHref = if (relPath.isEmpty()) {
                    "/s/${link.token}/zip"
                } else {
                    "/s/${link.token}/zip?p=${URLEncoder.encode(relPath, "UTF-8")}"
                }
                append(" <a class='sm-btn' style='margin-left:6px' href='").append(zipHref)
                    .append("'>Download ZIP</a>")
            }
            append("</div></div>")

            if (target.isFile) {
                val viewUrl = "/s/${link.token}/view"
                val rawUrl = "/s/${link.token}/raw"
                val thumbUrl = "/s/${link.token}/thumb"
                val textUrl = "/s/${link.token}/text"
                when {
                    isImageFile(target.name) -> {
                        append("<div class='preview-box'>")
                        append("<img class='photo-preview' src='").append(viewUrl)
                            .append("' alt='").append(escapeHtml(target.name))
                            .append("' onclick=\"openMedia('image','").append(viewUrl)
                            .append("','").append(rawUrl)
                            .append("','").append(escapeJs(target.name)).append("')\"/>")
                        append("</div>")
                    }
                    isVideoFile(target.name) -> {
                        append("<div class='preview-box'>")
                        append("<video class='video-player' controls playsinline preload='metadata' poster='")
                            .append(thumbUrl).append("' src='").append(viewUrl).append("'></video>")
                        append("</div>")
                    }
                    isAudioFile(target.name) -> {
                        append("<div class='preview-box audio-box'>")
                        append("<div class='audio-icon'>").append(fileTypeSvg("music")).append("</div>")
                        append("<audio class='audio-player' controls preload='metadata' src='")
                            .append(viewUrl).append("'></audio>")
                        append("</div>")
                    }
                    isPdfFile(target.name) -> {
                        append("<div class='preview-box'>")
                        append("<iframe class='doc-frame' src='").append(viewUrl).append("'></iframe>")
                        append("</div>")
                    }
                    isTextFile(target.name) -> {
                        val preview = readInlineTextSnippet(target)
                        append("<pre class='text-viewer'>").append(escapeHtml(preview)).append("</pre>")
                    }
                    else -> {
                        append("<div class='preview-box file-hero'>")
                        append(fileTypeSvg(fileCategory(target.name)))
                        append("<span class='meta'>").append(fileCategoryLabel(target.name)).append("</span>")
                        append("</div>")
                    }
                }
                append("<p class='meta'>Size: ").append(formatSize(target.length())).append("</p>")
                append("<a class='btn' href='").append(rawUrl).append("'>Download</a>")
                if (isTextFile(target.name)) {
                    append(" <a class='sm-btn' style='padding:10px 14px;margin-left:6px' href='")
                        .append(textUrl).append("' target='_blank'>Raw text</a>")
                }
            } else {
                // Clickable breadcrumb trail + search filter + List/Grid toggle
                append("<div class='crumbs'><a href='").append(buildFolderUrl(link.token, "", 1))
                    .append("'>").append(escapeHtml(link.displayName)).append("</a>")
                if (relPath.isNotEmpty()) {
                    var acc = ""
                    for (seg in relPath.split('/').filter { it.isNotEmpty() }) {
                        acc = if (acc.isEmpty()) seg else "$acc/$seg"
                        append(" <span class='crumb-sep'>›</span> <a href='")
                            .append(buildFolderUrl(link.token, acc, 1)).append("'>")
                            .append(escapeHtml(seg)).append("</a>")
                    }
                }
                append("</div>")

                append(
                    """
                    <div class='toolbar-row'>
                      <input id='filterInput' class='filter-input' type='search' placeholder='Filter files…' oninput='filterItems(this.value)' />
                      <div class='view-toggle'>
                        <button type='button' id='btnList' class='view-btn' onclick="setViewMode('list')">List</button>
                        <button type='button' id='btnGrid' class='view-btn' onclick="setViewMode('grid')">Grid</button>
                      </div>
                    </div>
                    """.trimIndent()
                )

                val allChildren = target.listFiles()?.sortedWith(
                    compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })
                ).orEmpty()
                val totalItems = allChildren.size
                val totalPages = ((totalItems + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
                val page = requestedPage.coerceIn(1, totalPages)
                val fromIdx = (page - 1) * PAGE_SIZE
                val toIdx = (fromIdx + PAGE_SIZE).coerceAtMost(totalItems)
                val pageChildren = if (fromIdx < toIdx) allChildren.subList(fromIdx, toIdx) else emptyList()

                if (totalPages > 1) {
                    append("<div class='pager-meta'>Showing ").append(fromIdx + 1).append("–")
                        .append(toIdx).append(" of ").append(totalItems).append(" items</div>")
                }

                append("<ul id='fileList' class='list'>")
                for (child in pageChildren) {
                    val childRel = if (relPath.isEmpty()) child.name else "$relPath/${child.name}"
                    val enc = URLEncoder.encode(childRel, "UTF-8")
                    val rawUrl = "/s/${link.token}/raw?p=$enc"
                    val viewUrl = "/s/${link.token}/view?p=$enc"
                    val thumbUrl = "/s/${link.token}/thumb?p=$enc"
                    val textUrl = "/s/${link.token}/text?p=$enc"
                    val nameJs = escapeJs(child.name)

                    append("<li data-name='").append(escapeHtml(child.name.lowercase(Locale.ROOT))).append("'><div class='item-left'>")
                    when {
                        child.isDirectory -> {
                            append("<span class='thumb-box icon-box'>").append(fileTypeSvg("folder")).append("</span>")
                            append("<div class='item-meta'><a class='item-name' href='")
                                .append(buildFolderUrl(link.token, childRel, 1))
                                .append("'>").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>Folder</span></div>")
                        }
                        isImageFile(child.name) -> {
                            append("<div class='thumb-box' onclick=\"openMedia('image','").append(viewUrl)
                                .append("','").append(rawUrl).append("','").append(nameJs)
                                .append("')\"><img loading='lazy' src='").append(thumbUrl)
                                .append("' alt=''/></div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('image','")
                                .append(viewUrl).append("','").append(rawUrl).append("','").append(nameJs)
                                .append("');return false\">").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>Photo • ").append(formatSize(child.length()))
                                .append("</span></div>")
                        }
                        isVideoFile(child.name) -> {
                            append("<div class='thumb-box' onclick=\"openMedia('video','").append(viewUrl)
                                .append("','").append(rawUrl).append("','").append(nameJs)
                                .append("','").append(thumbUrl).append("')\"><img loading='lazy' src='")
                                .append(thumbUrl).append("' alt=''/><span class='play-badge'>▶</span></div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('video','")
                                .append(viewUrl).append("','").append(rawUrl).append("','").append(nameJs)
                                .append("','").append(thumbUrl).append("');return false\">")
                                .append(escapeHtml(child.name)).append("</a><span class='sub'>Video • ")
                                .append(formatSize(child.length())).append("</span></div>")
                        }
                        isAudioFile(child.name) -> {
                            append("<div class='thumb-box icon-box' onclick=\"openMedia('audio','").append(viewUrl)
                                .append("','").append(rawUrl).append("','").append(nameJs)
                                .append("')\">").append(fileTypeSvg("music")).append("</div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('audio','")
                                .append(viewUrl).append("','").append(rawUrl).append("','").append(nameJs)
                                .append("');return false\">").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>Music • ").append(formatSize(child.length()))
                                .append("</span></div>")
                        }
                        isPdfFile(child.name) -> {
                            append("<div class='thumb-box icon-box' onclick=\"openMedia('pdf','").append(viewUrl)
                                .append("','").append(rawUrl).append("','").append(nameJs)
                                .append("')\">").append(fileTypeSvg("document")).append("</div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('pdf','")
                                .append(viewUrl).append("','").append(rawUrl).append("','").append(nameJs)
                                .append("');return false\">").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>PDF Document • ").append(formatSize(child.length()))
                                .append("</span></div>")
                        }
                        isTextFile(child.name) -> {
                            append("<div class='thumb-box icon-box' onclick=\"openMedia('text','").append(textUrl)
                                .append("','").append(rawUrl).append("','").append(nameJs)
                                .append("')\">").append(fileTypeSvg("text")).append("</div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('text','")
                                .append(textUrl).append("','").append(rawUrl).append("','").append(nameJs)
                                .append("');return false\">").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>Text • ").append(formatSize(child.length()))
                                .append("</span></div>")
                        }
                        else -> {
                            val cat = fileCategory(child.name)
                            append("<span class='thumb-box icon-box'>").append(fileTypeSvg(cat)).append("</span>")
                            append("<div class='item-meta'><a class='item-name' href='").append(rawUrl)
                                .append("'>").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>").append(fileCategoryLabel(child.name))
                                .append(" • ").append(formatSize(child.length())).append("</span></div>")
                        }
                    }
                    append("</div><div class='item-actions'>")
                    if (!child.isDirectory) {
                        append("<a class='sm-btn' href='").append(rawUrl).append("'>Download</a>")
                    }
                    if (canEdit) {
                        append(" <form style='display:inline' method='POST' action='/s/").append(link.token)
                            .append("/delete'><input type='hidden' name='p' value='")
                            .append(escapeHtml(childRel))
                            .append("'/><button class='sm' type='submit'>Delete</button></form>")
                    }
                    append("</div></li>")
                }
                append("</ul>")

                if (totalPages > 1) {
                    append("<div class='pager'>")
                    if (page > 1) {
                        append("<a class='sm-btn' href='").append(buildFolderUrl(link.token, relPath, page - 1))
                            .append("'>← Prev</a>")
                    } else {
                        append("<span class='pager-disabled'>← Prev</span>")
                    }
                    append("<span class='pager-info'>Page ").append(page).append(" / ").append(totalPages).append("</span>")
                    if (page < totalPages) {
                        append("<a class='sm-btn' href='").append(buildFolderUrl(link.token, relPath, page + 1))
                            .append("'>Next →</a>")
                    } else {
                        append("<span class='pager-disabled'>Next →</span>")
                    }
                    append("</div>")
                }

                if (canEdit) {
                    append(
                        """
                        <div id='dropZone' class='dropzone' onclick="document.getElementById('upFile').click()">
                          <input id='upFile' type='file' style='display:none' onchange='uploadFiles(this.files)' multiple />
                          <div class='drop-title'>Drop files here or tap to upload</div>
                          <div id='upStatus' class='meta'>Editor access enabled</div>
                          <div id='upBarWrap' class='up-bar-wrap' style='display:none'><div id='upBar' class='up-bar'></div></div>
                        </div>
                        <script>
                        const dz=document.getElementById('dropZone');
                        if(dz){
                          ['dragenter','dragover'].forEach(ev=>dz.addEventListener(ev,e=>{e.preventDefault();dz.classList.add('drag');}));
                          ['dragleave','drop'].forEach(ev=>dz.addEventListener(ev,e=>{e.preventDefault();dz.classList.remove('drag');}));
                          dz.addEventListener('drop',e=>{if(e.dataTransfer&&e.dataTransfer.files)uploadFiles(e.dataTransfer.files);});
                        }
                        function uploadFiles(files){
                          if(!files||!files.length)return;
                          const arr=Array.from(files);
                          const status=document.getElementById('upStatus');
                          const barWrap=document.getElementById('upBarWrap');
                          const bar=document.getElementById('upBar');
                          barWrap.style.display='block';
                          let idx=0;
                          function next(){
                            if(idx>=arr.length){location.reload();return;}
                            const f=arr[idx++];
                            status.textContent='Uploading '+f.name+' ('+idx+'/'+arr.length+')…';
                            const xhr=new XMLHttpRequest();
                            xhr.open('POST','/s/${link.token}/upload?p=${URLEncoder.encode(relPath, "UTF-8")}');
                            xhr.setRequestHeader('X-Filename',f.name);
                            xhr.upload.onprogress=e=>{if(e.lengthComputable)bar.style.width=Math.round((e.loaded/e.total)*100)+'%';};
                            xhr.onload=()=>next();
                            xhr.onerror=()=>{status.textContent='Upload failed for '+f.name;};
                            xhr.send(f);
                          }
                          next();
                        }
                        </script>
                        """.trimIndent()
                    )
                }
            }
            append("</div>")

            val comments = store.listComments(link.token)
            if (canComment || comments.isNotEmpty()) {
                append("<div class='card'><h3>Comments (").append(comments.size).append(")</h3>")
                for (c in comments) {
                    append("<p><strong>").append(escapeHtml(c.author)).append(":</strong> ")
                        .append(escapeHtml(c.text)).append("</p>")
                }
                if (canComment) {
                    append(
                        """
                        <form method='POST' action='/s/${link.token}/comment'>
                          <input name='author' placeholder='Your name' />
                          <input name='text' placeholder='Add a comment…' required />
                          <button type='submit'>Post</button>
                        </form>
                        """.trimIndent()
                    )
                }
                append("</div>")
            }

            append(
                """
                <div id='mediaModal' class='modal' onclick='if(event.target===this)closeMedia()'>
                  <div class='modal-card'>
                    <div class='modal-head'>
                      <span id='mediaTitle' class='modal-title'></span>
                      <div class='modal-acts'>
                        <button type='button' id='mediaPrev' class='sm-ghost' onclick='stepMedia(-1)'>‹</button>
                        <button type='button' id='mediaNext' class='sm-ghost' onclick='stepMedia(1)'>›</button>
                        <a id='mediaDownload' class='sm-btn' href='#'>Download</a>
                        <button type='button' class='sm-ghost' onclick='closeMedia()'>✕</button>
                      </div>
                    </div>
                    <div id='mediaBody' class='modal-body'></div>
                  </div>
                </div>
                <script>
                let mediaItems=[];
                let mediaIdx=-1;
                function collectMediaItems(){
                  mediaItems=[];
                  document.querySelectorAll('#fileList li .item-name[onclick*="openMedia("]').forEach(el=>{
                    const m=el.getAttribute('onclick');
                    if(m)mediaItems.push(el);
                  });
                }
                function filterItems(q){
                  const s=(q||'').trim().toLowerCase();
                  document.querySelectorAll('#fileList li').forEach(li=>{
                    const n=li.getAttribute('data-name')||'';
                    li.style.display=!s||n.includes(s)?'':'none';
                  });
                }
                function setViewMode(mode){
                  const list=document.getElementById('fileList');
                  if(!list)return;
                  list.classList.toggle('grid',mode==='grid');
                  const bl=document.getElementById('btnList'),bg=document.getElementById('btnGrid');
                  if(bl)bl.classList.toggle('active',mode!=='grid');
                  if(bg)bg.classList.toggle('active',mode==='grid');
                  try{localStorage.setItem('ft_share_view',mode);}catch(_){}
                }
                (function(){
                  let saved='list';
                  try{saved=localStorage.getItem('ft_share_view')||'list';}catch(_){}
                  setViewMode(saved);
                  collectMediaItems();
                })();
                function stepMedia(delta){
                  if(mediaItems.length<2||mediaIdx<0)return;
                  const next=(mediaIdx+delta+mediaItems.length)%mediaItems.length;
                  mediaItems[next].click();
                }
                async function openMedia(kind, viewUrl, rawUrl, title, posterUrl){
                  collectMediaItems();
                  mediaIdx=mediaItems.findIndex(el=>(el.getAttribute('onclick')||'').includes(viewUrl));
                  const hasNav=mediaItems.length>1&&mediaIdx>=0;
                  document.getElementById('mediaPrev').style.display=hasNav?'inline-flex':'none';
                  document.getElementById('mediaNext').style.display=hasNav?'inline-flex':'none';
                  const modal=document.getElementById('mediaModal');
                  const body=document.getElementById('mediaBody');
                  document.getElementById('mediaTitle').textContent=title;
                  document.getElementById('mediaDownload').href=rawUrl;
                  body.innerHTML='';
                  if(kind==='image'){
                    const img=document.createElement('img');
                    img.src=viewUrl;
                    img.className='modal-media';
                    body.appendChild(img);
                  }else if(kind==='video'){
                    const vid=document.createElement('video');
                    vid.src=viewUrl;
                    if(posterUrl)vid.poster=posterUrl;
                    vid.controls=true;
                    vid.autoplay=true;
                    vid.playsInline=true;
                    vid.preload='metadata';
                    vid.className='modal-media';
                    body.appendChild(vid);
                  }else if(kind==='audio'){
                    const aud=document.createElement('audio');
                    aud.src=viewUrl;
                    aud.controls=true;
                    aud.autoplay=true;
                    aud.preload='metadata';
                    aud.style.width='100%';
                    body.appendChild(aud);
                  }else if(kind==='pdf'){
                    const ifr=document.createElement('iframe');
                    ifr.src=viewUrl;
                    ifr.className='doc-frame';
                    body.appendChild(ifr);
                  }else if(kind==='text'){
                    const pre=document.createElement('pre');
                    pre.className='text-viewer';
                    pre.textContent='Loading…';
                    body.appendChild(pre);
                    try{
                      const r=await fetch(viewUrl);
                      pre.textContent=await r.text();
                    }catch(e){
                      pre.textContent='Failed to load text preview.';
                    }
                  }
                  modal.classList.add('open');
                }
                function closeMedia(){
                  const modal=document.getElementById('mediaModal');
                  const body=document.getElementById('mediaBody');
                  const media=body.querySelector('video,audio');
                  if(media){media.pause();media.removeAttribute('src');media.load();}
                  body.innerHTML='';
                  modal.classList.remove('open');
                }
                document.addEventListener('keydown',e=>{
                  const open=document.getElementById('mediaModal').classList.contains('open');
                  if(!open)return;
                  if(e.key==='Escape')closeMedia();
                  else if(e.key==='ArrowLeft')stepMedia(-1);
                  else if(e.key==='ArrowRight')stepMedia(1);
                });
                </script>
                """.trimIndent()
            )
        }
        return SimpleHttpResponse.html(200, pageShell(link.displayName, body))
    }

    private fun buildFolderUrl(token: String, relPath: String, page: Int): String {
        val params = mutableListOf<String>()
        if (relPath.isNotEmpty()) {
            params += "p=${URLEncoder.encode(relPath, "UTF-8")}"
        }
        if (page > 1) {
            params += "page=$page"
        }
        return if (params.isEmpty()) "/s/$token" else "/s/$token?${params.joinToString("&")}"
    }

    private fun readInlineTextSnippet(file: File): String {
        val total = file.length()
        val toRead = total.coerceAtMost(MAX_TEXT_PREVIEW_BYTES.toLong()).toInt()
        val buf = ByteArray(toRead)
        var read = 0
        FileInputStream(file).use { fis ->
            while (read < toRead) {
                val n = fis.read(buf, read, toRead - read)
                if (n <= 0) break
                read += n
            }
        }
        return String(buf, 0, read, Charsets.UTF_8) +
            if (total > MAX_TEXT_PREVIEW_BYTES) "\n\n… [Truncated — Download for full file]" else ""
    }

    private fun pageShell(title: String, body: String): String =
        """
        <!doctype html>
        <html lang='en' data-theme='dark'><head><meta charset='utf-8'/><meta name='viewport' content='width=device-width,initial-scale=1'/>
        <title>${escapeHtml(title)} • Filetalino</title>
        <style>
          html[data-theme='dark']{--bg:#0c1018;--glass:rgba(30,36,48,.72);--row:rgba(20,25,34,.72);--border:rgba(255,255,255,.15);--track:#141820;--fg:#e6edf7;--muted:#94a3b8;--accent:#b4c5e4;--accent-ink:#18202c;--accent-soft:rgba(180,197,228,.16)}
          html[data-theme='light']{--bg:#dde5f0;--glass:rgba(241,245,249,.74);--row:rgba(255,255,255,.72);--border:rgba(255,255,255,.72);--track:#e2e8f0;--fg:#162032;--muted:#475569;--accent:#4a628a;--accent-ink:#fff;--accent-soft:rgba(74,98,138,.14)}
          *{box-sizing:border-box}
          body{font-family:system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--fg);max-width:860px;margin:0 auto;padding:18px 16px 40px;min-height:100vh;background-image:radial-gradient(circle at 12% 10%,rgba(180,197,228,.22),transparent 42%),radial-gradient(circle at 88% 22%,rgba(94,129,172,.16),transparent 42%)}
          .brand-bar{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 14px;border-radius:20px;background:var(--glass);backdrop-filter:blur(28px) saturate(160%);-webkit-backdrop-filter:blur(28px) saturate(160%);border:1px solid var(--border);margin-bottom:16px}
          .brand-left{display:flex;align-items:center;gap:10px}
          .brand-logo{width:34px;height:34px;border-radius:10px;background:var(--accent);display:flex;align-items:center;justify-content:center;flex-shrink:0}
          .brand-name{font-size:17px;font-weight:700;letter-spacing:-.02em}
          .theme-btn{background:var(--track);color:var(--fg);border:1px solid var(--border);border-radius:12px;padding:6px 11px;font-size:12px;cursor:pointer}
          .card{background:var(--glass);backdrop-filter:blur(28px) saturate(160%);-webkit-backdrop-filter:blur(28px) saturate(160%);border:1px solid var(--border);border-radius:24px;padding:18px;margin-bottom:16px;box-shadow:0 18px 46px rgba(0,0,0,.22)}
          .pin-card{max-width:420px;margin:48px auto;text-align:center}
          .pin-form{display:flex;gap:8px;justify-content:center;margin-top:14px}
          .pin-input{width:170px;text-align:center;font-size:20px;letter-spacing:6px;font-weight:700}
          .title-row{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:10px}
          .title-row h2{margin:0;font-size:20px;letter-spacing:-.02em}
          .badge{display:inline-block;background:var(--accent-soft);color:var(--fg);border:1px solid var(--border);padding:4px 10px;border-radius:999px;font-size:11px;font-weight:600}
          .meta{color:var(--muted);font-size:13px}
          .crumbs{font-size:13px;color:var(--muted);margin-bottom:10px;display:flex;flex-wrap:wrap;align-items:center;gap:6px}
          .crumb-sep{opacity:.6}
          .toolbar-row{display:flex;gap:8px;align-items:center;margin-bottom:12px}
          .filter-input{flex:1;margin:0!important;padding:9px 12px!important;border-radius:12px!important}
          .view-toggle{display:inline-flex;background:var(--track);border:1px solid var(--border);border-radius:12px;padding:3px;gap:2px}
          .view-btn{background:transparent;color:var(--muted);border:none;border-radius:9px;padding:6px 11px;font-size:12px;font-weight:600;cursor:pointer}
          .view-btn.active{background:var(--accent);color:var(--accent-ink)}
          .pager-meta{color:var(--muted);font-size:12px;margin-bottom:8px}
          .pager{display:flex;align-items:center;justify-content:space-between;margin-top:14px;padding-top:12px;border-top:1px solid var(--border)}
          .pager-info{font-size:13px;font-weight:600}
          .pager-disabled{color:var(--muted);opacity:.5;font-size:12px;padding:5px 10px}
          .preview-box{margin:12px 0;text-align:center;background:var(--track);border-radius:16px;padding:10px;border:1px solid var(--border)}
          .audio-box{display:flex;flex-direction:column;align-items:center;gap:12px;padding:18px}
          .audio-player{width:100%}
          .photo-preview{max-width:100%;max-height:70vh;border-radius:12px;cursor:zoom-in;object-fit:contain}
          .video-player{width:100%;max-height:70vh;border-radius:12px;background:#000}
          .doc-frame{width:100%;height:72vh;border:none;border-radius:12px;background:#fff}
          .text-viewer{width:100%;max-height:72vh;overflow:auto;background:var(--track);color:var(--fg);padding:14px;border-radius:12px;font-family:ui-monospace,SFMono-Regular,monospace;font-size:13px;line-height:1.5;text-align:left;white-space:pre-wrap;word-break:break-word;margin:0}
          .file-hero{display:flex;flex-direction:column;align-items:center;gap:8px;padding:24px}
          .list{list-style:none;padding:0;margin:0;display:flex;flex-direction:column;gap:4px}
          .list li{padding:10px 12px;background:var(--row);border:1px solid var(--border);border-radius:8px;display:flex;justify-content:space-between;align-items:center;gap:10px}
          .list li:first-child{border-top-left-radius:16px;border-top-right-radius:16px}
          .list li:last-child{border-bottom-left-radius:16px;border-bottom-right-radius:16px}
          .list.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px}
          .list.grid li{flex-direction:column;align-items:stretch;border-radius:16px!important;padding:10px}
          .list.grid .item-left{flex-direction:column;align-items:stretch;gap:8px}
          .list.grid .thumb-box{width:100%;height:116px;border-radius:12px}
          .list.grid .item-actions{justify-content:space-between;margin-top:6px}
          .item-left{display:flex;align-items:center;gap:12px;min-width:0;flex:1}
          .item-meta{display:flex;flex-direction:column;min-width:0}
          .item-name{color:var(--fg);text-decoration:none;font-weight:600;font-size:14px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
          .sub{color:var(--muted);font-size:12px}
          .thumb-box{position:relative;width:52px;height:52px;border-radius:12px;overflow:hidden;background:var(--track);flex-shrink:0;display:flex;align-items:center;justify-content:center;cursor:pointer}
          .thumb-box img{width:100%;height:100%;object-fit:cover;display:block}
          .icon-box{background:var(--accent-soft)}
          .play-badge{position:absolute;inset:auto auto 5px 5px;background:rgba(0,0,0,.72);color:#fff;font-size:10px;padding:2px 6px;border-radius:6px}
          .item-actions{display:flex;align-items:center;gap:6px;flex-shrink:0}
          a{color:var(--accent);text-decoration:none}
          input{background:var(--track);color:var(--fg);border:1px solid var(--border);border-radius:12px;padding:10px 12px;margin:4px 4px 8px 0;font-size:14px}
          button,.btn{background:var(--accent);color:var(--accent-ink);border:none;border-radius:13px;padding:10px 16px;cursor:pointer;display:inline-block;font-size:14px;font-weight:650}
          .sm-btn{background:var(--accent);color:var(--accent-ink);border-radius:10px;padding:6px 11px;font-size:12px;font-weight:650;display:inline-block}
          .sm-ghost{background:var(--track);color:var(--fg);border:1px solid var(--border);border-radius:10px;padding:5px 10px;font-size:13px;cursor:pointer;display:inline-flex;align-items:center;justify-content:center}
          .sm{background:#ef4444;color:#fff;padding:6px 10px;font-size:12px;border-radius:10px}
          .dropzone{margin-top:14px;padding:18px;border-radius:18px;border:1.5px dashed var(--border);background:var(--row);text-align:center;cursor:pointer;transition:border-color .15s}
          .dropzone.drag{border-color:var(--accent);background:var(--accent-soft)}
          .drop-title{font-weight:650;font-size:14px;margin-bottom:4px}
          .up-bar-wrap{height:8px;border-radius:99px;background:var(--track);margin-top:10px;overflow:hidden}
          .up-bar{height:100%;width:0;background:var(--accent);transition:width .12s}
          .modal{display:none;position:fixed;inset:0;background:rgba(0,0,0,.82);backdrop-filter:blur(10px);z-index:50;align-items:center;justify-content:center;padding:16px}
          .modal.open{display:flex}
          .modal-card{background:var(--glass);backdrop-filter:blur(28px);border:1px solid var(--border);border-radius:22px;max-width:96vw;max-height:92vh;width:880px;display:flex;flex-direction:column;overflow:hidden}
          .modal-head{display:flex;justify-content:space-between;align-items:center;padding:12px 16px;border-bottom:1px solid var(--border);gap:10px}
          .modal-acts{display:flex;align-items:center;gap:6px;flex-shrink:0}
          .modal-title{font-weight:650;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
          .modal-body{padding:12px;display:flex;align-items:center;justify-content:center;background:var(--track);overflow:auto;width:100%}
          .modal-media{max-width:100%;max-height:76vh;border-radius:12px}
        </style></head><body>
        <header class='brand-bar'>
          <div class='brand-left'>
            <div class='brand-logo'>${appLogoSvg()}</div>
            <span class='brand-name'>Filetalino</span>
          </div>
          <button type='button' class='theme-btn' onclick='toggleShareTheme()'>Light / Dark</button>
        </header>
        <script>
          (function(){try{const t=localStorage.getItem('ft_share_theme');if(t==='light'||t==='dark')document.documentElement.setAttribute('data-theme',t);}catch(_){}})();
          function toggleShareTheme(){
            const r=document.documentElement;
            const n=r.getAttribute('data-theme')==='dark'?'light':'dark';
            r.setAttribute('data-theme',n);
            try{localStorage.setItem('ft_share_theme',n);}catch(_){}
          }
        </script>
        $body</body></html>
        """.trimIndent()

    private fun appLogoSvg(): String =
        "<svg width='22' height='22' viewBox='0 0 108 108' xmlns='http://www.w3.org/2000/svg'>" +
            "<path fill='rgba(255,255,255,.72)' d='M22,34C22,29.6 25.6,26 30,26H46L53,33H78C82.4,33 86,36.6 86,41V74C86,78.4 82.4,82 78,82H30C25.6,82 22,78.4 22,74Z'/>" +
            "<path fill='#fff' d='M22,44C22,40.7 24.7,38 28,38H80C83.3,38 86,40.7 86,44V74C86,78.4 82.4,82 78,82H30C25.6,82 22,78.4 22,74Z'/>" +
            "<path fill='#3b82f6' d='M54,48C55.4,54.2 58.6,57.4 65,58.8C58.6,60.2 55.4,63.4 54,69.6C52.6,63.4 49.4,60.2 43,58.8C49.4,57.4 52.6,54.2 54,48Z'/></svg>"

    private fun fileTypeSvg(category: String): String = when (category) {
        "folder" -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#60a5fa'><path d='M10 4H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-8l-2-2z'/></svg>"
        "music" -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#c084fc'><path d='M12 3v10.55A4 4 0 1 0 14 17V7h4V3h-6z'/></svg>"
        "document" -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#f87171'><path d='M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6zm2 14H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z'/></svg>"
        "text" -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#38bdf8'><path d='M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6zM8 12h8v2H8v-2zm0 4h5v2H8v-2zm5-7V3.5L18.5 9H13z'/></svg>"
        "app" -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#4ade80'><path d='M17.6 9.48l1.84-3.18a.5.5 0 1 0-.86-.5l-1.86 3.22a11.3 11.3 0 0 0-9.44 0L5.42 5.8a.5.5 0 1 0-.86.5L6.4 9.48A10.7 10.7 0 0 0 1 18h22a10.7 10.7 0 0 0-5.4-8.52zM7 15.25a1.25 1.25 0 1 1 0-2.5 1.25 1.25 0 0 1 0 2.5zm10 0a1.25 1.25 0 1 1 0-2.5 1.25 1.25 0 0 1 0 2.5z'/></svg>"
        "archive" -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#fbbf24'><path d='M20 6h-8l-2-2H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2zm-6 10h-2v-2h2v2zm0-4h-2v-2h2v2zm-2-2h-2V8h2v2z'/></svg>"
        else -> "<svg width='28' height='28' viewBox='0 0 24 24' fill='#94a3b8'><path d='M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6zm-1 7V3.5L18.5 9H13z'/></svg>"
    }

    private fun fileCategory(name: String): String = when {
        isAudioFile(name) -> "music"
        isDocumentFile(name) -> "document"
        isTextFile(name) -> "text"
        isAppFile(name) -> "app"
        isArchiveFile(name) -> "archive"
        else -> "file"
    }

    private fun fileCategoryLabel(name: String): String = when (fileCategory(name)) {
        "music" -> "Music"
        "document" -> "Document"
        "text" -> "Text"
        "app" -> "App"
        "archive" -> "Archive"
        else -> "File"
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
            val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            k to v
        }.toMap()
    }

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun escapeJs(s: String): String =
        s.replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"").replace("\n", "")

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    private fun isImageFile(name: String): Boolean = ext(name) in IMAGE_EXTENSIONS
    private fun isVideoFile(name: String): Boolean = ext(name) in VIDEO_EXTENSIONS
    private fun isAudioFile(name: String): Boolean = ext(name) in AUDIO_EXTENSIONS
    private fun isPdfFile(name: String): Boolean = ext(name) == "pdf"
    private fun isDocumentFile(name: String): Boolean = ext(name) in DOCUMENT_EXTENSIONS
    private fun isTextFile(name: String): Boolean = ext(name) in TEXT_EXTENSIONS
    private fun isAppFile(name: String): Boolean = ext(name) in APP_EXTENSIONS
    private fun isArchiveFile(name: String): Boolean = ext(name) in ARCHIVE_EXTENSIONS

    private fun guessMimeType(name: String): String =
        when (ext(name)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "svg" -> "image/svg+xml"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "avi" -> "video/x-msvideo"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            "pdf" -> "application/pdf"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "apk" -> "application/vnd.android.package-archive"
            "txt", "md", "log", "csv", "json", "xml", "kt", "java", "py", "js", "ts", "html", "css", "yml", "yaml", "sh", "ini", "conf", "gradle", "properties", "sql", "c", "cpp", "h" ->
                "text/plain; charset=utf-8"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }

    companion object {
        const val PAGE_SIZE = 30
        private const val MAX_TEXT_PREVIEW_BYTES = 512 * 1024
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "webm", "mkv", "mov", "3gp", "avi")
        private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac")
        private val DOCUMENT_EXTENSIONS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf")
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "log", "csv", "json", "xml", "kt", "java", "py", "js", "ts",
            "html", "css", "yml", "yaml", "sh", "ini", "conf", "gradle", "properties", "sql", "c", "cpp", "h"
        )
        private val APP_EXTENSIONS = setOf("apk", "apks", "aab", "xapk")
        private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")
    }
}
