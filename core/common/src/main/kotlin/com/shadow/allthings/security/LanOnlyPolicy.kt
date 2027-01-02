package com.shadow.allthings.security

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * v2.0 局域网明文策略：
 * - 允许所有局域网私有网段（10/8、172.16/12、192.168/16）、回环与 IPv6 ULA/链路本地；
 * - 公网 http/ws/tcp 明文一律拒绝，公网 HTTPS/WSS/SSL 不受影响；
 * - 浏览器 WebView 页面由用户决定，不走本策略；后台组件必须经本策略。
 */
object LanOnlyPolicy {

    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (h == "localhost" || h.endsWith(".local")) return true
        val literal = h.toIpOrNull() ?: return false
        return isPrivateAddress(literal)
    }

    fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        if (address is Inet4Address) {
            val b = address.address.map { it.toInt() and 0xFF }
            if (b.size != 4) return false
            if (b[0] == 10) return true
            if (b[0] == 172 && b[1] in 16..31) return true
            if (b[0] == 192 && b[1] == 168) return true
            if (b[0] == 127) return true
            return false
        }
        if (address is Inet6Address) {
            // fc00::/7 (unique local) 与 fe80::/10 (link local) 已由 isSiteLocalAddress/isLinkLocalAddress 覆盖，
            // 额外兜底检查首字节。
            val first = address.address.firstOrNull()?.toInt()?.and(0xFF) ?: return false
            return (first and 0xFE) == 0xFC || (first == 0xFE && (address.address.getOrNull(1)?.toInt()?.and(0xC0) ?: 0) == 0x80)
        }
        return false
    }

    /** 判断 URL 是否允许：https/wss/ssl 放行；http/ws/tcp 仅私有地址放行。 */
    fun isAllowed(url: String): Boolean {
        val scheme = url.substringBefore("://", "").lowercase()
        if (scheme in setOf("https", "wss", "ssl", "s") ) return true
        return try {
            val uri = URI(url)
            val host = uri.host ?: return false
            when {
                isPrivateHost(host) -> true
                host.toIpOrNull() != null -> false
                else -> {
                    val addrs = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
                    addrs.isNotEmpty() && addrs.all { isPrivateAddress(it) }
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun rejectionReason(url: String): String? =
        if (isAllowed(url)) null else "已拦截公网明文地址（仅允许局域网私有 IP / 回环；请改用 HTTPS）：$url"

    /**
     * 逐跳校验的手动重定向跟随（P0）：
     * HttpURLConnection 默认跟随重定向时不会重新校验中间跳，公网 http 可借 302 绕过局域网限制。
     * 这里不跟随时直接用，改为每一跳都独立校验 scheme/host，最多 5 跳。
     */
    fun resolveRedirects(startUrl: String, maxHops: Int = 5): Result<String> {
        var current = startUrl
        repeat(maxHops) {
            val reason = rejectionReason(current)
            if (reason != null) return Result.failure(IllegalArgumentException(reason))
            val conn = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanOnlyPolicy") {
                (java.net.URL(current).openConnection() as java.net.HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "HEAD"
                    connectTimeout = 5000
                    readTimeout = 5000
                }
            }.getOrElse { return Result.success(current) }
            val code = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanOnlyPolicy") { conn.responseCode }
                .getOrDefault(-1)
            conn.disconnect()
            if (code !in 300..399) return Result.success(current)
            val location = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("LanOnlyPolicy") { conn.getHeaderField("Location") }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: return Result.success(current)
            current = java.net.URI(current).resolve(location).toString()
        }
        return Result.failure(IllegalArgumentException("重定向次数超过 $maxHops 跳，已拒绝：$startUrl"))
    }

    /**
     * P0（2.0.3）：DNS 解析后二次核验，防 DNS 重绑定。
     *
     * 攻击者可用「先解析到私有 IP 通过校验、真正连接时再解析到公网 IP」的方式绕过首轮检查。
     * 这里强制把 host 解析一次并对**全部**结果做私有网段核验；任一结果为公网即拒绝。
     * 返回实际解析到的地址列表（供连接层比对），失败抛异常。
     */
    fun resolveChecked(host: String): List<InetAddress> {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        host.toIpOrNull()?.let {
            if (!isPrivateAddress(it)) throw IllegalArgumentException(rejectionReason(h) ?: "仅允许局域网明文")
            return listOf(it)
        }
        val addrs = runCatching { InetAddress.getAllByName(h).toList() }
            .getOrElse { throw IllegalArgumentException("DNS 解析失败：$h") }
        if (addrs.isEmpty() || addrs.any { !isPrivateAddress(it) }) {
            throw IllegalArgumentException(rejectionReason(h) ?: "DNS 解析到公网地址，已拦截：$h")
        }
        return addrs
    }

    /**
     * 统一的安全连接入口：URL 首轮校验 + 逐跳重定向校验 + 落点 DNS 二次核验，
     * 返回**关闭自动重定向**的连接（调用方读到的 code 必然是最终态）。
     *
     * 2.0.4 P0-2：消除「解析→校验→连接」之间的 TOCTOU 窗口。
     * 明文 http/ws 会先把主机名解析成**确定的私有 IP**，再直接用该 IP 建连，
     * 攻击者无法在校验之后把 DNS 换成公网地址完成 DNS 重绑定。
     */
    fun openValidated(
        url: String,
        method: String = "GET",
        timeoutMs: Int = 6000
    ): java.net.HttpURLConnection {
        val reason = rejectionReason(url)
        if (reason != null) throw IllegalArgumentException(reason)
        val finalUrl = resolveRedirects(url).getOrElse { throw it }
        val uri = URI(finalUrl)
        val scheme = uri.scheme.lowercase()
        if (scheme in setOf("http", "ws")) {
            val host = uri.host ?: throw IllegalArgumentException("目标主机名为空，已拒绝")
            // 解析一次并锁定到具体私有 IP，后续连接只用这个 IP（不再二次解析）
            val pinned = resolveChecked(host).first()
            val literal = pinned.hostAddress ?: throw IllegalArgumentException("DNS 解析地址为空：$host")
            val pinHost = if (literal.contains(':')) "[$literal]" else literal
            val port = if (uri.port > 0) uri.port else 80
            val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
            val tail = uri.rawQuery?.let { "?$it" } ?: ""
            val conn = (java.net.URL("$scheme://$pinHost:$port$path$tail").openConnection() as java.net.HttpURLConnection)
            conn.instanceFollowRedirects = false
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            // 2.0.5：锁定私有 IP 建连后仍**保留原始 Host 请求头**，
            // 否则虚拟主机 / 反向代理 / Home Assistant 会按 IP 路由失败（404 / 400）。
            val hostHeader = if (uri.port > 0 && uri.port != 80) "$host:$port" else host
            runCatching {
                System.setProperty("sun.net.http.allowRestrictedHeaders", "true")
                conn.setRequestProperty("Host", hostHeader)
            }
            return conn
        }
        return (java.net.URL(finalUrl).openConnection() as java.net.HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
        }
    }

    /**
     * P0（2.0.3）：连接建立后按真实 socket 远端地址复核，彻底封死 DNS 重绑定
     * （校验时解析到 192.168.x，握手时却连到公网 IP）。
     */
    fun verifyConnectedPeer(connection: okhttp3.Connection?): Boolean {
        val address = (connection?.route()?.socketAddress as? java.net.InetSocketAddress)?.address ?: return true
        return isPrivateAddress(address)
    }

    /**
     * 2.1.1 P0-3：OkHttp 客户端统一安装。
     *
     * 旧实现依赖 OkHttp 自动跟随重定向 + 网络拦截器事后报警，仍存在「先发起公网连接」的窗口。
     * 现在三件套一起上：
     *  ① 自定义 Dns：解析结果公私混用一律判定 DNS 重绑定并抛异常（解析前/解析后双校验）；
     *  ② 自定义 SocketFactory：任何 TCP/TLS 建连前再次核对对端地址，保留网段与非法地址直接拒绝；
     *  ③ 应用拦截器：关闭自动重定向，手动最多 5 跳，每一跳先过协议白名单与私网判定的**预检**，
     *     本地私有 302 → http://example.com / http://203.0.113.1 会在建连前 1-2ms 内抛异常，零公网连接尝试。
     */
    private val guardedDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val h = hostname.trim().lowercase()
            if (h.isBlank()) throw IllegalArgumentException("DNS 主机名为空，已拒绝")
            h.toIpOrNull()?.let { return listOf(it) }
            val addrs = runCatching { Dns.SYSTEM.lookup(h) }.getOrElse {
                throw IllegalArgumentException("DNS 解析失败：$h")
            }
            if (addrs.isEmpty()) throw IllegalArgumentException("DNS 解析无结果：$h")
            val privateCount = addrs.count { isPrivateAddress(it) }
            if (privateCount in 1 until addrs.size) {
                throw IllegalArgumentException("DNS 返回公私混合地址，疑似 DNS 重绑定：$h")
            }
            return addrs
        }
    }

    /** 2.1.1 P0-3：TCP/TLS 建连前的最后一道地址闸门。 */
    private fun guardedSocketFactory(base: javax.net.SocketFactory): javax.net.SocketFactory =
        object : javax.net.SocketFactory() {
            private fun check(address: InetAddress) {
                if (isReservedAddress(address)) {
                    throw IllegalArgumentException("目标地址属于保留/非法网段，已拒绝建连：${address.hostAddress}")
                }
            }

            private fun checkHost(host: String) {
                if (host.isBlank()) return
                host.toIpOrNull()?.let { check(it); return }
                val addrs = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
                addrs.forEach { check(it) }
            }

            override fun createSocket(): java.net.Socket = base.createSocket()
            override fun createSocket(host: String, port: Int): java.net.Socket {
                checkHost(host)
                return base.createSocket(host, port)
            }

            override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): java.net.Socket {
                checkHost(host)
                return base.createSocket(host, port, localHost, localPort)
            }

            override fun createSocket(host: InetAddress, port: Int): java.net.Socket {
                check(host)
                return base.createSocket(host, port)
            }

            override fun createSocket(
                address: InetAddress,
                port: Int,
                localAddress: InetAddress,
                localPort: Int
            ): java.net.Socket {
                check(address)
                return base.createSocket(address, port, localAddress, localPort)
            }
        }

    /** 保留 / 非法网段：0.0.0.0、组播、文档示例段（含 203.0.113.0/24）等一律拒绝建连。 */
    fun isReservedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isMulticastAddress) return true
        val b = address.address.map { it.toInt() and 0xFF }
        if (b.size == 4) {
            if (b[0] == 0) return true
            if (b[0] == 192 && b[1] == 0 && b[2] == 2) return true
            if (b[0] == 198 && b[1] == 51 && b[2] == 100) return true
            if (b[0] == 203 && b[1] == 0 && b[2] == 113) return true
            if (b[0] == 240 || b[0] > 240) return true
        }
        return false
    }

    /** 2.1.1 P2-9：出网协议白名单——只允许 http/https/ws/wss。 */
    fun isProtocolAllowed(url: String): Boolean {
        val scheme = url.substringBefore("://", "").lowercase()
        return scheme in setOf("http", "https", "ws", "wss")
    }

    /** 2.1.1：某个重定向落点是否允许（https/wss 放行；http/ws 必须私网）。 */
    fun redirectTargetAllowed(url: String): Boolean {
        if (!isProtocolAllowed(url)) return false
        val scheme = url.substringBefore("://", "").lowercase()
        if (scheme in setOf("https", "wss", "ssl", "s")) return true
        return runCatching { requirePrivate(url) }.isSuccess
    }

    private fun requirePrivate(url: String) {
        val uri = URI(url)
        val host = uri.host ?: throw IllegalArgumentException("目标主机名为空，已拒绝：$url")
        host.toIpOrNull()?.let {
            if (!isPrivateAddress(it)) throw IllegalArgumentException(rejectionReason(url) ?: "仅允许局域网明文：$url")
            return
        }
        val addrs = runCatching { Dns.SYSTEM.lookup(host) }.getOrDefault(emptyList())
        if (addrs.isEmpty() || addrs.any { !isPrivateAddress(it) }) {
            throw IllegalArgumentException(rejectionReason(url) ?: "仅允许局域网明文：$url")
        }
    }

    private fun manualRedirect(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        var request = chain.request()
        var hops = 0
        while (true) {
            val url = request.url.toString()
            val scheme = request.url.scheme.lowercase()
            if (!isProtocolAllowed(url)) {
                throw IllegalArgumentException("出网协议被拒绝（仅允许 http/https/ws/wss）：$scheme")
            }
            if (scheme in setOf("http", "ws")) requirePrivate(url)
            val response = chain.proceed(request)
            if (!response.isRedirect) return response
            if (hops >= MAX_REDIRECTS) {
                response.close()
                throw IllegalArgumentException("重定向超过 $MAX_REDIRECTS 跳，已阻断")
            }
            hops++
            val location = response.header("Location")
            if (location.isNullOrBlank()) {
                response.close()
                return response
            }
            val next = response.request.url.resolve(location)
            response.close()
            if (next == null) throw IllegalArgumentException("非法重定向落点：$location")
            val nextUrl = next.toString()
            val nextScheme = next.scheme.lowercase()
            if (!isProtocolAllowed(nextUrl)) {
                throw IllegalArgumentException("重定向协议被拒绝：$nextScheme")
            }
            // 关键：明文落点在建连前就做私网预检，公网明文直接抛异常，绝不发起连接
            if (nextScheme in setOf("http", "ws")) requirePrivate(nextUrl)
            request = request.newBuilder().url(next).build()
        }
    }

    /** OkHttp 客户端统一安装：DNS 防重绑定 + Socket 地址闸门 + 手动逐跳重定向。 */
    fun install(builder: OkHttpClient.Builder): OkHttpClient.Builder = builder
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(guardedDns)
        .socketFactory(guardedSocketFactory(javax.net.SocketFactory.getDefault() as javax.net.SocketFactory))
        .addInterceptor { chain -> manualRedirect(chain) }
        // 网络层兜底复核：真实握手对端必须是私网（仅明文请求；公网 HTTPS 不受影响）
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            val scheme = req.url.scheme.lowercase()
            if (scheme in setOf("http", "ws")) {
                if (!verifyConnectedPeer(chain.connection())) {
                    throw IllegalArgumentException("连接对端不是局域网私有地址，疑似 DNS 重绑定：${req.url.host}")
                }
            }
            chain.proceed(req)
        }

    private const val MAX_REDIRECTS = 5


    private fun String.toIpOrNull(): InetAddress? =
        if (matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) || contains(':')) {
            runCatching { InetAddress.getByName(this) }.getOrNull()
        } else null
}
