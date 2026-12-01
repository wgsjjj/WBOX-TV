package com.libretv.tv.data.sports

import android.util.Base64
import com.libretv.tv.data.DebugLog
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 瓜子体育（TVBox spider `GuaziSports` 的等价实现）。
 *
 * ## 为什么不用那个 jar
 *
 * 那个 jar 只有一个类 `com.github.catvod.spider.GuaziSports`，走 TVBox 的 Spider 接口，
 * 出来的东西是「vod_name / vod_play_url」这套点播模型 —— 一场比赛被当成一部「影片」，
 * 比分塞在 `vod_remarks`，线路塞在 `vod_play_url` 的 `#`/`$` 分隔串里。
 *
 * 对体育赛事来说这个模型是错的：
 * 1. 比分、进行到第几节这些**每秒都在变**，点播详情页拉一次就定住了；
 * 2. 线路地址带 `auth_key` 时效鉴权（见 [parseLines]），不能缓存，必须现取；
 * 3. 用户要的是「正在直播的比赛」，不是「一部叫『湖人 vs 勇士』的片子」。
 *
 * 所以这里直连它的接口自己解析，字段语义按体育来，不绕 TVBox。
 *
 * ## 接口
 *
 * - `POST {BASE}/gz/live/sports?parameter={密文}` —— 列表，body 里再传一遍同名字段
 * - `POST {BASE}/gz/live/detail?parameter={密文}` —— 详情，明文是 `{"mid":"123456"}`
 *
 * 参数是 **AES/CBC/PKCS5** 加密后 Base64 的；返回 JSON 里 `data` 字段是同样的密文，
 * 解出来才是真正的数组/对象。
 *
 * 加解密参数是从那个 jar 的字节码里读出来的常量（见 [enc] 注释），
 * 不是猜的 —— 实测能通，能解出真实的比赛数据。
 */
object GuaziSports {

    private const val TAG = "瓜子体育"

    /** 接口根地址（Cloudflare 后面，实测可用） */
    private const val BASE = "https://api.46d5umpk.com"

    private const val PATH_LIST = "/gz/live/sports"
    private const val PATH_DETAIL = "/gz/live/detail"

    /*
     * 加解密参数。三项都是 jar 里 `<clinit>` / `enc()` / `dec()` 的硬编码常量：
     *   SecretKeySpec("KANGEQIU@8868!~.".getBytes("UTF-8"), "AES")
     *   IvParameterSpec("0200010900030207".getBytes("UTF-8"))
     *   Cipher.getInstance("AES/CBC/PKCS5Padding")
     * Key 是 16 字节所以是 AES-128，IV 也是 16 字节，正好。
     */
    private const val AES_KEY = "KANGEQIU@8868!~."
    private const val AES_IV = "0200010900030207"

    /*
     * 客户端伪装头。原 jar 就是这么发的，服务端认这几项：
     * client-version 对不上会直接拒，user-platform 固定字符串 "null"（不是空）。
     */
    private const val UA = "okhttp/3.12.0"
    private const val CLIENT_VERSION = "3.0.1.1"

    /** 没传 tag 时用的占位对象 */
    private val DEFAULT_TAG = Any()

    /**
     * 并行拉取用的线程池。
     *
     * 固定 4 个线程正好对应 [SOURCES] 四个源，每次刷新一批全用上。
     * 用守护线程，App 退出时不拖住进程。
     */
    private val pool: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
            Thread(r, "guazi-sports").apply { isDaemon = true }
        }
    }

    /**
     * 专用 client。
     *
     * ## 超时为什么这么设
     *
     * 实测单次请求约 2 秒（服务端在 Cloudflare 后面）。原 jar 用的是 10s/15s，
     * 太松 —— 网络不好时用户要干等 25 秒才看到「失败」。
     * 这里收紧到 8s/10s，最坏 18 秒出结果，还是能容忍慢网。
     *
     * ## 为什么关掉 IPv6 重试
     *
     * 这个域名同时有 A 和 AAAA 记录。部分国内网络（尤其盒子/运营商 IPv6）
     * IPv6 路由不通，OkHttp 会先试 IPv6、卡到超时再回落 IPv4 —— 表现就是
     * 「明明网络正常，但每次都要等十几秒然后失败」。
     * `retryOnConnectionFailure(true)` 让它失败后自动换地址族重试一次。
     */
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            /*
             * **IPv4 优先**。
             *
             * 这个域名同时有 A 和 AAAA 记录。国内不少网络（尤其盒子、部分运营商）
             * IPv6 只有地址没有可用路由 —— OkHttp 按解析顺序先试 IPv6，
             * 卡满 connectTimeout 才回落到 IPv4，用户看到的就是「一直转圈然后失败」。
             * 这里自己解析、把 IPv4 排前面，把这一步的等待直接省掉。
             */
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    val all = okhttp3.Dns.SYSTEM.lookup(hostname)
                    val v4 = all.filterIsInstance<java.net.Inet4Address>()
                    return if (v4.isEmpty()) all else v4 + all.filterIsInstance<java.net.Inet6Address>()
                }
            })
            /*
             * 连接池放大：默认 maxRequestsPerHost = 5，用户连点几个分类时
             * 旧请求还卡着没超时，新请求就排队 —— 日志里 5 条 timeout 同时爆就是这么来的。
             */
            .dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 16
                maxRequestsPerHost = 16
            })
            .build()
    }

    // ==================== 数据源 ====================

    /**
     * 一个取数源。
     *
     * [param] 是发给接口的明文 JSON —— 原 jar 的 `CATS` 数组里第三列就是它。
     * 字段含义：frame 帧（0=全部）、hot 是否热门、tag 标签（37=NBA）、type 球类
     * （1=足球、2=篮球）。
     *
     * ## 为什么叫「源」而不是「分类」
     *
     * 用户 2026-11-26 两次提出「分类应该来自站点、界面要自适应」。
     * 实测确认：**接口根本不返回分类列表**，它只认 type/hot/tag 这几个人参，
     * 不同参数返回不同的场次集合。所以这四个不是「站点的分类」，
     * 而是「我用来把数据捞全的四个入口」。
     *
     * 界面上的分类（全部/足球/篮球、全部/直播中/今日/明日、各赛事名）
     * 全部由拉回来的数据现场推导，见 [balls] / [eventTabs] / [byStatus]。
     */
    data class Cat(val key: String, val name: String, val param: String)

    /**
     * 取数源。**四个一起并行拉，合并去重**。
     *
     * ## 为什么必须四个都拉
     *
     * 我一开始以为 `type=0` 是「全量」，实测不是 —— 它只有 36 场，
     * 而且**完全被 type=1 ∪ type=2 覆盖**（0 场独有），
     * 同时又漏掉了 `hot=1` 和 `tag=37` 各自独有的场次：
     *
     * | 源 | 场次 | 备注 |
     * |---|---|---|
     * | type=1（足球） | 37 | 全是足球 |
     * | type=2（篮球） | 39 | 全是篮球 |
     * | hot=1（热门） | 40 | 足球 29 + 篮球 11，含别处没有的 |
     * | tag=37（NBA） | 40 | 全是 NBA，含别处没有的 |
     * | **合并去重** | **143** | 42 个赛事 |
     *
     * 只拉一个源，用户会看到「怎么只有 36 场」「怎么没有 NBA」。
     *
     * ## 为什么并行
     *
     * 单次请求约 2 秒（服务端在 Cloudflare 后面），串行四个要 8 秒，
     * 并行实测 **2.7 秒**全部到齐 —— 和拉一个源几乎一样快。
     */
    private val SOURCES: List<Cat> = listOf(
        Cat("football", "足球", """{"frame":"0","hot":"0","tag":"0","type":"1"}"""),
        Cat("basketball", "篮球", """{"frame":"0","hot":"0","tag":"0","type":"2"}"""),
        Cat("hot", "热门", """{"frame":"0","hot":"1","tag":"0","type":"0"}"""),
        Cat("nba", "NBA", """{"frame":"0","hot":"0","tag":"37","type":"0"}""")
    )

    /** 球类筛选。**从数据里的 `ball_type` 推导**，不是写死的。 */
    data class Ball(val key: String, val name: String)

    /**
     * 从数据里推导出球类页签。
     *
     * `ball_type`：1=足球、2=篮球。只列出数据里真有的球类 ——
     * 某天接口只回篮球，就不会给一个点进去空白的「足球」页签。
     *
     * 第一个永远是「全部」（数据非空时）。
     */
    fun balls(list: List<Match>): List<Ball> {
        if (list.isEmpty()) return emptyList()
        val out = ArrayList<Ball>(3)
        out.add(Ball("all", "全部"))
        // 固定顺序：足球在篮球前面，和国内用户的习惯一致
        if (list.any { it.ballType == 1 }) out.add(Ball("football", "足球"))
        if (list.any { it.ballType == 2 }) out.add(Ball("basketball", "篮球"))
        return out
    }

    /** 按球类筛选。本地过滤，不发请求。 */
    fun byBall(list: List<Match>, key: String): List<Match> = when (key) {
        "football" -> list.filter { it.ballType == 1 }
        "basketball" -> list.filter { it.ballType == 2 }
        else -> list
    }

    /**
     * 赛事页签：**从数据里自适应出来的赛事名**。
     *
     * 用户 2026-11-26 要求「根据站点自适应界面」。
     *
     * 实测各球类下的 `event_name` 差别很大，而且天天在变：
     * - 篮球：NBA 40 / NCAA 11 / 俱乐部友谊赛 5 / 中台大专联 4 / 亚杯预 3 / WCBA 3 …
     * - 足球：欧协联 10 / 欧冠 9 / 欧联 8 / 印尼丙 5 / 哥伦甲 2 / 墨西超 2 / 泰U21 2 …
     *
     * 所以赛事名不能写死，只能拉完列表按 `event_name` 聚合。
     * 数量太少的不单独成页（只有 1 场的赛事会凑出二十多个页签，翻起来比滚动还累），
     * 统一并进「其他」。
     *
     * 页签顺序按**场次从多到少** —— 大赛事在前面，符合直觉。
     */
    fun eventTabs(list: List<Match>, minCount: Int = 2): List<String> {
        val count = LinkedHashMap<String, Int>()
        list.forEach { m ->
            val k = m.event.trim().ifBlank { "其他" }
            count[k] = (count[k] ?: 0) + 1
        }
        // 按场次降序，场次相同的保持接口原始顺序（LinkedHashMap 保序）
        val main = count.entries
            .filter { it.value >= minCount && it.key != "其他" }
            .sortedByDescending { it.value }
            .map { it.key }
        val hasMinor = count.any { it.key != "其他" && it.value < minCount } ||
            count.containsKey("其他")
        return if (hasMinor) main + "其他" else main
    }

    /**
     * 状态筛选。**这是站点自带的筛选器**，不是我想的。
     *
     * 原 jar 的 `homeContent` 里就返回了这个「状态」筛选组，
     * 四个值是 `all` / `live` / `today` / `tomorrow`，`categoryContent`
     * 里按 `map["状态"]` 取值过滤（见 jar 字节码 0x1668 起的逻辑）：
     * - live：只留 `isLive`
     * - today：今天的（进行中排前面）
     * - tomorrow：明天的
     * - all：不过滤
     *
     * 因为接口一次就把整批数据给全了，这个筛选在本地做就行，不用重发请求。
     */
    data class StatusFilter(val key: String, val name: String)

    val STATUS_FILTERS: List<StatusFilter> = listOf(
        StatusFilter("all", "全部"),
        StatusFilter("live", "直播中"),
        StatusFilter("today", "今日"),
        StatusFilter("tomorrow", "明日")
    )

    /** 按状态筛选。本地过滤，不发请求。 */
    fun byStatus(list: List<Match>, key: String): List<Match> {
        val now = System.currentTimeMillis()
        val dayStart = now - (now + 8 * 3600_000L) % 86_400_000L   // 东八区当天 0 点
        val dayEnd = dayStart + 86_400_000L
        return when (key) {
            "live" -> list.filter { it.isLive }
            "today" -> list.filter { it.matchTime in dayStart until dayEnd }
                .sortedByDescending { it.isLive }
            "tomorrow" -> list.filter { it.matchTime in dayEnd until dayEnd + 86_400_000L }
            else -> list
        }
    }

    // ==================== 数据模型 ====================

    /**
     * 一场比赛。
     *
     * 字段名尽量贴接口原样，方便对照排查；`homeScore`/`awayScore` 单独提出来，
     * 因为界面上要比分，不想每次都去 `home.score` 里捞。
     */
    data class Match(
        /** 比赛 id，进详情要用 */
        val mid: String,
        /** 赛事名：日职联 / 欧冠 / 世亚预 */
        val event: String,
        /** 轮次或阶段：第16轮，可能为空 */
        val stage: String,
        val homeName: String,
        val homeLogo: String,
        val homeScore: String,
        val awayName: String,
        val awayLogo: String,
        val awayScore: String,
        /** 开赛时间戳（秒） */
        val matchTime: Long,
        /**
         * 球类：1=足球、2=篮球。
         *
         * 界面上的「足球/篮球」页签就是按这个字段现场分组的，不是写死两页。
         */
        val ballType: Int,
        /** 状态文案：未开赛 / 进行中 / 第一节 / 完场 … */
        val status: String,
        /**
         * 0=未开赛 1=进行中 2=已结束。
         *
         * 用接口的 `m_status` 而不是 `match_status_info` 文案判断 ——
         * 篮球的文案是「第一节/第二节/第四节」，足球是「进行中」，光看字面没法统一。
         */
        val state: Int,
        /** 列表里就带的线路数（通常为 0，线路要进详情才有） */
        val lineCount: Int
    ) {
        val isLive: Boolean get() = state == 1
        val isUpcoming: Boolean get() = state == 0
        val isFinished: Boolean get() = state == 2

        /** 比分展示：未开赛不显示 0-0，那样看着像已经开打了 */
        val scoreText: String
            get() = if (state == 0) "" else "$homeScore - $awayScore"
    }

    /** 详情里的一条播放线路 */
    data class Line(val name: String, val url: String) {
        /**
         * 这条线路是不是**必须走网页嗅探**才能播（不是直链）。
         *
         * ## 判断依据（2026-11-28 实测 88看球 的真实数据）
         *
         * 站点返回的线路分三类：
         *
         * | 类型 | 例子 | 能不能直接播 |
         * |---|---|---|
         * | 直链 | `https://hello.ooo0ooo.top/live/xxx.m3u8` | ✅ 能 |
         * | 包装页 | `https://play.88player.top/m3u8.html?url=<编码地址>` | ⚠️ 解参数就能播 |
         * | 播放页 | `http://play.sportsteam368.com/play/kbs/?id=` | ❌ 要嗅探 |
         * | 直通车 | `https://demo.songzenet.com/paps.html?id=` | ❌ 要嗅探 |
         *
         * 前两类我们自己能处理；后两类是 jsjiami 混淆页 / 需现场签名，
         * 真实地址要执行 JS，只能靠 WebView 嗅探（实测整页渲染 6.1 秒）。
         *
         * > 注：`www.rtmpcdn.com` 那批直链已由上游脚本拉黑
         * > （域名废弃，DNS 被指向 shopify，请求全失败），
         * > 这里仍按直链处理是正确的 —— 万一有别的源用同名域，逻辑不用改。
         *
         * **这个属性给 UI 用**：列表里直接标出来，别让用户点进去干等。
         */
        val needsSniff: Boolean
            get() {
                val u = url.lowercase()
                if (u.startsWith("data:") || u.startsWith("blob:")) return false
                val path = u.substringBefore('?')
                /*
                 * `paps.html` **要嗅探**（2026-11-28 脚本更新后新增的一类）。
                 *
                 * 上游把 play.sportsteam368.com 的播放页转成了直通车：
                 * `https://demo.songzenet.com/paps.html?id=<encodedStr>`
                 * 这个页面自己会在打开时执行 JS 重新签名，静态解不出 m3u8，
                 * 只能靠 WebView 嗅探 —— 所以它属于「要嗅探」。
                 *
                 * 其余 `.html` / `.htm`（如 `88player.top/m3u8.html?url=`）
                 * 真地址就写在参数里，我们自己能解，不算必须嗅探。
                 */
                if (path.contains("paps.html")) return true
                // 包装页自己能解参数，不算「必须嗅探」
                if (path.endsWith(".html") || path.endsWith(".htm")) return false
                if (path.endsWith(".m3u8") || path.endsWith(".flv") ||
                    path.endsWith(".mp4") || path.contains("/m3u8/")
                ) return false
                // 其余（含 sportsteam368 的 /play/xxx/）都是要执行 JS 的播放页
                return true
            }
    }

    /** 比赛详情：基础信息 + 线路 */
    data class Detail(
        val match: Match,
        val lines: List<Line>,
        /** 接口另外给的直播地址（无后缀那种），通常不可播，留作兜底 */
        val liveUrl: String
    )

    /** 一次列表请求的结果：成功带数据，失败带原因（界面要能说清是网络还是接口变了） */
    sealed interface Result<out T> {
        data class Ok<T>(val data: T) : Result<T>
        data class Err(val message: String) : Result<Nothing>
    }

    // ==================== 对外接口 ====================

    /**
     * 拉全部场次（四个源并行，合并去重）。**阻塞，必须在 IO 线程**。
     *
     * ## 为什么合并去重
     *
     * 四个源的场次大量重叠（同一场比赛在足球、热门里都有），
     * 按 `mid` 去重，后到的覆盖先到的 —— 内容一样，谁覆盖谁都无所谓。
     *
     * ## 部分失败怎么办
     *
     * 四个源里只要**有一个成功**就返回 Ok，用部分数据先把界面撑起来，
     * 同时在 [Batch.partialErr] 里带上失败原因。全失败才返回 Err。
     *
     * 这样做是因为：四个源同时超时的概率远低于某一个超时，
     * 有一个源卡住就让用户整屏空白，是很差的体验。
     */
    fun loadAll(tag: Any? = null): Result<Batch> {
        val results = SOURCES.map { cat ->
            cat to java.util.concurrent.CompletableFuture.supplyAsync(
                { list(cat, tag) },
                pool
            )
        }
        val merged = LinkedHashMap<String, Match>()
        val failed = ArrayList<String>()
        var okCount = 0
        results.forEach { (cat, fut) ->
            val r = runCatching { fut.get(30, TimeUnit.SECONDS) }.getOrNull()
            when {
                r == null -> failed.add("${cat.name} 超时")
                r is Result.Ok -> {
                    okCount++
                    r.data.forEach { merged[it.mid] = it }
                }
                r is Result.Err -> failed.add("${cat.name} ${r.message}")
            }
        }
        if (okCount == 0) {
            return Result.Err(failed.firstOrNull()?.substringAfter(' ') ?: "拉取失败")
        }
        // 按开赛时间排序：进行中的排最前，然后按时间正序
        val list = merged.values.sortedWith(
            compareByDescending<Match> { it.isLive }.thenBy { it.matchTime }
        )
        DebugLog.log(
            TAG,
            "合并 ${SOURCES.size} 个源 → ${list.size} 场（成功 $okCount 个源）" +
                if (failed.isEmpty()) "" else "，失败：${failed.joinToString("；")}"
        )
        return Result.Ok(Batch(list, failed))
    }

    /**
     * [loadAll] 的结果。
     *
     * [partialErr] 非空表示「有源失败了，但还有数据能看」——
     * 界面可以显示一个不挡路的小提示，而不是整屏报错。
     */
    data class Batch(val list: List<Match>, val partialErr: List<String>) {
        val hasError: Boolean get() = partialErr.isNotEmpty()
    }

    /** 拉某个单源的比赛列表。**阻塞，必须在 IO 线程**。 */
    fun list(cat: Cat, tag: Any? = null): Result<List<Match>> = try {
        val text = call(PATH_LIST, cat.param, tag)
        val arr = JSONArray(text)
        val out = ArrayList<Match>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { out.add(parseMatch(it)) }
        }
        DebugLog.log(TAG, "${cat.name} 拉到 ${out.size} 场")
        Result.Ok(out)
    } catch (e: Throwable) {
        DebugLog.log(TAG, "${cat.name} 拉取失败：${e.message}")
        Result.Err(friendly(e))
    }

    /** 拉某场比赛的详情（含线路）。**阻塞，必须在 IO 线程**。 */
    fun detail(mid: String, tag: Any? = null): Result<Detail> = try {
        val text = call(PATH_DETAIL, """{"mid":"$mid"}""", tag)
        val o = JSONObject(text)
        val m = parseMatch(o)
        val lines = parseLines(o)
        DebugLog.log(TAG, "详情 $mid：${lines.size} 条线路")
        Result.Ok(Detail(m, lines, o.optString("live_url")))
    } catch (e: Throwable) {
        DebugLog.log(TAG, "详情 $mid 拉取失败：${e.message}")
        Result.Err(friendly(e))
    }

    /**
     * 取消某个 tag 名下的所有在途请求。
     *
     * 用户切分类/关页面时调它：否则旧请求还在阻塞等待，新请求又要挤进连接池 ——
     * 日志里那种「5 条 timeout 同时爆、之后所有请求全挂」就是旧请求没被取消堆出来的。
     */
    fun cancel(tag: Any) {
        runCatching {
            client.dispatcher.queuedCalls().filter { it.request().tag() === tag }.forEach {
                runCatching { it.cancel() }
            }
            client.dispatcher.runningCalls().filter { it.request().tag() === tag }.forEach {
                runCatching { it.cancel() }
            }
        }
    }

    /** 网络异常翻译成人话，别把 `SSLHandshakeException` 糊到用户脸上 */
    private fun friendly(e: Throwable): String = when {
        e is java.net.SocketTimeoutException -> "连接超时，检查网络后重试"
        e is java.net.UnknownHostException -> "连不上服务器，检查网络"
        e is org.json.JSONException -> "接口返回格式变了，稍后再试"
        else -> e.message?.take(60) ?: "未知错误"
    }

    // ==================== 网络 ====================

    /**
     * 发一次请求并返回**解密后的**明文。
     *
     * 密文要同时放在 query 和 body 里 —— 原 jar 就是这么发的，
     * 少一处服务端会回 400 或空 data。
     */
    private fun call(path: String, plain: String, tag: Any? = null): String {
        val enc = enc(plain)
        /*
         * **密文必须 URL 编码。**
         *
         * Base64 的字符集里有 `+`、`/`、`=`，直接拼进 query 会出事：
         * 服务端按 form-urlencoded 解析 query 时把 `+` 当成**空格**，
         * 密文就变了 —— 解出来是乱码，于是接口回「操作成功但 data 为空」，
         * 或者干脆卡住。这组参数里 `+` 出现得很随机（NBA 那组就有一个），
         * 所以表现为「有时能拉到、有时一直加载不出来」。
         *
         * 原 jar 用 `URLEncoder.encode(enc, "UTF-8")` 正是为了这个。
         * 注意 body 那边交给 FormBody，它自己会编码，不能重复编。
         */
        val encQ = java.net.URLEncoder.encode(enc, "UTF-8")
        val url = "$BASE$path?parameter=$encQ"
        val body = FormBody.Builder().add("parameter", enc).build()
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("User-Agent", UA)
            .header("content-type", "application/x-www-form-urlencoded")
            .header("user-platform", "null")
            .header("client-version", CLIENT_VERSION)
            .header("client-channel", "")
            .header("token", "")
            // 挂上 tag，页面退出/切分类时能按 tag 精确取消，不误伤别的请求
            .tag(Any::class.java, tag ?: DEFAULT_TAG)
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
            val data = JSONObject(raw).optString("data")
            if (data.isBlank()) {
                // 没有 data 说明服务端拒绝了，把它的 message 带出来便于排查
                val msg = JSONObject(raw).optString("message").ifBlank { "接口没返回数据" }
                throw java.io.IOException(msg)
            }
            return dec(data)
        }
    }

    // ==================== 加解密 ====================

    /**
     * 加密并 Base64。
     *
     * 注意 Base64 用的是 `NO_WRAP`：默认的 `DEFAULT` 会每 76 字符插换行，
     * 塞进 URL 里就废了（原 jar 用的是 `Base64.NO_WRAP`）。
     */
    fun enc(plain: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(AES_KEY.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(AES_IV.toByteArray(Charsets.UTF_8))
        )
        val out = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** 解密接口返回的 `data` 字段 */
    fun dec(b64: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(AES_KEY.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(AES_IV.toByteArray(Charsets.UTF_8))
        )
        val raw = Base64.decode(b64, Base64.DEFAULT)
        return String(cipher.doFinal(raw), Charsets.UTF_8)
    }

    // ==================== 解析 ====================

    private fun parseMatch(o: JSONObject): Match {
        val home = o.optJSONObject("home") ?: JSONObject()
        val away = o.optJSONObject("visiting") ?: JSONObject()
        val state = o.optInt("m_status", 0)
        return Match(
            mid = o.optString("mid").ifBlank { o.optString("id") },
            event = o.optString("event_name"),
            stage = o.optString("stage"),
            homeName = home.optString("name").ifBlank { "主队" },
            homeLogo = fixPic(home.optString("logo")),
            homeScore = home.optString("score").ifBlank { "0" },
            awayName = away.optString("name").ifBlank { "客队" },
            awayLogo = fixPic(away.optString("logo")),
            awayScore = away.optString("score").ifBlank { "0" },
            matchTime = o.optLong("match_time") * 1000L,
            ballType = o.optInt("ball_type", 0),
            // 详情接口用的是 statusInfo（"21:00"），列表用的是 match_status_info
            status = o.optString("match_status_info")
                .ifBlank { o.optString("statusInfo") }
                .ifBlank { stateText(state) },
            state = state,
            lineCount = (o.optJSONArray("line_list")?.length() ?: 0)
        )
    }

    private fun stateText(state: Int) = when (state) {
        0 -> "未开赛"
        1 -> "进行中"
        else -> "已结束"
    }

    /**
     * 取线路。
     *
     * 两个字段都可能存在：
     * - `line_list`：`[{name, url}]`，url 是带 `auth_key` 的 m3u8 —— **这个才是能播的**
     * - `live_line`：同上，部分场次只在它里面
     *
     * `live_url`（`https://pullxxx/live/{match_id}` 无后缀）实测对未开赛的场次直接 403，
     * 不当作线路，只在 [Detail.liveUrl] 里留一份兜底。
     */
    private fun parseLines(o: JSONObject): List<Line> {
        val out = LinkedHashMap<String, Line>()
        for (key in arrayOf("line_list", "live_line")) {
            val arr = o.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val u = it.optString("url").trim()
                if (u.isEmpty()) continue
                val n = it.optString("name").trim().ifBlank { "线路${out.size + 1}" }
                // 同一个地址可能两个字段都有，按 url 去重；重名但不同地址的加序号区分
                if (out.containsKey(u)) continue
                val finalName = if (out.values.any { it.name == n }) "$n·${out.size + 1}" else n
                out[u] = Line(finalName, u)
            }
        }
        return out.values.toList()
    }

    /**
     * 补全图片地址。
     *
     * 接口给的是 `https://resource.xxx/...` 全地址，但偶尔有 `//xxx` 这种协议相对的，
     * 原 jar 的 `fixPic` 就是干这个的。
     */
    private fun fixPic(u: String): String {
        val t = u.trim()
        if (t.isEmpty()) return ""
        return when {
            t.startsWith("//") -> "https:$t"
            t.startsWith("http") -> t
            else -> t
        }
    }

    /**
     * 播放这个地址要带的请求头。
     *
     * 线路是 `pullgz721.qmuiw.com` 这类 CDN 的 m3u8，实测不带 UA 也能拉，
     * 但带上原 jar 用的 `Lavf/57.83.100` 更稳（有些 CDN 会挡浏览器 UA）。
     */
    fun playHeaders(): Map<String, String> = mapOf("User-Agent" to "Lavf/57.83.100")

    /**
     * 线路地址是不是已经过期。
     *
     * `auth_key={expire}-0-0-{hash}` 第一段就是过期时间戳（秒）。
     * 过期了就别让用户点进去看黑屏 —— 列表里直接标出来，引导他刷新。
     *
     * ## 只对带 auth_key 的地址判断（2026-11-27 修正）
     *
     * 走订阅的体育站（`SportsSpider`）返回的线路是**播放页**
     * （`https://www.88kanqiu.one/live/xxx/play`、`play.sportsteam368.com/...`），
     * 根本不含 `auth_key`。以前这里没做区分，虽然正则匹配不上会 return false，
     * 但曾被误接到「校验失败」的路径上，导致整页线路全标「已过期」。
     *
     * 现在明确：**没有 auth_key = 不是我们的可判定格式 = 不过期**。
     * 判断权交给播放时的实际探测，不在列表阶段误杀。
     */
    fun isExpired(url: String): Boolean {
        if (!url.contains("auth_key=")) return false
        val m = Regex("auth_key=(\\d+)-").find(url) ?: return false
        val expire = m.groupValues[1].toLongOrNull() ?: return false
        return System.currentTimeMillis() / 1000 > expire
    }
}
