/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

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
 * thumbnails, photo previews, and HTTP Range (206) video playback.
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
                pageShell("Link Expired", "<h2>This share link has expired or been revoked.</h2>")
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
        return when (action) {
            "" -> renderMainPage(link, rootFile, relPath)
            "raw" -> handleFileResponse(request, rootFile, relPath, inline = false, maxRangeChunkBytes)
            "view" -> handleFileResponse(request, rootFile, relPath, inline = true, maxRangeChunkBytes)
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

    private fun handleFileResponse(
        request: SimpleHttpRequest,
        rootFile: File,
        relPath: String,
        inline: Boolean,
        maxRangeChunkBytes: Long
    ): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists() || !target.isFile) {
            return SimpleHttpResponse.text(404, "File not found")
        }
        val totalLength = target.length()
        val mime = guessMimeType(target.name)
        val safeName = target.name.replace("\"", "_")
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

        // When serving inline video over a chunk-capped relay without a Range header,
        // return an initial 206 slice so browsers immediately switch to Range requests.
        if (inline && isVideoFile(target.name) && totalLength > maxRangeChunkBytes && maxRangeChunkBytes > 0L) {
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
        // Fallback for small images if no native thumbnail provider is attached.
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
        // Lightweight SVG fallback for videos when frame extraction isn't available.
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

    private fun renderMainPage(link: LocalShareLink, rootFile: File, relPath: String): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists()) {
            return SimpleHttpResponse.text(404, "Path not found")
        }
        val canComment = LocalShareSecurity.canPerform(link.role, ShareAction.COMMENT)
        val canEdit = LocalShareSecurity.canPerform(link.role, ShareAction.EDIT)

        val body = buildString {
            append("<div class='card'>")
            append("<h2>").append(escapeHtml(link.displayName)).append("</h2>")
            append("<span class='badge'>").append(link.role.name).append("</span>")
            if (target.isFile) {
                val viewUrl = "/s/${link.token}/view"
                val rawUrl = "/s/${link.token}/raw"
                val thumbUrl = "/s/${link.token}/thumb"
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
                }
                append("<p class='meta'>Size: ").append(formatSize(target.length())).append("</p>")
                append("<a class='btn' href='").append(rawUrl).append("'>Download</a>")
            } else {
                if (relPath.isNotEmpty()) {
                    val parentRel = relPath.substringBeforeLast('/', "")
                    val parentHref = if (parentRel.isEmpty()) {
                        "/s/${link.token}"
                    } else {
                        "/s/${link.token}?p=${URLEncoder.encode(parentRel, "UTF-8")}"
                    }
                    append("<div style='margin-bottom:10px'><a href='").append(parentHref)
                        .append("'>⬅ Back</a></div>")
                }
                val children = target.listFiles()?.sortedWith(
                    compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })
                ).orEmpty()
                append("<ul class='list'>")
                for (child in children) {
                    val childRel = if (relPath.isEmpty()) child.name else "$relPath/${child.name}"
                    val enc = URLEncoder.encode(childRel, "UTF-8")
                    val isImg = !child.isDirectory && isImageFile(child.name)
                    val isVid = !child.isDirectory && isVideoFile(child.name)
                    val rawUrl = "/s/${link.token}/raw?p=$enc"
                    val viewUrl = "/s/${link.token}/view?p=$enc"
                    val thumbUrl = "/s/${link.token}/thumb?p=$enc"

                    append("<li><div class='item-left'>")
                    when {
                        child.isDirectory -> {
                            append("<span class='thumb-box icon-box'>📁</span>")
                            append("<a class='item-name' href='/s/").append(link.token).append("?p=").append(enc)
                                .append("'>").append(escapeHtml(child.name)).append("</a>")
                        }
                        isImg -> {
                            append("<div class='thumb-box' onclick=\"openMedia('image','").append(viewUrl)
                                .append("','").append(rawUrl).append("','").append(escapeJs(child.name))
                                .append("')\"><img loading='lazy' src='").append(thumbUrl)
                                .append("' alt=''/></div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('image','")
                                .append(viewUrl).append("','").append(rawUrl).append("','")
                                .append(escapeJs(child.name)).append("');return false\">")
                                .append(escapeHtml(child.name)).append("</a><span class='sub'>Photo • ")
                                .append(formatSize(child.length())).append("</span></div>")
                        }
                        isVid -> {
                            append("<div class='thumb-box' onclick=\"openMedia('video','").append(viewUrl)
                                .append("','").append(rawUrl).append("','").append(escapeJs(child.name))
                                .append("','").append(thumbUrl).append("')\"><img loading='lazy' src='")
                                .append(thumbUrl).append("' alt=''/><span class='play-badge'>▶</span></div>")
                            append("<div class='item-meta'><a class='item-name' href='#' onclick=\"openMedia('video','")
                                .append(viewUrl).append("','").append(rawUrl).append("','")
                                .append(escapeJs(child.name)).append("','").append(thumbUrl)
                                .append("');return false\">").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>Video • ").append(formatSize(child.length()))
                                .append("</span></div>")
                        }
                        else -> {
                            append("<span class='thumb-box icon-box'>📄</span>")
                            append("<div class='item-meta'><a class='item-name' href='").append(rawUrl)
                                .append("'>").append(escapeHtml(child.name))
                                .append("</a><span class='sub'>").append(formatSize(child.length()))
                                .append("</span></div>")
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
                if (canEdit) {
                    append(
                        """
                        <div class='row'>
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
                function openMedia(kind, viewUrl, rawUrl, title, posterUrl){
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
                  }else{
                    const vid=document.createElement('video');
                    vid.src=viewUrl;
                    if(posterUrl)vid.poster=posterUrl;
                    vid.controls=true;
                    vid.autoplay=true;
                    vid.playsInline=true;
                    vid.preload='metadata';
                    vid.className='modal-media';
                    body.appendChild(vid);
                  }
                  modal.classList.add('open');
                }
                function closeMedia(){
                  const modal=document.getElementById('mediaModal');
                  const body=document.getElementById('mediaBody');
                  const vid=body.querySelector('video');
                  if(vid){vid.pause();vid.removeAttribute('src');vid.load();}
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

    private fun pageShell(title: String, body: String): String =
        """
        <!doctype html>
        <html><head><meta charset='utf-8'/><meta name='viewport' content='width=device-width,initial-scale=1'/>
        <title>${escapeHtml(title)}</title>
        <style>
          body{font-family:system-ui,sans-serif;background:#11151d;color:#e5e7eb;max-width:780px;margin:24px auto;padding:0 16px}
          .card{background:#1c222e;border:1px solid #2e3748;border-radius:16px;padding:18px;margin-bottom:16px}
          .badge{display:inline-block;background:#334155;padding:4px 10px;border-radius:10px;font-size:12px;margin-bottom:12px}
          .meta{color:#94a3b8;font-size:13px}
          .preview-box{margin:12px 0;text-align:center;background:#0f131a;border-radius:12px;padding:8px}
          .photo-preview{max-width:100%;max-height:70vh;border-radius:10px;cursor:zoom-in;object-fit:contain}
          .video-player{width:100%;max-height:70vh;border-radius:10px;background:#000}
          .list{list-style:none;padding:0;margin:0}
          .list li{padding:10px 0;border-bottom:1px solid #262e3d;display:flex;justify-content:space-between;align-items:center;gap:10px}
          .item-left{display:flex;align-items:center;gap:12px;min-width:0;flex:1}
          .item-meta{display:flex;flex-direction:column;min-width:0}
          .item-name{color:#93c5fd;text-decoration:none;font-weight:500;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
          .sub{color:#94a3b8;font-size:12px}
          .thumb-box{position:relative;width:56px;height:56px;border-radius:10px;overflow:hidden;background:#0f131a;flex-shrink:0;display:flex;align-items:center;justify-content:center;cursor:pointer}
          .thumb-box img{width:100%;height:100%;object-fit:cover;display:block}
          .icon-box{font-size:24px;cursor:default}
          .play-badge{position:absolute;inset:auto auto 4px 4px;background:rgba(0,0,0,.72);color:#fff;font-size:10px;padding:2px 6px;border-radius:6px}
          .item-actions{display:flex;align-items:center;gap:6px;flex-shrink:0}
          a{color:#93c5fd;text-decoration:none}
          input{background:#0f131a;color:#fff;border:1px solid #334155;border-radius:10px;padding:10px;margin:4px 4px 8px 0}
          button,.btn{background:#3b82f6;color:#fff;border:none;border-radius:10px;padding:10px 16px;cursor:pointer;display:inline-block;font-size:14px}
          .sm-btn{background:#2563eb;color:#fff;border-radius:8px;padding:5px 10px;font-size:12px;display:inline-block}
          .sm{background:#ef4444;padding:5px 10px;font-size:12px;border-radius:8px}
          .modal{display:none;position:fixed;inset:0;background:rgba(0,0,0,.84);z-index:50;align-items:center;justify-content:center;padding:16px}
          .modal.open{display:flex}
          .modal-card{background:#161b26;border:1px solid #334155;border-radius:16px;max-width:96vw;max-height:92vh;width:820px;display:flex;flex-direction:column;overflow:hidden}
          .modal-head{display:flex;justify-content:space-between;align-items:center;padding:12px 16px;border-bottom:1px solid #262e3d;gap:10px}
          .modal-title{font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
          .modal-body{padding:12px;display:flex;align-items:center;justify-content:center;background:#0b0f17;overflow:auto}
          .modal-media{max-width:100%;max-height:76vh;border-radius:10px}
        </style></head><body>$body</body></html>
        """.trimIndent()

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

    private fun isImageFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in IMAGE_EXTENSIONS

    private fun isVideoFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in VIDEO_EXTENSIONS

    private fun guessMimeType(name: String): String =
        when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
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
            "pdf" -> "application/pdf"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "txt", "md", "log" -> "text/plain; charset=utf-8"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }

    companion object {
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "webm", "mkv", "mov", "3gp", "avi")
    }
}
