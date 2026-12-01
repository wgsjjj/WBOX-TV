package com.libretv.tv.push

import android.content.Context
import android.util.Base64
import com.libretv.tv.data.CrashLog
import com.libretv.tv.data.LiveExtras
import com.libretv.tv.data.ParentalConfig
import com.libretv.tv.data.SourceManager
import com.libretv.tv.data.TextCodec
import com.libretv.tv.data.VodApi
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 局域网推送服务：电视上跑一个 HTTP 服务，手机扫码打开网页，
 * 在网页里管理播放源、搜索影片、把内容推到电视上播放。
 *
 * 安全：所有接口都要求一个随机令牌(藏在二维码 URL 里)，
 * 同局域网的其他设备没有令牌就动不了你的配置。
 */
class PushServer(
    private val ctx: Context,
    private val sourceManager: SourceManager,
    port: Int,
    private val token: String
) : NanoHTTPD(port) {

    companion object {
        private val PORTS = intArrayOf(8080, 8081, 18080)

        /** 常驻实例。1.3.16 起服务不再随推送页关闭而停止，二维码一直有效 */
        @Volatile
        private var shared: PushServer? = null

        /**
         * 取当前实例，没有就启动一个。
         *
         * 以前是 PushPanel 进页面启动、退出就停，导致手机上点了推送、
         * 电视跳到详情页(推送页被顶掉)之后，手机端网页立刻 404 —— 想连续推第二部就得回电视重开。
         * 现在改成 App 级常驻：端口和令牌都不变，二维码一直能扫。
         */
        fun obtain(ctx: Context, sourceManager: SourceManager): PushServer? {
            shared?.let { if (it.isAlive) return it }
            val s = startOnFreePort(ctx, sourceManager) ?: return null
            shared = s
            return s
        }

        /** App 退出时释放 */
        fun stopShared() {
            shared?.let { runCatching { it.stop() } }
            shared = null
        }

        /** 依次尝试常用端口，全部被占用则返回 null */
        fun startOnFreePort(ctx: Context, sourceManager: SourceManager): PushServer? {
            val tk = randomToken()
            for (p in PORTS) {
                val s = PushServer(ctx, sourceManager, p, tk)
                try {
                    s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                    return s
                } catch (e: Exception) {
                    runCatching { s.stop() }
                }
            }
            return null
        }

        private fun randomToken(): String {
            val chars = "abcdefghijkmnpqrstuvwxyz23456789"
            return (1..10).map { chars.random() }.joinToString("")
        }

        /** 取本机局域网 IPv4，优先 wlan / eth 网卡 */
        fun localIp(): String {
            val found = mutableListOf<Pair<String, String>>()
            try {
                for (nif in NetworkInterface.getNetworkInterfaces()) {
                    if (!nif.isUp || nif.isLoopback) continue
                    val name = nif.name.orEmpty().lowercase()
                    for (addr in nif.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            found.add(name to (addr.hostAddress ?: continue))
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return found.firstOrNull { it.first.startsWith("wlan") }?.second
                ?: found.firstOrNull { it.first.startsWith("eth") }?.second
                ?: found.firstOrNull()?.second
                ?: "127.0.0.1"
        }
    }

    /**
     * 搜索用线程池。
     *
     * 以前是 6 个线程，而默认有 20 多个点播源 —— 得排 4 轮。慢源一占住线程，
     * 排在后面的源还没发出请求就撞上整体超时，所以手机上搜索总要等好几秒。
     * 调到 16 之后基本一轮并发跑完，首屏快很多。
     */
    private val searchPool = Executors.newFixedThreadPool(16)

    /** 搜索会话：先返回已经回来的结果，前端再轮询补全 */
    private val sessions = java.util.concurrent.ConcurrentHashMap<String, SearchSession>()

    /** 最后一次收到手机请求的时间，用来做空闲自动关闭 */
    @Volatile
    private var lastActive = System.currentTimeMillis()

    /** 真正的空闲时间从「最后一次请求」算起，超过 30 分钟没人用就自己关 */
    private val idleTimeoutMs = 30 * 60 * 1000L

    private val idleChecker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "push-idle").apply { isDaemon = true }
    }

    init {
        idleChecker.scheduleWithFixedDelay({
            if (System.currentTimeMillis() - lastActive > idleTimeoutMs) {
                runCatching { stop() }
            }
        }, 60, 60, TimeUnit.SECONDS)
    }

    val accessUrl: String get() = "http://${localIp()}:$listeningPort/?t=$token"

    /** 家长控制的手机设置页：同一个服务、同一个令牌，只是换个路径 */
    val parentalUrl: String get() = "http://${localIp()}:$listeningPort/pc?t=$token"

    /** 直接打开「源管理」那一页：直播源 / 点播源 / 台标 / 节目单都在里面 */
    val sourceUrl: String get() = "http://${localIp()}:$listeningPort/?t=$token&p=source"

    /**
     * 崩溃报告纯文本。
     *
     * 很多电视盒子没有 DocumentsUI（系统文件选择器），「导出文件」点了没反应甚至直接抛
     * ActivityNotFoundException。走这个地址，手机浏览器连同一个 WiFi 就能看到完整堆栈，
     * 长按全选复制发给开发者，盒子端什么都不用装。
     */
    val crashUrl: String get() = "http://${localIp()}:$listeningPort/crash?t=$token"

    override fun stop() {
        runCatching { idleChecker.shutdownNow() }
        runCatching { searchPool.shutdownNow() }
        if (shared === this) shared = null
        super.stop()
    }

    /** 一批搜索结果：按片名去重，完全匹配的排前面 */
    private class SearchSession(val keyword: String) {
        val createdAt = System.currentTimeMillis()
        private val order = ConcurrentLinkedQueue<String>()
        private val byName = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
        private val finished = java.util.concurrent.atomic.AtomicInteger(0)

        @Volatile
        var expected = 0

        @Volatile
        var done = false

        fun add(o: JSONObject) {
            val n = o.optString("name")
            if (n.isBlank()) return
            if (byName.putIfAbsent(n, o) == null) order.add(n)
        }

        fun finishOne() {
            if (finished.incrementAndGet() >= expected) done = true
        }

        fun snapshot(limit: Int): JSONArray {
            val arr = JSONArray()
            val names = order.toList().sortedWith(
                compareByDescending<String> { it == keyword }.thenBy { it.length }
            )
            for (n in names) {
                byName[n]?.let { arr.put(it) }
                if (arr.length() >= limit) break
            }
            return arr
        }
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val q = session.parameters

        // 令牌校验：网页本身也要带，免得别人直接扫端口
        val provided = q["t"]?.firstOrNull() ?: session.headers["x-token"]
        if (provided != token) {
            return newFixedLengthResponse(
                Response.Status.UNAUTHORIZED,
                "text/plain; charset=utf-8",
                "令牌无效，请重新扫描电视上的二维码"
            )
        }

        return try {
            // 有人还在用，重置空闲计时
            lastActive = System.currentTimeMillis()
            when (uri) {
                "/", "/index.html" -> {
                    // 必须把页面里的 __TOKEN__ 换成真令牌，否则网页发的所有接口请求都会 401。
                    // 之前漏了这一步：页面能打开(浏览器地址栏带着二维码里的令牌)，
                    // 但页面内 JS 里的 TK 还是占位符，搜索/加源全部失败而且没有任何提示。
                    newFixedLengthResponse(
                        Response.Status.OK, "text/html; charset=utf-8",
                        PAGE.replace("__TOKEN__", token)
                    ).also {
                        // 微信/X5 会把页面缓存住，前端 JS 改了用户还在跑旧代码（导入 txt 乱码就栽在这）
                        it.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
                        it.addHeader("Pragma", "no-cache")
                    }
                }
                "/api/ping" -> json(ok("pong"))
                // 崩溃报告：给「不支持导出文件」的盒子用，手机扫码直接读纯文本
                "/crash" -> newFixedLengthResponse(
                    Response.Status.OK, "text/plain; charset=utf-8",
                    CrashLog.latest() ?: "没有记录到崩溃日志。"
                ).also {
                    it.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
                }
                "/api/state" -> json(stateJson())
                // 搜索分两步：先立刻返回已经回来的结果，前端再轮询 /api/search/more 补全
                "/api/search" -> json(startSearchJson(q["kw"]?.firstOrNull().orEmpty()))
                "/api/search/more" -> json(moreSearchJson(q["id"]?.firstOrNull().orEmpty()))
                "/api/stop" -> json(stopJson())
                "/api/live/add" -> addLive(body(session))
                "/api/live/del" -> delLive(body(session))
                "/api/vod/add" -> addVod(body(session))
                "/api/vod/import" -> importVod(body(session))
                "/api/vod/del" -> delVod(body(session))
                "/api/push" -> handlePush(body(session))
                // ===== TVBox 订阅（手机推送）=====
                // 电视上「添加订阅」改成扫码：手机打开推送页在「订阅」页签里填地址，
                // 电视这边不用再忍受遥控器敲长地址。
                "/api/subs" -> json(subsStateJson())
                "/api/subs/add" -> addSub(body(session))
                "/api/subs/del" -> delSub(body(session))
                "/api/subs/toggle" -> toggleSub(body(session))
                "/api/subs/refresh" -> refreshSubs()
                // 家长控制：手机网页设置 PIN / 时长，免得在电视上按数字被旁边人看见
                "/pc" -> newFixedLengthResponse(
                    Response.Status.OK, "text/html; charset=utf-8",
                    PC_PAGE.replace("__TOKEN__", token)
                ).also {
                    it.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
                }
                "/api/pc/state" -> json(parentalStateJson())
                "/api/pc/save" -> saveParental(body(session))
                // 台标模板 / EPG 地址：直接并进「源管理」那一页，不再单独开页面
                "/api/extras/get" -> json(extrasStateJson())
                "/api/extras/save" -> saveExtras(body(session))
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found")
            }
        } catch (e: Exception) {
            json(JSONObject().put("ok", false).put("msg", e.message ?: "服务异常").toString())
        }
    }

    // ==================== 接口实现 ====================

    private fun stateJson(): String {
        val live = JSONArray()
        sourceManager.getLiveSources().forEach { live.put(it) }
        val vod = JSONArray()
        sourceManager.getVodSources().forEach {
            vod.put(JSONObject().put("name", it.name).put("api", it.apiUrl))
        }
        return JSONObject()
            .put("ok", true)
            .put("live", live)
            .put("vod", vod)
            .toString()
    }

    private fun addLive(req: JSONObject): Response {
        val url = req.optString("url").trim()
        /*
         * 推送页也接受单路流地址（rtsp / rtp / udp / rtmp）。
         * 这类地址不是订阅清单，由 LiveSourceLoader 合成一行 m3u 后直接播。
         */
        val direct = com.libretv.tv.data.LiveSourceLoader.isDirectChannel(url)
        if (!direct && !url.startsWith("http", ignoreCase = true)) {
            return json(err("直播源地址要以 http / rtsp / rtp / udp 开头"))
        }
        val list = sourceManager.getLiveSources().toMutableList()
        if (list.any { it == url }) return json(err("这个直播源已经存在"))
        list.add(url)
        sourceManager.saveLiveSources(list)
        // 手机推过来的源就是要用来看的：立刻设成当前源。
        // 以前只存进列表，电视上如果原来没选过源（或者选的那条被删了），
        // 进直播会一直在空转「加载中」，得去设置点一次「更新」才恢复。
        val active = sourceManager.getActiveLiveUrl()
        if (active.isBlank() || active !in list) {
            sourceManager.saveActiveLiveUrl(url)
        }
        // 新加的源一定没有缓存，清一下同名地址的旧缓存，免得拿到一份过期列表
        com.libretv.tv.data.LiveSourceLoader.invalidate(url)
        // addedLive 带上地址：设置页只需要数这一条的频道数，不用碰列表里别的源
        PushBridge.send(
            PushCommand.ReloadSources(liveChanged = true, vodChanged = false, addedLive = url)
        )
        return json(ok("直播源已添加"))
    }

    private fun delLive(req: JSONObject): Response {
        val url = req.optString("url").trim()
        val list = sourceManager.getLiveSources().toMutableList()
        if (!list.remove(url)) return json(err("找不到这个直播源"))
        sourceManager.saveLiveSources(list)
        PushBridge.send(PushCommand.ReloadSources(liveChanged = true, vodChanged = false))
        return json(ok("已删除"))
    }

    private fun addVod(req: JSONObject): Response {
        val name = req.optString("name").trim()
        val api = req.optString("api").trim()
        if (name.isEmpty()) return json(err("请填写源名称"))
        if (!api.startsWith("http")) return json(err("接口地址要以 http 开头"))
        val list = sourceManager.getVodSources().toMutableList()
        if (list.any { it.apiUrl == api }) return json(err("这个接口已经存在"))
        list.add(com.libretv.tv.data.VodSource(name, api))
        sourceManager.saveVodSources(list)
        PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        return json(ok("点播源已添加"))
    }

    /**
     * 批量导入点播源：手机端选一份 txt，把文本原样发过来，电视端按同一套规则解析。
     * 规则见 [SourceManager.parseVodText]：每行 `名称,地址`，井号注释行跳过，重复的自动忽略。
     */
    private fun importVod(req: JSONObject): Response {
        // 优先收 base64 原始字节：浏览器的 TextDecoder 在微信/X5 内核里解 GBK 会静默失败
        //（不抛异常、直接塞 U+FFFD），前端判断不出来的。电视端有 TextCodec，交给它判最稳。
        // text 字段保留，兼容缓存了旧页面的浏览器。
        val b64 = req.optString("b64")
        val text = if (b64.isNotEmpty()) {
            runCatching { TextCodec.decode(Base64.decode(b64, Base64.NO_WRAP)) }
                .getOrNull().orEmpty()
        } else {
            req.optString("text")
        }
        if (text.isBlank()) return json(err("没有收到文件内容"))
        val result = sourceManager.importVodSourcesText(text)
        val added = result.first
        val dup = result.second
        if (added > 0) {
            PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        }
        val msg = when {
            added > 0 && dup > 0 -> "已导入 $added 个，跳过 $dup 个重复的"
            added > 0 -> "已导入 $added 个点播源"
            dup > 0 -> "没有新源，这 $dup 个都已在列表里"
            else -> "文件里没找到可用的点播源"
        }
        return json(ok(msg))
    }

    private fun delVod(req: JSONObject): Response {
        val api = req.optString("api").trim()
        val list = sourceManager.getVodSources().toMutableList()
        val removed = list.removeAll { it.apiUrl == api }
        if (!removed) return json(err("找不到这个点播源"))
        sourceManager.saveVodSources(list)
        PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        return json(ok("已删除"))
    }

    // ==================== TVBox 订阅（手机推送） ====================

    /**
     * 当前订阅列表。
     *
     * VIP 订阅**不返回真实地址**：和 TV 端/手机端同一规则，只给
     * [VipSub.DISPLAY_NAME] 和一个「已隐藏」标记，地址永远不出电视。
     */
    private fun subsStateJson(): String {
        return try {
            val vipArr = JSONArray()
            val vipPermanent = com.libretv.tv.data.spider.VipSub.isPermanent(ctx)
            val vipDays = com.libretv.tv.data.spider.VipSub.remainingDays(ctx)

            com.libretv.tv.data.spider.SpiderSubs.list(ctx).forEach { s ->
                // 体育订阅是内置的，不在手机上给管理入口（和 TV 端一致）
                if (s.isSports) return@forEach
                val isVip = com.libretv.tv.data.spider.VipSub.isVipUrl(s.url)
                vipArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put(
                            "title",
                            if (isVip) com.libretv.tv.data.spider.VipSub.DISPLAY_NAME else s.title
                        )
                        // VIP 的地址根本不放进 JSON，前端拿不到就没法泄露
                        .put("url", if (isVip) "" else s.url)
                        .put("vip", isVip)
                        .put("enabled", s.enabled)
                        .put(
                            "sites",
                            runCatching {
                                com.libretv.tv.data.spider.SpiderSubs.siteCountIn(ctx, s.id)
                            }.getOrDefault(0)
                        )
                )
            }

            JSONObject()
                .put("ok", true)
                .put("vipActive", vipPermanent || vipDays > 0)
                // -1 = 长期有效，>0 = 剩余天数，0 = 未启用/已到期
                .put("vipDays", if (vipPermanent) -1 else vipDays)
                .put("subs", vipArr)
                .toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("msg", e.message ?: "读取订阅失败").toString()
        }
    }

    /**
     * 手机添加一条订阅：只存地址，立刻拉一次站点，拉完回站点数。
     *
     * 会阻塞几秒（要联网取配置），前端那边按钮已经显示「处理中…」。
     */
    private fun addSub(req: JSONObject): Response {
        val raw = req.optString("url").trim()
        if (raw.isEmpty()) return json(err("请填写订阅地址"))
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) {
            return json(err("地址要以 http:// 或 https:// 开头"))
        }
        val added = runCatching {
            com.libretv.tv.data.spider.SpiderSubs.add(ctx, raw)
        }.getOrElse { return json(err(it.message ?: "添加失败")) }
        if (!added) return json(err("这条地址已经在列表里了"))

        /*
         * 加完立刻拉一次：手机上不用再点「刷新」才知道这条对不对。
         *
         * 用 refreshAll(includeVip = false) 而不是单条刷新 —— SpiderSubs 没有暴露
         * 单条接口，而 refreshAll 本来就会跳过 VIP、把停用的订阅原样保留，
         * 复用它是安全的，也避免多写一份容易和主流程走偏的逻辑。
         */
        val n = runCatching {
            com.libretv.tv.data.spider.SpiderSubs.refreshAll(ctx, includeVip = false)
            val sub = com.libretv.tv.data.spider.SpiderSubs.list(ctx).firstOrNull { it.url == raw }
            if (sub == null) 0 else com.libretv.tv.data.spider.SpiderSubs.siteCountIn(ctx, sub.id)
        }.getOrDefault(0)

        PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        return json(ok(if (n > 0) "已添加，取到 $n 个站" else "已添加，但没取到站（检查网络后点刷新）"))
    }

    private fun delSub(req: JSONObject): Response {
        val id = req.optString("id").trim()
        if (id.isEmpty()) return json(err("缺少订阅 id"))
        val sub = com.libretv.tv.data.spider.SpiderSubs.list(ctx).firstOrNull { it.id == id }
            ?: return json(err("找不到这条订阅"))
        if (com.libretv.tv.data.spider.VipSub.matchesVip(sub.url, sub.name)) {
            // VIP 走密码启用/停止，不走这里
            return json(err("VIP 订阅请在电视上启用或停止"))
        }
        com.libretv.tv.data.spider.SpiderSubs.remove(ctx, id)
        PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        return json(ok("已删除，刷新后它的站会消失"))
    }

    private fun toggleSub(req: JSONObject): Response {
        val id = req.optString("id").trim()
        val on = req.optBoolean("enabled", true)
        if (id.isEmpty()) return json(err("缺少订阅 id"))
        runCatching { com.libretv.tv.data.spider.SpiderSubs.setEnabled(ctx, id, on) }
            .getOrElse { return json(err(it.message ?: "操作失败")) }
        PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        return json(ok(if (on) "已启用" else "已停用"))
    }

    /** 手机点「刷新全部」：把所有订阅重拉一遍 */
    private fun refreshSubs(): Response {
        val r = runCatching {
            com.libretv.tv.data.spider.SpiderSubs.refreshAll(ctx, includeVip = false)
        }.getOrElse { return json(err(it.message ?: "刷新失败")) }
        PushBridge.send(PushCommand.ReloadSources(liveChanged = false, vodChanged = true))
        return json(ok(r.message.ifBlank { "刷新完成" }))
    }

    private fun handlePush(req: JSONObject): Response {
        return when (req.optString("type")) {
            "detail" -> {
                val api = req.optString("api")
                val vodId = req.optString("vodId")
                if (api.isEmpty() || vodId.isEmpty()) return json(err("缺少影片信息"))
                PushBridge.send(
                    PushCommand.OpenDetail(api, vodId, req.optString("name"))
                )
                json(ok("已推送到电视"))
            }
            "search" -> {
                val kw = req.optString("keyword").trim()
                if (kw.isEmpty()) return json(err("搜索词为空"))
                PushBridge.send(PushCommand.OpenSearch(kw))
                json(ok("电视已开始搜索：" + kw))
            }
            else -> json(err("未知的推送类型"))
        }
    }

    /** 并发搜索所有点播源，按片名去重，完全匹配的排前面 */
    /**
     * 发起搜索，只等一小会儿就把已经回来的结果先返回。
     *
     * 完整搜索还在后台继续跑，前端拿到 id 后轮询 [moreSearchJson] 增量补全。
     * 这样首屏不到 1 秒就有东西可点，不用等最慢的那个源（以前要等满 9 秒）。
     */
    private fun startSearchJson(keyword: String): String {
        if (keyword.isBlank()) {
            return JSONObject().put("ok", true).put("id", "").put("done", true)
                .put("results", JSONArray()).toString()
        }
        cleanupSessions()
        val session = SearchSession(keyword)
        val sources = sourceManager.getVodSources()
        session.expected = sources.size
        if (sources.isEmpty()) {
            session.done = true
        } else {
            sources.forEach { src ->
                searchPool.execute {
                    try {
                        VodApi.search(src.apiUrl, keyword).take(15).forEach { item ->
                            if (item.name.isBlank() || item.vodId.isBlank()) return@forEach
                            session.add(
                                JSONObject()
                                    .put("name", item.name)
                                    .put("pic", item.pic)
                                    .put("remark", item.remark)
                                    .put("vodId", item.vodId)
                                    .put("api", src.apiUrl)
                                    .put("source", src.name)
                            )
                        }
                    } catch (_: Throwable) {
                        // 单个源失败不影响整体
                    } finally {
                        session.finishOne()
                    }
                }
            }
        }

        // 给快的源 700ms 时间，通常这一批就够点了；剩下的让前端轮询补
        val deadline = System.currentTimeMillis() + 700
        while (!session.done && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }

        val id = java.util.UUID.randomUUID().toString().take(8)
        sessions[id] = session
        return JSONObject()
            .put("ok", true)
            .put("id", id)
            .put("done", session.done)
            .put("results", session.snapshot(40))
            .toString()
    }

    /** 轮询后续结果 */
    private fun moreSearchJson(id: String): String {
        val s = sessions[id]
            ?: return JSONObject().put("ok", false).put("msg", "搜索会话已过期").toString()
        return JSONObject()
            .put("ok", true)
            .put("id", id)
            .put("done", s.done)
            .put("results", s.snapshot(40))
            .toString()
    }

    /** 清理 3 分钟前的搜索会话 */
    private fun cleanupSessions() {
        val now = System.currentTimeMillis()
        sessions.entries.removeAll { now - it.value.createdAt > 3 * 60 * 1000L }
    }

    /**
     * 手机端主动结束推送。
     * 先把自己的响应写完再关，否则手机会看到连接被重置。
     */
    private fun stopJson(): String {
        Thread {
            runCatching {
                Thread.sleep(400)
                stop()
            }
        }.apply { isDaemon = true }.start()
        return ok("推送已结束，电视上的二维码已失效")
    }

    // ==================== 工具 ====================

    private fun body(session: IHTTPSession): JSONObject {
        return try {
            /*
             * 中文乱码的根因就在这里。
             *
             * NanoHTTPD 2.3.1 解析请求体时，字符集是从 Content-Type 里读的；
             * 网页那边 fetch 写的是 'Content-Type: application/json'，没带 charset，
             * NanoHTTPD 就退回默认的 US-ASCII —— 每个汉字字节都被换成 U+FFFD，
             * 收到手上已经是「????」，再想转回 UTF-8 也救不回来。
             * （导入 txt 走的是 base64，不受影响，所以之前只修好了导入那一条路。）
             *
             * parseBody 还没被调用，headers 就是普通的 HashMap，在这里把 charset 补上，
             * 后面它就按 UTF-8 解码了。服务端兜住这一层，以后前端漏写 charset 也不会再乱。
             */
            @Suppress("UNCHECKED_CAST")
            (session.headers as? MutableMap<String, String>)?.let { h ->
                val ct = h["content-type"]
                if (ct != null && !ct.contains("charset", true)) {
                    h["content-type"] = "$ct; charset=utf-8"
                }
            }
            val map = HashMap<String, String>()
            session.parseBody(map)
            val raw = map["postData"].orEmpty()
            if (raw.isBlank()) JSONObject() else JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun json(text: String): Response =
        newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", text)

    private fun ok(msg: String): String =
        JSONObject().put("ok", true).put("msg", msg).toString()

    private fun err(msg: String): String =
        JSONObject().put("ok", false).put("msg", msg).toString()

    // ==================== 家长控制 ====================

    private fun parentalStateJson(): String {
        val cfg = ParentalConfig(ctx)
        return JSONObject()
            .put("ok", true)
            .put("enabled", cfg.enabled)
            .put("hasPin", cfg.hasPin())
            .put("limitMin", cfg.limitMinutes)
            .toString()
    }

    /**
     * 手机端保存家长控制。
     * pin 留空表示不改（第一次设置时才必填）；limitMin=0 表示不限时长。
     */
    private fun saveParental(req: JSONObject): Response {
        val cfg = ParentalConfig(ctx)
        val pin = req.optString("pin").trim()
        if (pin.isNotEmpty()) {
            if (pin.length != ParentalConfig.PIN_LENGTH || pin.any { !it.isDigit() }) {
                return json(err("PIN 必须是 4 位数字"))
            }
            cfg.setPin(pin)
        }
        if (req.has("limitMin")) {
            val m = req.optInt("limitMin", 0)
            if (m < 0 || m > ParentalConfig.MAX_LIMIT_MIN) {
                return json(err("时长请填 0 - " + ParentalConfig.MAX_LIMIT_MIN + " 分钟"))
            }
            cfg.limitMinutes = m
        }
        if (req.has("enabled")) {
            val on = req.optBoolean("enabled", false)
            if (on && !cfg.hasPin()) return json(err("请先设置 PIN 再开启"))
            cfg.enabled = on
        }
        return json(ok("已保存"))
    }

    // ==================== 台标 / EPG ====================

    private fun extrasStateJson(): String {
        val ex = LiveExtras(ctx)
        return JSONObject()
            .put("ok", true)
            .put("logoTpl", ex.logoTemplate)
            .put("logoEnabled", ex.logoEnabled)
            .put("epgUrl", ex.epgUrl)
            .put("epgEnabled", ex.epgEnabled)
            .put("defaultLogo", LiveExtras.DEFAULT_LOGO_TEMPLATE.trim())
            .put("selfLogo", LiveExtras.SELF_LOGO_TEMPLATE)
            .put("defaultEpg", LiveExtras.DEFAULT_EPG_URL)
            .toString()
    }

    /**
     * 手机端保存台标模板 / EPG 地址。
     *
     * 只做「格式上说得通」的校验：台标行必须带 {name}，EPG 行必须以 http 开头。
     * 地址通不通不在这里拦——镜像经常时好时坏，拦下来反而拦掉能用的，
     * 让 2.2.x 的多源轮询在播放时自己换下一个。
     */
    private fun saveExtras(req: JSONObject): Response {
        val ex = LiveExtras(ctx)
        var epgChanged = false

        if (req.has("logoTpl")) {
            val lines = req.optString("logoTpl").lines().map { it.trim() }.filter { it.isNotEmpty() }
            val valid = lines.filter { it.contains("{name}") }
            if (lines.isNotEmpty() && valid.isEmpty()) {
                return json(err("台标地址里必须含 {name} 占位符，它会被换成频道名"))
            }
            ex.logoTemplate = valid.joinToString("\n")
        }
        if (req.has("logoEnabled")) ex.logoEnabled = req.optBoolean("logoEnabled", true)

        if (req.has("epgUrl")) {
            val lines = req.optString("epgUrl").lines().map { it.trim() }.filter { it.isNotEmpty() }
            val bad = lines.firstOrNull { !it.startsWith("http") }
            if (bad != null) return json(err("EPG 地址要以 http 开头：" + bad))
            val merged = lines.joinToString("\n")
            epgChanged = merged != ex.epgUrl
            ex.epgUrl = merged
        }
        if (req.has("epgEnabled")) ex.epgEnabled = req.optBoolean("epgEnabled", true)

        PushBridge.send(PushCommand.ExtrasChanged(epgChanged))
        return json(ok("已保存，电视端已生效"))
    }

    // ==================== 网页 ====================
    // 注意：整段是 Kotlin 原始字符串，里面不能出现美元符号，JS 一律用字符串拼接。

    private val PAGE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0b1220">
<title>WBOX 推送</title>
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#0b1220;color:#e5e7eb;font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;padding-bottom:40px}
.wrap{max-width:720px;margin:0 auto;padding:0 14px}
header{padding:18px 0 12px;display:flex;align-items:center;justify-content:space-between}
.brand{font-size:20px;font-weight:600;letter-spacing:.5px}
.brand span{color:#3b82f6}
.dot{display:inline-block;width:7px;height:7px;border-radius:50%;background:#22c55e;margin-right:6px;vertical-align:1px}
.dot.off{background:#ef4444}
.tip{font-size:12px;color:#8b98ab}
.end{border:1px solid #2b394f;background:transparent;color:#8b98ab;border-radius:8px;padding:8px 12px;font-size:12px}
.tabs{display:flex;gap:8px;margin:6px 0 14px}
.tab{flex:1;padding:10px 0;border:0;border-radius:10px;background:#152033;color:#9aa8bd;font-size:15px;font-weight:500}
.tab.on{background:#1d4ed8;color:#fff}
.bar{display:flex;gap:8px}
input{flex:1;width:100%;padding:12px 14px;border:1px solid #253145;border-radius:10px;background:#111a2b;color:#fff;font-size:16px;outline:none}
input:focus{border-color:#3b82f6}
button.act{padding:12px 18px;border:0;border-radius:10px;background:#2563eb;color:#fff;font-size:15px;font-weight:500;white-space:nowrap}
button.act:active{background:#1d4ed8}
button.ghost{background:#1f2a3c;color:#c7d2e2}
.hint{font-size:13px;color:#8b98ab;margin:12px 2px}
.grid{display:grid;grid-template-columns:repeat(2,1fr);gap:10px}
.card{display:flex;gap:10px;background:#111a2b;border:1px solid #1e293b;border-radius:12px;padding:8px;align-items:center}
.card:active{border-color:#3b82f6;background:#152033}
.card img{width:52px;height:74px;object-fit:cover;border-radius:8px;background:#1e293b;flex:0 0 auto}
.card .m{min-width:0;flex:1}
.card .n{font-size:14px;font-weight:500;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.card .r{font-size:12px;color:#8b98ab;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin-top:2px}
.card .s{font-size:11px;color:#5b6b82;margin-top:3px}
.row{display:flex;gap:8px;align-items:center;background:#111a2b;border:1px solid #1e293b;border-radius:10px;padding:10px 12px;margin-bottom:8px}
.row .t{flex:1;min-width:0;font-size:13px;color:#c7d2e2;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.row .t b{display:block;font-size:14px;color:#e5e7eb;margin-bottom:2px}
.del{border:0;background:#3b1d24;color:#f87171;border-radius:8px;padding:7px 12px;font-size:13px}
.sec{font-size:13px;color:#8b98ab;margin:20px 2px 8px;font-weight:500}
.form{margin-top:10px;display:flex;flex-direction:column;gap:8px}
/* 台标 / 节目单：长地址只能用键盘粘，所以给多行输入框 */
textarea{width:100%;padding:12px;border:1px solid #253145;border-radius:10px;background:#111a2b;color:#c7d2e2;font:13px/1.5 ui-monospace,Menlo,Consolas,monospace;outline:none;resize:vertical;word-break:break-all}
textarea:focus{border-color:#3b82f6}
.swrow{display:flex;align-items:center;justify-content:space-between;gap:10px;font-size:14px;color:#c7d2e2}
.sw{position:relative;flex:0 0 auto;width:50px;height:29px}
.sw input{opacity:0;width:0;height:0;position:absolute;flex:none}
.sw span{position:absolute;inset:0;background:#253145;border-radius:29px;transition:.2s}
.sw span:before{content:"";position:absolute;width:23px;height:23px;left:3px;top:3px;background:#8b98ab;border-radius:50%;transition:.2s}
.sw input:checked+span{background:#2563eb}
.sw input:checked+span:before{left:24px;background:#fff}
.acts{display:flex;gap:8px;flex-wrap:wrap}
.acts button.act{flex:1;min-width:46%;padding:11px 10px;font-size:14px}
#toast{position:fixed;left:50%;bottom:28px;transform:translateX(-50%);background:#1d4ed8;color:#fff;padding:10px 18px;border-radius:20px;font-size:14px;opacity:0;transition:opacity .2s;pointer-events:none;z-index:9}
#toast.on{opacity:1}
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div>
      <div class="brand">Libre<span>TV</span></div>
      <div class="tip"><span class="dot" id="dot"></span><span id="conn">正在连接电视…</span></div>
    </div>
    <button class="end" id="btnEnd">结束推送</button>
  </header>

  <div class="tabs">
    <button class="tab on" data-p="search">搜索</button>
    <button class="tab" data-p="source">源管理</button>
    <button class="tab" data-p="subs">订阅</button>
  </div>

  <section id="p-search">
    <div class="bar">
      <input id="kw" placeholder="输入片名搜索" autocomplete="off" autocorrect="off">
      <button class="act" id="btnSearch">搜索</button>
    </div>
    <div class="hint" id="hint">搜索会同时在电视的多个点播源里查找，点结果即可在电视上打开</div>
    <div class="grid" id="results"></div>
  </section>

  <section id="p-source" hidden>
    <div class="sec">直播源（m3u / txt 订阅地址，也可填 rtsp 单路地址）</div>
    <div id="liveList"></div>
    <div class="form">
      <input id="liveUrl" placeholder="http://example.com/playlist.m3u 或 rtsp://...">
      <button class="act" id="btnAddLive">添加直播源</button>
    </div>
    <div class="sec">点播源（苹果 CMS 接口）</div>
    <div id="vodList"></div>
    <div class="form">
      <input id="vodName" placeholder="源名称，如 暴风资源">
      <input id="vodApi" placeholder="http://xxx.com/api.php/provide/vod">
      <button class="act" id="btnAddVod">添加点播源</button>
      <button class="act ghost" id="btnImportVod">导入 txt 清单（可批量）</button>
      <input type="file" id="vodFile" accept=".txt,text/plain" style="display:none">
    </div>

    <div class="sec">直播台标</div>
    <div class="form">
      <div class="swrow">
        <span>显示台标</span>
        <div class="sw"><input type="checkbox" id="logoOn"><span></span></div>
      </div>
      <textarea id="logoTpl" rows="4" spellcheck="false" autocapitalize="off" placeholder="https://example.com/logo/{name}.png（每行一个，前一条取不到自动换下一条）"></textarea>
      <div class="acts">
        <button class="act ghost" id="btnMineLogo">用自建台标库</button>
        <button class="act ghost" id="btnDefaultLogo">恢复默认镜像</button>
      </div>
    </div>

    <div class="sec">节目单 EPG</div>
    <div class="form">
      <div class="swrow">
        <span>显示节目单</span>
        <div class="sw"><input type="checkbox" id="epgOn"><span></span></div>
      </div>
      <textarea id="epgUrl" rows="3" spellcheck="false" autocapitalize="off" placeholder="http://example.com/e.xml（每行一个，先填的优先）"></textarea>
      <div class="acts">
        <button class="act ghost" id="btnDefaultEpg">填入默认源</button>
      </div>
      <button class="act" id="btnSaveExtras">保存台标与节目单</button>
    </div>
    <div class="hint">保存后台标缓存会作废重拉，节目单会立即重新下载</div>
  </section>

  <!-- ===== TVBox 订阅：电视上「添加订阅」的扫码落点 ===== -->
  <section id="p-subs" hidden>
    <div class="sec">TVBox 订阅</div>
    <div class="hint" style="margin-top:0">
      粘一份 TVBox 配置地址（返回 sites 数组的那种 JSON），电视上几十个站会一起加进来。
      可以直接粘多行，一行一条，一次全加。
    </div>
    <div class="form">
      <textarea id="subUrls" rows="3" spellcheck="false" autocapitalize="off"
        placeholder="https://example.com/tvbox.json&#10;（可粘多行，一行一条）"></textarea>
      <button class="act" id="btnAddSub">添加订阅</button>
    </div>

    <div class="sec">已有订阅</div>
    <div id="subList"></div>
    <div class="acts">
      <button class="act ghost" id="btnRefreshSubs">刷新全部</button>
    </div>
    <div class="hint">停用只是这次不加载它的站，记录还在；删除会连它的站一起移除。</div>
  </section>
</div>
<div id="toast"></div>
<script>
var TK = '__TOKEN__';
function api(path, body){
  var sep = path.indexOf('?') >= 0 ? '&' : '?';
  var opt = {};
  // charset 不能省：不带的话 NanoHTTPD 按 US-ASCII 解包，中文名字会变成 ????
  if(body){ opt.method='POST'; opt.headers={'Content-Type':'application/json; charset=UTF-8'}; opt.body=JSON.stringify(body); }
  // 25 秒超时：电视端搜索最多等 9 秒，留足余量；卡住时给出明确提示而不是一直转
  var ctl = (typeof AbortController!=='undefined') ? new AbortController() : null;
  if(ctl) opt.signal = ctl.signal;
  var timer = setTimeout(function(){ if(ctl) ctl.abort(); }, 25000);
  return fetch(path + sep + 't=' + encodeURIComponent(TK), opt).then(function(r){
    clearTimeout(timer);
    if(!r.ok){
      if(r.status === 401) throw new Error('令牌失效，请重新扫电视上的二维码');
      throw new Error('电视返回 HTTP ' + r.status);
    }
    return r.text();
  }).then(function(t){
    try { return JSON.parse(t); }
    catch(e){ throw new Error('电视返回的内容不是 JSON'); }
  });
}

// 连接状态：每 5 秒探一次，断了立刻变红，不用靠猜
function setConn(ok){
  var d = document.getElementById('dot'), t = document.getElementById('conn');
  if(ok){
    if(d.className !== 'dot') d.className = 'dot';
    t.textContent = '已连接电视 · 同一局域网';
  } else {
    d.className = 'dot off';
    t.textContent = '连接已断开，请确认电视还停在推送页';
  }
}
function ping(){
  api('/api/ping').then(function(){ setConn(true); }).catch(function(){ setConn(false); });
}
setTimeout(ping, 300);
setInterval(ping, 6000);
// 兜底：任何没被 catch 的请求失败也要吐个提示，不再"点了没反应"
window.addEventListener('unhandledrejection', function(ev){
  var m = (ev && ev.reason && ev.reason.message) ? ev.reason.message : '网络错误';
  toast('请求失败：'+m);
});
function toast(msg){
  var el=document.getElementById('toast');
  el.textContent=msg; el.className='on';
  clearTimeout(window._tt);
  window._tt=setTimeout(function(){ el.className=''; },1800);
}
function esc(s){
  return String(s==null?'':s).replace(/[&<>"']/g,function(c){
    return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];
  });
}
function showPage(p){
  document.querySelectorAll('.tab').forEach(function(x){
    x.className = (x.getAttribute('data-p') === p) ? 'tab on' : 'tab';
  });
  document.getElementById('p-search').hidden = (p !== 'search');
  document.getElementById('p-source').hidden = (p !== 'source');
  var sp = document.getElementById('p-subs');
  if(sp) sp.hidden = (p !== 'subs');
  if(p === 'source'){ loadSources(); loadExtras(); }
  if(p === 'subs'){ loadSubs(); }
}
document.querySelectorAll('.tab').forEach(function(b){
  b.onclick=function(){ showPage(b.getAttribute('data-p')); };
});

var lastResults=[], searchSeq=0, searchTimer=null, renderedCount=-1, renderedDone=false;

function renderResults(list, kw, done){
  lastResults = list || [];
  // 条数没变就不重绘，免得轮询把用户正在点的卡片刷走
  if(lastResults.length === renderedCount && done === renderedDone) return;
  renderedCount = lastResults.length;
  renderedDone = done;
  var box=document.getElementById('results');
  if(!lastResults.length){
    box.innerHTML='';
    document.getElementById('hint').textContent = done ? ('没有找到「'+kw+'」') : ('正在搜索「'+kw+'」…');
    return;
  }
  document.getElementById('hint').textContent = '找到 '+lastResults.length+' 部'
    + (done ? '' : '（还在继续搜）') + '，点击可在电视上打开';
  var h='';
  for(var i=0;i<lastResults.length;i++){
    var r=lastResults[i];
    h+='<div class="card" data-i="'+i+'">'
      +'<img src="'+esc(r.pic)+'" onerror="this.style.visibility=\'hidden\'">'
      +'<div class="m"><div class="n">'+esc(r.name)+'</div>'
      +'<div class="r">'+esc(r.remark||'')+'</div>'
      +'<div class="s">'+esc(r.source||'')+'</div></div></div>';
  }
  box.innerHTML=h;
  box.querySelectorAll('.card').forEach(function(c){
    c.onclick=function(){
      var r=lastResults[parseInt(c.getAttribute('data-i'),10)];
      api('/api/push',{type:'detail',api:r.api,vodId:r.vodId,name:r.name}).then(function(res){
        toast(res.ok?('电视已打开：'+r.name):res.msg);
      }).catch(function(e){ toast('推送失败：'+((e&&e.message)||'网络错误')); });
    };
  });
}

// 首批结果先渲染，剩下的每 600ms 补一次，直到电视端说搜完了
function pollMore(id, kw, seq, n){
  if(seq !== searchSeq || n > 25) return;
  searchTimer=setTimeout(function(){
    api('/api/search/more?id='+id).then(function(d){
      if(seq !== searchSeq || !d.ok) return;
      renderResults(d.results, kw, d.done);
      if(!d.done) pollMore(id, kw, seq, n+1);
    }).catch(function(){});
  }, 600);
}

function doSearch(){
  var kw=document.getElementById('kw').value.trim();
  if(!kw){ toast('请输入片名'); return; }
  searchSeq++;
  var seq=searchSeq;
  if(searchTimer){ clearTimeout(searchTimer); searchTimer=null; }
  renderedCount=-1; renderedDone=false; lastResults=[];
  document.getElementById('hint').textContent='正在搜索 '+kw+' …';
  document.getElementById('results').innerHTML='';
  api('/api/search?kw='+encodeURIComponent(kw)).then(function(d){
    if(seq !== searchSeq) return;
    if(!d.ok){ document.getElementById('hint').textContent=d.msg||'搜索失败'; return; }
    renderResults(d.results, kw, d.done);
    if(!d.done) pollMore(d.id, kw, seq, 0);
  }).catch(function(e){
    document.getElementById('hint').textContent='搜索失败：'+((e&&e.message)||'网络错误');
  });
}
document.getElementById('btnSearch').onclick=doSearch;
document.getElementById('kw').addEventListener('keydown',function(e){ if(e.key==='Enter') doSearch(); });

function loadSources(){
  api('/api/state').then(function(d){
    var lh='';
    (d.live||[]).forEach(function(u){
      lh+='<div class="row"><div class="t">'+esc(u)+'</div>'
        +'<button class="del" data-u="'+esc(u)+'">删除</button></div>';
    });
    var lv=document.getElementById('liveList');
    lv.innerHTML = lh || '<div class="hint">暂无直播源</div>';
    lv.querySelectorAll('.del').forEach(function(b){
      b.onclick=function(){
        api('/api/live/del',{url:b.getAttribute('data-u')}).then(function(r){ toast(r.msg); loadSources(); });
      };
    });
    var vh='';
    (d.vod||[]).forEach(function(v){
      vh+='<div class="row"><div class="t"><b>'+esc(v.name)+'</b>'+esc(v.api)+'</div>'
        +'<button class="del" data-a="'+esc(v.api)+'">删除</button></div>';
    });
    var vv=document.getElementById('vodList');
    vv.innerHTML = vh || '<div class="hint">暂无点播源</div>';
    vv.querySelectorAll('.del').forEach(function(b){
      b.onclick=function(){
        api('/api/vod/del',{api:b.getAttribute('data-a')}).then(function(r){ toast(r.msg); loadSources(); });
      };
    });
  }).catch(function(e){
    toast('读取源列表失败：'+((e&&e.message)||'网络错误'));
  });
}
document.getElementById('btnAddLive').onclick=function(){
  var u=document.getElementById('liveUrl').value.trim();
  if(!u) return toast('请填写直播源地址');
  api('/api/live/add',{url:u}).then(function(r){
    toast(r.msg);
    if(r.ok){ document.getElementById('liveUrl').value=''; loadSources(); }
  });
};
document.getElementById('btnAddVod').onclick=function(){
  var n=document.getElementById('vodName').value.trim();
  var a=document.getElementById('vodApi').value.trim();
  if(!n||!a) return toast('名称和接口地址都要填');
  api('/api/vod/add',{name:n,api:a}).then(function(r){
    toast(r.msg);
    if(r.ok){ document.getElementById('vodName').value=''; document.getElementById('vodApi').value=''; loadSources(); }
  });
};
// txt 清单常见是记事本存的 GBK。浏览器端 TextDecoder 在微信/X5 内核上解 GBK 会静默失败
//（不抛异常、直接塞 U+FFFD），前端根本判断不出来。这里直接把原始字节 base64 发给电视，
// 由电视端的 TextCodec 统一判编码，不赌浏览器实现。
function bytesToBase64(u8){
  var s='';
  for(var i=0;i<u8.length;i++) s+=String.fromCharCode(u8[i]);
  return btoa(s);
}
// 导入 txt：手机上选文件，把字节原样发给电视，电视端按同一套规则解析落库
document.getElementById('btnImportVod').onclick=function(){
  document.getElementById('vodFile').click();
};
document.getElementById('vodFile').onchange=function(e){
  var f=e.target.files&&e.target.files[0];
  if(!f) return;
  var rd=new FileReader();
  rd.onload=function(){
    var u8=new Uint8Array(rd.result);
    if(!u8.length) return toast('文件是空的');
    api('/api/vod/import',{b64:bytesToBase64(u8)}).then(function(r){
      toast(r.msg);
      if(r.ok) loadSources();
    }).catch(function(){ toast('导入失败，检查电视是否还在推送页'); });
  };
  rd.readAsArrayBuffer(f);
  e.target.value='';
};

// ===== TVBox 订阅 =====
// 电视上「添加订阅」已经改成扫码落到这里：遥控器敲长地址太痛苦，
// 手机粘完直接推过去，电视那边立刻就能用。
var SUBS = null;
function loadSubs(){
  api('/api/subs').then(function(d){
    if(!d.ok){ toast(d.msg||'读取订阅失败'); return; }
    SUBS = d;
    var box = document.getElementById('subList');
    var list = d.subs || [];
    if(!list.length){
      box.innerHTML = '<div class="hint">电视上还没有订阅</div>';
      return;
    }
    var h = '';
    list.forEach(function(s, i){
      var badge = s.vip ? '<span style="color:#fbbf24">VIP</span>' : '';
      var urlLine = s.vip
        ? '<span style="color:#6b7280">（内置，已隐藏）</span>'
        : esc(s.url);
      h += '<div class="row"><div class="t"><b>' + esc(s.title) + ' ' + badge + '</b>'
        + urlLine
        + '<span style="color:#5b6b82"> · ' + s.sites + ' 个站'
        + (s.enabled ? '' : ' · 已停用') + '</span></div>';
      if(!s.vip){
        h += '<button class="del" data-i="' + i + '" data-act="toggle" data-on="'
          + (s.enabled ? '0' : '1') + '">' + (s.enabled ? '停用' : '启用') + '</button>';
        h += '<button class="del" data-i="' + i + '" data-act="del">删除</button>';
      }
      h += '</div>';
    });
    box.innerHTML = h;
    box.querySelectorAll('.del').forEach(function(b){
      b.onclick = function(){
        var s = list[parseInt(b.getAttribute('data-i'), 10)];
        if(!s) return;
        var act = b.getAttribute('data-act');
        if(act === 'del'){
          if(!confirm('删除「' + s.title + '」？它的站也会一起移除')) return;
          api('/api/subs/del', {id: s.id}).then(function(r){ toast(r.msg); loadSubs(); });
        } else {
          api('/api/subs/toggle', {id: s.id, enabled: b.getAttribute('data-on') === '1'})
            .then(function(r){ toast(r.msg); loadSubs(); });
        }
      };
    });
  }).catch(function(e){
    toast('读取订阅失败：' + ((e && e.message) || '网络错误'));
  });
}
document.getElementById('btnAddSub').onclick = function(){
  var raw = document.getElementById('subUrls').value || '';
  // 一行一条，空行和 # 注释行跳过
  var urls = raw.split('\n').map(function(x){ return x.trim(); })
    .filter(function(x){ return x && x.charAt(0) !== '#'; });
  if(!urls.length) return toast('请先填写订阅地址');
  var btn = this;
  btn.disabled = true;
  var old = btn.textContent;
  btn.textContent = '正在添加…';
  var i = 0, okN = 0, msgs = [];
  function next(){
    if(i >= urls.length){
      btn.disabled = false;
      btn.textContent = old;
      document.getElementById('subUrls').value = '';
      toast(okN + '/' + urls.length + ' 条已添加' + (msgs.length ? '：' + msgs[0] : ''));
      loadSubs();
      return;
    }
    var u = urls[i++];
    btn.textContent = '正在添加 ' + i + '/' + urls.length + '…';
    api('/api/subs/add', {url: u}).then(function(r){
      if(r.ok) okN++; else msgs.push(r.msg);
      next();
    }).catch(function(e){
      msgs.push((e && e.message) || '网络错误');
      next();
    });
  }
  next();
};
document.getElementById('btnRefreshSubs').onclick = function(){
  var btn = this;
  btn.disabled = true;
  var old = btn.textContent;
  btn.textContent = '正在刷新…';
  api('/api/subs/refresh', {}).then(function(r){
    toast(r.msg);
    btn.disabled = false;
    btn.textContent = old;
    loadSubs();
  }).catch(function(e){
    toast('刷新失败：' + ((e && e.message) || '网络错误'));
    btn.disabled = false;
    btn.textContent = old;
  });
};

// ===== 台标 / 节目单（原来单独一页，2.2.19 起并进源管理）=====
var EXT = {}, extLoaded = false;
function loadExtras(){
  if(extLoaded) return;
  api('/api/extras/get').then(function(r){
    if(!r.ok){ return; }
    EXT = r; extLoaded = true;
    document.getElementById('logoTpl').value = r.logoTpl || '';
    document.getElementById('epgUrl').value = r.epgUrl || '';
    document.getElementById('logoOn').checked = !!r.logoEnabled;
    document.getElementById('epgOn').checked = !!r.epgEnabled;
  }).catch(function(){});
}
document.getElementById('btnMineLogo').onclick=function(){
  document.getElementById('logoTpl').value = EXT.selfLogo || '';
};
document.getElementById('btnDefaultLogo').onclick=function(){
  document.getElementById('logoTpl').value = EXT.defaultLogo || '';
};
document.getElementById('btnDefaultEpg').onclick=function(){
  document.getElementById('epgUrl').value = EXT.defaultEpg || '';
};
document.getElementById('btnSaveExtras').onclick=function(){
  var body = JSON.stringify({
    logoTpl: document.getElementById('logoTpl').value,
    logoEnabled: document.getElementById('logoOn').checked,
    epgUrl: document.getElementById('epgUrl').value,
    epgEnabled: document.getElementById('epgOn').checked
  });
  api('/api/extras/save',{method:'POST',body:body}).then(function(r){
    toast(r.msg || (r.ok ? '已保存' : '保存失败'));
    if(r.ok) extLoaded = false;
  }).catch(function(){ toast('保存失败，网络不通'); });
};

// 手动结束推送：电视端服务随之停止，二维码失效（下次要回电视重新打开推送页）
document.getElementById('btnEnd').onclick=function(){
  if(!confirm('结束后电视上的二维码会失效，下次需要回电视重新打开推送页。确定吗？')) return;
  api('/api/stop').then(function(r){
    toast(r.msg);
    setConn(false);
    var b=document.getElementById('btnEnd');
    b.disabled=true;
    b.textContent='已结束';
  }).catch(function(){ toast('已结束'); });
};

// 电视上「手机扫码管理源」给的地址带着 p=source，进来直接落在源管理页。
// 必须放在脚本末尾：loadExtras 用到的 EXT 变量在上面才初始化，提前调用会被清空。
if(location.search.indexOf('p=source') >= 0) showPage('source');
</script>
</body>
</html>"""

    /** 家长控制的手机设置页：够用就好，一个表单两个按钮 */
    private val PC_PAGE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>家长控制</title>
<style>
*{box-sizing:border-box}
body{margin:0;padding:22px 18px 40px;background:#0b1220;color:#e5e7eb;
 font:16px/1.6 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif}
h1{font-size:20px;margin:0 0 6px}
.sub{color:#8a97ac;font-size:13px;margin:0 0 18px}
.card{background:#152033;border-radius:14px;padding:16px 16px 18px;margin-bottom:14px}
.st{font-size:14px;color:#34d399;margin-bottom:4px}
label{display:block;font-size:14px;color:#b6c2d4;margin:14px 0 6px}
input[type=text],input[type=number]{width:100%;padding:12px;border-radius:10px;
 border:1px solid #2a3a55;background:#0e1728;color:#fff;font-size:16px;outline:none}
input:focus{border-color:#2563eb}
.row{display:flex;align-items:center;justify-content:space-between;margin-top:16px;
 font-size:15px;color:#d7e0ec}
input[type=checkbox]{width:22px;height:22px}
button{width:100%;padding:14px;border:0;border-radius:12px;background:#2563eb;color:#fff;
 font-size:16px;font-weight:600;margin-top:6px}
.hint{color:#6b7280;font-size:12px;margin-top:10px;line-height:1.5}
#msg{color:#93c5fd;font-size:14px;margin-top:12px;min-height:20px}
</style>
</head>
<body>
<h1>家长控制</h1>
<p class="sub">设置电视端的 PIN 码和每次解锁后的可用时长</p>

<div class="card">
  <div class="st" id="st">读取中…</div>
  <label>PIN 码（4 位数字，留空表示不修改）</label>
  <input type="text" id="pin" inputmode="numeric" maxlength="4" placeholder="不修改请留空">
  <label>每次解锁后可用时长（分钟，0 = 不限制）</label>
  <input type="number" id="lim" inputmode="numeric" min="0" max="720" value="0">
  <div class="row"><span>启用家长控制</span><input type="checkbox" id="on"></div>
  <button onclick="save()">保存到电视</button>
  <div id="msg"></div>
  <div class="hint">保存后电视端立刻生效：退出 App 再打开就要输 PIN；设了时长的，看满时长会自动锁屏。</div>
</div>
<script>
var TK = '__TOKEN__';
function el(id){return document.getElementById(id);}
fetch('/api/pc/state?t=' + TK).then(function(r){return r.json();}).then(function(s){
  el('on').checked = !!s.enabled;
  el('lim').value = s.limitMin || 0;
  el('st').textContent = s.hasPin ? (s.enabled ? '当前：已开启' : '当前：已关闭') : '当前：还没设置 PIN';
}).catch(function(){ el('st').textContent = '读取失败，请刷新页面'; });

function save(){
  var pin = el('pin').value.trim();
  var lim = parseInt(el('lim').value || '0', 10);
  var on = el('on').checked;
  if (pin && (pin.length !== 4 || isNaN(parseInt(pin, 10)))) { alert('PIN 必须是 4 位数字'); return; }
  if (isNaN(lim) || lim < 0 || lim > 720) { alert('时长请填 0 - 720 分钟'); return; }
  el('msg').textContent = '正在保存…';
  fetch('/api/pc/save?t=' + TK, {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify({pin: pin, limitMin: lim, enabled: on})
  }).then(function(r){return r.json();}).then(function(j){
    el('msg').textContent = j.msg || (j.ok ? '已保存' : '保存失败');
    if (j.ok) {
      el('pin').value = '';
      fetch('/api/pc/state?t=' + TK).then(function(r){return r.json();}).then(function(s){
        el('st').textContent = s.hasPin ? (s.enabled ? '当前：已开启' : '当前：已关闭') : '当前：还没设置 PIN';
        el('on').checked = !!s.enabled;
        el('lim').value = s.limitMin || 0;
      });
    }
  }).catch(function(){ el('msg').textContent = '网络错误，确认手机和电视在同一 WiFi'; });
}
</script>
</body>
</html>"""

}
