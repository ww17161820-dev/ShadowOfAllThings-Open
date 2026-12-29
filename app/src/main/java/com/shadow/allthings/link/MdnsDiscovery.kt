package com.shadow.allthings.link

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * mDNS 局域网发现：监听标准服务 _home-assistant._tcp，
 * 解析出主机与端口后直接作为 Home Assistant 地址使用，免手输 IP。
 */
class MdnsDiscovery(private val context: Context) {

    data class Found(val name: String, val host: String, val port: Int) {
        val url: String get() = "http://$host:$port"
    }

    private val nsdManager: NsdManager? =
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var finished = false

    @Volatile
    var discovering: Boolean = false
        private set

    fun discover(onFound: (Found) -> Unit, onDone: (String) -> Unit) {
        if (!com.shadow.allthings.core.CapabilityGuard.isOn("device_link")) {
            onDone("设备连接中枢能力卡已关闭（CapabilityGuard: device_link）")
            return
        }
        val nsd = nsdManager
        if (nsd == null) {
            onDone("系统不支持 mDNS 发现")
            return
        }
        if (discovering) {
            onDone("正在发现中…")
            return
        }
        discovering = true
        finished = false
        acquireLock()
        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                Log.i(TAG, "开始发现 $serviceType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType.startsWith(SERVICE_TYPE)) {
                    pending.addLast(serviceInfo)
                    resolveNext(nsd, onFound, onDone)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "服务离线 ${serviceInfo.serviceName}")
            }

            override fun onDiscoveryStopped(serviceType: String) {
                finish(onDone, "mDNS 发现结束")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                finish(onDone, "mDNS 启动失败（错误码 $errorCode）")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                finish(onDone, "mDNS 停止失败（错误码 $errorCode）")
            }
        }
        listener = discoveryListener
        val started = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            true
        }.getOrElse {
            Log.w(TAG, "discoverServices 失败", it)
            false
        }
        if (!started) {
            finish(onDone, "mDNS 启动失败：${com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") { "服务发现不可用" }.getOrDefault("")}")
            return
        }
        handler.postDelayed({ stop() }, DISCOVERY_WINDOW_MS)
    }

    fun stop() {
        if (!discovering) return
        val nsd = nsdManager
        val current = listener
        listener = null
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") { if (nsd != null && current != null) nsd.stopServiceDiscovery(current) }
        finish(null, "mDNS 发现结束")
    }

    private fun resolveNext(
        nsd: NsdManager,
        onFound: (Found) -> Unit,
        onDone: (String) -> Unit
    ) {
        if (resolving) return
        val next = pending.removeFirstOrNull() ?: return
        resolving = true
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                resolving = false
                Log.w(TAG, "解析失败 ${serviceInfo.serviceName} code=$errorCode")
                resolveNext(nsd, onFound, onDone)
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                resolving = false
                val host = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") { serviceInfo.host?.hostAddress }.getOrNull()
                if (!host.isNullOrBlank() && serviceInfo.port > 0) {
                    onFound(Found(serviceInfo.serviceName, host, serviceInfo.port))
                }
                resolveNext(nsd, onFound, onDone)
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") { nsd.resolveService(next, resolveListener) }.onFailure {
            resolving = false
            Log.w(TAG, "resolveService 异常", it)
            resolveNext(nsd, onFound, onDone)
        }
    }

    private fun finish(onDone: ((String) -> Unit)?, message: String) {
        if (finished) return
        finished = true
        discovering = false
        releaseLock()
        onDone?.invoke(message)
    }

    private fun acquireLock() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("shadow-mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLock() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MdnsDiscovery") { multicastLock?.release() }
        multicastLock = null
    }

    companion object {
        private const val TAG = "ShadowMdns"
        private const val SERVICE_TYPE = "_home-assistant._tcp."
        private const val DISCOVERY_WINDOW_MS = 9000L
    }
}
