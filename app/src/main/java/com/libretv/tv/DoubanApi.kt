package com.libretv.tv.data

import android.content.Context
import com.libretv.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 豆瓣条目 */
data class DoubanItem(
    val id: String,
    val title: String,
    val rate: String = "",
    val cover: String = "",
    /** 豆瓣类型：movie / tv。片单接口自带；老接口按请求参数补上 */
    val type: String = "",
    /**
     * 来源榜单标签：「热门」「综艺」「日本动画」。
     *
     * 豆瓣整站不可达时，首页三排和分类页要靠它从落盘缓存/内置快照里
     * 切出「电影」「剧集」「综艺」「动漫」四类 —— 没有这个字段的话，
     * 兜底只能整份塞进热榜那一排，另外三排和分类页直接空着。
     */
    val tag: String = ""
)

/**
 * 豆瓣熔断器。
 *
 * 有些网络（运营商挡、公司网、部分手机流量出口）是**整站不可达**的：
 * 2026-11-14 的用户日志里四个榜单同一秒全部 `InterruptedIOException timeout`，
 * 一条都没回。这种情况下首页和分类页每次进来都要把超时等满 ——
 * 首页四路并发等 6 秒，分类页等 4 秒再来一次重试，用户体感就是「以前秒加载，现在转圈」。
 *
 * 熔断之后这些等待直接省掉：一段时间内不再发豆瓣请求，
 * 立刻返回落盘缓存 / 内置快照，首页三排直接走采集站兜底。
 * 到期自动放行一次试探，通了就恢复（[onSuccess] 清零）。
 */
internal object DoubanCircuit {

    /** 连续失败几次判定「不可达」。首页一次并发就是四路，实际等于第一批就熔断 */
    private const val FAIL_THRESHOLD = 3

    /** 熔断时长：太短会反复试探拖慢首屏，太长则网络恢复后迟迟用不上豆瓣 */
    private const val DEAD_MS = 10 * 60_000L

    @Volatile
    private var failStreak = 0

    @Volatile
    private var deadUntil = 0L

    /**
     * 有没有任何一条豆瓣请求成功过。
     *
     * 两条接口的死活不一样：`j/search_subjects` 可能整条挂掉（2026-11-14 实测就是），
     * 而移动端片单接口好得很。片单接口一旦成功过，就说明「豆瓣是通的，只是某个接口废了」，
     * 这时候不能再因为老接口超时把整站熔断 —— 否则会把唯一能用的那条路一起关掉。
     */
    @Volatile
    private var reachable = false

    /** 现在是否处于熔断期 */
    fun isDead(): Boolean = System.currentTimeMillis() < deadUntil

    /** 还剩几秒恢复，只用于日志 */
    fun leftSec(): Long =
        ((deadUntil - System.currentTimeMillis()) / 1000).coerceAtLeast(0)

    /** 有一条路通了：立刻解除熔断，并记下「豆瓣是通的」 */
    fun onSuccess() {
        reachable = true
        failStreak = 0
        deadUntil = 0L
    }

    fun onFail(why: String) {
        if (reachable) return
        failStreak++
        if (failStreak >= FAIL_THRESHOLD && !isDead()) {
            deadUntil = System.currentTimeMillis() + DEAD_MS
            DebugLog.log("豆瓣连续 $failStreak 路失败（$why），${DEAD_MS / 1000} 秒内直接走兜底")
        }
    }
}

/**
 * 豆瓣热搜：抓取豆瓣的公开热榜接口，作为主页推荐和搜索页热搜词。
 * type=movie 电影 / tv 剧集；tag 可以是 热门、综艺、动漫 等。
 * 失败时返回空列表，由调用方降级到内置快照 / 采集站数据。
 */
object DoubanApi {

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

    /** application context，给落盘缓存用（在 [LibreTVApp.onCreate] 里注入） */
    @Volatile
    private var app: Context? = null

    fun attach(ctx: Context) {
        app = ctx.applicationContext
    }

    /**
     * 老接口（`movie.douban.com/j/search_subjects`）最近一次网络层失败的时间。
     *
     * 为什么单独记一条：两条接口的死活不一致。2026-11-14 实测的那张手机卡上，
     * 移动端片单接口 0.3 秒就回，而老接口整站静默丢包 —— 可老接口是我们
     * 在片单接口失败后的**第二选择**，每试一次就要多等一次超时。
     * 记下失败时间，10 分钟内直接跳过，首屏就不用为一条已经废掉的路反复买单。
     */
    @Volatile
    private var legacyDeadAt = 0L

    private const val LEGACY_COOLDOWN_MS = 10 * 60_000L

    /**
     * 只给 IPv4 的解析器。
     *
     * 这是「盒子上四个榜单全空、电脑上却秒回」最典型的原因：豆瓣双栈，
     * 系统解析会同时拿到 A 和 AAAA，OkHttp 按顺序先连 IPv6。很多家庭宽带 /
     * 光猫根本没通 IPv6，包发出去石沉大海，要等连接超时才回退到 IPv4 ——
     * 而我们已经把 callTimeout 设成几秒，于是四路全部超时、整页退回采集站。
     *
     * 有 IPv4 就只给它，省掉这段无谓的等待。真的只有 IPv6 的域名原样返回。
     */
    private object Ipv4OnlyDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = runCatching { Dns.SYSTEM.lookup(hostname) }.getOrElse { return emptyList() }
            val v4 = all.filterIsInstance<Inet4Address>()
            return if (v4.isNotEmpty()) v4 else all
        }
    }

    /** 豆瓣专用客户端：IPv4 优先；UA / Referer / Accept 都在请求里单独给 */
    private val client: OkHttpClient by lazy {
        HttpClient.client.newBuilder().dns(Ipv4OnlyDns).build()
    }

    /**
     * 发一次请求，返回 (响应体, 失败描述)。成功时描述为空串。
     *
     * 失败描述会原样写进调试日志（设置 → 调试），设备上到底是 403、超时还是
     * 证书错，一眼能看出来 —— 以前这里全部 catch 成空列表，问题永远查不到。
     */
    private fun fetchJson(
        url: String,
        timeoutSec: Long,
        referer: String = "https://movie.douban.com/",
        ua: String = UA
    ): Pair<String?, String> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            // 豆瓣对「没有来源页的裸请求」风控很紧，带上来源更像个正经调用
            .header("Referer", referer)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .build()
        val host = TlsCompat.hostOf(url)
        val relaxed = TlsCompat.isRelaxed(host)
        val first = once(if (relaxed) TlsCompat.relaxedClient else client, req, timeoutSec, if (relaxed) "(放宽)" else "")
        if (first.body != null) return first.body to ""
        // 证书错（盒子时间不对、根证书缺失最常见）只对这一次放宽校验再试一次
        if (!relaxed && TlsCompat.isCertError(first.err)) {
            TlsCompat.markBroken(host)
            val retry = once(TlsCompat.relaxedClient, req, timeoutSec, "(放宽)")
            if (retry.body != null) return retry.body to ""
            return null to retry.describe()
        }
        return null to first.describe()
    }

    private class Reply(val body: String?, val err: Throwable?, val note: String) {
        fun describe(): String {
            val m = err?.message?.replace('\n', ' ')?.take(70) ?: ""
            return (note + if (m.isNotEmpty()) " $m" else "").ifBlank { "无响应" }
        }
    }

    private fun once(
        c: OkHttpClient,
        req: Request,
        timeoutSec: Long,
        tag: String
    ): Reply = try {
        c.newBuilder().callTimeout(timeoutSec, TimeUnit.SECONDS).build()
            .newCall(req).execute().use { resp ->
                if (resp.isSuccessful) Reply(resp.body?.string(), null, "")
                else Reply(null, null, "HTTP ${resp.code}$tag")
            }
    } catch (e: Throwable) {
        Reply(null, e, e.javaClass.simpleName + tag)
    }

    /**
     * 拉某个榜单的前 N 部。
     *
     * [pageStart] 是给手机首页「下拉刷新换一批」用的：豆瓣这个接口本来就是分页的，
     * 同一个标签往下翻 10 条就是另一批片，比换标签更稳（换标签有的组合是空的）。
     */
    fun hotItems(
        type: String,
        tag: String = "热门",
        limit: Int = 20,
        timeoutSec: Long = 3,
        pageStart: Int = 0,
        sort: String = "recommend"
    ): List<DoubanItem> = hotItemsDiag(
        type, tag, limit, timeoutSec, log = false, pageStart = pageStart, sort = sort
    ).first

    /**
     * 豆瓣榜单接口的备用入口：移动端 rexxar 的「片单」接口。
     *
     * 2026-11-14 实测发现主的 `j/search_subjects` 在很多网络上已经**半死**：
     * TCP 连得上、TLS 握手 0.1 秒就完成，但 HTTP 请求发出去没有任何回包，
     * 一直挂到 callTimeout（表现为 `InterruptedIOException timeout`，不是 403）。
     * 同一时刻 `movie.douban.com/j/new_search_subjects` 能回 200 但慢到 7 秒，
     * 而 `m.douban.com/rexxar/api/v2/subject_collection/{id}/items` 稳定 0.2~0.4 秒。
     *
     * 所以改成「先 rexxar，失败再退回原接口」：
     *  - 支持 start/count 真分页（首页「换一批」不再依赖 page_start 回空）；
     *  - 带评分（rating.value），「高分优先」可以在本地排；
     *  - 每条都带封面、年份、地区。
     *
     * 只有下面这张表里列出的组合才走 rexxar（都是实测有数据的片单），
     * 其余标签（华语/欧美/韩国/剧情……）仍然走原接口，行为不变。
     */
    private fun collectionOf(type: String, tag: String): String? = when ("$type/$tag") {
        "movie/热门" -> "movie_hot"
        "movie/最新" -> "movie_showing"
        "movie/豆瓣高分" -> "movie_top250"
        "tv/热门" -> "tv_hot"
        "tv/综艺" -> "tv_variety_show"
        "tv/动漫" -> "tv_animation"
        "tv/日本动画" -> "tv_animation"
        "tv/国产剧" -> "tv_domestic"
        "tv/美剧" -> "tv_american"
        "tv/韩剧" -> "tv_korean"
        "tv/日剧" -> "tv_japanese"
        "tv/纪录片" -> "tv_documentary"
        else -> null
    }

    /** 移动端 UA：rexxar 是 App 内嵌页面在用的接口，配桌面 UA 更容易被风控 */
    private const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"

    /**
     * 从片单条目里挖出封面地址。
     *
     * 豆瓣这套接口同一个 `subject_collection_items` 里字段是不统一的：
     *  - 电影：`cover: {url, width, height}`（有的还带 `cover_url` 字符串）
     *  - 剧集 / 综艺 / 动画：`pic: {large, normal}` —— 是**对象**，没有 cover
     *  - 老接口 `j/search_subjects`：`cover` 就是字符串
     *
     * 以前统一 `optString("pic")`，碰到对象会拿到整段 JSON 文本，Coil 加载不了，
     * 表现就是「榜单有了，但很多没有图片」，而且只有电影那排正常。
     *
     * 最后兜到 `photos[0]`（剧照）：新剧还没出正式海报时豆瓣给的就是这个。
     */
    private fun coverOf(o: JSONObject): String {
        o.optJSONObject("cover")?.optString("url").orEmpty().asPicUrl()
            .let { if (it.isNotEmpty()) return it }
        o.optJSONObject("pic")?.let { p ->
            for (k in PIC_SIZES) {
                val u = p.optString(k).asPicUrl()
                if (u.isNotEmpty()) return u
            }
        }
        for (k in listOf("cover_url", "pic", "cover")) {
            val u = picTextOf(o.optString(k))
            if (u.isNotEmpty()) return u
        }
        val photos = o.optJSONArray("photos")
        if (photos != null) {
            for (i in 0 until minOf(photos.length(), 3)) {
                val u = photos.optString(i).asPicUrl()
                if (u.isNotEmpty()) return u
            }
        }
        return ""
    }

    /**
     * 字段可能是字符串，也可能是被别人 toString 过的 JSON 文本。
     *
     * 后者来自旧版本的落盘缓存（2.8.6 之前把 `pic` 对象写成了 `{"large":...}`）。
     * 这种脏数据不清掉的话，老用户升级上来首页还是灰的 —— 缓存 20 分钟才过期，
     * 用户根本不会等。这里顺手解析一次，脏数据自然被治成正常地址。
     */
    private fun picTextOf(s: String): String {
        val t = s.trim()
        if (!t.startsWith("{")) return t.asPicUrl()
        val o = runCatching { JSONObject(t) }.getOrNull() ?: return ""
        o.optString("url").asPicUrl().let { if (it.isNotEmpty()) return it }
        for (k in PIC_SIZES) {
            val u = o.optString(k).asPicUrl()
            if (u.isNotEmpty()) return u
        }
        return ""
    }

    /** 取封面时优先大图：同一张海报 large 约 400px，normal 只有 100px，排到卡片上会糊 */
    private val PIC_SIZES = listOf("large", "normal", "small")

    /**
     * 走 rexxar 片单接口拉一批。返回空 = 这个片单拉不到（调用方自动退回原接口）。
     *
     * [sort] 进不来 rexxar 的参数里，所以「高分优先」在本地按评分重排 ——
     * 片单本身是豆瓣排好的，重排只在用户明确选了排序时做。
     */
    private fun hotItemsRexxar(
        collection: String,
        limit: Int,
        timeoutSec: Long,
        pageStart: Int,
        sort: String
    ): Pair<List<DoubanItem>, String> {
        val url = "https://m.douban.com/rexxar/api/v2/subject_collection/$collection/items" +
                "?start=$pageStart&count=$limit"
        val (json, why) = fetchJson(
            url,
            timeoutSec,
            referer = "https://m.douban.com/subject_collection/$collection",
            ua = MOBILE_UA
        )
        if (json == null) return emptyList<DoubanItem>() to why
        return try {
            val arr = JSONObject(json).getJSONArray("subject_collection_items")
            var list = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val rating = o.optJSONObject("rating")?.optDouble("value", 0.0) ?: 0.0
                DoubanItem(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    rate = if (rating > 0) String.format("%.1f", rating) else "",
                    cover = coverOf(o),
                    // 片单条目自带 type（movie/tv），留着比用请求参数瞎猜准
                    type = o.optString("type")
                )
            }.filter { it.title.isNotBlank() }
            if (sort == "rank") list = list.sortedByDescending { it.rate.toDoubleOrNull() ?: 0.0 }
            list to ""
        } catch (e: Throwable) {
            emptyList<DoubanItem>() to "rexxar 解析失败"
        }
    }

    /** 同 [hotItems]，但把失败原因一并带出来，供 [hotAll] 汇总写日志 */
    private fun hotItemsDiag(
        type: String,
        tag: String,
        limit: Int,
        timeoutSec: Long,
        log: Boolean = true,
        pageStart: Int = 0,
        sort: String = "recommend"
    ): Pair<List<DoubanItem>, String> {
        // 熔断期内不发请求：直接当「空」，调用方会走缓存/内置快照/采集站兜底
        if (DoubanCircuit.isDead()) return emptyList<DoubanItem>() to "熔断"
        val started0 = android.os.SystemClock.elapsedRealtime()
        // 先试移动端片单接口（快且支持真分页），不通再退回原接口
        val collection = collectionOf(type, tag)
        if (collection != null) {
            val (list, why) = hotItemsRexxar(collection, limit, timeoutSec, pageStart, sort)
            if (list.isNotEmpty()) {
                DoubanCircuit.onSuccess()
                if (log) {
                    DebugLog.log(
                        "豆瓣 $type/$tag ${list.size} 条 " +
                                "${android.os.SystemClock.elapsedRealtime() - started0}ms（$collection）"
                    )
                }
                return stamp(list, type, tag) to ""
            }
            if (log) DebugLog.log("豆瓣 $type/$tag 片单接口失败：$why，改试原接口")
        }
        // 老接口在冷却期：直接当它不可用，别再花 3 秒验证一次
        if (System.currentTimeMillis() - legacyDeadAt < LEGACY_COOLDOWN_MS) {
            return emptyList<DoubanItem>() to "老接口冷却中"
        }
        val encodedTag = URLEncoder.encode(tag, "UTF-8")
        val url = "https://movie.douban.com/j/search_subjects" +
                "?type=$type&tag=$encodedTag&sort=$sort&page_limit=$limit&page_start=$pageStart"
        val started = android.os.SystemClock.elapsedRealtime()
        /*
         * 老接口的超时压到 3 秒。
         *
         * 走到这里说明移动端片单接口刚刚已经失败过一次了 —— 这时候再给老接口
         * 一次 5 秒的完整等待，单排最坏就是 10 秒（首页四排并发也一样是 10 秒）。
         * 而 `movie.douban.com` 在部分出口是**静默丢包**（TLS 握手成功、HTTP 零回包），
         * 等它基本等于白等：3 秒回不来的，30 秒也回不来。
         */
        val (json, why) = fetchJson(url, timeoutSec.coerceAtMost(3))
        if (json == null) {
            // 只有网络层失败才算「豆瓣不可达」；JSON 解析失败说明其实通了，不该熔断
            legacyDeadAt = System.currentTimeMillis()
            DoubanCircuit.onFail(why)
            if (log) DebugLog.log("豆瓣 $type/$tag 失败：$why")
            return emptyList<DoubanItem>() to why
        }
        legacyDeadAt = 0L
        DoubanCircuit.onSuccess()
        return try {
            val arr = JSONObject(json).getJSONArray("subjects")
            val list = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DoubanItem(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    rate = o.optString("rate"),
                    cover = coverOf(o)
                )
            }.filter { it.title.isNotBlank() }
            if (log) {
                DebugLog.log(
                    "豆瓣 $type/$tag ${list.size} 条 ${android.os.SystemClock.elapsedRealtime() - started}ms"
                )
            }
            // 老接口的条目里没有 type，只能按请求参数补
            stamp(list, type, tag) to ""
        } catch (e: Throwable) {
            if (log) DebugLog.log("豆瓣 $type/$tag 解析失败：${e.javaClass.simpleName}")
            emptyList<DoubanItem>() to "解析失败"
        }
    }

    /**
     * 给条目补上「类型 + 榜单标签」。
     *
     * 片单接口的电影条目自带 type，剧集/综艺/动画也带（都是 tv），但**不知道
     * 它来自哪个榜** —— 而兜底时要靠标签把「综艺」和「动漫」分开。
     * 老接口的条目连 type 都没有。所以一律用请求时的 type/tag 兜底，
     * 条目自带的 type 优先（更准）。
     */
    private fun stamp(list: List<DoubanItem>, type: String, tag: String): List<DoubanItem> =
        list.map { it.copy(type = it.type.ifBlank { type }, tag = it.tag.ifBlank { tag }) }

    /**
     * 首屏四个榜单并发请求，各自使用真实网络时限，按原顺序合并去重。
     *
     * 超时 6 秒：四个请求本来就是并发的，最坏也就多等几秒；而 2~5 秒在很多盒子上
     * 连 DNS 解析 + TLS 握手都走不完 —— 一起超时，推荐页整页退化成采集站的
     * 「最新更新」（角标变成「更新至第 26 集」），看起来就完全不像豆瓣热榜了。
     *
     * @param interleave 是否把四个榜**交错**合并（电影/剧/综艺/动漫轮着取）。
     *   手机首页四排里，「豆瓣热榜」和「电影热播」是两排并列的：顺序合并时
     *   `movie/热门` 那 18 部排在池子最前面，热榜前 10 部就是电影热播前 10 部，
     *   两排一模一样（用户 2026-11-10 报的就是这个）。交错后热榜变成混合榜，
     *   跟单类榜重合度降到 1/4 以下。TV 端推荐页是一整排混着看的，默认不交错，
     *   保持原来的观感不变。
     */
    suspend fun hotAll(interleave: Boolean = false, timeoutSec: Long = 6): List<DoubanItem> = coroutineScope {
        // 熔断中：不排队、不超时，立刻返回空 —— 上层会拿落盘缓存/内置快照，首页照样有东西
        if (DoubanCircuit.isDead()) {
            DebugLog.log("豆瓣已熔断，跳过榜单请求（还剩 ${DoubanCircuit.leftSec()} 秒）")
            return@coroutineScope emptyList()
        }
        val specs = listOf(
            Triple("movie", "热门", 18),
            Triple("tv", "热门", 14),
            Triple("tv", "综艺", 8),
            Triple("tv", "动漫", 8)
        )
        val jobs = specs.map { (type, tag, limit) ->
            async(Dispatchers.IO) { hotItemsDiag(type, tag, limit, timeoutSec = timeoutSec) }
        }
        val parts = jobs.map { it.await() }
        val merged = if (interleave) interleaveByTitle(parts.map { it.first })
        else parts.flatMap { it.first }.distinctBy { it.title }
        // 汇总一行：哪一路挂了、挂在哪一步，日志里直接能读
        if (merged.isEmpty()) {
            val detail = specs.indices.joinToString("；") { i ->
                val (t, tag, _) = specs[i]
                "$t/$tag ${parts[i].second.ifBlank { "空" }}"
            }
            DebugLog.log("豆瓣榜单全空：$detail")
        }
        if (merged.isNotEmpty()) HotCache.save(merged)
        merged
    }

    /**
     * 四个榜轮着取：第 1 部电影、第 1 部剧、第 1 部综艺、第 1 部动漫、
     * 第 2 部电影……按片名去重。
     *
     * 这样切出来的前 10 部天然是「什么都有」的混合热榜，而不是一整排电影。
     */
    private fun interleaveByTitle(lists: List<List<DoubanItem>>): List<DoubanItem> {
        val out = ArrayList<DoubanItem>()
        val seen = HashSet<String>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) {
            for (list in lists) {
                val it = list.getOrNull(i) ?: continue
                if (it.title.isBlank()) continue
                if (seen.add(it.title)) out.add(it)
            }
        }
        return out
    }

    /** 上次成功拉到的豆瓣榜单；从没成功过就是空列表 */
    fun cachedHot(): List<DoubanItem> = HotCache.load()

    /**
     * 上次成功写入缓存的时间戳（毫秒），从没成功过就是 0。
     *
     * 搜索页靠它判断「这份缓存还算不算新」：以前的逻辑是**每次**进搜索页都重新拉一遍
     * 四个豆瓣榜单，弱网下光等它就要十几秒，用户看到的就是一个转不停的圈。
     */
    fun cachedHotTime(): Long = HotCache.time()

    /**
     * 打包在 APK 里的榜单快照（`res/raw/douban_seed.json`，60 条）。
     *
     * 这是最后一道保险：设备一次都没成功连上豆瓣时（DNS 被劫持、运营商挡了、
     * 盒子根本没通外网），推荐页至少还能显示真实的豆瓣榜单，而不是采集站的
     * 「更新至第 26 集」。快照内容就是豆瓣四个榜单本身，评分和海报都是真的，
     * 点开一样按片名去采集站找源，只是片单可能比线上旧几天。
     *
     * 2.8.8 起快照带 `type`/`tag`（电影 20 / 剧集 16 / 综艺 12 / 动漫 12），
     * 并且按四类**交错**排列：首页三排和分类页四个大类都能从它切出内容，
     * 热榜那排也不会退化成清一色电影。
     *
     * 线上只要成功过一次，[cachedHot] 的落盘缓存就会盖在它前面，快照只负责兜底。
     */
    fun seedHot(): List<DoubanItem> {
        val ctx = app ?: return emptyList()
        return runCatching {
            val raw = ctx.resources.openRawResource(R.raw.douban_seed)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseArray(raw)
        }.getOrDefault(emptyList())
    }

    /**
     * 分类页四个大类 → 片单取值的映射。
     *
     * nav 的写法跟 [sourceBrowseFallback] 那套对齐，调用方只传界面上的大类名，
     * 不必自己记住「综艺和动漫都是 tv、只能靠标签区分」这件事。
     */
    fun offlineForNav(nav: String, limit: Int = 20): List<DoubanItem> = when (nav) {
        "热门电影" -> offlineByTags("movie", listOf("热门", "最新", "豆瓣高分"), limit)
        "热门电视" -> offlineByTags("tv", listOf("热门", "国产剧", "美剧"), limit)
        "热门综艺" -> offlineByTags("tv", listOf("综艺"), limit)
        "热门动漫" -> offlineByTags("tv", listOf("日本动画", "动漫", "动画"), limit)
        else -> emptyList()
    }

    /**
     * 豆瓣整站不可达时，从「落盘缓存 → 内置快照」里按大类切出一屏。
     *
     * 之前的兜底只有一条线：热榜那排吃整份缓存/快照，另外三排和分类页直接退采集站。
     * 一台没导入点播源的手机（只用直播的用户很常见）碰上豆瓣被挡，
     * 首页就只剩一排、分类页一句「豆瓣暂时没有响应」—— 看起来就是整个版本坏了。
     *
     * 顺序是「精确标签 → 同类型 → 有多少给多少」：综艺和动漫在豆瓣都是 tv，
     * 只有标签能把它们分开；标签不够时退到整类，总比空屏强。
     */
    fun offlineByTags(type: String, tags: List<String>, limit: Int = 14): List<DoubanItem> {
        val cached = cachedHot()
        // 2.8.8 之前写进缓存的条目没有 type/tag，根本切不了大类 ——
        // 这种时候直接换内置快照（它是按四类重建过的），别拿废数据硬凑
        val pool = cached.takeIf { list -> list.any { it.type.isNotBlank() } } ?: seedHot()
        if (pool.isEmpty()) return emptyList()
        val sameType = pool.filter { it.type == type }
        val byTag = sameType.filter { it.tag in tags }
        val picked = when {
            byTag.size >= OFFLINE_MIN -> byTag
            sameType.size >= OFFLINE_MIN -> sameType
            byTag.isNotEmpty() -> byTag
            else -> return emptyList()
        }
        return picked.distinctBy { it.title }.take(limit)
    }

    /** 一屏至少这么多条才算「能用」；更少就别硬凑，让上层去试采集站 */
    private const val OFFLINE_MIN = 6

    /** 缓存和快照是同一个数组格式，解析收在一处 */
    private fun parseArray(raw: String): List<DoubanItem> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title")
            if (title.isBlank()) null else DoubanItem(
                id = o.optString("id"),
                title = title,
                rate = o.optString("rate"),
                cover = coverOf(o),
                // 2.8.8 之前写进缓存/快照的条目没有这两个字段，读出来是空串，
                // 兜底时按「类型未知」处理，不会污染分类
                type = o.optString("type"),
                tag = o.optString("tag")
            )
        }
    }.getOrDefault(emptyList())

    /**
     * 豆瓣榜单落盘缓存。
     *
     * 为什么要它：`hotAll()` 是"四路并发、谁回来算谁"，任何一路超时都只是少几条，
     * 但四路全挂（网络刚连上、DNS 没热、豆瓣临时限流）时 [buildRecommend] 会退回
     * 采集站的「最新更新」—— 推荐页一下子从豆瓣热榜变成「更新至第 xx 集」，
     * 用户看到的就是"推荐页怎么不是豆瓣了"。
     *
     * 存一份上次成功的 40 来条当底：网络没拿到先顶上，下次刷新成功再覆盖。
     * 数据量很小（4 个字段 × 40 条），SharedPreferences 足够。
     */
    private object HotCache {
        private const val SP = "libretv_douban_hot"
        private const val KEY_ITEMS = "items"
        private const val KEY_TIME = "time"

        fun save(items: List<DoubanItem>) {
            val ctx = app ?: return
            runCatching {
                val arr = JSONArray()
                items.forEach { d ->
                    arr.put(JSONObject().apply {
                        put("id", d.id)
                        put("title", d.title)
                        put("rate", d.rate)
                        put("cover", d.cover)
                        // 有这两个字段，豆瓣挂了以后首页三排/分类页才能按大类切
                        put("type", d.type)
                        put("tag", d.tag)
                    })
                }
                ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                    .putString(KEY_ITEMS, arr.toString())
                    .putLong(KEY_TIME, System.currentTimeMillis())
                    .apply()
            }
        }

        fun load(): List<DoubanItem> {
            val ctx = app ?: return emptyList()
            val raw = runCatching {
                ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
                    .getString(KEY_ITEMS, null)
            }.getOrNull() ?: return emptyList()
            return parseArray(raw)
        }

        fun time(): Long {
            val ctx = app ?: return 0L
            return runCatching {
                ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).getLong(KEY_TIME, 0L)
            }.getOrDefault(0L)
        }
    }

    /** 只取片名(给搜索页热搜用) */
    suspend fun hotTitles(): List<String> = hotAll().map { it.title }

    // ==================== 搜索页热搜池 ====================
    /*
     * 搜索页要「换一批」，光靠 hotAll() 那 40 多个片名翻不了两页。
     * 这里并发抓多个分类凑一个大池子（约 80~120 条），落盘缓存，
     * 下次进搜索页直接铺满，网络回来再静默替换。
     *
     * 超时压到 4 秒：热搜是「有没有都行」的装饰性数据，豆瓣连不上时
     * 不能让整页干等 —— 用户看到的是键盘好了、右边一片空白。
     */
    private fun hotItemFast(type: String, tag: String, limit: Int): List<DoubanItem> {
        /*
         * 先走移动端片单接口。
         *
         * 这个函数是搜索页热搜池唯一的数据源，一次并发 8 路。以前它直连老接口
         * `movie.douban.com/j/search_subjects` —— 而实测（2026-11-14）该接口对
         * 部分出口是**静默丢包**（TLS 握手成功、HTTP 零回包），8 路各自挂满 4 秒，
         * 用户看到的就是「热搜第一次要等三四秒才出来」。而同一时刻片单接口 0.3 秒就回。
         *
         * hotPool 的 8 个规格在 [collectionOf] 里全都有对应片单，网络正常时
         * 一次都不会走到下面的老接口。
         */
        val collection = collectionOf(type, tag)
        if (collection != null) {
            val (fast, _) = hotItemsRexxar(
                collection, limit, timeoutSec = 3, pageStart = 0, sort = "recommend"
            )
            if (fast.isNotEmpty()) return stamp(fast, type, tag)
        }
        // 老接口在冷却期（刚才失败过）：别再花 3 秒验证一次
        if (System.currentTimeMillis() - legacyDeadAt < LEGACY_COOLDOWN_MS) return emptyList()
        val encodedTag = URLEncoder.encode(tag, "UTF-8")
        val url = "https://movie.douban.com/j/search_subjects" +
                "?type=$type&tag=$encodedTag&sort=recommend&page_limit=$limit&page_start=0"
        val (json, _) = fetchJson(url, 3)
        if (json == null) {
            legacyDeadAt = System.currentTimeMillis()
            return emptyList()
        }
        return runCatching {
            val arr = JSONObject(json).getJSONArray("subjects")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                DoubanItem(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    rate = o.optString("rate"),
                    cover = coverOf(o)
                )
            }.filter { it.title.isNotBlank() }.let { stamp(it, type, tag) }
        }.getOrDefault(emptyList())
    }

    /** 热搜池：并行 8 路，单路 4 秒超时，哪路回来算哪路 */
    suspend fun hotPool(): List<String> = coroutineScope {
        val specs = listOf(
            "movie" to "热门",
            "tv" to "热门",
            "movie" to "最新",
            "movie" to "豆瓣高分",
            "tv" to "国产剧",
            "tv" to "美剧",
            "tv" to "综艺",
            "tv" to "动漫"
        )
        val jobs = specs.map { (t, tag) ->
            async(Dispatchers.IO) { runCatching { hotItemFast(t, tag, 30) }.getOrDefault(emptyList()) }
        }
        val seen = HashSet<String>()
        val out = mutableListOf<String>()
        jobs.forEach { job ->
            runCatching { job.await() }.getOrNull()?.forEach { item ->
                if (seen.add(item.title)) out.add(item.title)
            }
        }
        out
    }
}

/**
 * 分类页的豆瓣规格：导航项 → 二级标签 → 实际请求 → 排序参数。
 *
 * 单独拎出来是因为这三件事以前在三处各写一份（TV 筛选面板、手机分类页、首页快捷入口），
 * 改一个忘了另一个，就会出现「电视上能选出片、手机上点了空白」。
 *
 * 表里的标签全是**实测有数据**的（2026-11-11/12 逐条打过接口）：
 * `movie` + 热门/最新/豆瓣高分/华语/欧美/韩国/日本/剧情/动画/纪录片/冷门佳片/短片、
 * `tv` + 热门/国产剧/美剧/英剧/韩剧/日剧/港剧/纪录片 都能回 20 条；
 * 「动作」「喜剧」「科幻」「恐怖」「动漫」这类纯类型词只回 0~3 条，一个都没往里放。
 */
object DoubanCategory {

    /** 一路请求：豆瓣的 type + tag 组合 */
    data class Spec(val type: String, val tag: String)

    /** 分类页的四个导航项（和 HomeScreen 的 NAV_ITEMS 里那四个名字一致） */
    val NAVS = listOf("热门电影", "热门电视", "热门动漫", "热门综艺")

    fun isNav(nav: String): Boolean = nav in NAVS

    /** 默认拉哪几路。动漫要拼两路：电影动画（剧场版）+ 番剧 */
    fun defaultSpecs(nav: String): List<Spec> = when (nav) {
        "热门电影" -> listOf(Spec("movie", "热门"))
        "热门电视" -> listOf(Spec("tv", "热门"))
        "热门动漫" -> listOf(Spec("movie", "动画"), Spec("tv", "日本动画"))
        "热门综艺" -> listOf(Spec("tv", "综艺"))
        else -> emptyList()
    }

    /** 二级标签。别往里加"动作""喜剧"这种豆瓣不认的纯类型词。 */
    fun tags(nav: String): List<String> = when (nav) {
        "热门电影" -> listOf(
            "热门", "最新", "豆瓣高分", "华语", "欧美", "韩国", "日本",
            "剧情", "动画", "纪录片", "冷门佳片", "短片"
        )
        "热门电视" -> listOf("热门", "国产剧", "美剧", "英剧", "韩剧", "日剧", "港剧", "纪录片")
        "热门动漫" -> listOf("日本动画", "动画")
        "热门综艺" -> listOf("综艺")
        else -> emptyList()
    }

    /** 排序项（界面上显示的三个） */
    val ORDERS = listOf("近期热度", "首播时间", "高分优先")

    /**
     * 选了某个二级标签之后实际要发的请求。
     *
     * 动漫是特例：两个标签各自对应一路，选了哪个就只发哪一路，
     * 不能还挂着另一路（否则「只看剧场版」里会混进番剧）。
     */
    fun specsOf(nav: String, tag: String): List<Spec> = when {
        tag.isBlank() -> defaultSpecs(nav)
        nav == "热门动漫" -> when (tag) {
            "日本动画" -> listOf(Spec("tv", "日本动画"))
            "动画" -> listOf(Spec("movie", "动画"))
            else -> defaultSpecs(nav)
        }
        // 电影大类走 movie，其余（电视/综艺/动漫的兜底）走 tv
        else -> listOf(Spec(if (nav == "热门电影") "movie" else "tv", tag))
    }

    /** 排序项 → 豆瓣 sort 参数（只有这三个，实测都能用） */
    fun sortOf(order: String): String = when (order) {
        "首播时间" -> "time"
        "高分优先" -> "rank"
        else -> "recommend"
    }

    /**
     * 拉一页分类内容。
     *
     * 多路（动漫）并发，回来按顺序合并去重 —— 任何一路挂了都只当那一路没内容，
     * 不影响另一路（豆瓣偶尔会对单个 tag 限流）。
     */
    suspend fun load(
        nav: String,
        tag: String,
        order: String,
        limit: Int = 20,
        pageStart: Int = 0
    ): List<DoubanItem> = coroutineScope {
        val specs = specsOf(nav, tag)
        if (specs.isEmpty()) return@coroutineScope emptyList()
        val sort = sortOf(order)
        val parts = specs.map { s ->
            async(Dispatchers.IO) {
                runCatching {
                    DoubanApi.hotItems(
                        s.type, s.tag,
                        limit = limit,
                        // 8 秒太长：豆瓣不通的时候（限流、运营商挡），
                        // 用户要对着「正在加载豆瓣片单…」干等 8 秒才看到错误页。
                        // 正常 200~500ms 就回来了，3 秒足够慢网用 ——
                        // 冷启动这一页已经有落盘快照/内置快照顶着，网络只是「换新」。
                        timeoutSec = 3,
                        pageStart = pageStart,
                        sort = sort
                    )
                }.getOrDefault(emptyList())
            }
        }.map { it.await() }
        parts.flatten().distinctBy { it.title }
    }
}
