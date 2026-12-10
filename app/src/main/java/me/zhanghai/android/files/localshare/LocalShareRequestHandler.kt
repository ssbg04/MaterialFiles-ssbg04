/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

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
    val body: ByteArray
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

/**
 * Shared HTTP request router used identically by both the LAN ServerSocket and the Cloudflare
 * Worker Durable Object WebSocket tunnel. Enforces expiry, Restricted PIN, roles, and path jail.
 */
class LocalShareRequestHandler(private val store: LocalShareStore) {
    fun handle(request: SimpleHttpRequest, nowMillis: Long = System.currentTimeMillis()): SimpleHttpResponse {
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

        return when (action) {
            "" -> renderMainPage(link, rootFile, queryParams["p"].orEmpty())
            "raw" -> handleDownload(rootFile, queryParams["p"].orEmpty())
            "comment" -> handleComment(request, link)
            "upload" -> handleUpload(request, link, rootFile, queryParams["p"].orEmpty())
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

    private fun handleDownload(rootFile: File, relPath: String): SimpleHttpResponse {
        val target = if (rootFile.isFile) rootFile else LocalShareSecurity.resolveSafeChild(rootFile, relPath)
        if (target == null || !target.exists() || !target.isFile) {
            return SimpleHttpResponse.text(404, "File not found")
        }
        val bytes = target.readBytes()
        val safeName = target.name.replace("\"", "_")
        return SimpleHttpResponse(
            status = 200,
            headers = mapOf(
                "Content-Type" to guessMimeType(target.name),
                "Content-Disposition" to "attachment; filename=\"$safeName\"",
                "Content-Length" to bytes.size.toString()
            ),
            body = bytes
        )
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
                append("<p>Size: ").append(target.length()).append(" bytes</p>")
                append("<a class='btn' href='/s/").append(link.token).append("/raw'>Download</a>")
            } else {
                val children = target.listFiles()?.sortedWith(
                    compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })
                ).orEmpty()
                append("<ul class='list'>")
                for (child in children) {
                    val childRel = if (relPath.isEmpty()) child.name else "$relPath/${child.name}"
                    val enc = URLEncoder.encode(childRel, "UTF-8")
                    append("<li>")
                    if (child.isDirectory) {
                        append("<a href='/s/").append(link.token).append("?p=").append(enc).append("'>📁 ")
                            .append(escapeHtml(child.name)).append("</a>")
                    } else {
                        append("<a href='/s/").append(link.token).append("/raw?p=").append(enc).append("'>📄 ")
                            .append(escapeHtml(child.name)).append("</a>")
                    }
                    if (canEdit) {
                        append(" <form style='display:inline' method='POST' action='/s/").append(link.token)
                            .append("/delete'><input type='hidden' name='p' value='")
                            .append(escapeHtml(childRel))
                            .append("'/><button class='sm' type='submit'>Delete</button></form>")
                    }
                    append("</li>")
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
        }
        return SimpleHttpResponse.html(200, pageShell(link.displayName, body))
    }

    private fun pageShell(title: String, body: String): String =
        """
        <!doctype html>
        <html><head><meta charset='utf-8'/><meta name='viewport' content='width=device-width,initial-scale=1'/>
        <title>${escapeHtml(title)}</title>
        <style>
          body{font-family:system-ui,sans-serif;background:#11151d;color:#e5e7eb;max-width:720px;margin:24px auto;padding:0 16px}
          .card{background:#1c222e;border:1px solid #2e3748;border-radius:16px;padding:18px;margin-bottom:16px}
          .badge{display:inline-block;background:#334155;padding:4px 10px;border-radius:10px;font-size:12px;margin-bottom:12px}
          .list{list-style:none;padding:0} .list li{padding:8px 0;border-bottom:1px solid #262e3d;display:flex;justify-content:space-between}
          a{color:#93c5fd;text-decoration:none} input{background:#0f131a;color:#fff;border:1px solid #334155;border-radius:10px;padding:10px;margin:4px 4px 8px 0}
          button,.btn{background:#3b82f6;color:#fff;border:none;border-radius:10px;padding:10px 16px;cursor:pointer;display:inline-block}
          .sm{background:#ef4444;padding:4px 10px;font-size:12px}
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

    private fun guessMimeType(name: String): String =
        when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "mp4" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "txt", "md", "log" -> "text/plain; charset=utf-8"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
}
