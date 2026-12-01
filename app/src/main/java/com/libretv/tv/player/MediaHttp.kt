package com.libretv.tv.player

import com.libretv.tv.data.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

/**
 * 本机有没有**真正能出去**的 IPv6（带缓存：探测不便宜，30 秒算一次就够）。
 *
 * ## 只认网卡地址是不够的（2026-11-28 线上问题）
 *
 * 用户报「88看球 的线路 D1 / A1 官网能播，APP 黑屏」。
 *
 * 实测 `hello.ooo0ooo.top`（线路 D1）解析出 **8 个 AAAA 记录**，
 * 而 `www.rtmpcdn.com`（A1）只有 A 记录。盒子的 `hasIpv6` 只检查
 * 「网卡上有没有非链路本地的 IPv6 地址」—— 很多宽带会给盒子分配一个
 * 全局 IPv6（`:xxxx` 那种），但**运营商并没有真正放通 IPv6 出口**。
 *
 * 于是这里判定「有 IPv6」，把 8 个 AAAA 全排到前面，OkHttp 挨个试这 8 个
 * 连不通的地址（每个都要等 connect timeout），最后才轮到 IPv4。
 * 表现就是：**点下去黑屏十几秒，然后失败**。
 *
 * ## 现在的做法
 *
 * 两道门槛：
 * 1. 网卡上有全局 IPv6 地址（原逻辑）
 * 2. **并且**真的能连上一个 IPv6 目标（探测一次，结果缓存 30 秒）
 *
 * 第 2 步用 `Inet6Address` 直连一个已知可用的 IPv6（Google/Cloudflare DNS），
 * 500ms 超时。连不上就认为「没有 IPv6 出口」，回落纯 IPv4 排序 ——
 * 这样哪怕运营商只给了地址没给路由，也不会拖慢播放。
 */
private val hasIpv6: Boolean
    get() {
        val now = System.currentTimeMillis()
        if (ipv6CheckedAt != 0L && now - ipv6CheckedAt < 30_000L) return ipv6Available
        val hasLocalV6 = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { nif ->
                nif.isUp && !nif.isLoopback &&
                        nif.inetAddresses.toList().any { a ->
                            a is Inet6Address && !a.isLinkLocalAddress &&
                                    !a.isLoopbackAddress && !a.isAnyLocalAddress
                        }
            }
        }.getOrDefault(false)
        ipv6Available = hasLocalV6 && probeIpv6Egress()
        ipv6CheckedAt = now
        return ipv6Available
    }

/**
 * 真的能不能连出去IPv6：直连一个 IPv6 字面量地址试一下。
 *
 * 用 Cloudflare DNS 的 `2606:4700:4700::1111:443` —— 全球任播、不需要 DNS、
 * 不依赖任何第三方域名解析，纯测「本机到 IPv6 公网有没有路由」。
 *
 * 500ms 超时：够一次同城 RTT，连不上就是真没有出口。
 * 放在子线程里跑，绝不阻塞解析调用方。
 */
private fun probeIpv6Egress(): Boolean = runCatching {
    val task = java.util.concurrent.FutureTask {
        runCatching {
            val addr = java.net.InetAddress.getByName("2606:4700:4700::1111")
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress(addr, 443), 500)
                true
            }
        }.getOrDefault(false)
    }
    val th = Thread(task, "ipv6-probe").apply { isDaemon = true }
    th.start()
    task.get(900, java.util.concurrent.TimeUnit.MILLISECONDS)
}.getOrDefault(false)

@Volatile
private var ipv6Available = false

@Volatile
private var ipv6CheckedAt = 0L

/**
 * IPv6 优先的解析器。
 *
 * 只在「本机确实有 IPv6 出口」时才把 AAAA 记录排前面；没有 IPv6 就原样返回，
 * 交给 OkHttp 自己按序试。
 *
 * 为什么需要它：我们碰到的这类直播源（`http://域名:端口/频道名`）常常只在 IPv6 上监听，
 * 但域名同时挂着一条连不通的 A 记录。按默认顺序先试 IPv4，就要白等一个连接超时
 * （以前是 15 秒），换台时每个台都要白等一次。
 *
 * ## 按域名的 IPv6 失败黑名单（2026-11-28 加）
 *
 * 「整机有 IPv6 出口」不代表「这个域名的 IPv6 也通」。实测 88看球 的线路
 * `hello.ooo0ooo.top` 有 8 个 AAAA，某些网络下全连不上，而 IPv4 好好能用。
 *
 * 所以再加一层：某个域名**第一次**用 IPv6 连失败后，60 秒内不再给它排 IPv6 优先，
 * 直接走 NAT64/IPv4。失败信号由 [noteIpv6Failure] 从播放错误回调里打进来。
 */
private object Ipv6FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        if (all.size <= 1) return all
        val v6 = all.filterIsInstance<Inet6Address>()
        if (v6.isEmpty() || !hasIpv6) return all
        // 这个域名的 IPv6 最近连挂过 → 这次把 IPv4 放前面，别再白等一遍
        if (isIpv6Blacklisted(hostname)) {
            return all.filterNot { it is Inet6Address } + v6
        }
        return v6 + all.filterNot { it is Inet6Address }
    }
}

/** 域名 → 记进黑名单的时刻 */
private val ipv6FailAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
private const val IPV6_FAIL_TTL_MS = 60_000L

private fun isIpv6Blacklisted(host: String): Boolean {
    val at = ipv6FailAt[host] ?: return false
    if (System.currentTimeMillis() - at < IPV6_FAIL_TTL_MS) return true
    ipv6FailAt.remove(host)
    return false
}

/**
 * 记一次「这个域名的 IPv6 连不上」。
 *
 * 由 PlayerController 的播放错误回调调用：错误信息里出现
 * `UnknownHost` / `ConnectException` / `SocketTimeout` 且 URL 域名有 AAAA 时打进来。
 * 只影响该域名 60 秒，过后自动恢复（网络可能真的恢复了）。
 */
fun noteIpv6Failure(url: String) {
    runCatching {
        val host = java.net.URI(url).host ?: return
        if (host.isBlank()) return
        ipv6FailAt[host] = System.currentTimeMillis()
        DebugLog.log("MediaHttp", "IPv6 连接失败，60 秒内 $host 优先走 IPv4")
    }
}

/**
 * 播放器专用网络层（直播取流走这里）。
 *
 * 为什么不用 media3 自带的 `DefaultHttpDataSource`：
 *
 * 它底层是 `HttpURLConnection`，连接复用（keep-alive）的池子是**进程级全局**的，
 * App 自己既看不到也清不掉。直播源里有一类特别不友好的：连接建立后服务端不吭声、
 * 也不回数据，在我们这边读超时之前它就一直半死在那里 —— 这条半死连接会被塞回全局池，
 * 之后每一次同域名的请求都优先捡它，于是「一个频道卡住，后面所有频道全卡住」，
 * 换台、重进页面都没用（池子是进程级的，换播放器实例也清不掉），只有杀进程才恢复。
 * 用户看到的就是「前面几个台好好的，一个台放不出来之后全废了」，而同一台机器上
 * 别的 App 却能放 —— 因为那是另一个进程、另一个连接池。
 *
 * 换成 OkHttp 之后，连接池是我们自己的，出问题可以 `evictAll()` 一把清干净，
 * 还能顺手做一件对 IPv6-only 源很关键的事：解析结果里优先用 IPv6。
 */
internal object MediaHttp {

    /**
     * 连接池：直播 HLS 是「一个分片一个请求」，两三分片之间只隔几秒。
     *
     * 以前 keep-alive 只留 5 秒、池子只留 2 条，等于每拉一两个分片就得重新
     * TCP 握手一次。面板对并发连接本来就抠（有的还要排队），新连接往往比
     * 复用旧连接慢好几倍 —— 表现出来就是「每隔一会儿卡一下」。
     * VLC 全程一条连接打到底，所以它顺。
     *
     * 现在 keep-alive 放到 30 秒、池子 4 条：清单和分片基本都能复用，
     * 空闲连接还是会被系统回收，不至于攒一堆死连接。
     */
    private val pool = ConnectionPool(4, 30, TimeUnit.SECONDS)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(pool)
        .dns(Ipv6FirstDns)
        // 连不上就换下一个地址（OkHttp 会按解析结果逐个试），别死等 15 秒
        .connectTimeout(8, TimeUnit.SECONDS)
        // 直播分片可能来得慢，但也不能像以前那样 20 秒才发现已经死了
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        // 直播是长连接，绝不能设 callTimeout，否则播到一半会被自己掐断
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 交给 media3 建 DataSource 用 */
    fun client(): OkHttpClient = client

    /**
     * 短平快的探测用客户端：只拿来「顺手读一眼清单」。
     *
     * 读清单发生在起播那一瞬间（和 [com.libretv.tv.PlayerController] 里的 sniff 同一个位置，
     * 本来就是同步请求），所以总预算必须掐死 —— 1.5 秒拿不到就当没有，
     * 千万别让一个半死的面板把起播拖成黑屏。
     */
    private val quick: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(1_200, TimeUnit.MILLISECONDS)
            .readTimeout(1_200, TimeUnit.MILLISECONDS)
            .writeTimeout(1_200, TimeUnit.MILLISECONDS)
            .callTimeout(1_500, TimeUnit.MILLISECONDS)
            // 探测请求不参与连接复用计数，别把刚建好的连接占住
            .connectionPool(ConnectionPool(2, 10, TimeUnit.SECONDS))
            .build()
    }

    fun quickClient(): OkHttpClient = quick

    /**
     * 证书过期源的宽松版：只在 [TlsCompat] 把该域名标成「证书有问题」之后才用。
     * 配置完全沿用上面的连接池 / IPv6 优先 / 超时，只是不校验证书。
     */
    private val relaxedClient: OkHttpClient by lazy {
        com.libretv.tv.data.TlsCompat.relax(client.newBuilder()).build()
    }

    /** 按 URL 选客户端：正常源走严格校验，只有被标记过的域名才放宽 */
    fun clientFor(url: String?): OkHttpClient =
        if (com.libretv.tv.data.TlsCompat.isRelaxed(com.libretv.tv.data.TlsCompat.hostOf(url))) {
            relaxedClient
        } else {
            client
        }

    /**
     * 把所有连接一次性掐掉：正在飞的请求取消，池里的空闲连接清空。
     *
     * 只在「这一路确定出问题了」的时候调（起播超时、播放报错），
     * 否则会把正常的复用连接也一起干掉，换台白多几次握手。
     */
    fun dropAll(reason: String) {
        runCatching { client.dispatcher.cancelAll() }
        runCatching { pool.evictAll() }
        DebugLog.log("已清空播放连接池（$reason）")
    }

    /**
     * 把域名解析出来的地址记进日志。
     *
     * IPv6-only 的源出问题时，第一个要确认的就是「到底解析出了什么、我们连的是哪个地址」。
     * 不记这一条，日志里只剩「一直缓冲」，根本看不出是连不上还是连上了没数据。
     */
    fun logAddresses(url: String) {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return
        if (host.isBlank()) return
        logScope.launch {
            val list = withTimeoutOrNull(3_000) {
                runCatching { runInterruptible { Ipv6FirstDns.lookup(host) } }.getOrNull()
            }
            if (list.isNullOrEmpty()) {
                DebugLog.log("DNS $host → 解析失败或超时")
            } else {
                val ipv6Note = if (hasIpv6) "（本机有 IPv6，已优先用 IPv6）" else "（本机没有 IPv6）"
                DebugLog.log("DNS $host → " + list.joinToString(" ") { it.hostAddress ?: "?" } + ipv6Note)
            }
        }
    }

    /** 日志用的长驻小协程作用域，别跟着某一路播放一起死 */
    private val logScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
