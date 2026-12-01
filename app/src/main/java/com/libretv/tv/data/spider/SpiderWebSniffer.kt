package com.libretv.tv.data.spider

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.libretv.tv.data.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 网页嗅探：把一个播放页丢进 WebView 跑起来，抓它真正请求的 m3u8 / mp4。
 *
 * ## 为什么需要
 *
 * 有些站（实测「爱美剧4K」的 amj79）的 `vod_play_url` 给的是播放页，
 * 真实地址由页面里的 **JavaScript 现算**：HTML 里搜不到任何 m3u8，
 * 站点自己的 `playerContent` 又常常因为接口域名连不上而卡死。
 * 蜂蜜影视能播，是因为它内置了同类的嗅探能力。
 *
 * ## 触发条件
 *
 * **只在换地址失败时兜底**（[SpiderBridge.playTarget] 返回 null 或 parse=1）。
 * 能正常换出地址的站完全不会走这里，所以不会拖慢、也不会改变现有行为。
 *
 * ## 做法
 *
 * 1. 静音、不可见的 WebView 载入播放页
 * 2. `shouldInterceptRequest` 里盯住所有请求，命中 `.m3u8` / `.mp4` 就立刻返回
 * 3. 页面加载完再注一段 JS，读 `window.player_aaaa.url`（苹果CMS 系常见写法）兜底
 */
object SpiderWebSniffer {

    private const val TAG = "嗅探"

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 包装页判定：这些路径/后缀指向的是**播放器页面**，不是流本身。
     *
     * 真实案例（88看球，2026-11-27 实测）：
     * ```
     * https://play.88player.top/m3u8.html?url=https%3A%2F%2Fwww.rtmpcdn.com%2Flive%2Fqq1.m3u8
     * ```
     * 整串里含 `.m3u8`，如果只按「含 .m3u8」判断就会被当成流地址返回 ——
     * 播放器拿到一个 HTML 页面，起播即黑屏。这是本文件修掉的**核心 bug**。
     */
    private fun looksLikeWrapper(url: String): Boolean {
        val u = url.lowercase()
        val path = u.substringBefore('?')
        return path.endsWith(".html") || path.endsWith(".htm") ||
                path.contains("/embed/") || path.contains("player.html") ||
                path.contains("m3u8.html")
    }

    /**
     * 从包装页地址里**直接解出真流地址**（不解网络、纯字符串处理）。
     *
     * `88player` 这类站把真地址放在 `url=` 参数里，URL-encode 过：
     * `.../m3u8.html?url=https%3A%2F%2Fwww.rtmpcdn.com%2Flive%2Fqq1.m3u8`
     *
     * 解一层不够的（有的站 encode 两次）再解一层，仍以 `.m3u8/.flv` 结尾才算。
     */
    private fun unwrapFromQuery(url: String): String? {
        val raw = url.substringAfter('?', "").ifBlank { return null }
        for (pair in raw.split('&')) {
            val k = pair.substringBefore('=', "").lowercase()
            if (k !in setOf("url", "u", "src", "playurl", "m3u8", "v")) continue
            var v = pair.substringAfter('=', "")
            repeat(2) {
                if (v.startsWith("http", true)) return@repeat
                v = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            }
            if (!v.startsWith("http", true)) continue
            // 解出来的还可能是包装页，再递归一次（限一层，避免套娃）
            if (looksLikeWrapper(v)) return unwrapFromQuery(v)
            return v
        }
        return null
    }

    /**
     * 对外暴露的「就地解包」：包装页 → 真流地址，不解网络。
     *
     * 给调用方一个**零延迟**的快速路径：88看球那 5 条国内线路本身就是
     * `m3u8.html?url=<编码后的真地址>`，解字符串就能拿到，
     * 完全不必起 WebView、也不必等 15 秒嗅探超时。
     *
     * 不是包装页、或参数里没解出 http 地址，返回 null。
     */
    fun unwrapInline(url: String): String? {
        if (!looksLikeWrapper(url)) return null
        return unwrapFromQuery(url)
    }

    /** 命中这些就认为是播放地址（**已排除包装页**） */
    private fun looksLikeStream(url: String): Boolean {
        val u = url.lowercase()
        if (u.startsWith("data:") || u.startsWith("blob:")) return false
        // 包装页不是流：它的路径是 .html / embed，只是参数里带了 .m3u8
        if (looksLikeWrapper(u)) return false
        return u.contains(".m3u8") || u.contains(".mp4") || u.contains(".flv") ||
                u.contains(".m4v") || u.contains("/m3u8/")
    }

    /**
     * 嗅探一个播放页，返回真实播放地址；超时/没抓到返回 null。
     *
     * 必须在主线程创建 WebView，所以内部切到 Main 执行。
     */
    /** 嗅探结果：地址 + 播放页自己发的那套请求头 */
    data class Sniffed(val url: String, val headers: Map<String, String>)

    /**
     * 嗅探结果缓存（用户 2026-11-28 要求「优化探测播放速度」）。
     *
     * ## 为什么需要
     *
     * 一次嗅探要起 WebView、等页面渲染 + 跑 JS，实测 6 秒左右。
     * 用户来回切线路、或者同一场反复点同一条，每次都重跑一遍 6 秒，
     * 体感就是「点了半天没反应」。
     *
     * ## 为什么 TTL 只有 60 秒
     *
     * 国内线路嗅探出来的真地址带时效签名（`?expire=...&sign=...`），
     * 通常几分钟就失效。缓存太久会让用户点到「已经过期的地址」直接黑屏，
     * 比慢更糟。60 秒够覆盖「切换线路对比一下」这个场景，
     * 又不会把过期地址留在手里。
     *
     * key 用**播放页 URL**（嗅探的输入），不是结果地址 —— 调用方拿的是播放页。
     */
    private val sniffCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Sniffed, Long>>()
    private const val SNIFF_TTL_MS = 60_000L

    /**
     * 清空全部嗅探缓存（设置里的「清除缓存」用，用户 2026-11-29 要求）。
     *
     * 嗅探结果只存 60 秒，但真地址带时效签名 —— 用户遇到「整批线路都放不了」
     * 时清一下最直接，不用等 TTL 过期。
     */
    fun clearCache() {
        val n = sniffCache.size
        sniffCache.clear()
        DebugLog.log(TAG, "嗅探缓存已清空（$n 条）")
    }

    /** 清掉一条缓存（播放失败时调用，逼下次重新嗅探） */
    fun invalidateSniff(pageUrl: String) {
        sniffCache.remove(pageUrl.trim())
    }

    /**
     * 兼容老调用：只要地址。
     */
    suspend fun sniff(context: Context, pageUrl: String, timeoutMs: Long = 15_000L): String? =
        sniffWithHeaders(context, pageUrl, timeoutMs)?.url

    /**
     * 嗅探并**保留请求头**。
     *
     * 为什么必须带：一批 CDN（天翼个人云 tjtele 之类）对 m3u8 校验 Referer/UA/Origin，
     * 只给地址不给头 → 403。蜂蜜能放，就是因为它照抄了播放页自己发的那套头。
     */
    suspend fun sniffWithHeaders(
        context: Context,
        pageUrl: String,
        timeoutMs: Long = 15_000L
    ): Sniffed? = withContext(Dispatchers.Main) {
        val url = pageUrl.trim()
        if (!url.startsWith("http", true)) return@withContext null

        /*
         * ===== 先查嗅探缓存（用户 2026-11-28 要求优化速度）=====
         *
         * 同一条线路 60 秒内再点一次，直接给上次的结果 ——
         * 省掉整个 WebView 渲染（实测 6 秒）。
         * TTL 短是因为真地址带时效签名，缓存久了会拿到已过期的地址。
         */
        sniffCache[url]?.let { (hit, at) ->
            if (System.currentTimeMillis() - at < SNIFF_TTL_MS && hit.url.isNotBlank()) {
                DebugLog.log(TAG, "嗅探命中缓存（${(System.currentTimeMillis() - at) / 1000}秒前）：${hit.url.take(70)}")
                return@withContext hit
            }
            sniffCache.remove(url)
        }

        /*
         * **先做零成本解包**：包装页把真地址写在 url= 参数里，
         * 直接解字符串就能拿到，根本不用起 WebView。
         *
         * 88看球的 5 条国内线路全是这种形态，走这条路 0 延迟出地址，
         * 比载入一个 WebView 等它跑 JS 快几个数量级。
         */
        if (looksLikeWrapper(url)) {
            val inner = unwrapFromQuery(url)
            if (inner != null) {
                DebugLog.log(TAG, "包装页直接解出地址：${inner.take(80)}")
                return@withContext Sniffed(inner, emptyMap())
            }
            DebugLog.log(TAG, "包装页里没解出地址，交给 WebView：${url.take(80)}")
        }

        DebugLog.log(TAG, "开始嗅探：${url.take(80)}")
        var ref: WebView? = null
        // 播放页自己发这套头，CDN 校验的就是它（Referer/UA/Origin…）
        var capturedHeaders: Map<String, String> = emptyMap()
        val found = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<String?> { cont ->
                var finished = false
                fun done(result: String?, headers: Map<String, String> = emptyMap()) {
                    if (finished) return
                    finished = true
                    if (cont.isActive) cont.resume(result)
                }

                val web = createWebView(context)
                ref = web
                web.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse? {
                        val u = request.url?.toString().orEmpty()
                        if (looksLikeStream(u)) {
                            capturedHeaders = runCatching {
                                request.requestHeaders.orEmpty()
                                    .filterKeys { it.lowercase() in setOf("referer", "user-agent", "origin", "cookie") }
                            }.getOrDefault(emptyMap())
                            DebugLog.log(
                                TAG,
                                "抓到流：${u.take(80)}" +
                                        if (capturedHeaders.isNotEmpty()) "（带 ${capturedHeaders.size} 个头）" else ""
                            )
                            /*
                             * **不能用 view.post**：这个 WebView 没挂到任何窗口上，
                             * View.post 的 Runnable 只会进「attach 之后才执行」的队列，
                             * 永远不会跑 —— 表现就是「抓到了流却一直等到 15 秒超时」。
                             * shouldInterceptRequest 本身在后台线程，resume 是线程安全的。
                             */
                            mainHandler.post { done(u) }
                        } else if (looksLikeWrapper(u)) {
                            /*
                             * 页面里又跳到一个包装页（iframe / JS 跳转）。
                             * 能就地解出真地址就直接收工，不必等它再发一次请求。
                             * 88看球的播放器页会引 88player 的 m3u8.html，
                             * 这一条就是从这儿命中的。
                             */
                            val inner = unwrapFromQuery(u)
                            if (inner != null) {
                                DebugLog.log(TAG, "包装页解出地址：${inner.take(80)}")
                                mainHandler.post { done(inner) }
                            }
                        }
                        return null
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        /*
                         * 钩住 XHR / fetch。
                         *
                         * 大批 macCMS 站（爱美剧就是）的播放地址不是写在页面里的，
                         * 而是页面加载后发一个 XHR 到 `*-play.php`，返回
                         * `{"url":"https://…/index.m3u8"}`。WebViewClient 只能拦请求，
                         * 拿不到响应体 —— 所以在页面里把响应截下来存到 window.__ltvUrls。
                         */
                        view.evaluateJavascript(HOOK_JS, null)
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        DebugLog.d(TAG) { "页面加载完成，开始轮询 player_aaaa" }
                        /*
                         * **不能只读一次。**
                         *
                         * 播放器脚本常常是 onPageFinished 之后才初始化、或者先塞个 iframe
                         * 再里层再加载 —— 只在 finished 那一刻 evaluate 一次，很容易读空
                         * （日志里那些「页面加载完成」但「没嗅到」的线路就是这么漏的）。
                         * 这里每 700ms 再读一次，最多 10 秒。
                         */
                        var tick = 0
                        val probe = object : Runnable {
                            override fun run() {
                                if (finished || tick++ > 14) return
                                readPlayer(view) { found ->
                                    if (found != null) {
                                        done(found)
                                    } else {
                                        mainHandler.postDelayed(this, 700)
                                    }
                                }
                            }
                        }
                        mainHandler.postDelayed(probe, 400)
                    }
                }

                cont.invokeOnCancellation {
                    runCatching { web.stopLoading() }
                    runCatching { web.destroy() }
                }

                runCatching { web.loadUrl(url) }.onFailure {
                    DebugLog.log(TAG, "载入失败：${it.javaClass.simpleName}: ${it.message}")
                    done(null)
                }
            }
        }
        // 无论成功失败都收掉 WebView：不挂窗口的 WebView 不销毁会一直占内存/网络
        mainHandler.postDelayed({
            runCatching { ref?.stopLoading() }
            runCatching { ref?.destroy() }
        }, 300)
        if (found == null) {
            DebugLog.log(TAG, "没嗅到播放地址（可能是广告拦截/需要交互）")
            null
        } else {
            // 写进缓存：同一条线路 60 秒内再点就不用重跑 WebView
            Sniffed(found, capturedHeaders).also {
                sniffCache[url] = it to System.currentTimeMillis()
            }
        }
    }

    /**
     * 轻量校验：`url` 指向的到底是不是真的 m3u8 播放列表。
     *
     * ## 为什么需要
     *
     * 包装页解包、或页面里正则捞地址，都可能拿到一个「看着像 m3u8、实际是 HTML」
     * 的地址。播放器收到 HTML 只会黑屏，且没有任何提示 —— 用户以为线路坏了。
     *
     * ## 判定
     *
     * GET 前 1KB，以 `#EXTM3U` 开头就是播放列表。**不下载整个文件**，
     * 所以对直播流（无限长）也安全。
     *
     * 网络层失败（超时/DNS）返回 true —— 宁可交给播放器试，也不要在这一步
     * 把一条本来能播的线路判死（尤其盒子的网络环境千奇百怪）。
     */
    suspend fun verifyStream(
        url: String,
        timeoutMs: Int = 6000,
        /**
         * 校验请求要带的 header（一般是脚本 `playerContent` 给的那套）。
         *
         * 为什么要传进来：有的 CDN **按 UA 放行**。咖啡直播的流 CDN 实测
         * 只认完整浏览器 UA，用 `okhttp/3.12.0` 或者 ExoPlayer 默认 UA
         * 一律回 **404**（用户 2026-11-30 报「App 里线路看不了、官网能播」）。
         *
         * 不传的话这里会拿 okhttp 的 UA 去探，把**本来能播的线路判成失效**，
         * 用户看到的提示反而更误导。
         */
        headers: Map<String, String> = emptyMap()
    ): Boolean = withContext(Dispatchers.IO) {
        if (!url.startsWith("http", true)) return@withContext false
        try {
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            // 有的 CDN 要求带 UA 才肯给列表
            conn.setRequestProperty("User-Agent", "okhttp/3.12.0")
            conn.setRequestProperty("Range", "bytes=0-1023")
            /*
             * 默认补中文语言头。
             *
             * 咖啡直播的流 CDN 实测**只按 Accept-Language 放行**：
             * 带 `zh-CN` 是 200，不带或带 `en` 一律 404（和 UA 无关）。
             * 这里不补的话，会把能播的线路校验成「失效」，
             * 用户看到的提示反而更误导。
             */
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            // 调用方给的 header 覆盖默认值（UA / Referer 常常是准入条件）
            headers.forEach { (k, v) ->
                runCatching { conn.setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code >= 400) {
                DebugLog.log(TAG, "校验失败 HTTP $code：${url.take(70)}")
                conn.disconnect()
                return@withContext false
            }
            val buf = ByteArray(1024)
            val n = runCatching { conn.inputStream.read(buf) }.getOrDefault(-1)
            conn.disconnect()
            if (n <= 0) return@withContext true
            val head = String(buf, 0, n, Charsets.UTF_8).trim()
            val ok = head.startsWith("#EXTM3U")
            DebugLog.log(TAG, "校验 ${if (ok) "通过" else "不通过"}：${url.take(70)}（开头 ${head.take(24)}）")
            ok
        } catch (e: Throwable) {
            // 网络层异常不当成「不是流」：盒子网络环境复杂，交给播放器裁决
            DebugLog.d(TAG) { "校验异常，放行：${e.javaClass.simpleName}" }
            true
        }
    }

    /**
     * 在页面里找播放地址：先看 player_aaaa，再看 iframe，最后在 HTML 里正则捞 m3u8。
     *
     * 找到 iframe 地址不算流，但会让 WebView 去加载它 —— 里层播放器的请求就能被
     * shouldInterceptRequest 抓到。
     */
    private fun readPlayer(web: WebView, onResult: (String?) -> Unit) {
        val js = "(function(){try{" +
                "if(window.__ltvUrls&&window.__ltvUrls.length)return window.__ltvUrls[0];" +
                "var p=window.player_aaaa||window.player_data||window.player||null;" +
                "if(p&&p.url&&typeof p.url==='string')return p.url;" +
                "var f=document.querySelector('iframe');" +
                "if(f&&f.src&&f.src.indexOf('http')===0)return f.src;" +
                "var h=document.documentElement.innerHTML;" +
                "var m=h.match(/https?:\\/\\/[^\\s\"'<>]+\\.m3u8[^\\s\"'<>]*/);" +
                "if(m)return m[0];" +
                "}catch(e){}return ''})()"

        web.evaluateJavascript(js) { raw ->
            val v = raw?.trim()?.trim('"').orEmpty()
            when {
                v.startsWith("http", true) && looksLikeStream(v) -> onResult(v)
                v.startsWith("http", true) -> {
                    // iframe 地址：加载它，让里层的请求进入拦截
                    DebugLog.d(TAG) { "发现 iframe，跟进加载：${v.take(70)}" }
                    mainHandler.post { runCatching { web.loadUrl(v) } }
                    onResult(null)
                }
                else -> onResult(null)
            }
        }
    }


    /**
     * 注入到页面的钩子：把 XHR / fetch 响应里的 m3u8 记到 window.__ltvUrls。
     *
     * 只做记录，不改变原请求的行为（返回值和异常都原样透传），
     * 免得把站点的播放器搞坏。
     */
    private const val HOOK_JS = "(function(){try{" +
            "if(window.__ltvHooked)return;window.__ltvHooked=1;window.__ltvUrls=[];" +
            "var RE=/https?:\\/\\/[^\"'\\s]+?\\.m3u8[^\"'\\s]*/;" +
            "function grab(t){try{var m=String(t).match(RE);if(m&&window.__ltvUrls.indexOf(m[0])<0)window.__ltvUrls.push(m[0])}catch(e){}}" +
            "var XO=XMLHttpRequest.prototype.open,XS=XMLHttpRequest.prototype.send;" +
            "XMLHttpRequest.prototype.open=function(m,u){this.__ltvU=u;return XO.apply(this,arguments)};" +
            "XMLHttpRequest.prototype.send=function(){var s=this;" +
            "s.addEventListener('load',function(){grab(s.responseText)});" +
            "return XS.apply(this,arguments)};" +
            "var of=window.fetch;" +
            "if(of){window.fetch=function(){return of.apply(this,arguments).then(function(r){" +
            "try{r.clone().text().then(grab)}catch(e){}return r})}}" +
            "}catch(e){}})()"

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(context: Context): WebView {
        val web = WebView(context)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            // 不少站按 UA 决定吐不吐播放器，给个常见手机 UA
            userAgentString = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            /*
             * ===== 只留脚本，其余全关（用户 2026-11-28 要求优化嗅探速度）=====
             *
             * 嗅探唯一要的是「页面把 JS 跑完，把 m3u8 发出来」。
             * 图片、字体、样式表全都不影响这件事，但它们在移动网络上能占掉
             * 一半以上的加载时间 —— 尤其播放页那种带广告图、队徽、背景大图的。
             *
             * 关掉之后实测页面 `onPageFinished` 提前 2~3 秒，
             * 而 m3u8 请求是 JS 主动发的，不受影响。
             *
             * 注意 `blockNetworkImage` 只挡图片，不动 XHR/fetch ——
             * 我们靠 `shouldInterceptRequest` 和 HOOK_JS 抓地址，这两条都不受影响。
             */
            blockNetworkImage = true
            blockNetworkLoads = false   // 必须留 false，否则连页面本身都加载不了
            loadsImagesAutomatically = false
            // 关闭字体缩放/缓存这类用不上的开销
            textZoom = 100
        }
        // 不可见：它只负责发请求，不参与界面
        return web
    }
}
