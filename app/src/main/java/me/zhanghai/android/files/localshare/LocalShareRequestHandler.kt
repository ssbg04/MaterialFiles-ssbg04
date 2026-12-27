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
        val err = if (invalid) "<p style='color:#f87171'>Incorrect PIN. Try again.</p>" else ""
        return pageShell(
            "Restricted Share",
            """
            <div class='card'>
              <h2>${escapeHtml(link.displayName)}</h2>
              <p>This shared link is restricted. Enter the 6-digit PIN from the host device.</p>
              $err
              <form method='POST' action='/s/${link.token}/unlock'>
                <input name='pin' type='password' inputmode='numeric' placeholder='Enter PIN' required />
                <button type='submit'>Unlock</button>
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
                if (relPath.isNotEmpty()) {
                    val parentRel = relPath.substringBeforeLast('/', "")
                    val parentHref = buildFolderUrl(link.token, parentRel, 1)
                    append("<div style='margin-bottom:10px'><a href='").append(parentHref)
                        .append("'>⬅ Back</a></div>")
                }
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

                append("<ul class='list'>")
                for (child in pageChildren) {
                    val childRel = if (relPath.isEmpty()) child.name else "$relPath/${child.name}"
                    val enc = URLEncoder.encode(childRel, "UTF-8")
                    val rawUrl = "/s/${link.token}/raw?p=$enc"
                    val viewUrl = "/s/${link.token}/view?p=$enc"
                    val thumbUrl = "/s/${link.token}/thumb?p=$enc"
                    val textUrl = "/s/${link.token}/text?p=$enc"
                    val nameJs = escapeJs(child.name)

                    append("<li><div class='item-left'>")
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
                        <div class='row' style='margin-top:12px'>
                          <input id='upFile' type='file' />
                          <button type='button' onclick='uploadFile()'>Upload</button>
                        </div>
                        <script>
                        async function uploadFile(){
                          const f=document.getElementById('upFile').files[0];
                          if(!f)return;
                          await fetch('/s/${link.token}/upload?p=${URLEncoder.encode(relPath, "UTF-8")}',{
                            method:'POST',headers:{'X-Filename':f.name},body:f
                          });
                          location.reload();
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
                      <div>
                        <a id='mediaDownload' class='sm-btn' href='#'>Download</a>
                        <button type='button' class='sm' style='background:#334155;margin-left:6px' onclick='closeMedia()'>✕</button>
                      </div>
                    </div>
                    <div id='mediaBody' class='modal-body'></div>
                  </div>
                </div>
                <script>
                async function openMedia(kind, viewUrl, rawUrl, title, posterUrl){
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
                document.addEventListener('keydown',e=>{if(e.key==='Escape')closeMedia();});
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
        <html><head><meta charset='utf-8'/><meta name='viewport' content='width=device-width,initial-scale=1'/>
        <title>${escapeHtml(title)} • Filetalino</title>
        <style>
          body{font-family:system-ui,sans-serif;background:#11151d;color:#e5e7eb;max-width:800px;margin:20px auto;padding:0 16px}
          .brand-bar{display:flex;align-items:center;gap:10px;margin-bottom:16px}
          .brand-logo{width:34px;height:34px;border-radius:10px;background:#3b82f6;display:flex;align-items:center;justify-content:center;flex-shrink:0}
          .brand-name{font-size:18px;font-weight:700;letter-spacing:-0.01em}
          .card{background:#1c222e;border:1px solid #2e3748;border-radius:16px;padding:18px;margin-bottom:16px}
          .title-row{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:8px}
          .title-row h2{margin:0}
          .badge{display:inline-block;background:#334155;padding:4px 10px;border-radius:10px;font-size:12px}
          .meta{color:#94a3b8;font-size:13px}
          .pager-meta{color:#94a3b8;font-size:12px;margin-bottom:8px}
          .pager{display:flex;align-items:center;justify-content:space-between;margin-top:14px;padding-top:12px;border-top:1px solid #262e3d}
          .pager-info{color:#cbd5e1;font-size:13px;font-weight:500}
          .pager-disabled{color:#475569;font-size:12px;padding:5px 10px}
          .preview-box{margin:12px 0;text-align:center;background:#0f131a;border-radius:12px;padding:10px}
          .audio-box{display:flex;flex-direction:column;align-items:center;gap:12px;padding:18px}
          .audio-player{width:100%}
          .photo-preview{max-width:100%;max-height:70vh;border-radius:10px;cursor:zoom-in;object-fit:contain}
          .video-player{width:100%;max-height:70vh;border-radius:10px;background:#000}
          .doc-frame{width:100%;height:72vh;border:none;border-radius:10px;background:#fff}
          .text-viewer{width:100%;max-height:72vh;overflow:auto;background:#0b0f17;color:#e2e8f0;padding:14px;border-radius:10px;font-family:ui-monospace,SFMono-Regular,monospace;font-size:13px;line-height:1.5;text-align:left;white-space:pre-wrap;word-break:break-word;margin:0;box-sizing:border-box}
          .file-hero{display:flex;flex-direction:column;align-items:center;gap:8px;padding:24px}
          .list{list-style:none;padding:0;margin:0}
          .list li{padding:10px 0;border-bottom:1px solid #262e3d;display:flex;justify-content:space-between;align-items:center;gap:10px}
          .item-left{display:flex;align-items:center;gap:12px;min-width:0;flex:1}
          .item-meta{display:flex;flex-direction:column;min-width:0}
          .item-name{color:#93c5fd;text-decoration:none;font-weight:500;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
          .sub{color:#94a3b8;font-size:12px}
          .thumb-box{position:relative;width:54px;height:54px;border-radius:10px;overflow:hidden;background:#0f131a;flex-shrink:0;display:flex;align-items:center;justify-content:center;cursor:pointer}
          .thumb-box img{width:100%;height:100%;object-fit:cover;display:block}
          .icon-box{background:#141b29}
          .play-badge{position:absolute;inset:auto auto 4px 4px;background:rgba(0,0,0,.72);color:#fff;font-size:10px;padding:2px 6px;border-radius:6px}
          .item-actions{display:flex;align-items:center;gap:6px;flex-shrink:0}
          a{color:#93c5fd;text-decoration:none}
          input{background:#0f131a;color:#fff;border:1px solid #334155;border-radius:10px;padding:10px;margin:4px 4px 8px 0}
          button,.btn{background:#3b82f6;color:#fff;border:none;border-radius:10px;padding:10px 16px;cursor:pointer;display:inline-block;font-size:14px}
          .sm-btn{background:#2563eb;color:#fff;border-radius:8px;padding:5px 10px;font-size:12px;display:inline-block}
          .sm{background:#ef4444;padding:5px 10px;font-size:12px;border-radius:8px}
          .modal{display:none;position:fixed;inset:0;background:rgba(0,0,0,.84);z-index:50;align-items:center;justify-content:center;padding:16px}
          .modal.open{display:flex}
          .modal-card{background:#161b26;border:1px solid #334155;border-radius:16px;max-width:96vw;max-height:92vh;width:860px;display:flex;flex-direction:column;overflow:hidden}
          .modal-head{display:flex;justify-content:space-between;align-items:center;padding:12px 16px;border-bottom:1px solid #262e3d;gap:10px}
          .modal-title{font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
          .modal-body{padding:12px;display:flex;align-items:center;justify-content:center;background:#0b0f17;overflow:auto;width:100%;box-sizing:border-box}
          .modal-media{max-width:100%;max-height:76vh;border-radius:10px}
        </style></head><body>
        <header class='brand-bar'>
          <div class='brand-logo'>${appLogoSvg()}</div>
          <span class='brand-name'>Filetalino</span>
        </header>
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
