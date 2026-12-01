package com.libretv.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 直播源 m3u 的拉取层，专门处理「源站慢/偶尔抽风」这件事。
 *
 * 为什么不能复用 HttpClient：那套是给点播列表用的 10s/15s 超时，对 IPTV 源太紧。
 * 实测 `iptv.cqshushu.com` 这类套了 Cloudflare 的源，首字节 3~7 秒很常见，
 * 偶尔整段超时；而 http 还会先 301 到 https，等于两次建连，10s 连接超时很容易踩线。
 * 结果是：第一次进直播页能加载，退回来再进就一直转圈，最后报「这个源没加载到频道」。
 *
 * 这里做三件事：
 * 1. 超时放宽到连接 10s / 读 15s（源站首字节慢是常态，但也不能让界面长时间干等），
 *    并允许 OkHttp 自身的连接失败重试；
 * 2. 失败后带退避再试一轮，扛住偶发超时；
 * 3. 结果做内存缓存，10 分钟内重进直播页直接命中，不走网络；
 *    网络彻底失败但手里有旧数据时，返回旧数据(stale=true)，不让界面变成空白。
 */
object LiveSourceLoader {

    /**
     * @param text      拉到的原文，null 表示彻底失败
     * @param fromCache 是否来自缓存
     * @param stale     缓存是否已经过期(网络失败时的兜底)，界面可以提示「显示的是上次的列表」
     * @param error     失败原因，给人看的中文短句
     */
    data class Loaded(
        val text: String?,
        val fromCache: Boolean = false,
        val stale: Boolean = false,
        val error: String = ""
    )

    /**
     * 单频道直连协议。
     *
     * 直播源列表里存的一直被当成「订阅地址」——拉一份 m3u/txt 回来再解析。
     * 但 `rtsp://` / `rtp://` / `udp://` 这类地址**本身就是一路流**，不是清单：
     * 拿去用 OkHttp 抓只会得到 `Expected URL scheme 'http' or 'https'`，
     * 用户看到的是「添加成功但一个台都没有」。所以这类地址单独走直连分支。
     */
    private val DIRECT_SCHEMES = listOf(
        "rtsp://", "rtp://", "udp://", "rtmp://", "rtmps://", "mms://"
    )

    /** 这个直播源地址是不是「一路流」而不是「一份清单」 */
    fun isDirectChannel(url: String): Boolean {
        val u = url.trim().substringBefore("|").lowercase()
        return DIRECT_SCHEMES.any { u.startsWith(it) }
    }

    /**
     * 把单频道地址包成一份最小 m3u。
     *
     * 下游（设置页数频道数、直播页解析、归并）全都只认 m3u/txt 正文，
     * 在这里合成一份比在整条链路上到处加 if 干净得多。
     */
    fun directChannelList(url: String): String {
        val name = directChannelName(url)
        return "#EXTM3U\n#EXTINF:-1 group-title=\"直连源\",$name\n${url.trim()}\n"
    }

    /**
     * 从地址里取一个能看的名字。
     *
     * `rtsp://wowzaec2demo.streamlock.net/vod/mp4:BigBuckBunny_115k.mov`
     * → `RTSP · BigBuckBunny_115k`；组播地址没有路径，就退成 `UDP · 239.1.1.1:1234`。
     * 频道列表、选源弹窗、日志里都拿它当台名，总比一整串 URL 强。
     */
    fun directChannelName(url: String): String {
        val clean = url.trim().substringBefore("|")
        val proto = clean.substringBefore("://", "stream").uppercase().ifBlank { "STREAM" }
        val body = clean.substringAfter("://", clean).substringBefore("?").trimEnd('/')
        val path = body.substringAfter("/", "")
        var seg = path.substringAfterLast('/').trim()
        // `mp4:BigBuckBunny_115k.mov` 这种把容器名写在前面，取冒号后面的
        if (seg.contains(':')) seg = seg.substringAfterLast(':')
        seg = seg.substringBeforeLast('.', seg).trim()
        val label = seg.ifBlank { body }.ifBlank { clean }.take(28)
        return "$proto · $label"
    }

    /** 缓存有效期：10 分钟。直播源的分组/频道变动不频繁，够用 */
    private const val TTL_MS = 10 * 60 * 1000L

    /** 缓存条目上限，防止用户反复换源把内存撑大 */
    private const val MAX_ENTRIES = 8

    private data class Entry(val text: String, val at: Long)

    private val cache = HashMap<String, Entry>()

    /** 每个地址一把锁：同一个源被两处同时强刷时，只让第一个真的发请求 */
    private val locks = HashMap<String, Mutex>()

    private fun lockFor(url: String): Mutex = synchronized(locks) { locks.getOrPut(url) { Mutex() } }

    private fun put(url: String, text: String) {
        synchronized(cache) {
            // 超过上限就把最旧的一条丢掉，直播源一般也就三五个，不会真的走到这里
            if (cache.size >= MAX_ENTRIES && !cache.containsKey(url)) {
                cache.minByOrNull { it.value.at }?.let { cache.remove(it.key) }
            }
            cache[url] = Entry(text, System.currentTimeMillis())
        }
    }

    // 超时别放太大：以前连接 20s + 读 30s 再重试三轮，最坏能挂两分半，
    // 电视上就表现成「一直加载中」。现在单次最多 10+15 秒，两轮封顶也就半分钟出头。
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * 后台预热：不占锁、不重试，失败就返回 0。
     *
     * 设置页推送完源会顺手拉一次频道数。这一步如果走 [load]，
     * 会占住这个地址的锁，用户紧接着点进直播就要排在后面干等，
     * 等多久取决于源站多慢 —— 之前「推送完进直播一直加载中」就是这么来的。
     */
    suspend fun prefetch(url: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        // 本地 m3u 不走网络：直接解析文件，一样回报频道数
        if (SourceManager.isLocalLive(url)) {
            val text = SourceManager.readLocalLive(url)
            return@withContext if (text != null) M3uParser.parse(text).size to ""
            else 0 to "本地频道文件丢了，请重新导入"
        }
        // 单频道直连源：只有一路，不用联网也知道是 1 个台
        if (isDirectChannel(url)) return@withContext 1 to ""
        val (text, err) = fetch(url)
        if (text != null) {
            put(url, text)
            M3uParser.parse(text).size to ""
        } else {
            0 to err
        }
    }

    /**
     * @param force 手动「重试」或用手机推送页改过源时为 true，跳过缓存直接重新拉
     */
    suspend fun load(url: String, force: Boolean = false): Loaded = withContext(Dispatchers.IO) {
        /*
         * 本地 m3u（导入的文件）直接读磁盘，不走网络、也不进缓存。
         *
         * 不进缓存是故意的：用户重导一份同名文件的目的就是"换掉里面的频道"，
         * 缓存住旧正文会让重导看起来完全没生效 —— 这种"操作没反应"最难解释。
         * 读一份几百 KB 的私有目录文件是毫秒级，不值得为它做缓存。
         */
        if (SourceManager.isLocalLive(url)) {
            val text = SourceManager.readLocalLive(url)
            return@withContext if (text != null) {
                DebugLog.log("直播源 本地文件 ${text.length} 字节 ${url.take(60)}")
                Loaded(text)
            } else {
                Loaded(null, error = "本地频道文件丢了，请重新导入")
            }
        }

        /*
         * 单频道直连源：本地合成清单，不联网。
         *
         * 用 cache 也没意义（内容由地址本身决定），直接在内存里生成一行 m3u 交给下游。
         */
        if (isDirectChannel(url)) {
            return@withContext Loaded(directChannelList(url))
        }

        val cached = synchronized(cache) { cache[url] }
        val now = System.currentTimeMillis()
        if (!force && cached != null && now - cached.at < TTL_MS) {
            return@withContext Loaded(cached.text, fromCache = true)
        }

        // 启动预热和直播页首屏会同时来强刷同一个地址，只发一次请求就够了：
        // 后到的那个排队等前面拉完，直接吃刚写进缓存的这一份。
        lockFor(url).withLock {
            val fresh = synchronized(cache) { cache[url] }
            if (fresh != null && System.currentTimeMillis() - fresh.at < 2_000L) {
                Loaded(fresh.text, fromCache = true)
            } else {
                fetchWithRetry(url)
            }
        }
    }

    /** 带退避重试的实拉；网络彻底失败时退回旧数据 */
    private suspend fun fetchWithRetry(url: String): Loaded {
        val cached = synchronized(cache) { cache[url] }
        var lastError = ""
        // 0ms / 1.2s 两次机会：源站偶发超时基本重试一次就过。
        // 三次改两次是为了别让用户对着「加载中」等太久。
        for (wait in longArrayOf(0L, 1_200L)) {
            if (wait > 0) delay(wait)
            val t0 = System.currentTimeMillis()
            val result = fetch(url)
            val text = result.first
            if (text != null) {
                put(url, text)
                DebugLog.log("直播源 ${text.length} 字节 ${System.currentTimeMillis() - t0}ms ${url.take(60)}")
                return Loaded(text)
            }
            lastError = result.second
            DebugLog.log("直播源拉取失败 ${url.take(60)}：$lastError")
        }

        // 网络彻底失败：有旧数据就用旧的，比给用户看一块空白强
        return if (cached != null) {
            Loaded(cached.text, fromCache = true, stale = true, error = lastError)
        } else {
            Loaded(null, error = lastError)
        }
    }

    /** 清掉某个源的缓存(用户在设置里删源时调用，避免内存里留着没用的列表) */
    fun invalidate(url: String) {
        synchronized(cache) { cache.remove(url) }
    }

    /**
     * 缓存是不是刚刚才拉过（默认 2 分钟内）。
     *
     * 手机推送完源，设置页那边已经用 [prefetch] 拉过一遍了；直播页收到广播后
     * 如果还强行 force=true 再拉一次，等于白白再等一次源站响应 —— 表现就是
     * 「推完源点直播还是加载中」。这里让界面自己判断要不要真的重拉。
     */
    fun isFresh(url: String, maxAgeMs: Long = 2 * 60 * 1000L): Boolean {
        val e = synchronized(cache) { cache[url] } ?: return false
        return System.currentTimeMillis() - e.at < maxAgeMs
    }

    /** @return first=正文，second=失败原因 */
    private fun fetch(url: String): Pair<String?, String> {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", HttpClient.UA)
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body
                when {
                    !resp.isSuccessful -> null to "HTTP ${resp.code}"
                    body == null -> null to "响应为空"
                    else -> {
                        // 不能直接用 body.string()：源站不声明 charset 时它一律按 UTF-8 解，
                        // 国内大量 GBK 的 m3u/txt 会把频道名全解成 �。交给 TextCodec 判编码。
                        val text = TextCodec.decode(body.bytes(), body.contentType())
                        if (looksLikeList(text)) text to ""
                        else null to "返回的不是频道列表"
                    }
                }
            }
        } catch (e: Exception) {
            null to humanError(e)
        }
    }

    /**
     * 只排除明显的错误页(HTML)，其余交给 M3uParser 判断。
     * 直播源格式很杂：m3u、国标 txt、纯 "名称,地址" 都可能，不能要求必须是 #EXTM3U。
     */
    private fun looksLikeList(text: String): Boolean {
        val head = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t').take(400).lowercase()
        if (head.startsWith("<!doctype") || head.startsWith("<html")) return false
        return text.contains("#EXTINF") || text.contains("://")
    }

    private fun humanError(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "源站响应超时"
        is java.net.UnknownHostException -> "域名解析失败"
        is java.net.ConnectException -> "连不上源站"
        is javax.net.ssl.SSLException -> "HTTPS 握手失败"
        else -> (e.message ?: "请求失败").take(24)
    }
}
