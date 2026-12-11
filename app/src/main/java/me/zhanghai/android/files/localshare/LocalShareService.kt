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
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.okHttpClient
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.WakeWifiLock
import me.zhanghai.android.files.util.valueCompat
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Foreground service hosting both the LAN HTTP share server (port 8765) and outbound
 * Cloudflare Worker Durable Object WebSocket relays for outside-network links.
 */
class LocalShareService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler by lazy { LocalShareRequestHandler(LocalShareManager.getStore()) }
    private val relayClient by lazy {
        okHttpClient.newBuilder()
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    private lateinit var wakeWifiLock: WakeWifiLock
    private var serverSocket: ServerSocket? = null
    private val activeRelaySockets = ConcurrentHashMap<String, WebSocket>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wakeWifiLock = WakeWifiLock(LocalShareService::class.java.simpleName)
        wakeWifiLock.isAcquired = true
        startForegroundNotification()
        startLanHttpServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SHARING) {
            for (link in LocalShareManager.listLinks()) {
                LocalShareManager.revoke(link.token)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val activeLinks = LocalShareManager.listLinks()
        if (activeLinks.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        wakeWifiLock.isAcquired = true
        startForegroundNotification(activeLinks.size)
        syncCloudflareRelays(activeLinks)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep serving active share links even when the user leaves the app in Recents.
        val activeLinks = LocalShareManager.listLinks()
        if (activeLinks.isNotEmpty()) {
            syncCloudflareRelays(activeLinks)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (this::wakeWifiLock.isInitialized) {
            wakeWifiLock.isAcquired = false
        }
        for (ws in activeRelaySockets.values) {
            try {
                ws.close(1000, "Service stopped")
            } catch (_: Exception) {
            }
        }
        activeRelaySockets.clear()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundNotification(linkCount: Int = 1) {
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
            .setContentText(getString(R.string.local_share_notification_text, linkCount, DEFAULT_PORT))
            .setContentIntent(openLinksIntent)
            .addAction(0, getString(R.string.local_share_stop_action), stopIntent)
            .setOngoing(true)
            .build()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun startLanHttpServer() {
        serviceScope.launch {
            val socket = try {
                ServerSocket(DEFAULT_PORT)
            } catch (_: Exception) {
                return@launch
            }
            serverSocket = socket
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                launch { handleLanClient(client) }
            }
        }
    }

    private fun handleLanClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
            val input = BufferedInputStream(s.getInputStream())
            val req = readHttpRequest(input) ?: return
            val resp = handler.handle(req)
            val out = s.getOutputStream()
            val headerBlock = buildString {
                append("HTTP/1.1 ").append(resp.status).append(' ').append(statusText(resp.status)).append("\r\n")
                for ((k, v) in resp.headers) {
                    append(k).append(": ").append(v).append("\r\n")
                }
                if (resp.headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                    append("Content-Length: ").append(resp.body.size).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            out.write(headerBlock.toByteArray(Charsets.ISO_8859_1))
            if (resp.body.isNotEmpty()) {
                out.write(resp.body)
            }
            out.flush()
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
        val relayBase = Settings.LOCAL_SHARE_RELAY_URL.valueCompat.trim().trimEnd('/')
        val wantedTokens = links
            .filter { it.publicRelayEnabled && relayBase.isNotEmpty() }
            .associateBy { it.token }

        for (existingToken in activeRelaySockets.keys.toList()) {
            if (existingToken !in wantedTokens) {
                activeRelaySockets.remove(existingToken)?.close(1000, "Link disabled or revoked")
            }
        }

        for ((token, link) in wantedTokens) {
            if (!activeRelaySockets.containsKey(token)) {
                connectRelayWebSocket(relayBase, link)
            }
        }
    }

    private fun connectRelayWebSocket(relayBase: String, link: LocalShareLink) {
        val wsBase = when {
            relayBase.startsWith("https://") -> "wss://" + relayBase.removePrefix("https://")
            relayBase.startsWith("http://") -> "ws://" + relayBase.removePrefix("http://")
            else -> "wss://$relayBase"
        }
        val request = Request.Builder()
            .url("$wsBase/host/${link.token}?hostKey=${link.hostKey}")
            .build()
        val socket = relayClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    serviceScope.launch {
                        handleRelayMessage(webSocket, text)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    activeRelaySockets.remove(link.token, webSocket)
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
                }
            }
        )
        activeRelaySockets[link.token] = socket
    }

    private fun handleRelayMessage(webSocket: WebSocket, text: String) {
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        if (json.optString("type") != "http_request") return
        val id = json.optString("id")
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
        val body = if (bodyB64.isNotEmpty()) Base64.decode(bodyB64, Base64.DEFAULT) else ByteArray(0)
        val resp = handler.handle(SimpleHttpRequest(method, path, query, headers, body))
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
    }

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        303 -> "See Other"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        410 -> "Gone"
        else -> "Error"
    }

    companion object {
        const val DEFAULT_PORT = 8765
        private const val ACTION_STOP_SHARING = "me.zhanghai.android.files.action.STOP_LOCAL_SHARING"
        private const val CHANNEL_ID = "local_share_channel"
        private const val NOTIFICATION_ID = 7301
        private const val MAX_BODY_BYTES = 25 * 1024 * 1024

        fun sync(context: Context) {
            try {
                val active = LocalShareManager.listLinks()
                val intent = Intent(context, LocalShareService::class.java)
                if (active.isEmpty()) {
                    context.stopService(intent)
                } else {
                    ContextCompat.startForegroundService(context, intent)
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
            val base = Settings.LOCAL_SHARE_RELAY_URL.valueCompat.trim().trimEnd('/')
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
