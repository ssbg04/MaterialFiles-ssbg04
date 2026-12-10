/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.ftpserver

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.provider.ftp.client.Protocol
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FtpServer as FtpServerStorage
import me.zhanghai.android.files.storage.Storages
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat
import java.util.concurrent.ConcurrentHashMap

data class DiscoveredFtpDevice(
    val serviceName: String,
    val host: String,
    val port: Int,
    val anonymous: Boolean,
    val username: String
) {
    val displayName: String
        get() = serviceName.removePrefix(FtpLanDiscovery.SERVICE_NAME_PREFIX).ifBlank { serviceName }

    val url: String
        get() = "ftp://$host:$port"
}

/** Pure LAN host/port parser for deterministic JVM unit tests. */
object FtpLanUrlParser {
    fun parseLanAddress(raw: String, defaultPort: Int = 2121): Pair<String, Int>? {
        val cleaned = raw.trim()
            .removePrefix("ftp://")
            .removePrefix("ftps://")
            .substringBefore('/')
            .substringAfterLast('@')
            .trim()
        if (cleaned.isEmpty()) return null
        val colonIdx = cleaned.lastIndexOf(':')
        return if (colonIdx > 0 && cleaned.indexOf(':') == colonIdx) {
            val host = cleaned.substring(0, colonIdx).trim()
            val port = cleaned.substring(colonIdx + 1).trim().toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) null else host to port
        } else {
            cleaned to defaultPort
        }
    }
}

/**
 * Zero-dependency LAN FTP peer broadcast and discovery using Android's built-in NsdManager (mDNS).
 */
object FtpLanDiscovery {
    const val SERVICE_TYPE = "_materialfiles-ftp._tcp."
    const val SERVICE_NAME_PREFIX = "MaterialFiles-"

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var registeredServiceName: String? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private val discoveredMap = ConcurrentHashMap<String, DiscoveredFtpDevice>()
    private val _discoveredDevicesLiveData = MutableLiveData<List<DiscoveredFtpDevice>>(emptyList())
    val discoveredDevicesLiveData: LiveData<List<DiscoveredFtpDevice>> = _discoveredDevicesLiveData

    fun registerService(context: Context, port: Int, anonymous: Boolean, username: String?) {
        unregisterService(context)
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "$SERVICE_NAME_PREFIX${Build.MODEL}".take(60)
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("anon", if (anonymous) "1" else "0")
            if (!anonymous && !username.isNullOrBlank()) {
                setAttribute("user", username)
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                registeredServiceName = info.serviceName
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registeredServiceName = null
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                registeredServiceName = null
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        try {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            registrationListener = null
        }
    }

    fun unregisterService(context: Context) {
        val listener = registrationListener ?: return
        registrationListener = null
        registeredServiceName = null
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        try {
            nsdManager.unregisterService(listener)
        } catch (_: Exception) {
        }
    }

    fun startDiscovery(context: Context) {
        stopDiscovery(context)
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        discoveredMap.clear()
        emitDiscovered()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}

            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceName == registeredServiceName) {
                    return
                }
                @Suppress("DEPRECATION")
                try {
                    nsdManager.resolveService(
                        service,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}

                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                if (serviceInfo.serviceName == registeredServiceName) return
                                @Suppress("DEPRECATION")
                                val host = serviceInfo.host?.hostAddress ?: return
                                val port = serviceInfo.port
                                val anonAttr = serviceInfo.attributes["anon"]?.let { String(it) }
                                val userAttr = serviceInfo.attributes["user"]?.let { String(it) }
                                val device = DiscoveredFtpDevice(
                                    serviceName = serviceInfo.serviceName,
                                    host = host,
                                    port = port,
                                    anonymous = anonAttr != "0",
                                    username = userAttr.orEmpty()
                                )
                                discoveredMap[serviceInfo.serviceName] = device
                                emitDiscovered()
                            }
                        }
                    )
                } catch (_: Exception) {
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                if (discoveredMap.remove(service.serviceName) != null) {
                    emitDiscovered()
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                stopDiscovery(context)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            discoveryListener = null
        }
    }

    fun stopDiscovery(context: Context) {
        val listener = discoveryListener ?: return
        discoveryListener = null
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        try {
            nsdManager.stopServiceDiscovery(listener)
        } catch (_: Exception) {
        }
    }

    fun connectToLanFtp(
        context: Context,
        host: String,
        port: Int,
        username: String = Authority.ANONYMOUS_USERNAME,
        password: String = Authority.ANONYMOUS_PASSWORD,
        customName: String? = null
    ) {
        val resolvedUser = username.ifBlank { Authority.ANONYMOUS_USERNAME }
        val resolvedPass = if (resolvedUser == Authority.ANONYMOUS_USERNAME && password.isEmpty()) {
            Authority.ANONYMOUS_PASSWORD
        } else {
            password
        }
        val authority = Authority(
            protocol = Protocol.FTP,
            host = host,
            port = port,
            username = resolvedUser,
            mode = Authority.DEFAULT_MODE,
            encoding = Authority.DEFAULT_ENCODING
        )
        val existing = Settings.STORAGES.valueCompat
            .filterIsInstance<FtpServerStorage>()
            .firstOrNull { it.authority == authority }
        val storage = FtpServerStorage(
            id = existing?.id,
            customName = customName ?: existing?.customName ?: "LAN ($host)",
            authority = authority,
            password = resolvedPass,
            relativePath = ""
        )
        Storages.addOrReplace(storage)
        context.startActivitySafe(FileListActivity.createViewIntent(storage.path))
    }

    private fun emitDiscovered() {
        _discoveredDevicesLiveData.postValue(
            discoveredMap.values.sortedBy { it.displayName.lowercase() }
        )
    }
}
