package com.shadow.allthings.dialog

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 网络哨兵：系统网络回调驱动，状态变化即时推送到 UI。
 * 离线时全系统照常运转；上线时自动叠加云端大脑能力。
 */
class NetworkSentinel(context: Context) {

    data class State(
        val online: Boolean,
        val transport: String,
        val since: Long = System.currentTimeMillis()
    ) {
        val label: String get() = if (online) "上线" else "离线"
    }

    private val connectivity =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private var last: State? = null

    private val _state = MutableStateFlow(probe())
    val state: StateFlow<State> = _state

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _state.value = probe()
        }

        override fun onLost(network: Network) {
            _state.value = probe()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            _state.value = probe()
        }
    }

    init {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("NetworkSentinel") { connectivity.registerDefaultNetworkCallback(callback) }
    }

    fun isOnline(): Boolean = _state.value.online

    fun refresh() {
        _state.value = probe()
    }

    private fun probe(): State {
        val active = connectivity.activeNetwork
        val caps = active?.let { connectivity.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val transport = when {
            caps == null -> "无连接"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "蜂窝"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "其他"
        }
        val previous = last
        val since = if (previous != null && previous.online == online) previous.since
        else System.currentTimeMillis()
        return State(online, transport, since).also { last = it }
    }
}
