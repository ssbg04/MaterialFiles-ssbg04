/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.LruCache
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.app.okHttpClient
import me.zhanghai.android.files.util.WakeWifiLock
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class RelayConnectionState {
    OFFLINE,
    CONNECTING,
    CONNECTED,
    ERROR
}

/**
 * Foreground service hosting both the LAN HTTP share server (port 8765) and outbound
 * Cloudflare Worker Durable Object WebSocket relays synchronously for active share links.
 */
class LocalShareService : Service() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        throwable.printStackTrace()
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val thumbnailCache = object : LruCache<String, ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val thumbnailProvider = ThumbnailProvider { file, isVideo ->
        generateThumbnailJpeg(file, isVideo)
    }
    private val handler by lazy {
        LocalShareRequestHandler(LocalShareManager.getStore(), thumbnailProvider)
    }
    private val relayClient by lazy {
        okHttpClient.newBuilder()
            .pingInterval(25, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    private var wakeWifiLock: WakeWifiLock? = null
    @Volatile
    private var serverSocket: ServerSocket? = null
    private val lanServerLock = Any()
    private val activeRelaySockets = ConcurrentHashMap<String, WebSocket>()
    private val activeRelayUrls = ConcurrentHashMap<String, String>()
    private val relayStates = ConcurrentHashMap<String, RelayConnectionState>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            wakeWifiLock = WakeWifiLock(LocalShareService::class.java.simpleName).apply {
                isAcquired = true
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        startForegroundNotification()
        ensureLanHttpServerRunning()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SHARING) {
            startForegroundNotification(0)
            LocalShareManager.revokeAll()
            stopSelf()
            return START_NOT_STICKY
        }
        val activeLinks = LocalShareManager.listLinks()
        if (activeLinks.isEmpty()) {
            startForegroundNotification(0)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            wakeWifiLock?.isAcquired = true
        } catch (_: Exception) {
        }
        startForegroundNotification(activeLinks.size)
        ensureLanHttpServerRunning()
        syncCloudflareRelays(activeLinks)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep serving active share links even when the user leaves the app in Recents.
        val activeLinks = LocalShareManager.listLinks()
        if (activeLinks.isNotEmpty()) {
            ensureLanHttpServerRunning()
            syncCloudflareRelays(activeLinks)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        try {
            wakeWifiLock?.isAcquired = false
        } catch (_: Exception) {
        }
        for (ws in activeRelaySockets.values) {
            try {
                ws.close(1000, "Service stopped")
            } catch (_: Exception) {
            }
        }
        activeRelaySockets.clear()
        activeRelayUrls.clear()
        relayStates.clear()
        _relayStatesLiveData.postValue(emptyMap())
        synchronized(lanServerLock) {
            try {
                serverSocket?.close()
            } catch (_: Exception) {
            }
            serverSocket = null
        }
        _lanRunningLiveData.postValue(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundNotification(linkCount: Int = 1) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.local_share_notification_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
                manager?.createNotificationChannel(channel)
            }
            val openLinksIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, SharedLinksActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, LocalShareService::class.java).setAction(ACTION_STOP_SHARING),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.notification_icon)
                .setContentTitle(getString(R.string.local_share_notification_title))
                .setContentText(
                    getString(R.string.local_share_notification_text, linkCount.coerceAtLeast(1), DEFAULT_PORT)
                )
                .setContentIntent(openLinksIntent)
                .addAction(0, getString(R.string.local_share_stop_action), stopIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun ensureLanHttpServerRunning() {
        val current = serverSocket
        if (current != null && !current.isClosed) {
            _lanRunningLiveData.postValue(true)
            return
        }
        serviceScope.launch {
            val socket = synchronized(lanServerLock) {
                val existing = serverSocket
                if (existing != null && !existing.isClosed) {
                    _lanRunningLiveData.postValue(true)
                    return@launch
                }
                try {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(DEFAULT_PORT))
                    }.also { serverSocket = it }
                } catch (e: Exception) {
                    e.printStackTrace()
                    _lanRunningLiveData.postValue(false)
                    return@launch
                }
            }
            _lanRunningLiveData.postValue(true)
            try {
                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch { handleLanClient(client) }
                }
            } finally {
                _lanRunningLiveData.postValue(false)
            }
        }
    }

    private fun handleLanClient(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 15_000
                val input = BufferedInputStream(s.getInputStream())
                val req = readHttpRequest(input) ?: return
                val resp = handler.handle(req)
                val out = s.getOutputStream()
                val contentLength = resp.bodyRange?.let { it.last - it.first + 1L }
                    ?: resp.bodyFile?.length()
                    ?: resp.body.size.toLong()
                val headerBlock = buildString {
                    append("HTTP/1.1 ").append(resp.status).append(' ')
                        .append(statusText(resp.status)).append("\r\n")
                    for ((k, v) in resp.headers) {
                        append(k).append(": ").append(v).append("\r\n")
                    }
                    if (resp.headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                        append("Content-Length: ").append(contentLength).append("\r\n")
                    }
                    append("Connection: close\r\n\r\n")
                }
                out.write(headerBlock.toByteArray(Charsets.ISO_8859_1))
                val file = resp.bodyFile
                val range = resp.bodyRange
                if (file != null && file.isFile) {
                    if (range != null) {
                        streamFileRange(file, range, out)
                    } else {
                        FileInputStream(file).use { fis ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = fis.read(buffer)
                                if (n <= 0) break
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                } else if (resp.body.isNotEmpty()) {
                    out.write(resp.body)
                }
                out.flush()
            }
        } catch (_: Exception) {
            // Client disconnected or timed out; ignore safely without crashing service.
        }
    }

    private fun readHttpRequest(input: BufferedInputStream): SimpleHttpRequest? {
        val requestLine = readLineCrlf(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0]
        val fullTarget = parts[1]
        val qIdx = fullTarget.indexOf('?')
        val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
        val query = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLineCrlf(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(buf, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            if (read == contentLength) buf else buf.copyOf(read)
        } else {
            ByteArray(0)
        }
        return SimpleHttpRequest(method, path, query, headers, body)
    }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
        }
        return baos.toString("ISO-8859-1")
    }

    private fun syncCloudflareRelays(links: List<LocalShareLink>) {
        val relayBase = getRelayBaseUrl()
        val wantedTokens = links
            .filter { it.publicRelayEnabled && relayBase.isNotEmpty() }
            .associateBy { it.token }

        for (existingToken in activeRelaySockets.keys.toList()) {
            val existingUrl = activeRelayUrls[existingToken]
            if (existingToken !in wantedTokens || existingUrl != relayBase) {
                activeRelaySockets.remove(existingToken)?.close(1000, "Link disabled or relay URL changed")
                activeRelayUrls.remove(existingToken)
                relayStates.remove(existingToken)
            }
        }

        for ((token, link) in wantedTokens) {
            if (!activeRelaySockets.containsKey(token)) {
                connectRelayWebSocket(relayBase, link)
            }
        }
        publishRelayStates()
    }

    private fun connectRelayWebSocket(relayBase: String, link: LocalShareLink) {
        val wsBase = when {
            relayBase.startsWith("https://") -> "wss://" + relayBase.removePrefix("https://")
            relayBase.startsWith("http://") -> "ws://" + relayBase.removePrefix("http://")
            else -> "wss://$relayBase"
        }
        val request = try {
            Request.Builder()
                .url("$wsBase/host/${link.token}?hostKey=${link.hostKey}")
                .build()
        } catch (e: Exception) {
            e.printStackTrace()
            relayStates[link.token] = RelayConnectionState.ERROR
            publishRelayStates()
            return
        }
        relayStates[link.token] = RelayConnectionState.CONNECTING
        publishRelayStates()
        try {
            val socket = relayClient.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (activeRelaySockets[link.token] === webSocket) {
                            relayStates[link.token] = RelayConnectionState.CONNECTED
                            publishRelayStates()
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        serviceScope.launch {
                            handleRelayMessage(webSocket, text)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        activeRelaySockets.remove(link.token, webSocket)
                        activeRelayUrls.remove(link.token)
                        relayStates[link.token] = RelayConnectionState.ERROR
                        publishRelayStates()
                        serviceScope.launch {
                            delay(5_000L)
                            val stillActive = LocalShareManager.getByToken(link.token)
                            if (stillActive != null && stillActive.publicRelayEnabled) {
                                syncCloudflareRelays(LocalShareManager.listLinks())
                            }
                        }
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        activeRelaySockets.remove(link.token, webSocket)
                        activeRelayUrls.remove(link.token)
                        relayStates[link.token] = RelayConnectionState.OFFLINE
                        publishRelayStates()
                    }
                }
            )
            activeRelaySockets[link.token] = socket
            activeRelayUrls[link.token] = relayBase
        } catch (e: Exception) {
            e.printStackTrace()
            relayStates[link.token] = RelayConnectionState.ERROR
            publishRelayStates()
        }
    }

    private fun publishRelayStates() {
        _relayStatesLiveData.postValue(relayStates.toMap())
    }

    private fun handleRelayMessage(webSocket: WebSocket, text: String) {
        try {
            val json = JSONObject(text)
            if (json.optString("type") != "http_request") return
            val id = json.optString("id")
            if (id.isEmpty()) return
            val method = json.optString("method", "GET")
            val path = json.optString("path", "")
            val query = json.optString("query", "")
            val headersJson = json.optJSONObject("headers")
            val headers = mutableMapOf<String, String>()
            if (headersJson != null) {
                val keys = headersJson.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headers[k] = headersJson.optString(k)
                }
            }
            val bodyB64 = json.optString("bodyBase64", "")
            val body = if (bodyB64.isNotEmpty()) {
                Base64.decode(bodyB64, Base64.DEFAULT)
            } else {
                ByteArray(0)
            }
            val rawResp = handler.handle(
                SimpleHttpRequest(method, path, query, headers, body),
                maxRangeChunkBytes = MAX_RELAY_CHUNK_BYTES
            )
            val resp = if (rawResp.bodyFile != null) {
                val file = rawResp.bodyFile
                val range = rawResp.bodyRange
                if (range != null) {
                    val len = range.last - range.first + 1L
                    if (len > MAX_RELAY_FILE_BYTES) {
                        SimpleHttpResponse.text(413, "Requested range exceeds Cloudflare Worker relay limit.")
                    } else {
                        rawResp.copy(body = readFileRangeBytes(file, range), bodyFile = null, bodyRange = null)
                    }
                } else if (file.length() > MAX_RELAY_FILE_BYTES) {
                    SimpleHttpResponse.text(
                        413,
                        "File exceeds ${MAX_RELAY_FILE_BYTES / (1024 * 1024)} MB Cloudflare Worker relay limit. Use the LAN link on local Wi-Fi for large files."
                    )
                } else {
                    rawResp.copy(body = file.readBytes(), bodyFile = null)
                }
            } else {
                rawResp
            }
            val respHeaders = JSONObject()
            for ((k, v) in resp.headers) {
                respHeaders.put(k, v)
            }
            val respJson = JSONObject().apply {
                put("type", "http_response")
                put("id", id)
                put("status", resp.status)
                put("headers", respHeaders)
                put("bodyBase64", Base64.encodeToString(resp.body, Base64.NO_WRAP))
            }
            webSocket.send(respJson.toString())
        } catch (e: OutOfMemoryError) {
            e.printStackTrace()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun streamFileRange(file: File, range: LongRange, out: java.io.OutputStream) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(range.first)
            var remaining = range.last - range.first + 1L
            val buffer = ByteArray(64 * 1024)
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val n = raf.read(buffer, 0, toRead)
                if (n <= 0) break
                out.write(buffer, 0, n)
                remaining -= n
            }
        }
    }

    private fun readFileRangeBytes(file: File, range: LongRange): ByteArray {
        val len = (range.last - range.first + 1L).coerceAtLeast(0L).toInt()
        val buf = ByteArray(len)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(range.first)
            var offset = 0
            while (offset < len) {
                val n = raf.read(buf, offset, len - offset)
                if (n <= 0) break
                offset += n
            }
            return if (offset == len) buf else buf.copyOf(offset)
        }
    }

    private fun generateThumbnailJpeg(file: File, isVideo: Boolean): ByteArray? {
        val cacheKey = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        thumbnailCache.get(cacheKey)?.let { return it }
        val bitmap: Bitmap = try {
            if (isVideo) {
                decodeVideoThumbnail(file)
            } else {
                decodeImageThumbnail(file)
            }
        } catch (_: Throwable) {
            null
        } ?: return null
        val jpeg = try {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 75, baos)
            baos.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
        if (jpeg != null && jpeg.isNotEmpty()) {
            thumbnailCache.put(cacheKey, jpeg)
        }
        return jpeg
    }

    private fun decodeImageThumbnail(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > THUMB_MAX_DIM * 2 || bounds.outHeight / sample > THUMB_MAX_DIM * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        return scaleDownBitmap(decoded, THUMB_MAX_DIM)
    }

    private fun decodeVideoThumbnail(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    THUMB_MAX_DIM,
                    THUMB_MAX_DIM
                ) ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            frame?.let { scaleDownBitmap(it, THUMB_MAX_DIM) }
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun scaleDownBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val dstW = (w * ratio).toInt().coerceAtLeast(1)
        val dstH = (h * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, dstW, dstH, true)
        if (scaled !== src) {
            src.recycle()
        }
        return scaled
    }

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        303 -> "See Other"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        410 -> "Gone"
        413 -> "Payload Too Large"
        416 -> "Range Not Satisfiable"
        else -> "Error"
    }

    companion object {
        const val DEFAULT_PORT = 8765
        private const val ACTION_STOP_SHARING = "me.zhanghai.android.files.action.STOP_LOCAL_SHARING"
        private const val CHANNEL_ID = "local_share_channel"
        private const val NOTIFICATION_ID = 7301
        private const val MAX_BODY_BYTES = 25 * 1024 * 1024
        private const val MAX_RELAY_FILE_BYTES = 16 * 1024 * 1024L
        private const val MAX_RELAY_CHUNK_BYTES = 4 * 1024 * 1024L
        private const val THUMB_MAX_DIM = 320

        private val _lanRunningLiveData = MutableLiveData(false)
        val lanRunningLiveData: LiveData<Boolean> = _lanRunningLiveData

        private val _relayStatesLiveData = MutableLiveData<Map<String, RelayConnectionState>>(emptyMap())
        val relayStatesLiveData: LiveData<Map<String, RelayConnectionState>> = _relayStatesLiveData

        /**
         * Thread-safe relay URL reader that reads directly from SharedPreferences so calling it
         * from background threads never triggers LiveData.setValue().
         */
        fun getRelayBaseUrl(): String =
            try {
                val key = application.getString(R.string.pref_key_local_share_relay_url)
                val defaultUrl = application.getString(R.string.pref_default_value_local_share_relay_url)
                (defaultSharedPreferences.getString(key, defaultUrl) ?: defaultUrl)
                    .trim()
                    .trimEnd('/')
            } catch (_: Exception) {
                ""
            }

        fun sync(context: Context) {
            try {
                val appContext = context.applicationContext
                val active = LocalShareManager.listLinks()
                val intent = Intent(appContext, LocalShareService::class.java)
                if (active.isEmpty()) {
                    appContext.stopService(intent)
                } else {
                    ContextCompat.startForegroundService(appContext, intent)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        fun getLanShareUrl(token: String): String {
            val ip = findLanIpv4() ?: "127.0.0.1"
            return "http://$ip:$DEFAULT_PORT/s/$token"
        }

        fun getPublicShareUrl(token: String): String? {
            val base = getRelayBaseUrl()
            if (base.isEmpty()) return null
            val normalized = if (base.startsWith("http://") || base.startsWith("https://")) {
                base
            } else {
                "https://$base"
            }
            return "$normalized/s/$token"
        }

        private fun findLanIpv4(): String? =
            try {
                NetworkInterface.getNetworkInterfaces()?.toList()
                    ?.filter { it.isUp && !it.isLoopback }
                    ?.flatMap { it.inetAddresses.toList() }
                    ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    ?.hostAddress
            } catch (_: Exception) {
                null
            }
    }
}
