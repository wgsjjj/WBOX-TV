package com.libretv.tv.data.spider

import android.content.Context
import com.libretv.tv.data.BgGate
import com.libretv.tv.data.HttpClient
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.SpiderPic
import com.libretv.tv.data.VodCategory
import com.libretv.tv.data.VodDetail
import com.libretv.tv.data.VodItem
import com.libretv.tv.data.VodPlayLine
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * spider 站的调用桥。
 *
 * 作用是把 jar 里那些 `csp_XXX` 类的方法返回值（TVBox 那套 JSON）翻译成项目自己的
 * [VodItem] / [VodDetail]，这样上层（搜索、详情、播放）完全不用知道底下是 HTTP 采集站
 * 还是在跑别人的 jar。
 *
 * ## 为什么全靠反射
 * 站点类来自运行时 `DexClassLoader`，编译期根本不存在，只能 `Method.invoke`。
 * 参数基本都用基类签名：
 * ```
 * homeContent(Z)String
 * categoryContent(String tid, String pg, Z filter, HashMap extend)String
 * detailContent(List<String> ids)String
 * searchContent(String key, Z quick)String
 * playerContent(String flag, String id, List<String> vipFlags)String
 * ```
 * 这几个方法都定义在 `com.github.catvod.crawler.Spider` 上，`getMethod` 拿得到继承来的，
 * 不用管具体站有没有覆盖。
 *
 * ## 为什么必须自己控制超时
 * 协程的 `withTimeoutOrNull` **掐不断**这里的阻塞调用（jar 内部是同步 OkHttp），
 * 到点了协程被取消，底层线程还在那儿跑、连接还占着。85 个站一起搜的时候，
 * 一个卡死的站就能把线程池吃满。所以统一走 [callWithTimeout]：线程池 + `Future.get(ms)`。
 */
object SpiderBridge {

    private const val TAG = "Spider"
    private const val DEFAULT_TIMEOUT_MS = 12_000L

    /**
     * 换播放地址（`playerContent`）的上限。
     *
     * 比搜索宽得多：这一步站里常要再抓一次播放页、调一次接口、拼一次 m3u8，
     * 实测「爱美剧4K」在 12 秒的旧上限下稳定超时（日志：SpiderTimeout 超过 12000ms），
     * 而站点本身能出地址 —— 蜂蜜影视那边默认给的时间也远大于 12 秒。
     *
     * 真正的上限还会被配置里的 `timeout` 字段抬高（见 [playTarget]）。
     */
    private const val PLAY_TIMEOUT_MS = 30_000L

    /** 搜索里每个站的默认上限：比 CMS 源宽松一点，spider 站常要翻两跳 */
    const val SEARCH_TIMEOUT_MS = 12_000L

    /**
     * 聚合搜索（虚拟源「TVBox」）一次最多问几个站。
     *
     * ## 2026-11-29 从 12 提到 40（覆盖全部站点）
     *
     * 用户反馈「订阅里加了「🌼茉莉 • 1080🌼」这个站，重新获取了也搜不到」。
     *
     * 查下来根因就是这里：WBOX.json 有 **27 个可搜站**，而聚合搜索硬性 `take(12)`，
     * 排在第 13 位之后的一律**永远搜不到**。茉莉正好排第 27 位，
     * 连它的搜索请求都没发出去过。
     *
     * 这不是个例 —— 咕咕动漫、海星、叽哔、番茄、樱花、兔小贝、红果、去看吧、
     * 海外1080、半日1080、剧圈、影探、咸鱼、苹果4K **一共 16 个站全都受影响**。
     *
     * ## 为什么放宽不会拖慢首屏
     *
     * `aggregate` 用的是 `ExecutorCompletionService`：谁先回来就先交给调用方
     * （见下面的长注释）。提高站点上限只是**让更多站进入队列**，
     * 前 12 个该多快还是多快，用户看到第一条结果的时间不变。
     *
     * 到 [AGG_TIMEOUT_MS] 还没跑完的照样丢掉，已经回来的照用。
     * 所以最坏情况仍是 12 秒，只是「能搜到的站」从 12 个变成全部。
     *
     * 40 是个留余量的值：当前配置 27 个可搜站，以后加站也不用再改这里。
     */
    const val AGG_MAX_SITES = 40

    /**
     * 聚合搜索同时跑几个站。
     *
     * **等于站数**（2026-11-12 从 8 提到 12）。
     *
     * 以前是 8 并发跑 12 个站：后 4 个站要排队，而排在前面的 PanSou / JjSou 这种
     * 一站能卡满 8 秒，等它们腾出线程，整轮 12 秒已经到点 —— 后面几个站根本没被
     * 问过就被砍了。日志里表现为「8 个站 4 个有结果」，而且每次少掉的站还不一样。
     *
     * 全部并发之后，整轮耗时 = 最慢那个站自己，不再被排队拖长。
     *
     * ## 2026-11-29 提到 20
     *
     * 站点上限提到 40 之后，12 个线程要分 4 批才能跑完，
     * 后面的站会一直在排队 —— 而超时只有 12 秒，等于还是搜不到。
     * 提到 20 让 27 个站基本两批跑完，绝大多数能在超时前返回。
     *
     * 不再无脑提到 40：每个站内部还会开 OkHttp 连接，
     * 40 个线程同时打会把盒子的连接数和内存吃满（低端盒子只有 1~2GB）。
     */
    const val AGG_CONCURRENCY = 20

    /** 聚合搜索整轮上限：到点把还没回来的站丢掉，已经回来的照用 */
    const val AGG_TIMEOUT_MS = 12_000L

    /**
     * 配置里很多站写着 `timeout: 60`（网盘搜索站要并发查好几个网盘，确实慢），
     * 但让用户在搜索页干等一分钟不现实 —— 配置值只当参考，实际封顶这个数。
     */
    private const val MAX_SEARCH_MS = 12_000L

    @Volatile
    private var appContext: Context? = null

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /** 这条源要不要走 spider 路径（CMS 采集站的 apiUrl 是 http 开头，不会命中） */
    fun isSpider(apiUrl: String): Boolean = apiUrl.startsWith("csp_")

    /** 已导入的站里，有哪些是可搜的 */
    fun searchableSites(context: Context): List<SpiderSite> = SpiderSites.searchable(context)

    /**
     * 可搜站的 api 列表（不用传 Context，给详情页这种顶层 suspend 函数用）。
     *
     * 配置里 `searchable=0` 的站（TVBox 首页那种导航站）搜片永远是空的，
     * 铺进「按片名兜底搜索」只是白等一个超时。拿不到上下文时返回空表，
     * 调用方自己决定要不要退化成「全都试」。
     */
    fun searchableApis(): List<String> {
        val ctx = appContext ?: return emptyList()
        return runCatching { SpiderSites.searchable(ctx).map { it.api } }.getOrDefault(emptyList())
    }

    fun hasSites(context: Context): Boolean = !SpiderSites.isEmpty(context)

    /**
     * 站点的显示名，用于「正在「多多4K」里取详情…」这类提示。
     *
     * 详情页是顶层 suspend 函数，手上没有 Context；这里用 attach 时存下的
     * applicationContext 反查，查不到就回退成 api 本身（`csp_xxx`），
     * 至少能让用户和日志对上是哪个站。
     *
     * **优先 displayName**（「🍊橘汁 • 4K🍊」这种给人看的名），为空才退回 `key`。
     * 以前只取 `key`，界面上会露出 `csp_XbJz` 这种标识符（用户 2026-11-27 反馈）。
     */
    fun siteTitle(api: String): String {
        val ctx = appContext ?: return api
        return runCatching {
            SpiderSites.siteOf(ctx, api)?.let { it.displayName.ifBlank { it.key } }
        }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: api
    }

    /**
     * 固定大小的线程池。
     *
     * 不用 cached：85 个站同时搜会瞬间建 85 个线程，jar 内部还各自持有 OkHttp 连接池，
     * 盒子上直接 OOM。8 个并发配合上层信号量足够。
     * `isDaemon` 保证 App 退出时不会因为还有卡住的站在跑而拖住进程。
     */
    /*
     * **有上限的池，别再无上限。**
     *
     * 教训（2.9.18 → 2.9.47）：cached 池无上限，几十个站同时搜索 + 换地址时，
     * 每个卡在 `Socket.connect` 的请求都新开线程且不响应中断 → 线程爆炸、
     * 连接资源耗尽 → 连本应能通的请求也建不起连接 → 全线超时。
     * 等十几分钟系统 TCP 超时回收后一次性恢复 —— 用户看到的就是
     * 「所有站点同一时间一起好」，一度被误判成限流。
     *
     * 正确做法：给个足够大但封顶的上限（40），配合 10s 空闲回收，
     * 既不因太小而排队卡死，也不因无上限而把系统拖垮。
     */
    @Volatile
    private var pool: java.util.concurrent.ThreadPoolExecutor =
        java.util.concurrent.ThreadPoolExecutor(
            8, 40, 10L, TimeUnit.SECONDS,
            /*
             * **必须用阻塞队列，不能 SynchronousQueue。**
             *
             * SynchronousQueue 不存任务：池子满员时 submit 会直接抛
             * RejectedExecutionException —— 播放池只有 16 个线程，连着点几次
             * （换线路 + 重试 + 详情页并发换地址）就满，之后**所有播放请求瞬间失败**，
             * 用户看到的就是「好好的站突然都不能放了」。
             * 换成 LinkedBlockingQueue：满了就排队，只是慢一点，不会失败。
             */
            java.util.concurrent.LinkedBlockingQueue<Runnable>(),
            { r -> Thread(r, "spider-call").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
        )


    /**
     * 最近失败过的站点（时间戳）。
     *
     * 用途：区分「某个站坏了」和「整台设备网络不通」。
     * 用户遇到的典型场景：刚装好时挂着代理能播，重启后代理掉了 ——
     * 一堆站同时 `Socket.connect` 卡死，看着像「解析全坏了」，其实是网断了。
     */
    private val recentConnectFails = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Long>>()

    private fun noteConnectFail(siteApi: String) {
        val now = System.currentTimeMillis()
        recentConnectFails.add(siteApi to now)
        // 只留最近 3 分钟
        while (true) {
            val head = recentConnectFails.peek() ?: break
            if (now - head.second > 180_000) recentConnectFails.poll() else break
        }
        // 连着几个站都连不上：立刻自愈，不等用户去切屏
        val distinct = recentConnectFails
            .filter { now - it.second < 60_000 }
            .map { it.first }
            .distinct()
        if (distinct.size >= 3) selfHeal("60 秒内 ${distinct.size} 个站连不上")
    }

    /**
     * 是不是「大面积连不上」：最近 60 秒内有 >=3 个**不同站点**连不上。
     *
     * 只用来给用户一句提示，不参与任何自动重试决策。
     */
    /** 上次自愈的时间，避免短时间内反复重建 */
    @Volatile
    private var lastHealAt = 0L

    /**
     * **自愈**：清掉自家连接池 + 重建站点实例。
     *
     * 用户实测：一堆站同时 `Socket.connect` 卡死，**切一下屏再回来就好了** ——
     * 说明是进程内积攒了僵死的连接/站点对象（jar 自己 new 的 OkHttp，
     * 里面那些已经半死的连接会被反复复用）。
     * 与其让用户手动切屏，不如检测到「多个站同时连不上」时自己重建一次。
     */
    private fun selfHeal(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastHealAt < 60_000) return
        lastHealAt = now
        DebugLog.log(TAG, "自愈（$reason）：清连接池 + 重建站点实例")
        runCatching { com.libretv.tv.data.HttpClient.client.connectionPool.evictAll() }
        runCatching { com.libretv.tv.data.HttpClient.client.dispatcher.cancelAll() }
        runCatching { com.libretv.tv.data.spider.SpiderRuntime.reset() }
    }

    fun networkLooksDown(): Boolean {
        val now = System.currentTimeMillis()
        val recent = recentConnectFails.filter { now - it.second < 60_000 }
        val down = recent.map { it.first }.distinct().size >= 3
        if (down) selfHeal("60 秒内 ${recent.map { it.first }.distinct().size} 个站连不上")
        return down
    }


    /**
     * DNS 预热。
     *
     * 用户实测（决定性的现象）：重装后影片加载不出来，**切到蜂蜜播一个再切回来就好了**。
     * 两边共用的只有系统资源 —— 最可能就是系统 DNS 缓存：
     * 这些站/CDN 的域名在部分网络下解析慢甚至丢包，`Socket.connect` 就卡在解析+连接上；
     * 蜂蜜解析成功一次后写进系统缓存，我们的请求随即命中缓存，立刻就能连。
     *
     * 这里在换地址前先把域名解析一遍（多次、短超时），并把耗时打进日志：
     * - 解析慢/失败 → 日志里能直接看到，用户也能知道是 DNS 问题
     * - 解析成功后系统缓存就热了，jar 里那些自己的 OkHttp 请求也会快起来
     */
    private val dnsWarmed = java.util.concurrent.ConcurrentHashMap<String, Long>()



    /**
     * 从一段文本（配置/站点 ext/jar 地址）里提取域名，记进预热集合。
     *
     * 场景：全新安装时预热集是空的，而蜂蜜只要在前台刷新一次首页，
     * 我们就能播了 —— 因为它顺手把那些域名解析了（系统 DNS 缓存是全局的）。
     * 所以订阅刷新完，我们就把配置里出现的域名全解析一遍，不等用户点播放。
     */
    fun collectHosts(text: String?) {
        if (text.isNullOrBlank()) return
        val re = Regex("https?://([A-Za-z0-9.-]+\\.[A-Za-z]{2,})")
        re.findAll(text).take(200).forEach { m ->
            rememberHost(m.groupValues[1].lowercase())
        }
    }

    /** 立刻在后台把所有已知域名预热一遍 */
    fun warmNow() = warmKnownHosts()

    /**
     * 预热进度，给界面显示用。
     *
     * 用户反馈：「预热没做完就去点影片，照样放不了」——所以必须让用户看见在预热，
     * 而不是让他自己撞上超时再猜。
     */
    val warmRunning = androidx.compose.runtime.mutableStateOf(false)
    val warmDone = androidx.compose.runtime.mutableIntStateOf(0)
    val warmTotal = androidx.compose.runtime.mutableIntStateOf(0)


    /**
     * 网络分层探测：DNS / TCP / TLS 各自耗时。
     *
     * 为什么要有：用户反馈「切到蜂蜜刷新一下，我们就能播」，
     * 但日志里看不出到底卡在哪一层（DNS？TCP 握手？TLS？还是站方接口本身）。
     * 这里把三层分别计时打出来，一次就能定位。
     */
    private fun netProbe(url: String?) {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return
        val host = uri.host ?: return
        val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
        Thread {
            // 1) DNS
            val t0 = System.currentTimeMillis()
            val addrs = runCatching { java.net.InetAddress.getAllByName(host) }.getOrNull()
            val dnsMs = System.currentTimeMillis() - t0
            // 2) TCP
            var tcpMs = -1L
            var tlsMs = -1L
            val addr = addrs?.firstOrNull()
            if (addr != null) {
                val t1 = System.currentTimeMillis()
                val sock = runCatching { java.net.Socket() }.getOrNull()
                val tcpOk = runCatching {
                    sock?.connect(java.net.InetSocketAddress(addr, port), 8000)
                    true
                }.getOrDefault(false)
                tcpMs = System.currentTimeMillis() - t1
                if (tcpOk && uri.scheme == "https") {
                    val t2 = System.currentTimeMillis()
                    runCatching {
                        val ssl = javax.net.ssl.SSLContext.getInstance("TLS")
                            .apply { init(null, null, null) }
                            .socketFactory
                            .createSocket(sock, host, port, true) as javax.net.ssl.SSLSocket
                        ssl.startHandshake()
                        ssl.close()
                    }
                    tlsMs = System.currentTimeMillis() - t2
                }
                runCatching { sock?.close() }
            }
            DebugLog.log(
                TAG,
                "网络探测 $host dns=${dnsMs}ms tcp=${tcpMs}ms tls=${tlsMs}ms" +
                        (if (addrs == null) "（DNS 失败）" else "")
            )
        }.apply { isDaemon = true; name = "net-probe" }.start()
    }

    private const val KEY_HOSTS = "spider_hosts"

    /** 记住用过的域名（最多 60 个），下次启动提前预热 */
    private fun rememberHost(host: String) {
        if (host.isBlank() || host.matches(Regex("^[0-9.]+$"))) return
        runCatching {
            val sp = appContext?.getSharedPreferences("libretv_spider", android.content.Context.MODE_PRIVATE)
                ?: return
            val set = (sp.getStringSet(KEY_HOSTS, emptySet()) ?: emptySet()).toMutableSet()
            if (set.add(host) && set.size <= 60) {
                sp.edit().putStringSet(KEY_HOSTS, set).apply()
            }
        }
    }

    /**
     * 启动时把已知域名解析热一遍。
     *
     * 依据（用户实测，决定性）：**切到蜂蜜播一个，再回来我们所有线路立刻就能播**。
     * 两个 App 之间唯一共享的就是系统 DNS 缓存（Android 的 netd 是全局缓存）。
     * 所以这里复刻那个效果：把之前用过的域名在后台解析好，别等用户点了才去解析。
     */
    fun warmKnownHosts() {
        // 体育页在抢带宽嗅探线路时，域名预热让路（用户 2026-11-28 要求）
        if (BgGate.skip()) {
            DebugLog.log(TAG, "预热：后台任务暂停中，跳过")
            return
        }
        val ctx = appContext ?: return
        Thread {
            val sp = runCatching {
                ctx.getSharedPreferences("libretv_spider", android.content.Context.MODE_PRIVATE)
            }.getOrNull() ?: return@Thread
            val hosts = sp.getStringSet(KEY_HOSTS, emptySet())?.toList() ?: return@Thread
            if (hosts.isEmpty()) {
                DebugLog.log(TAG, "预热：已知域名 0 个（还没播过任何站），跳过")
                return@Thread
            }
            warmTotal.value = hosts.size
            warmDone.value = 0
            warmRunning.value = true
            hosts.forEach { h ->
                repeat(2) { i ->
                    val ok = runCatching { java.net.InetAddress.getAllByName(h).isNotEmpty() }
                        .getOrDefault(false)
                    if (ok) {
                        warmDone.value++
                        return@repeat
                    }
                    Thread.sleep(200)
                }
            }
            warmRunning.value = false
            DebugLog.log(TAG, "预热 ${hosts.size} 个域名完成")
        }.apply { isDaemon = true; name = "dns-warm" }.start()
    }

    /**
     * 预热一个 URL 的域名解析（公开版，供体育页等调用）。
     *
     * 立刻返回，解析丢后台线程 —— 调用方不必等。已经热过的域名 5 分钟内不重复解析。
     *
     * ## 为什么体育页需要它（2026-11-28）
     *
     * 88看球 的线路分散在 `sportsteam368` / `88player` / `rtmpcdn` 等多个 CDN，
     * 用户点第一条时才做 DNS + TLS，首包要 1~2 秒。详情页拿到线路列表后
     * 把所有域名一次性预热，点的时候通常已经就绪 —— 感知上「点了就播」。
     *
     * 纯优化：失败什么都不做，不影响主流程。
     */
    fun warmHost(url: String) {
        if (!url.startsWith("http", true)) return
        Thread { runCatching { warmDns(url) } }.apply { isDaemon = true }.start()
    }

    private fun warmDns(url: String?) {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return
        rememberHost(host)
        if (host.isBlank() || host.matches(Regex("^[0-9.]+$"))) return
        val last = dnsWarmed[host] ?: 0L
        if (System.currentTimeMillis() - last < 5 * 60_000) return

        val t0 = System.currentTimeMillis()
        repeat(3) { i ->
            val ok = runCatching {
                val addrs = java.net.InetAddress.getAllByName(host)
                addrs.isNotEmpty()
            }.getOrDefault(false)
            val cost = System.currentTimeMillis() - t0
            if (ok) {
                dnsWarmed[host] = System.currentTimeMillis()
                DebugLog.log(TAG, "DNS 就绪：$host（第 ${i + 1} 次，${cost}ms）")
                return
            }
            if (i < 2) Thread.sleep(300)
        }
        DebugLog.log(TAG, "DNS 解析失败：$host（${System.currentTimeMillis() - t0}ms）—— 这类站多半卡在这一步")
    }


    /**
     * 硬重置：等价于「杀进程重开」但在 App 内完成。
     *
     * 用户实测：不切走等多久都放不了，切到别的 App 再回来就好了 ——
     * 说明进程里有卡死的东西（jar 里的静态 Http 客户端、僵死连接等）。
     * 这里把所有能重建的都重建一遍：站点实例、jar 加载器、连接池、地址缓存。
     */
    fun hardReset() {
        DebugLog.log(TAG, "手动重置：重建加载器 / 清连接池 / 清地址缓存")
        runCatching { SpiderRuntime.reset() }
        runCatching { PlayUrlCache.clear() }
        runCatching { com.libretv.tv.data.HttpClient.client.connectionPool.evictAll() }
        runCatching { com.libretv.tv.data.HttpClient.client.dispatcher.cancelAll() }
        recentConnectFails.clear()
        lastHealAt = 0L
        /*
         * **必须清掉闸门和在跑任务表。**
         *
         * 之前漏了这一步：`withApiGate` 里 `finally { gate.release() }` 只有在
         * block() 正常返回时才执行；block 卡死在 jar 内部时永远不会执行，
         * 这把闸门就永久被占 —— 之后所有请求都被判「站点忙」，
         * 连点重置都救不回来（重置没清这两个表）。
         */
        runCatching {
            apiGates.clear()
            apiGateAt.clear()
            inflight.clear()
            DebugLog.log(TAG, "已清空站点闸门与在跑任务表")
        }
        /*
         * **换掉线程池**。
         *
         * 卡死在 jar 调用里的线程停不下来（阻塞在网络 IO，不响应中断）；
         * 重置加载器不会让它们复活，所以必须把池整个换掉，新请求才有线程可用。
         * 这一步之前漏了，导致「点重置也没用、只能重启进程」。
         */
        /*
         * 换线程池，并**把在跑的任务 interrupt 掉**。
         *
         * 换成蜂蜜式 `cancel(true)` 之后，活着的任务是可以被打断的；
         * 但「用户手点重置」意味着他认为一切都僵住了，此时最稳妥的是
         * 把当前池里的任务全部打断、再开新池，等于进程内重启。
         * （旧代码在这里丢 HandlerThread，现在没有 HandlerThread 了。）
         */
        runCatching {
            runCatching { pool.shutdownNow() }
            runCatching { playPool.shutdownNow() }
            sitePools.values.forEach { runCatching { it.shutdownNow() } }
            sitePools.clear()
            pool = newPool("spider-call", 8, 40)
            playPool = newPool("spider-play", 4, 16)
            DebugLog.log(TAG, "线程池已更换，旧任务已 interrupt")
        }
    }


    /**
     * 同一个换地址请求的「单飞」表。
     *
     * ## 这是本轮真正的 bug
     *
     * 日志实测：同一条 `AMJ-专享4K / 894762-24-1` 在 20 秒内被问了 3 次，
     * 每次我们超时放弃，但 **jar 内部那个请求并不会停**（它用的是自己的 OkHttp，
     * `call.cancel()` 我们根本碰不到）。jar 的 OkHttp 默认对同一 host 只允许 5 个并发，
     * 卡满之后，这个站**所有线路**的请求都进排队 —— 用户看到的就是「整站都放不了」，
     * 只有杀掉进程（或手动重置加载器）才能清空。
     *
     * 所以：同一个 key 只允许一个在跑，后来者直接等它的结果，绝不重复发起。
     */
    private val inflight = java.util.concurrent.ConcurrentHashMap<
            String, java.util.concurrent.FutureTask<PlayInfo?>>()

    /**
     * 同一地址只允许一个请求在跑，**而且超时了也不放弃它**。
     *
     * ## 这一条是本轮的关键
     *
     * 666.jar 里橘汁（XbJz）这类站有一把类级锁 `LOCK` 包住网络请求
     * （字节码里能看到 `LOCK / client / crypt`）。我们原先超时后就把等待丢掉、
     * 回头再发一次 —— 丢掉的线程还在跑、还握着那把锁，于是后来的请求全在排队：
     *
     *   第 1 次卡 → 我们 12 秒放弃（锁没放）
     *   第 2 次 → 抢不到锁 → 又 12 秒
     *   第 3、4 次 → 全在等同一把锁
     *
     * 表现就是「越点越放不出来」，而不用这把锁的站（小苹果/独播库/大师兄）永远正常；
     * 某一次终于成功（最早那个线程跑完、锁释放）之后一切恢复 —— 和用户观察完全一致。
     *
     * 所以：任务建好就**留在表里跑到结束**，超时只是我们不等了，
     * 结果仍然写进缓存；下一次调用直接等这个已经在跑的任务，绝不再起新的。
     */
    private fun dedup(
        key: String,
        ms: Long,
        onDone: ((PlayInfo) -> Unit)? = null,
        block: () -> PlayInfo?
    ): PlayInfo? {
        var created = false
        val task = inflight.computeIfAbsent(key) {
            created = true
            java.util.concurrent.FutureTask<PlayInfo?>(java.util.concurrent.Callable { block() })
        }
        if (created) {
            Thread {
                try {
                    task.run()
                    val r = runCatching { task.get() }.getOrNull()
                    if (r != null) {
                        runCatching { onDone?.invoke(r) }
                    }
                } catch (t: Throwable) {
                    DebugLog.log(TAG, "后台换地址异常：${t.javaClass.simpleName}")
                } finally {
                    // 只有**真的跑完**才从表里摘掉
                    inflight.remove(key)
                }
            }.apply { isDaemon = true; name = "spider-single" }.start()
        }
        return runCatching { task.get(ms, TimeUnit.MILLISECONDS) }.getOrNull()
    }

    /**
     * 调用 jar 站点的执行方式 —— **照蜂蜜影视的写法重写**（2026-11-27）。
     *
     * ## 为什么推倒重来
     *
     * 之前这里是一条常驻 `HandlerThread`，超时只 `quitSafely()`。
     * **`quitSafely()` 不会中断正在执行的 block**，只会往消息队列投一条「空闲后退出」。
     * 于是每次超时都留下一个仍在跑、且可能攥着 jar 类级锁的僵尸线程，
     * 后续每条线路都排在它后面 —— 这半年里我在这上面打了十几个补丁
     * （代际作废、换 ClassLoader、清实例、改超时、换闸门…），全是绕，不是解。
     *
     * ## 蜂蜜是怎么做的（FongMi/TV 源码 + base.apk 5.9.0 反编译双向核对）
     *
     * ```
     * ViewModelTaskRunner.execute(type, timeoutMs, callable, ...)
     *   → Task.submit(callable, timeoutMs)
     *       CallTimeout ct = new CallTimeout(timeoutMs)
     *       ct.start(runnable)                    // 注册到期回调
     *       Task.executor.execute(task)            // 丢进普通线程池
     * ```
     * 其中：
     * - `Task.executor` = **`Executors.newFixedThreadPool(5)`**，普通池，
     *   **没有 HandlerThread、没有 Looper**
     * - `CallTimeout` = catvod 的 `com.github.catvod.utils.CallTimeout`，
     *   用 `ThreadLocal CURRENT` 追踪当前线程的截止时间，到点 `future.cancel(true)`
     * - `JarLoader.load()` 开头还有一句 `if (Thread.interrupted()) return;`
     *
     * 也就是说**蜂蜜靠 interrupt 让卡住的调用自己退出**，而不是「丢线程 + 换新线程」。
     * OkHttp 的阻塞 socket 读在 `cancel(true)` 后会抛 `InterruptedIOException`，
     * 线程正常结束，锁随之释放 —— 这才是「切后台就通」之外的正解。
     *
     * 我们之前不敢用普通池，是因为假设「jar 要用 Handler / 主线程回调」。
     * 反编译核对后这个假设不成立：蜂蜜全链路没有任何 HandlerThread。
     */
    private fun <T> callOnSpiderThread(ms: Long, block: () -> T): T? {
        /*
         * 用 FutureTask 而不是裸 submit：需要拿到 future 才能在超时后 cancel(true)。
         *
         * `cancel(true)` 会 interrupt 执行该任务的线程；阻塞在
         * `SocketInputStream.socketRead0` 上的调用会抛 `InterruptedIOException`
         * 让出线程，jar 内部的锁也就在 finally 里释放了 ——
         * 这正是我们以前缺的那一环。
         *
         * ## 为什么入口要清中断标志
         *
         * 线程是从池里复用的。上一个任务被 `cancel(true)` 打断后，中断标志可能
         * **残留在这条线程上**。不清掉的话，下一个任务一进来就是「已中断」状态：
         * jar 里的 `if (Thread.interrupted()) return;`（蜂蜜 `JarLoader.load()`
         * 开头就有这一句）会直接返回空，表现为「什么都没做就失败了」。
         * 所以这里先自己吃掉这个标志，让任务从干净状态开始。
         */
        Thread.interrupted()
        val task = java.util.concurrent.FutureTask<T>(java.util.concurrent.Callable {
            try {
                block()
            } finally {
                /*
                 * 退出时再清一次：打断可能发生在 block() 内部，
                 * 不清的话这条线程回到池里会带着「已中断」标记污染下一个任务。
                 */
                Thread.interrupted()
            }
        })
        val started = System.currentTimeMillis()
        try {
            pool.execute(task)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            DebugLog.log(TAG, "线程池拒绝任务，改在当前线程执行：${e.javaClass.simpleName}")
            return block()
        }
        return try {
            task.get(ms, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            /*
             * 超时：**真的打断它**，而不是丢下不管。
             * 打断后线程会从 socketRead0 抛异常退出，锁随之释放。
             */
            val cancelled = runCatching { task.cancel(true) }.getOrDefault(false)
            DebugLog.log(
                TAG,
                "调用超时 ${ms}ms（实际 ${System.currentTimeMillis() - started}ms），" +
                        "已 interrupt=${cancelled} —— 线程会从阻塞读里退出并释放锁"
            )
            /*
             * 顺手把线程栈打出来：万一 interrupt 也没能救回来
             * （比如卡在 native 的 poll 上不响应），日志里能直接看到是哪一帧。
             */
            runCatching { dumpStuckThreads("spider-") }
            throw SpiderTimeout(ms)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause ?: e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { task.cancel(true) }
            throw SpiderTimeout(ms)
        }
    }

    /**
     * 清闸门与在跑任务表，**保留站点实例**。
     *
     * 卡死那一刻 `withApiGate` 的 `finally` 可能没执行到，闸门会被永久占住，
     * 之后的请求全被判「站点忙」。这里只清这两张表，不动实例 ——
     * 橘子4K 的握手成果 `Crypt.booted` 挂在实例上，丢了就得重新握手。
     *
     * （换成可打断执行后，换线已经不需要调它了；留给「点重置」这类场景用。）
     */
    fun clearGates() {
        runCatching {
            apiGates.clear()
            apiGateAt.clear()
            inflight.clear()
        }
        DebugLog.log(TAG, "站点闸门与在跑任务表已清空")
    }

    /**
     * 换线重试用：**连 ClassLoader 一起重建**（这才是「切后台就通」的真正等价物）。
     *
     * ## 这是「切后台回来就通了」的确切原因
     *
     * 2026-11-27 日志实证：
     * ```
     * 11:21:38  第 1 条线路 AMJ-专享4K 开始换地址
     * 11:21:43  6 秒超时（站点其实是通的 —— 用户确认这条线路正常）
     * 11:22:00  resetLooper()：清掉 21 个站点实例  → 下一条线路照样 6 秒超时
     * 11:22:01  hardReset()：重建 ClassLoader
     * 11:22:01  同一站点换出地址只要 737ms        ← 差别只有这一步
     * ```
     * `hardReset` 会 `SpiderRuntime.reset()`，也就是**换掉 `DexClassLoader`**；
     * 而只清实例时，对象是新的，但**类还是同一批 Class**。
     *
     * jar 里的站把锁放在 **静态字段** 上（XbJz 字节码里那个 `LOCK`），
     * 静态字段属于 Class 对象，**不属于实例**。所以：
     *
     * 1. 某个线程卡死在 `socketRead0` 上，它攥着静态 `LOCK` 永不释放
     *    （阻塞在网络 IO 的线程**不响应 interrupt**，`quitSafely` 也抢不走）
     * 2. 只换实例：新对象用的还是同一个 Class、同一把静态锁 → 照样排队
     * 3. **只有换 ClassLoader** 才会得到全新的 Class 和全新的静态锁 → 立刻通
     *
     * 「切后台再回来」在多数机器上会让进程被回收，静态状态（含 ClassLoader 和锁）
     * 全部重来 —— 效果和这里完全一致，只是更彻底。这就是为什么用户观察到
     * 「切后台 100% 能通、我们自己的重置时灵时不灵」。
     *
     * 代价：重建 10MB dex 的 ClassLoader 约几百毫秒（odex 已生成，不用重新 dexopt），
     * 只在**一条线路已经明确超时之后**做，正常播放完全不受影响。
     * 不清 [PlayUrlCache]（那是 hardReset 才做的事），免得把刚拿到的可用地址也扔了。
     */
    fun rebuildForRetry() {
        val t0 = System.currentTimeMillis()
        /*
         * 闸门和在跑任务表必须一起清：卡死的那次调用可能没走到 finally，
         * 闸门就被永久占住 —— 不清的话后来的请求会被判「站点忙」。
         */
        runCatching {
            apiGates.clear()
            apiGateAt.clear()
            inflight.clear()
        }
        runCatching { SpiderRuntime.reset() }
        DebugLog.log(
            TAG,
            "深度重建：ClassLoader + 站点实例 + 闸门已换新（${System.currentTimeMillis() - t0}ms）" +
                    " —— 静态类级状态随旧 Class 一起作废"
        )
    }

    /**
     * 网页嗅探失败后的兜底：自己抓页面 + QuickJS 本地跑脚本算地址。
     */
    fun resolveViaJs(pageUrl: String, timeoutMs: Long = 12_000): String? {
        if (!pageUrl.startsWith("http", true)) return null
        if (!JsEngine.available()) return null
        val html = runCatching {
            val req = okhttp3.Request.Builder()
                .url(pageUrl)
                .header("User-Agent", com.libretv.tv.data.HttpClient.UA)
                .build()
            com.libretv.tv.data.HttpClient.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use null
                r.body?.string()
            }
        }.getOrNull() ?: return null
        val found = JsEngine.extractFromPage(html)
        if (found != null) DebugLog.log(TAG, "JS 兜底拿到地址：${found.take(60)}")
        return found
    }


    /**
     * **每个站同时只允许一个换地址请求**。
     *
     * 实测日志：蚂蚁资源 / 咕噜4K / 旋风VIP / 爱奇艺 在同一个时间窗口里一起超时。
     * 不同线路本该是互不影响的独立请求，一起卡说明它们被**站点类内部的同一把锁**
     * 挡住了（XbJz 的字节码里有 `LOCK` 字段）。
     *
     * 所以这里做站点级串行：一个站在换地址时，其它线路的请求直接快速失败，
     * 而不是排队排队再排队（排队只会让每条线路都白等 6 秒）。
     *
     * 锁持有超过 30 秒就换一把新的 —— 说明那个线程彻底卡死了，
     * 不能让它把整个站永久锁住。
     */
    private val apiGates = java.util.concurrent.ConcurrentHashMap<
            String, java.util.concurrent.Semaphore>()
    private val apiGateAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun <T> withApiGate(api: String, waitMs: Long, block: () -> T): T {
        val heldAt = apiGateAt[api] ?: 0L
        /*
         * 判「锁是不是被卡死的线程永久占着」。
         *
         * 原来写死 8 秒 —— 那是按「单次换地址 6 秒」定的。
         * 但橘子4K 这类站要先握手，正常持有就能到 20~30 秒，
         * 8 秒判死会把**正在正常干活的请求**锁换掉，导致同一站点两个请求并发，
         * jar 内部的类级锁反而真的撞在一起（症状和「卡死」一模一样，很难区分）。
         *
         * 现在跟着本次预算走：超过预算的 2 倍才算卡死。
         * 正常情况下这个分支永远不会命中；真卡死时也一定能在放弃前换掉。
         */
        val staleMs = (waitMs * 2).coerceIn(8_000L, 90_000L)
        if (heldAt > 0 && System.currentTimeMillis() - heldAt > staleMs) {
            DebugLog.log(TAG, "站点「$api」的锁已持有超过 ${staleMs}ms，换新锁")
            apiGates[api] = java.util.concurrent.Semaphore(1)
            apiGateAt.remove(api)
        }
        val gate = apiGates.computeIfAbsent(api) { java.util.concurrent.Semaphore(1) }
        if (!gate.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) {
            DebugLog.log(TAG, "站点「$api」正忙于上一个请求，本次跳过（不排队）")
            throw SpiderTimeout(waitMs)
        }
        apiGateAt[api] = System.currentTimeMillis()
        return try {
            block()
        } finally {
            apiGateAt.remove(api)
            runCatching { gate.release() }
        }
    }


    /**
     * 连续失败计数：同一站连续失败 3 次就自动重置运行时。
     *
     * 用户实测「切后台再回来 100% 能播」—— 那是进程被系统回收、所有静态状态重来。
     * 我们没法主动杀自己，但可以把能重置的全重置一遍（加载器 + 闸门 + 在跑表 + 连接池），
     * 效果尽可能接近「重开进程」。
     */
    private val failStreak = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private var lastAutoHealAt = 0L

    private fun noteFail(api: String) {
        val n = (failStreak[api] ?: 0) + 1
        failStreak[api] = n
        /*
         * 2 → 3，且只在**真连不上**时才自愈（2026-11-27 重构后调整）。
         *
         * 之前把阈值降到 2，是因为那时超时只能「丢线程」，救不回来只能靠整体重建。
         * 现在超时会 `cancel(true)` 真正 interrupt 掉卡住的调用，线程和锁都会自己释放，
         * 不再需要动不动就重建运行时 —— 而 `hardReset()` 会 `shutdownNow` 所有池，
         * 有把刚播起来的正常请求一起打断的风险（13:22 日志里就出现过）。
         *
         * 所以放宽回 3 次，并把冷却拉到 2 分钟：只有连续三次、且确实不是瞬时抖动，
         * 才认为运行时真的坏了。
         */
        if (n < 3) return
        val now = System.currentTimeMillis()
        if (now - lastAutoHealAt < 120_000L) return
        lastAutoHealAt = now
        failStreak.clear()
        DebugLog.log(TAG, "站点「$api」连续失败 $n 次，自动重建运行时")
        runCatching { hardReset() }
    }

    private fun noteOk(api: String) {
        if (failStreak.containsKey(api)) failStreak.remove(api)
    }

    private class SpiderTimeout(ms: Long) : RuntimeException("超过 ${ms}ms 未返回")


    /**
     * 造一个新池。
     *
     * 独立成函数是为了「饱和时换池」——见 [pickPool]。
     */
    private fun newPool(name: String, core: Int, max: Int): java.util.concurrent.ThreadPoolExecutor =
        java.util.concurrent.ThreadPoolExecutor(
            core, max, 10L, TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue<Runnable>(),
            { r -> Thread(r, name).apply { isDaemon = true } }
        )


    /**
     * **按站点隔离的执行器**：每个站一个单线程池。
     *
     * 用户提的建议，也是这次问题的正解：
     * 「点哪个站的影片就用哪个站的线程」。
     *
     * 以前所有站共用一个池，某个站的请求卡死在网络里时，它把公共线程一个个占满，
     * 别的站就没线程可用 —— 表现成「点什么都放不了」，只有重启进程才恢复。
     * 现在一个站一条线程：卡死的站只卡它自己，别的站照常。
     *
     * 单线程还有个好处：同一个站不会被我们并发打（jar 内部对同一 host 只有 5 个槽，
     * 我们串行反而更稳）。
     */
    private val sitePools = java.util.concurrent.ConcurrentHashMap<
            String, java.util.concurrent.ThreadPoolExecutor>()

    private fun sitePool(api: String): java.util.concurrent.ThreadPoolExecutor {
        if (sitePools.size > 48) {
            // 站点太多时清掉空闲的，避免线程无限增长
            sitePools.entries.removeAll { it.value.activeCount == 0 && it.value.queue.isEmpty() }
        }
        return sitePools.computeIfAbsent(api) {
            newPool("spider-site-${it.takeLast(12)}", 1, 1).apply {
                allowCoreThreadTimeOut(true)
            }
        }
    }

    /**
     * 挑一个能干活儿的池；**饱和就换新的**。
     *
     * ## 为什么必须这样
     *
     * 用户实测：卡住时点「⟳ 重置」有时也没用，必须切后台让进程重启才恢复。
     * 原因是我们能重置的（加载器、站点实例、连接池）都重置了，
     * 但**池里那些已经卡死在 jar 调用里的线程停不下来**（阻塞在网络 IO，不响应中断）。
     * 16 个线程全卡死之后，新任务只是在队列里排队，永远轮不到 —— 表现就是「怎么点都没反应」，
     * 只有杀进程能清空。
     *
     * 所以：一旦发现「所有线程都在忙 + 队列里还有活等着」，直接换一个新池。
     * 旧线程随它去（daemon，等它自己超时返回后自然结束），新请求立刻有线程可用。
     */
    private fun pickPool(play: Boolean): java.util.concurrent.ThreadPoolExecutor {
        val cur = if (play) playPool else pool
        val saturated = cur.activeCount >= cur.maximumPoolSize && cur.queue.isNotEmpty()
        if (!saturated) return cur

        val fresh = newPool(if (play) "spider-play" else "spider-call", if (play) 4 else 8, if (play) 16 else 40)
        if (play) playPool = fresh else pool = fresh
        DebugLog.log(
            TAG,
            "线程池饱和（${cur.activeCount} 忙 / ${cur.queue.size} 排队），已换新池"
        )
        return fresh
    }

    private fun <T> callWithTimeout(ms: Long, block: () -> T): T =
        callWithTimeoutOn(pool, ms, block)

    /** 指定线程池的限时调用：播放走 [playPool]，不和搜索抢线程 */
    private fun <T> callWithTimeoutOn(
        executor: java.util.concurrent.ExecutorService,
        ms: Long,
        block: () -> T
    ): T {
        val f = try {
            pickPool(executor === playPool).submit(Callable { block() })
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // 池子满了：宁可当前线程同步跑，也不能让播放直接失败
            DebugLog.log(TAG, "线程池已满，改在当前线程执行：${e.javaClass.simpleName}")
            return block()
        }
        return try {
            f.get(ms, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            f.cancel(true)
            /*
             * 超时了要能说清「卡在哪」。
             *
             * 站点 playerContent 卡满 30 秒，可能是等 HTTP、等锁、等主线程回调，
             * 光看「未返回」什么都判断不了。把池里那几个线程的栈打出来，
             * 一眼就能看出是网络还是死等。
             */
            dumpStuckThreads(if (executor === playPool) "spider-play" else "spider-call")
            throw SpiderTimeout(ms)
        } catch (e: java.util.concurrent.ExecutionException) {
            // 池子里抛的异常会被包一层 ExecutionException，剥开才能看到真实原因
            throw e.cause ?: e
        }
    }

    /** 单个站该等多久：优先用配置里的 `timeout` 秒数，封顶 [MAX_SEARCH_MS] */
    private fun siteTimeout(api: String, fallback: Long): Long {
        val ctx = appContext ?: return fallback
        val sec = runCatching { SpiderSites.siteOf(ctx, api)?.timeout ?: 0 }.getOrDefault(0)
        return if (sec in 1..MAX_SEARCH_MS / 1000) sec * 1000L else fallback
    }

    private fun requireContext(): Context =
        appContext ?: throw IllegalStateException("SpiderBridge 未初始化")

    /** 取站点对象（内部按类名缓存实例，站里常把 cookie 存在成员变量上） */
    private fun site(api: String, extOverride: String? = null): Any? {
        /*
         * ===== 建站全程防护（用户 2026-12-01：开 VIP 后进详情/搜索直接闪退）=====
         *
         * 建站要走 DexClassLoader + 反射 newInstance，异常类型很杂：
         * `ClassNotFoundException` / `NoSuchMethodException` / `InvocationTargetException`
         * / `ExceptionInInitializerError` / 站点自己 init 里抛的运行时异常……
         *
         * 原来这里**没有 catch**，任何一个站初始化失败都会直接把异常抛到调用方，
         * 调用方再没接住就是闪退 —— 表现就是「开 VIP 后一进详情页就崩」。
         *
         * 现在统一吃掉并记日志：坏站只会「没有结果」，不会带走整个页面。
         */
        val ctx = requireContext()
        // 会让进程 abort 的站：搜索不会问它，这里再挡一道，防止详情/换源把它拉起来
        if (api.substringBefore('#') in SpiderSites.CRASH_SITES) return null
        val ext = runCatching { extOverride ?: SpiderSites.extOf(ctx, api) }.getOrDefault("")
        return runCatching {
            SpiderRuntime.newSite(ctx, api, ext)
        }.onFailure { e ->
            DebugLog.log(
                TAG,
                "建站失败 $api：${e.javaClass.simpleName}: ${(e.message ?: "").take(160)}" +
                        (e.cause?.let { " ← ${it.javaClass.simpleName}: ${(it.message ?: "").take(120)}" } ?: "")
            )
        }.getOrNull()
    }

    // ---------------------------------------------------------------- 对外接口

    /**
     * 搜索。返回的条目 `sourceApi` 已经填成 `csp_XXX`，
     * 后续点详情时 [com.libretv.tv.data.VodApi.detail] 会凭这个前缀回到这里。
     */
    fun search(api: String, keyword: String, timeoutMs: Long = 0): List<VodItem> {
        val json = searchRaw(api, keyword, timeoutMs) ?: return emptyList()
        return parseVodList(json, api)
    }

    /**
     * 搜索并把每条结果直接解析成详情。
     *
     * spider 的 `searchContent` 一般**一次就返回 `vod_play_url`**（不像苹果CMS 有
     * `ac=list` / `ac=videolist` 两种粒度），所以能和 [com.libretv.tv.data.VodApi.searchDetails]
     * 对齐：搜一次就够，不必再按 vod_id 补一次详情往返。
     * 少数站搜索只回列表字段，播放地址为空 —— 上层会对最终选中的那一条再调 [detail]。
     */
    fun searchDetails(api: String, keyword: String, timeoutMs: Long = 0): List<VodDetail> {
        val json = searchRaw(api, keyword, timeoutMs) ?: return emptyList()
        val arr = rootArray(json, "list") ?: return emptyList()
        val out = ArrayList<VodDetail>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("vod_id")
            if (id.isBlank()) continue
            out.add(toDetail(o, api, id))
        }
        return out
    }

    /**
     * 搜索的原始 JSON。
     *
     * **建站也要在超时里**：`site(api)` 会跑站点的 `init(context, ext)`，
     * 网盘类站的 init 里要拿 cookie、解密配置、探测线路，都是网络请求。
     * 上一版把建站放在 `callWithTimeout` 外面，只要有一个站 init 卡住，
     * 那个协程就永远不返回、`awaitAll` 永远等不到 —— 表现就是"点了搜一下，
     * 屏幕上一直是搜索中，日志里只有一两个站的失败"。
     */
    /**
     * 换播放地址专用的线程池 —— **必须和搜索池分开**。
     *
     * 症状（用户实测）：同一部片蜂蜜影视秒开，这边 12 秒超时说「playerContent 未返回」。
     * 根因不是站慢，是线程池被搜索占满了：分组搜索会同时问十几个站，
     * 其中 PanSou / ZhaoJu 这类每次卡满 8 秒的超时站，把 [pool] 的 8 个线程吃到一点不剩，
     * 紧接着的 playerContent 提交进去只能排队，等到 12 秒上限就被判超时 —— 一次都没真正跑过。
     *
     * 播放是「用户等在那儿」的操作，不能排在搜索后面。给 4 个线程单开。
     */
    @Volatile
    private var playPool: java.util.concurrent.ThreadPoolExecutor =
        java.util.concurrent.ThreadPoolExecutor(
            4, 16, 10L, TimeUnit.SECONDS,
            java.util.concurrent.LinkedBlockingQueue<Runnable>(),
            { r -> Thread(r, "spider-play").apply { isDaemon = true; priority = Thread.NORM_PRIORITY } }
        )

    /**
     * 换出来的播放地址缓存（10 分钟）。
     *
     * 站里算一次地址要抓播放页、调接口，成功一次就值得留着：用户点一次失败、
     * 再点一次、退回详情再进来，每次都重算太亏。换线路/换集是不同的 key，不会串。
     */
    private class CachedPlay(val info: PlayInfo, val at: Long)
    private val playCache = java.util.concurrent.ConcurrentHashMap<String, CachedPlay>()
    private const val PLAY_CACHE_TTL_MS = 10 * 60 * 1000L

    /**
     * 作废「指向某个地址」的换地址缓存。
     *
     * 站点会把失效页当正常响应返回（HTTP 200 + 一段「链接失效了」的 HTML），
     * 我们换出来照样缓存 10 分钟。播放器报错后如果不清掉，接下来 10 分钟内
     * 每次重试、每次自动换线路回来拿到的都是这个死地址 ——
     * 表现就是「自动换线路全失败，手动点一下又能播」（手动那次往往换了线路、key 不同）。
     *
     * 播放一失败就调这里，逼着下次必须重新向站点要地址。
     */
    fun invalidatePlayCache(url: String) {
        if (url.isBlank()) return
        runCatching {
            val dead = playCache.entries
                .filter { it.value.info.url == url }
                .map { it.key }
            dead.forEach { playCache.remove(it) }
            if (dead.isNotEmpty()) {
                DebugLog.d(TAG) { "作废换地址缓存 ${dead.size} 条：${url.take(50)}" }
            }
        }
    }

    /**
     * 每个站最后一次搜索失败的原因。
     *
     * 搜索这条路是「失败就返回空列表」，上层分不清「这个站真没有」和
     * 「这个站挂了 / 类没加载上」。用户看到的就是「搜不到河豚4K」，
     * 但实际原因可能是 `ClassNotFoundException: csp_HeTun4K`（配置带的 jar 没下来）。
     * 这里把原因留一份，分组搜索页把它显示在站点标题上。
     */
    private val lastSearchError = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 空串表示上一次搜索没报错 */
    fun lastSearchErrorOf(api: String): String = lastSearchError[api].orEmpty()

    private fun searchRaw(api: String, keyword: String, timeoutMs: Long): String? {
        val ms = if (timeoutMs > 0) timeoutMs else siteTimeout(api, SEARCH_TIMEOUT_MS)
        val t0 = System.currentTimeMillis()
        return runCatching {
            callWithTimeoutOn(sitePool(api), ms) { searchRawDirect(api, keyword) }
        }.onSuccess {
            lastSearchError.remove(api)
        }.getOrElse { e ->
            val root = rootCause(e)
            val cost = System.currentTimeMillis() - t0
            val msg = "${root.javaClass.simpleName}: ${root.message?.take(160) ?: "无信息"}"
            lastSearchError[api] = friendlyError(root, msg)
            DebugLog.d(TAG) { "${api.removePrefix("csp_")} 搜索失败（${cost}ms）：$msg" }
            null
        }
    }

    /**
     * 真正干活的版本：**不提交线程池**，也不做超时。
     *
     * 拆出来是给 [searchAll] 用的 —— 聚合搜索本身要占一批线程，
     * 如果里面再往 [callWithTimeout] 的固定池提交任务，池子会被自己占满然后死锁
     * （8 个站各自提交一个任务，池里 8 个线程全在等自己排队的任务）。
     */
    private fun searchRawDirect(api: String, keyword: String): String {
        val obj = site(api) ?: error("建站返回 null")
        // searchContent 在基类上是 (String, boolean)，个别改版加了第三个参数。
        // 挑一次调一次，不要"先试两参、异常再试三参"——那会把失败站的时间翻倍。
        val m = obj.javaClass.methods.firstOrNull {
            it.name == "searchContent" && it.parameterTypes.size == 2
        } ?: obj.javaClass.methods.firstOrNull {
            it.name == "searchContent"
        } ?: error("站点没有 searchContent 方法")
        m.isAccessible = true
        val args: Array<Any?> =
            if (m.parameterTypes.size >= 3) arrayOf(keyword, false, "") else arrayOf(keyword, false)
        return m.invoke(obj, *args) as? String ?: ""
    }

    // ------------------------------------------------------------ 聚合搜索（虚拟源「TVBox」）

    /**
     * 聚合搜索用的线程池。
     *
     * 和 [pool] 分开是必须的：聚合要一次占 N 个线程，而 [pool] 是单站调用的限时池，
     * 混用会互相饿死。池子小（[AGG_CONCURRENCY]）是因为每个站内部还会开 OkHttp 连接，
     * 盒子上同时跑十几个站会 OOM。
     */
    private val aggPool = Executors.newFixedThreadPool(AGG_CONCURRENCY) { r ->
        Thread(r, "spider-agg").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    /**
     * 聚合搜索。
     *
     * 为什么不是"把 51 个站都塞进源列表"：用户搜一次要被问 51 遍，弱网下必然全部超时，
     * 而且源列表里突然多出 51 个条目（「觅盘」「多多4K」…）也没法看。
     * 折中成一个虚拟源「TVBox」，内部并发跑前 [limit] 个可搜站。
     *
     * 用 `invokeAll(tasks, timeout)` 而不是逐个 `get`：一次性并发跑完，
     * 超时是**整轮**的上限，到点把没回来的取消掉，已经回来的结果照用。
     */
    private fun <T> aggregate(
        keyword: String,
        limit: Int,
        timeoutMs: Long,
        parse: (json: String, api: String) -> List<T>,
        onBatch: ((List<T>) -> Unit)? = null
    ): List<T> {
        if (keyword.isBlank()) return emptyList()
        val ctx = appContext ?: return emptyList()
        if (!ensureReady(ctx)) return emptyList()
        val sites = SpiderSites.searchable(ctx).take(limit)
        if (sites.isEmpty()) return emptyList()

        /*
         * ===== 同 api 的多个站要用 `api#key` 区分（2026-11-29 修「茉莉搜不到」）=====
         *
         * 一个 spider 类可以服务多个站（`csp_AppGet` 同时给咕咕和茉莉用，
         * 靠 `ext` 里的 url 区分）。如果搜索时只传 `csp_AppGet`，
         * `siteOf` 永远返回第一个站（咕咕），茉莉的接口**一次都不会被请求**。
         *
         * 这里按「这个 api 有几个站」决定要不要加后缀，只算一次：
         * - 只有一个站 → 保持 `csp_XXX`，不动既有数据和缓存
         * - 有多个站 → 用 `csp_XXX#key`，`siteOf` 按 key 精确定位
         *
         * 返回的 `sourceApi` 也带后缀，后面查详情/播放能回到同一站。
         */
        val apiCount = sites.groupingBy { it.api }.eachCount()
        val scoped = sites.associateWith { s ->
            if ((apiCount[s.api] ?: 0) > 1) "${s.api}#${s.key}" else s.api
        }

        val tasks = sites.map { s ->
            val api = scoped[s] ?: s.api
            Callable {
                val t0 = System.currentTimeMillis()
                runCatching {
                    val json = searchRawDirect(api, keyword)
                    parse(json, api)
                }.getOrElse { e ->
                    val root = rootCause(e)
                    DebugLog.d(TAG) {
                        "${s.key} 搜索失败（${System.currentTimeMillis() - t0}ms）：" +
                                "${root.javaClass.simpleName}: ${root.message?.take(100) ?: "无信息"}"
                    }
                    emptyList<T>()
                }
            }
        }
        /*
         * 用 CompletionService 而不是 invokeAll（2026-11-12 改）。
         *
         * invokeAll 是「整轮跑完才一次性返回」：12 个站里只要有一个耗到 8 秒，
         * 用户就得盯着转圈等到第 8 秒才看见第一条结果 —— 而前几个站其实 1 秒就回来了。
         * 改成「谁先回来就先交出去」，搜索页能边搜边显示，体感差距就是十几秒和一两秒。
         */
        val ecs = java.util.concurrent.ExecutorCompletionService<List<T>>(aggPool)
        val futures = runCatching { tasks.map { ecs.submit(it) } }.getOrElse { e ->
            DebugLog.d(TAG) { "聚合搜索提交失败：${e.javaClass.simpleName}: ${e.message}" }
            return emptyList()
        }
        val out = ArrayList<T>()
        var timedOut = 0
        val deadline = System.currentTimeMillis() + timeoutMs
        var done = 0
        while (done < futures.size) {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 0) break
            val f = runCatching { ecs.poll(remain, TimeUnit.MILLISECONDS) }.getOrNull() ?: break
            done++
            val batch = runCatching { f.get() }.getOrElse { emptyList() }
            if (batch.isNotEmpty()) {
                out.addAll(batch)
                onBatch?.invoke(batch)
            }
        }
        timedOut = futures.count { !it.isDone }
        if (timedOut > 0) {
            DebugLog.d(TAG) { "聚合搜索：$timedOut 个站到点未返回，已跳过" }
            futures.forEach { if (!it.isDone) it.cancel(true) }
        }
        return out
    }

    /** 虚拟源「TVBox」的搜索（只列表字段，TV 遥控器那边够用） */
    fun searchAll(
        keyword: String,
        limit: Int = AGG_MAX_SITES,
        timeoutMs: Long = AGG_TIMEOUT_MS,
        onBatch: ((List<VodItem>) -> Unit)? = null
    ): List<VodItem> =
        aggregate(keyword, limit, timeoutMs, { json, api -> parseVodList(json, api) }, onBatch)

    /** 虚拟源「TVBox」的搜索，直接带播放地址（手机端/详情页用） */
    fun searchAllDetails(
        keyword: String,
        limit: Int = AGG_MAX_SITES,
        timeoutMs: Long = AGG_TIMEOUT_MS,
        onBatch: ((List<VodDetail>) -> Unit)? = null
    ): List<VodDetail> =
        aggregate(keyword, limit, timeoutMs, { json, api -> parseDetailList(json, api) }, onBatch)

    private fun parseDetailList(json: String, api: String): List<VodDetail> {
        val arr = rootArray(json, "list") ?: return emptyList()
        val out = ArrayList<VodDetail>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("vod_id")
            if (id.isBlank()) continue
            out.add(toDetail(o, api, id))
        }
        return out
    }

    private fun ensureReady(ctx: Context): Boolean = runCatching {
        SpiderRuntime.ensure(ctx) != null
    }.getOrDefault(false)

    fun category(
        api: String,
        typeId: String,
        page: Int = 1,
        filter: Boolean = false,
        extend: HashMap<String, String> = HashMap(),
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): List<VodItem> {
        val json = runCatching {
            callWithTimeoutOn(sitePool(api), timeoutMs) {
                val obj = site(api) ?: error("建站返回 null")
                invokeString(
                    obj, "categoryContent",
                    arrayOf(String::class.java, String::class.java, Boolean::class.javaPrimitiveType!!, HashMap::class.java),
                    arrayOf<Any?>(typeId, page.toString(), filter, extend)
                ) ?: error("无返回")
            }
        }.getOrNull() ?: return emptyList()
        return parseVodList(json, api)
    }

    /**
     * 拿 `categoryContent` 的**原始 JSON**，不做字段解析。
     *
     * 给体育站用：它们的 `list` 项用的是 `mid` / `match_time` / `home` / `visiting`
     * 这套体育自己的字段，不是点播的 `vod_id` / `vod_name`。
     * 走 [category] 的话 `parseVodList` 一个字段都对不上，解析出来全是空条目 ——
     * 这也是「订阅导入了、体育页还是空的」的原因之一。
     *
     * 调用方自己解析（见 `SportsSpider.list`）。
     */
    fun categoryRaw(
        api: String,
        typeId: String,
        page: String = "1",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): String? = runCatching {
        callWithTimeoutOn(sitePool(api), timeoutMs) {
            val obj = site(api) ?: error("建站返回 null")
            invokeString(
                obj, "categoryContent",
                arrayOf(String::class.java, String::class.java, Boolean::class.javaPrimitiveType!!, HashMap::class.java),
                arrayOf<Any?>(typeId, page, false, HashMap<String, String>())
            ) ?: error("无返回")
        }
    }.onFailure {
        DebugLog.log(TAG, "categoryContent 失败：$api / $typeId → ${describeShort(it)}")
    }.getOrNull()

    /**
     * 详情缓存。
     *
     * 详情页在被全屏播放顶掉 / 用户按返回又进来时都会重新组合，以前每次都重新
     * `detailContent` 打一遍网络，表现是「退出来又要转圈」。这些数据几分钟内不会变，
     * 直接复用。
     *
     * ## TTL 5 分钟 → 2 小时（用户 2026-11-30 反馈）
     *
     * 用户看一部长影片，全屏退出回到详情，又变成「正在读这个站的详情…」。
     *
     * 5 分钟对一部电影来说远远不够 —— 正片 1.5~2 小时，中途退出一次就必然过期。
     * 而详情本身（片名、海报、线路、剧集列表）**在一场观影过程中几乎不会变**，
     * 缓存 2 小时完全安全：
     *
     * - 想拿最新剧集 → 详情页有下拉/重试入口，走 `refresh` 会绕过缓存
     * - 真过期了也只是多一次网络请求，和现在的体验一样
     *
     * ## 24 条就整表清空 → 改成按时间逐出（同一个 bug 的另一半）
     *
     * 原来 `if (size > 24) clear()` 是**整表清空**。用户看长片时，
     * 后台的「其他站点搜索」、体育预热、分类页点来点去，都会往这个表里塞条目，
     * 一超过 24 条就把**正在看的那部片也一起扔掉** —— 退出全屏自然又要重拉。
     *
     * 现在改成逐出最久未用的那条，并且**正在观看的片受保护**（见 [detailCacheKeep]）。
     */
    private class CachedDetail(val d: VodDetail, val at: Long)
    private val detailCache = java.util.concurrent.ConcurrentHashMap<String, CachedDetail>()
    private const val DETAIL_CACHE_TTL_MS = 2 * 60 * 60 * 1000L

    /**
     * 详情缓存条数上限。
     *
     * 详情里带完整剧集列表，单条几十 KB，64 条大约几 MB，内存压力可控。
     * 原来只有 24 且满了整表清空，用户翻几页分类就把正在看的片挤掉了。
     */
    private const val DETAIL_CACHE_MAX = 64

    /**
     * 「这一条不能逐出」的 key（`api|vodId`）。
     *
     * 用户正在看的那部片，即使缓存表满了也要留着 —— 否则退出全屏还是要重拉。
     * 由详情页在开始播放时设置、离开时清空。
     */
    @Volatile
    private var detailCacheKeep: String? = null

    /** 标记「这部片正在看，别从缓存里逐出」。传 null 取消标记。 */
    fun keepDetail(api: String, vodId: String?) {
        detailCacheKeep = if (vodId.isNullOrBlank()) null else "$api|$vodId"
    }

    /**
     * 只读地看一眼缓存里有没有这部片的详情（**不发网络请求**）。
     *
     * 详情页重建时用来给 `loading` 定初值：有缓存就直接铺出来、不闪加载态。
     * 过期的不返回 —— 让调用方老老实实走 [detail] 重新拉。
     */
    fun peekDetail(api: String, vodId: String): VodDetail? {
        val c = detailCache["$api|$vodId"] ?: return null
        return if (System.currentTimeMillis() - c.at < DETAIL_CACHE_TTL_MS) c.d else null
    }

    fun detail(api: String, vodId: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): VodDetail? {
        val ck = "$api|$vodId"
        detailCache[ck]?.let { c ->
            if (System.currentTimeMillis() - c.at < DETAIL_CACHE_TTL_MS) {
                DebugLog.d(TAG) { "复用详情缓存：${c.d.name}" }
                return c.d
            }
            detailCache.remove(ck)
        }
        val json = runCatching {
            callWithTimeoutOn(sitePool(api), timeoutMs) {
                val obj = site(api) ?: error("建站返回 null")
                invokeString(
                    obj, "detailContent",
                    arrayOf(List::class.java),
                    arrayOf<Any?>(listOf(vodId))
                ) ?: error("无返回")
            }
        }.getOrNull() ?: return null
        val arr = rootArray(json, "list") ?: return null
        val o = arr.optJSONObject(0) ?: return null
        val d = toDetail(o, api, vodId)
        /*
         * 超出上限时逐出**最久未用**的一条，而不是整表清空。
         *
         * 正在观看的那条（`detailCacheKeep`）跳过不删。
         */
        if (detailCache.size >= DETAIL_CACHE_MAX) {
            val victim = detailCache.entries
                .filter { it.key != detailCacheKeep }
                .minByOrNull { it.value.at }
                ?.key
            if (victim != null) {
                detailCache.remove(victim)
                DebugLog.d(TAG) { "详情缓存已满，逐出最久未用：$victim" }
            }
        }
        detailCache[ck] = CachedDetail(d, System.currentTimeMillis())
        return d
    }

    /** 首页分类（TVBox 的 `class` 数组），给以后接"TVBox 自己的首页"留的 */
    fun categories(api: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<VodCategory> =
        home(api, timeoutMs)?.classes ?: emptyList()

    /**
     * 拿 `detailContent` 的**原始 JSON**，不做字段解析。
     *
     * 给体育站用：它们的详情返回 `match_info` / `lines` 这套体育字段，
     * 不是点播的 `vod_play_from` / `vod_play_url`。走 [detail] 会解析出一堆空值。
     * 调用方自己解析（见 `SportsSpider.detail`）。
     */
    fun detailRaw(api: String, vodId: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): String? =
        runCatching {
            callWithTimeoutOn(sitePool(api), timeoutMs) {
                val obj = site(api) ?: error("建站返回 null")
                invokeString(
                    obj, "detailContent",
                    arrayOf(List::class.java),
                    arrayOf<Any?>(listOf(vodId))
                ) ?: error("无返回")
            }
        }.onFailure {
            DebugLog.log(TAG, "detailContent 失败：$api / $vodId → ${describeShort(it)}")
        }.getOrNull()

    /** 首页整体：分类 tab + 卡片。见 [home] */
    class HomeBundle(val classes: List<VodCategory>, val items: List<VodItem>)

    /**
     * 拉一个站的首页（TVBox `homeContent` 的全部内容）。
     *
     * 以前只取 `class` 那一半（[categories]），`list` 直接丢掉 —— 对采集站无所谓，
     * 但「配置中心」(`csp_Config`) 这种站首页根本没有片，价值全在 `list`：
     * 一张卡片就是一个配置项（夸克个人中心 / 设置夸克Cookie / 夸克网盘线程 / 画质…），
     * 点卡片再走 [action]。
     *
     * 反编译 666.jar 确认 `Config.homeContent` 只回两段：
     * `{"class":[{"type_id":"other","type_name":"综合配置"},…],"list":[]}` —— 卡片不是它给的，
     * 是 `categoryContent(type_id)` 按 tab 出的。所以这页要先 home 拿 tab、再逐个 category 拿卡。
     */
    fun home(api: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): HomeBundle? {
        val json = runCatching {
            callWithTimeoutOn(sitePool(api), timeoutMs) {
                val obj = site(api) ?: error("建站返回 null")
                invokeString(
                    obj, "homeContent",
                    arrayOf(Boolean::class.javaPrimitiveType!!),
                    arrayOf<Any?>(false)
                ) ?: error("无返回")
            }
        }.getOrElse { e ->
            DebugLog.log(TAG, "homeContent 失败（$api）：${describeShort(e)}")
            return null
        }
        val classes = ArrayList<VodCategory>()
        runCatching { JSONObject(json).optJSONArray("class") }.getOrNull()?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("type_id").ifBlank { o.optString("type_name") }
                val name = o.optString("type_name").ifBlank { id }
                if (id.isNotBlank()) classes.add(VodCategory(id, name))
            }
        }
        return HomeBundle(classes, parseVodList(json, api))
    }

    /**
     * TVBox 的 `action` 通道：卡片点击下发指令。
     *
     * **界面不用我们画**。反编译确认 `Config.action(id)` 收到指令后：
     * `Init.execute(runnable)`（站自己的线程池）→ 解析出 flag →
     * `Init.run(runnable)`（post 到主线程）→ `new AlertDialog.Builder(Init.getConfigActivity())`
     * 自己弹原生对话框。扫码、单选、输入框、帮助文案全在 jar 里，宿主什么都不用解析。
     *
     * 所以这里唯一要保证的两件事：
     * 1. 调用时**页面必须在前台** —— 站里用 `Init.getConfigActivity()` 反射
     *    `ActivityThread.mActivities` 取当前 Activity 当对话框宿主，取不到就弹不出来
     *    （而且会被 try/catch 吞掉，表现为"点了没反应"）；
     * 2. 不用切线程：站内部自己丢线程池，这里同步调用不会卡 UI。
     */
    fun action(api: String, id: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        val ok = runCatching {
            callWithTimeoutOn(sitePool(api), timeoutMs) {
                val obj = site(api) ?: error("建站返回 null")
                val m = obj.javaClass.methods.firstOrNull {
                    it.name == "action" && it.parameterTypes.size == 1
                } ?: error("${obj.javaClass.simpleName} 没有 action(String)")
                m.isAccessible = true
                m.invoke(obj, id)
            }
        }.onSuccess { noteOk(api) }.onFailure { e ->
            noteFail(api)
            DebugLog.log(TAG, "action「$id」失败（$api）：${describeShort(e)}")
        }.isSuccess
        if (ok) DebugLog.log(TAG, "action「$id」已下发（$api）")
        return ok
    }

    /** 反射异常压成一行：类名 + 消息（InvocationTargetException 的 message 恒为 null，必须剥 cause） */
    /**
     * 把建站/搜索异常翻成用户能懂的一句话。
     *
     * 最常见的两种都不是网络问题：
     * - `ClassNotFoundException: com.github.catvod.spider.Xxx` → 配置带的 jar 没下来，
     *   或者内置 jar 里没有这个类（用户会以为「这个站坏了」）
     * - `建站返回 null` → 类找到了但 newInstance 失败，通常是 jar 版本不匹配
     */
    /** 打印指定前缀的线程栈（超时诊断用） */
    private fun dumpStuckThreads(prefix: String) {
        runCatching {
            Thread.getAllStackTraces().forEach { (t, st) ->
                if (!t.name.startsWith(prefix)) return@forEach
                DebugLog.log(TAG, "线程「${t.name}」栈（${st.size} 帧）：")
                st.take(14).forEach { f ->
                    DebugLog.log(TAG, "    at $f")
                }
            }
        }
    }

    private fun friendlyError(root: Throwable, raw: String): String = when {
        root is ClassNotFoundException || raw.contains("ClassNotFoundException") ->
            "缺少这个站的组件（订阅自带的 jar 没下下来），点「刷新全部」再试"
        root is NoClassDefFoundError || raw.contains("NoClassDefFoundError") ->
            "组件里的类对不上（jar 版本不匹配），换一份订阅试试"
        root is java.net.UnknownHostException -> "域名解析失败，检查网络"
        root is java.net.SocketTimeoutException -> "连接超时，稍后再试"
        raw.contains("建站返回 null") -> "这个站初始化失败（jar 版本可能不匹配）"
        else -> raw
    }

    /** 一行说清这个异常是啥（订阅页、分组搜索页要给用户看，所以不是 private） */
    fun describeShort(e: Throwable): String {
        val root = rootCause(e)
        return "${root.javaClass.simpleName}: ${root.message?.take(140) ?: "无信息"}"
    }

    /** `playerContent` 的解析结果 */
    class PlayInfo(val url: String, val headers: Map<String, String>, val parse: Boolean)

    /**
     * 拿播放地址。
     *
     * 返回 `parse=1` 表示这个地址要交给嗅探器解析（网页），我们这边暂时没有嗅探能力，
     * 直接返回 null 让上层提示"需要解析，暂不支持" —— 比丢一个网页地址给 ExoPlayer
     * 然后黑屏要清楚得多。
     */
    fun player(api: String, flag: String, id: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): PlayInfo? {
        val json = runCatching {
            /*
             * 站点级串行 + 可中断的限时调用。
             *
             * 串行：橘汁这类站内部有类级锁，多条线路并发只会一起排队。
             * 限时：超时**真的 interrupt** 掉执行线程（蜂蜜的 CallTimeout 同款思路），
             * 让卡在 socket 读上的调用抛异常退出、锁随之释放。
             *
             * 等锁的时间跟本次超时对齐：橘子4K 这类要握手的站，
             * 前一个请求还在跑时新请求等太久会判「站点忙」——
             * 但也不能等太短，否则自己把重试掐掉了。
             */
            withApiGate(api, timeoutMs) {
            callOnSpiderThread(timeoutMs) {
                val obj = site(api) ?: error("建站返回 null")
                invokeString(
                    obj, "playerContent",
                    arrayOf(String::class.java, String::class.java, List::class.java),
                    arrayOf<Any?>(flag, id, emptyList<String>())
                ) ?: error("playerContent 返回 null（站方不打算给这个线路吐地址）")
            }
            }
        }.onFailure { e ->
            /*
             * 这里以前是静默的 getOrNull()：站方不给地址、方法签名对不上、超时，
             * 三种情况在日志里都看不出来。App99 的 VIP 线路就是这样 ——
             * 点了没反应，只知道「换不出地址」，不知道为什么。
             */
            val root = rootCause(e)
            DebugLog.log(
                TAG,
                "playerContent 失败：$api / $flag / ${id.take(30)} → " +
                        "${root.javaClass.simpleName}: ${root.message?.take(120) ?: "无信息"}"
            )
            // 连不上（TCP 层）单独记一笔，用来判断「是不是整网不通」
            val chain = generateSequence(e as Throwable?) { it.cause }.take(8).toList()
            if (chain.any { it is java.net.ConnectException || it is java.net.SocketTimeoutException ||
                        it is java.net.UnknownHostException }) {
                noteConnectFail(api)
            }
        }.getOrNull() ?: return null
        /*
         * 把站方**原样返回的内容**记下来。
         *
         * 用户报「瓜子影视播放解析不出内容」，但搜索是好的 —— 说明 jar 和接口通着，
         * 只是 playerContent 吐的东西不对（空 url / parse=1 / 报错字段）。
         * 不看原始返回只能猜。
         */
        DebugLog.log(TAG, "$api.playerContent 原始返回：${json.take(160)}")
        val text = json.trim()
        val o = runCatching { JSONObject(text) }.getOrNull()
        /*
         * url 字段本身可能就是一段 JSON 数组（移动 139 云盘给的是
         * `["1080","https://…index.m3u8"]`），必须洗一遍再交给播放器。
         */
        val rawUrl = o?.optString("url").orEmpty().ifBlank { o?.optString("playUrl").orEmpty() }
        val url = normalizeUrl(rawUrl).ifBlank {
            if (text.startsWith("[")) normalizeUrl(text) else ""
        }
        val hdr = HashMap<String, String>()
        o?.optJSONObject("header")?.let { h ->
            h.keys().forEach { k -> h.optString(k).takeIf { it.isNotBlank() }?.let { hdr[k] = it } }
        }
        // parse 可能是数字 1，也可能是字符串 "1"
        val parse = o?.optInt("parse", 0) == 1 || o?.optString("parse") == "1"
        if (url.isBlank()) {
            // 没地址又把 parse 置了：说明要网页嗅探，返回空地址 + parse 让上层提示
            DebugLog.d(TAG) { "playerContent 没给地址（parse=$parse）：${text.take(140)}" }
            return if (parse) PlayInfo("", hdr, true) else null
        }
        return PlayInfo(url, hdr, parse)
    }

    /**
     * 真正开播前问一次「这一集怎么放」。
     *
     * - 值本身就是直链（http / magnet）：原样返回，不发任何请求，不拖慢起播
     * - 其它（spider 站给的集 id、网盘分享 id）：问站的 `playerContent(线路名, id)`
     *   换真实地址和 header —— 网盘和防盗链的站基本都要带 header 才播得动
     *
     * 返回 null 表示这个站也换不出来，上层按「这一集没有可用地址」处理。
     */
    fun playTarget(api: String, line: String, ep: String, timeoutMs: Long = 0L): PlayInfo? {
        // 先把 JSON 数组/带引号的值洗成真地址，再判断是不是直链
        val v = normalizeUrl(ep)
        if (v.isBlank()) return null
        // 采集站没有 playerContent 可问，原值就是地址
        if (!isSpider(api)) return PlayInfo(v, emptyMap(), parse = false)

        val flag = line.ifBlank { "" }
        val cacheKey = "$api|$flag|$v"
        /*
         * ===== 缓存要跳过「必须重新嗅探」的地址（2026-11-28 脚本更新适配）=====
         *
         * 上游 `playerContent` 对播放页会加 `_t` 时间戳强制换 URL，
         * 让我们的缓存自然失效、重新嗅探 —— 但 **`paps.html` 是例外**：
         * 它的 `J_get()` 读到字符串末尾（不按 `&` 切分），
         * 带 `&_t=...` 会被吞进 id 里导致解析失败，所以上游对它不加 `_t`。
         *
         * 结果就是 `paps.html` 的 URL 每次一样，如果我们缓存 10 分钟，
         * 用户第二次点同一条线路会拿到上次嗅探的**旧签名地址**，
         * 播放器直接报「链接已过期」。
         *
         * 所以：`paps.html` / `m3u8.html` 这类包装页一律**不读缓存**，
         * 每次都走一遍嗅探拿新签名。代价是多花几秒，但能播。
         */
        val mustRenew = v.contains("paps.html") || v.contains("m3u8.html") ||
                v.contains("player.html")
        if (!mustRenew) {
            playCache[cacheKey]?.let { c ->
                if (System.currentTimeMillis() - c.at < PLAY_CACHE_TTL_MS && c.info.url.isNotBlank()) {
                    DebugLog.d(TAG) { "复用缓存地址：${c.info.url.take(50)}" }
                    return c.info
                }
                playCache.remove(cacheKey)
            }
        }
        /*
         * spider 站：**必须先问站里的 playerContent**，不能看到 http 就直接丢给播放器。
         *
         * 有的站的 `vod_play_url` 给的是「播放页」而不是视频地址，真实地址要现算 ——
         * 实测「爱美剧4K」的某一集就是 `https://amj79.com/vodplay/894762-24-1.html`，
         * 直接交给 ExoPlayer 的后果是：
         *   UnrecognizedInputFormatException（裸流试一次）→
         *   ParserException: Input does not start with the #EXTM3U header（HLS 再试一次）
         * 用户看到的就是「蜂蜜影视能播，这边放不了」。
         *
         * 以前为了省一次反射调用，看到 http 就短路了，省下的几十毫秒换来的是整条线路不可用。
         */
        /*
         * 超时取值规则（2.9.64 改）：
         *
         * - **调用方明确给了就用调用方的**。详情页按「有嗅探 8 秒 / 没有 15 秒」传下来，
         *   以前这里用 `maxOf` 和站点配置比大小，站点写 30 秒就把 8 秒顶掉了 ——
         *   日志里那些「超过 30000ms 未返回」就是这么来的，用户干等 30 秒。
         * - 调用方没给（0）才用「站点配置 / 播放默认」里较大的那个。
         */
        val ms = if (timeoutMs > 0) timeoutMs else siteTimeout(api, maxOf(DEFAULT_TIMEOUT_MS, PLAY_TIMEOUT_MS))
        /*
         * 换地址前把域名解析热起来，但**不要阻塞**主流程。
         *
         * 以前是同步调用：DNS 慢的时候先白等 3~8 秒才去问站里，等于把等待叠加起来。
         * 现在丢到后台线程，和 playerContent 并行 —— 谁先好算谁的。
         */
        if (v.startsWith("http", true)) {
            val u = v
            Thread { runCatching { warmDns(u) } }.apply { isDaemon = true }.start()
            netProbe(u)
        }
        val t0 = System.currentTimeMillis()
        // 同一个地址只允许一个请求在跑，超时也不放弃（详见 dedup 的注释）
        val info = dedup(
            cacheKey, ms,
            onDone = { r -> PlayUrlCache.put(api, flag, ep.trim(), r.url, r.headers) }
        ) { player(api, flag, ep.trim(), ms) }
        if (info != null && info.url.isNotBlank()) {
            /*
             * 补一个 Referer 兜底。
             *
             * 不少站换出来的直链挂在 CDN 上，校验 Referer 才给拉 m3u8/ts；
             * 站方自己忘了在 header 里带，播放器就表现为「BUFFERING 二十秒然后 IDLE，
             * 连一条错误都没有」（实测 lf1.wikjdd.cn 那条线路就是这个）。
             * 播放页地址本身就在同域，用它当 Referer 是最合理的猜测。
             */
            val withRef = if (info.headers.keys.none { it.equals("Referer", true) }) {
                val ref = runCatching {
                    val u = java.net.URI(v)
                    if (u.host.isNullOrBlank()) "" else "${u.scheme}://${u.host}/"
                }.getOrDefault("")
                if (ref.isNotBlank()) PlayInfo(info.url, info.headers + ("Referer" to ref), info.parse)
                else info
            } else info

            if (playCache.size > 48) playCache.clear()
            playCache[cacheKey] = CachedPlay(withRef, System.currentTimeMillis())
            DebugLog.log(
                TAG,
                "换出地址 ${System.currentTimeMillis() - t0}ms" +
                        (if (withRef.headers.isNotEmpty()) "（带 ${withRef.headers.size} 个头）" else "") +
                        "：${withRef.url.take(60)}"
            )
            return withRef
        }
        // 站没给地址：原值本身像媒体直链（.m3u8/.mp4/…）或磁力，就直接用
        if (looksLikeMedia(v)) return PlayInfo(v, emptyMap(), parse = false)
        /*
         * **解析中转地址（.php / m.php?data=… 等）要再请求一次拿真 m3u8。**
         *
         * 蜂蜜能播、我们不能播的关键差异就在这：很多站返回的不是媒体直链，
         * 而是 `https://xfyvideo.online/m.php?data=…` 这种「中转」——它自己还得
         * 再跳一次才吐 m3u8。我们以前看到非 .m3u8 就当成「没换出地址」丢掉，
         * 用户就卡在「正在向这个站要播放地址」。
         *
         * 这里对这种地址发起一次跟随请求，抽出真正的媒体地址。
         */
        if (looksLikeUrl(v) && !v.lowercase().endsWith(".html")) {
            val real = resolvePlaybackUrl(v)
            if (real != null) return PlayInfo(real, emptyMap(), parse = false)
        }
        // 站要求网页嗅探（parse=1）也照实返回，让上层给「换条线路」的提示
        if (info != null) return info
        DebugLog.d(TAG) { "playerContent 没换出地址：$api / $flag / ${v.take(40)}" }
        return null
    }

    /**
     * 解析中转地址：请求一次，从中抽出真正的媒体地址。
     *
     * 中转地址常见的两种形态：
     * 1. 返回 302 重定向到 m3u8 —— 跟随重定向即可
     * 2. 返回一小段文本，里面嵌着 m3u8 地址 —— 正则捞出来
     *
     * 都不成则返回 null，交给上层嗅探/换线路。
     */
    private fun resolvePlaybackUrl(url: String): String? {
        return runCatching {
            val client = HttpClient.client
            val resp = client.newCall(
                okhttp3.Request.Builder()
                    .url(url)
                    .header("User-Agent", HttpClient.UA)
                    .build()
            ).execute()
            resp.use { r ->
                if (r.isRedirect) {
                    val loc = r.header("Location")
                    if (loc != null && looksLikeMedia(loc)) return@use loc
                }
                val body = r.body?.string().orEmpty()
                val m = Regex("https?://[^\\s\"']+\\.m3u8[^\\s\"']*")
                    .find(body)?.value
                if (m != null && looksLikeMedia(m)) m else null
            }
        }.getOrNull()
    }

    /**
     * 这个值本身是不是「能直接喂给播放器」的媒体地址。
     *
     * 和 [looksLikeUrl] 的区别：后者只判断「是不是 http」，连网页地址也算；
     * 这里只认扩展名（或磁力）。判断播放回退时用它 —— 播放页 `.html` 不能算直链。
     */
    private fun looksLikeMedia(v: String): Boolean {
        if (v.startsWith("magnet:", true)) return true
        val path = v.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".m3u") || path.endsWith(".mp4") ||
                path.endsWith(".mkv") || path.endsWith(".flv") || path.endsWith(".ts") ||
                path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mp3") ||
                path.endsWith(".m4a") || path.endsWith(".aac")
    }

    // ---------------------------------------------------------------- 反射细节

    private fun invokeString(
        obj: Any,
        name: String,
        types: Array<Class<*>>,
        args: Array<Any?>
    ): String? {
        val m = runCatching { obj.javaClass.getMethod(name, *types) }.getOrNull() ?: runCatching {
            // 有的站重载了方法但签名略有差别，退一步按名字找
            obj.javaClass.methods.firstOrNull {
                it.name == name && it.parameterTypes.size == types.size
            }
        }.getOrNull()
        if (m == null) {
            DebugLog.log(TAG, "${obj.javaClass.simpleName} 没有 $name(${types.joinToString(",") { it.simpleName }})")
            return null
        }
        m.isAccessible = true
        return try {
            m.invoke(obj, *args) as? String
        } catch (e: Throwable) {
            // 反射抛的 InvocationTargetException message 恒为 null，必须剥开
            DebugLog.log(TAG, "${obj.javaClass.simpleName}.$name 失败：${rootCause(e).let {
                "${it.javaClass.simpleName}: ${it.message?.take(140) ?: "无信息"}"
            }}")
            null
        }
    }

    private fun rootCause(e: Throwable): Throwable {
        var t = e
        var guard = 0
        while (t.cause != null && t.cause !== t && guard++ < 8) t = t.cause!!
        return t
    }

    // ---------------------------------------------------------------- JSON 转换

    private fun rootArray(json: String, field: String): JSONArray? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        return o.optJSONArray(field)
    }

    /**
     * TVBox 的 list 数组 → [VodItem]。
     *
     * 字段名是 catvod 的标准 `vod_*` 那套；`vod_id` 有时是数字有时是字符串，
     * `optString` 两种都能接住（数字会转成 "12345"）。
     */
    fun parseVodList(json: String, api: String): List<VodItem> {
        val arr = rootArray(json, "list") ?: return emptyList()
        val out = ArrayList<VodItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("vod_id")
            val name = o.optString("vod_name")
            if (id.isBlank() || name.isBlank()) continue
            out.add(
                VodItem(
                    vodId = id,
                    name = name,
                    pic = SpiderPic.clean(o.optString("vod_pic"), api),
                    remark = o.optString("vod_remarks"),
                    typeId = o.optString("type_id"),
                    typeName = o.optString("type_name"),
                    area = o.optString("vod_area"),
                    year = o.optString("vod_year"),
                    score = o.optString("vod_score").takeIf { it != "0.0" && it != "0" }.orEmpty(),
                    time = o.optString("vod_time"),
                    sourceApi = api
                )
            )
        }
        return out
    }

    private fun toDetail(o: JSONObject, api: String, fallbackId: String): VodDetail {
        val from = o.optString("vod_play_from")
        val urls = o.optString("vod_play_url")
        val lines = parseLines(from, urls)
        return VodDetail(
            vodId = o.optString("vod_id").ifBlank { fallbackId },
            name = o.optString("vod_name"),
            pic = SpiderPic.clean(o.optString("vod_pic"), api),
            content = cleanHtml(o.optString("vod_content")),
            // playUrls 只放「能直接交给播放器」的那一条线路，TV 端和缓存还在用它；
            // 全部线路和原始值都在 lines 里，手机详情页按线路切
            playUrls = bestLinePlayUrls(lines),
            lines = lines,
            typeName = o.optString("type_name"),
            year = o.optString("vod_year"),
            area = o.optString("vod_area"),
            remarks = o.optString("vod_remarks"),
            score = o.optString("vod_score").takeIf { it != "0.0" && it != "0" }.orEmpty(),
            director = o.optString("vod_director"),
            actor = o.optString("vod_actor"),
            updateTime = o.optString("vod_time"),
            sourceApi = api
        )
    }

    /**
     * 把一个「集地址」洗成能直接丢给播放器的 URL。
     *
     * 有些站（移动 139 云盘就是）给的是一段 JSON 而不是地址：
     * ```
     * ["1080","https://xxx.hls/1080/index.m3u8?ecc=..."]
     * ```
     * 以前原样丢给 ExoPlayer，报 `MalformedURLException: no protocol: ["1080","https...`，
     * 屏幕上就是永远黑着。蜂蜜那边能放，是因为它的播放层认得这个格式。
     *
     * 这里统一处理三种情况：JSON 数组（含 `[["1080","u"],["720","u"]]` 这种带清晰度的）、
     * JSON 对象（`{"url":"..."}`）、以及被引号/转义包了一层的普通地址。
     * 不是这几种形状的值（比如站内的集 id）原样返回，交给 `playerContent` 去换。
     */
    fun normalizeUrl(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        // 整段被引号包住（"https://..."），去掉外层引号
        if (s.length > 1 && (s.startsWith("\"") && s.endsWith("\""))) {
            s = s.substring(1, s.length - 1).trim()
        }
        if (s.startsWith("[") || s.startsWith("{")) {
            val picked = pickFromJson(s)
            if (picked.isNotEmpty()) return picked
        }
        // 转义过的斜杠：https:\/\/a.com\/b.m3u8
        if (s.contains("\\/")) s = s.replace("\\/", "/")
        /*
         * 有的站在地址后面拼「解析器 / 片名 / 集数」：
         * `https://v.lzcdn27.com/…/index.m3u8@lzm3u8@生化危机：爆发夜@1`
         *
         * 这段后缀是给站方自己的播放器看的标记，交给 ExoPlayer 就是一条 404 ——
         * 表现是转十秒圈然后回详情（日志里只有 BUFFERING 和 IDLE，连错误都没有）。
         * 只在「@ 前面已经是完整媒体地址」时才切，避免切坏 `http://user:pass@host/x`。
         */
        if (s.contains('@') && looksLikeUrl(s)) {
            val head = s.substringBefore('@')
            if (head.endsWith(".m3u8") || head.endsWith(".mp4") || head.endsWith(".flv")) s = head
            else if (head.contains(".m3u8?")) s = head
        }
        return s.trim()
    }

    private fun looksLikeUrl(v: String): Boolean =
        v.startsWith("http", true) || v.startsWith("magnet:", true)

    /**
     * 从 JSON 里挑一条地址。
     *
     * 收集所有 (清晰度标签, 地址) 后取清晰度数字最大的那条 —— `["1080",u]` 与
     * `[["1080",u1],["720",u2]]` 两种形状都能落到对的那一条上。没有标签的取第一条。
     */
    private fun pickFromJson(json: String): String {
        val cands = ArrayList<Pair<String, String>>()
        val root = runCatching { JSONArray(json) }.getOrNull()
            ?: runCatching { JSONObject(json) }.getOrNull()
            ?: return ""
        collectUrls(root, cands)
        if (cands.isEmpty()) return ""
        if (cands.size == 1) return cands[0].second
        val scored = cands.map { (tag, u) ->
            (Regex("(\\d{3,4})").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0) to u
        }
        val top = scored.maxOf { it.first }
        return scored.first { it.first == top }.second
    }

    private fun collectUrls(node: Any?, out: MutableList<Pair<String, String>>) {
        when (node) {
            is JSONArray -> {
                var i = 0
                while (i < node.length()) {
                    val v = node.opt(i)
                    // ["1080","url"]：前一个是标签、后一个是地址
                    if (v is String && !looksLikeUrl(v)) {
                        val next = node.opt(i + 1)
                        if (next is String && looksLikeUrl(next)) {
                            out.add(v.trim() to next.trim())
                            i += 2
                            continue
                        }
                    }
                    if (v is JSONObject) {
                        val u = v.optString("url").ifBlank { v.optString("playUrl") }
                        if (looksLikeUrl(u)) {
                            val tag = v.optString("name").ifBlank { v.optString("label") }
                                .ifBlank { v.optString("quality") }
                            out.add(tag.trim() to u.trim())
                            i++
                            continue
                        }
                    }
                    if (v is String && looksLikeUrl(v)) {
                        out.add("" to v.trim())
                        i++
                        continue
                    }
                    collectUrls(v, out)
                    i++
                }
            }
            is JSONObject -> {
                val u = node.optString("url").ifBlank { node.optString("playUrl") }
                if (looksLikeUrl(u)) {
                    out.add(node.optString("name").trim() to u.trim())
                } else {
                    node.keys().forEach { k -> collectUrls(node.opt(k), out) }
                }
            }
            is String -> if (looksLikeUrl(node)) out.add("" to node.trim())
        }
    }

    /** 这个值能不能直接丢给播放器（真正的直链，不用再去站里换） */
    fun isDirectLink(v: String): Boolean = looksLikeUrl(normalizeUrl(v))

    /**
     * 挑一条线路给 [VodDetail.playUrls] 用。
     *
     * 判据是「直链最多的那条」，而不是第一条：jar 里第一条经常是网盘线路（给的是
     * 夸克/阿里的分享 id，本站播放器放不了），直链往往在第二、第三条上。
     * 全都不是直链时返回空 —— 上层会显示「该源暂无地址」，比塞个 id 进去黑屏清楚。
     */
    private fun bestLinePlayUrls(lines: List<VodPlayLine>): Map<String, String> {
        val best = lines.maxByOrNull { l -> l.episodes.count { isDirectLink(it.second) } }
            ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        best.episodes.forEach { (name, url) ->
            if (isDirectLink(url)) out.putIfAbsent(name, url)
        }
        return out
    }

    /**
     * `vod_play_from` / `vod_play_url` → 多线路。
     *
     * 格式（`$$$` 分线路，`#` 分集，`$` 分集名和地址）：
     * ```
     * from: 线路一$$$线路二
     * url : 第1集$http://a.m3u8#第2集$http://b.m3u8$$$第1集$http://c.m3u8
     * ```
     * **地址原样保留**：spider 站常给「集 id」而不是直链，要等播放时用
     * `playerContent(线路名, id)` 才换得到真实地址。老版本在这里按 http 开头过滤，
     * 结果整部片被洗成 0 集 —— 用户看到的就是「搜得到、点开没得看」。
     */
    fun parseLines(playFrom: String, playUrl: String): List<VodPlayLine> {
        if (playUrl.isBlank()) return emptyList()
        /*
         * 线路名要过一遍中文映射（用户 2026-11-29 反馈「线路怎么不是中文」）。
         *
         * 苹果CMS 的 `vod_play_from` 是**采集站自己的代号**
         * （`dyttm3u8$$$ffm3u8$$$PAN1$$$…`），不是给人看的。
         * 爱美剧那类站自己给中文所以看着正常，茉莉 1080 这种直接透传代号就成了乱码。
         *
         * `mapAll` 会顺手去掉重名（`dyttm3u8` 和 `dytt` 都映射成「电影天堂」时
         * 变成「电影天堂」「电影天堂2」），查不到的代号原样保留。
         */
        val names = PlayLineNames.mapAll(playFrom.split("$$$").map { it.trim() })
        val out = ArrayList<VodPlayLine>()
        playUrl.split("$$$").forEachIndexed { i, block ->
            val eps = ArrayList<Pair<String, String>>()
            block.split("#").forEach { ep ->
                val s = ep.trim()
                if (s.isEmpty()) return@forEach
                /*
                 * 整段就是一个地址的情况先处理掉：`["1080","https://…"]` 这类 JSON
                 * 数组里可能带 `$`（query 里），按 `$` 去切会把地址切成两半。
                 * 洗出来是地址就整段收下，集名按序号补。
                 */
                val whole = normalizeUrl(s)
                if (looksLikeUrl(whole) && (s.startsWith("[") || s.startsWith("{"))) {
                    eps.add("第${eps.size + 1}集" to whole)
                    return@forEach
                }
                val idx = s.indexOf('$')
                if (idx <= 0) {
                    // 没有「集名$地址」结构（有的站只给一串地址）：按序号补个集名
                    if (looksLikeUrl(whole)) eps.add("第${eps.size + 1}集" to whole)
                    return@forEach
                }
                val name = s.substring(0, idx).trim()
                val url = normalizeUrl(s.substring(idx + 1))
                if (name.isBlank() || url.isBlank()) return@forEach
                eps.add(name to url)
            }
            if (eps.isNotEmpty()) {
                val lineName = names.getOrNull(i).orEmpty().ifBlank { "线路${i + 1}" }
                out.add(VodPlayLine(lineName, eps))
            }
        }
        return out
    }

    /** 兼容老调用点：拍平成一份「集名 → 直链」 */
    fun parsePlayUrls(playFrom: String, playUrl: String): Map<String, String> =
        bestLinePlayUrls(parseLines(playFrom, playUrl))

    /** 简介里常带 HTML 标签和 `&nbsp;`，详情页是纯文本渲染，要先洗掉 */
    private fun cleanHtml(s: String): String {
        if (s.isBlank()) return ""
        return s.replace(Regex("<[^>]{1,200}>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace(Regex("[ \\t]{2,}"), " ")
            .trim()
    }
}
