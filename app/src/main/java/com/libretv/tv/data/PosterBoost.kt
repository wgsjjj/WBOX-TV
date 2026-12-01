package com.libretv.tv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 海报补全：列表里没图的条目，按片名/片源补一张能看的图。
 *
 * 为什么要有这个东西：
 *  - 采集站的列表接口经常**只给片名不给海报**，但同一站的详情接口里 vod_pic 是全的；
 *  - 采集站的海报放在站主自己那台机器上，没 CDN，一张图 2~5 秒很常见；
 *  - 豆瓣图床实测 227KB 只要 60ms，快的不是一点。
 *
 * 所以按「先便宜、后准确」三级来补：
 *
 *  ① **本地榜单池**（零请求）：首页/搜索页那份豆瓣热榜本来就带海报，
 *     片名对得上就直接用，热播剧和院线片大多在这一步就出图。
 *  ② **采集站详情接口**（`ac=videolist&ids=`）：同源、100% 对得上片，
 *     代价是多一次请求 —— 但 [VodApi.detail] 自己有缓存，
 *     用户点进详情页时正好命中，等于把详情页也预热了。
 *  ③ **豆瓣搜索接口**（兜底）：`m.douban.com/rexxar/api/v2/search/subjects`。
 *
 * 关于第 ③ 级的两条实测结论（2026-11-14）：
 *  - 老接口 `movie.douban.com/j/subject_suggest` 现在对匿名请求**直接返回 `[]`**
 *    （HTTP 200，body 两个字节），不是超时也不是 403 ——
 *    搜索页从 2.8.6 起一张海报都补不上，就是它。
 *  - 新接口 `search/subjects` 能返回 `subjects.items[].target`（含 title / cover_url / uri），
 *    但**连续请求十几次后会 403 `need_login`**。所以这一级串行执行（并发 1），
 *    吃到两个 403 就软熔断 5 分钟，绝不因为它拖慢前两级。
 *
 * 另外 cover_url 是带签名的 CDN 地址（`qnmob3-sign.doubanio.com/...?sa_cv=`），
 * 会过期。落盘前统一重建成长期有效的经典地址：
 *   `img3.doubanio.com/view/photo/m_ratio_poster/public/p<id>.jpg`
 */
object PosterBoost {

    /** 移动端 UA：rexxar 是手机 App 的接口，桌面 UA 容易吃到空结果 */
    private const val UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"

    private const val PREFS = "libretv_poster"
    private const val PREFIX = "p_"
    /** 磁盘缓存最多留这么多条，超了就整体清空重来（每条约 100 字节，不值得做 LRU） */
    private const val MAX_DISK = 800

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    /** 采集站详情：同时最多问 3 个站，别把站主打挂了 */
    private val detailGate = Semaphore(3)

    /** 豆瓣搜索：必须串行，并发一高立刻 403 */
    private val doubanGate = Semaphore(1)

    private val memo = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 400
    }

    /** 本地榜单池（落盘缓存 + 内置快照）的片名→海报索引，省掉一整轮网络请求 */
    @Volatile
    private var boardPool: Map<String, String>? = null

    @Volatile
    private var boardPoolAt = 0L

    /** 豆瓣搜索被判定「要登录」之后，这段时间内不再尝试 */
    @Volatile
    private var doubanDeadUntil = 0L

    @Volatile
    private var doubanFails = 0

    @Volatile
    private var prefs: android.content.SharedPreferences? = null

    /** 冷启动就把磁盘缓存挂上，首页第一屏不用等 */
    fun attach(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    /**
     * 给一条列表数据找封面。找不到返回 null，调用方保留原来的占位。
     */
    suspend fun resolve(item: VodItem): String? {
        val key = item.name.trim()
        if (key.length < 2) return null

        synchronized(memo) { memo[key] }?.let { return it.ifBlank { null } }
        prefs?.getString(PREFIX + key, null)?.let { cached ->
            synchronized(memo) { memo[key] = cached }
            return cached.ifBlank { null }
        }

        // ① 本地榜单池：热播剧基本都在里面，零请求零等待
        val local = withContext(Dispatchers.IO) { fromBoard(key) }
        if (local != null) return remember(key, local)

        // ② 采集站详情：同源，最准
        val bySource = fromSource(item)
        if (bySource != null) return remember(key, bySource)

        // ③ 豆瓣搜索兜底
        val fromDouban = fromDouban(key)
        if (fromDouban != null) return remember(key, fromDouban)

        // 都没找到就不落缓存：下次搜索（或网络好了）还要能再试
        return null
    }

    private fun remember(key: String, url: String): String {
        synchronized(memo) { memo[key] = url }
        runCatching {
            val p = prefs ?: return@runCatching
            if (p.all.size > MAX_DISK) p.edit().clear().apply()
            p.edit().putString(PREFIX + key, url).apply()
        }
        return url
    }

    // ---------------------------------------------------------------- ① 本地榜单

    private fun fromBoard(name: String): String? =
        boardIndex()?.get(norm(name))?.takeIf { it.isNotBlank() }

    /**
     * 榜单索引。5 分钟重建一次：榜单本身一天也变不了几次，
     * 没必要每次搜索都重新拼一遍 Map。
     */
    private fun boardIndex(): Map<String, String>? {
        val now = System.currentTimeMillis()
        boardPool?.let { if (now - boardPoolAt < 5 * 60_000L) return it }
        val built = runCatching {
            (DoubanApi.cachedHot() + DoubanApi.seedHot())
                .filter { it.title.length >= 2 && it.cover.isNotBlank() }
                .associateBy { norm(it.title) }
                .mapValues { posterUrl(it.value.cover) }
                .filterValues { it.isNotBlank() }
        }.getOrNull() ?: return boardPool
        boardPool = built
        boardPoolAt = now
        return built
    }

    // ---------------------------------------------------------------- ② 采集站详情

    /**
     * 问采集站要详情，从 `vod_pic` 拿封面。
     *
     * 列表接口不给图、详情接口给图，是采集站的通病（用户 2026-11-14 的反馈：
     * 「搜索结果没图，但点进详情页有图」）。同源拿到的图不会配错片。
     */
    private suspend fun fromSource(item: VodItem): String? {
        if (item.sourceApi.isBlank() || item.vodId.isBlank()) return null
        return withTimeoutOrNull(8_000) {
            detailGate.withPermit {
                withContext(Dispatchers.IO) {
                    runCatching {
                        VodApi.detail(item.sourceApi, item.vodId, timeoutSec = 6)?.pic
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                }
            }
        }
    }

    // ---------------------------------------------------------------- ③ 豆瓣搜索

    /**
     * 豆瓣搜索。熔断期内直接返回 null，一个请求都不发。
     *
     * 这个接口匿名能查，但**连续请求十几次后就 403 need_login**，
     * 所以：串行（[doubanGate] 并发 1）+ 连续两次失败熔断 5 分钟。
     * 它只是第 ③ 级，慢一点、偶尔不可用都不影响前两级。
     */
    private suspend fun fromDouban(name: String): String? {
        if (System.currentTimeMillis() < doubanDeadUntil) return null
        val (url, alive) = withTimeoutOrNull(4_000) {
            doubanGate.withPermit {
                withContext(Dispatchers.IO) {
                    runCatching { query(name) }.getOrDefault("" to false)
                }
            }
        } ?: return null
        if (!alive) {
            // 吃瘪（403 need_login / 空 body）：连续两次就停 5 分钟
            doubanFails++
            if (doubanFails >= 2) {
                doubanDeadUntil = System.currentTimeMillis() + 5 * 60_000L
                doubanFails = 0
            }
            return null
        }
        doubanFails = 0
        return url.ifBlank { null }
    }

    /**
     * @return 第一个值是封面地址（空 = 接口通了但没匹配到），
     *         第二个值 = 接口是否正常应答（false 表示被挡/失败，要计入熔断）。
     */
    private fun query(name: String): Pair<String, Boolean> {
        val url = "https://m.douban.com/rexxar/api/v2/search/subjects" +
                "?q=" + URLEncoder.encode(searchName(name), "UTF-8") + "&start=0&count=6"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", "https://m.douban.com/search/")
            .header("Accept", "application/json")
            .build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return "" to false
            val body = r.body?.string().orEmpty()
            if (body.isBlank()) return "" to false
            val items = JSONObject(body)
                .optJSONObject("subjects")
                ?.optJSONArray("items")
                ?: return "" to false
            return (pickPoster(items, name) ?: "") to true
        }
    }

    /**
     * 拿去豆瓣搜索的词。
     *
     * 采集站的片名爱带尾巴：「黑鸽 第1季」「黑帆 第1季」「XXX 国语」「XXX HD」。
     * 带着这些去豆瓣搜会跑偏 —— 实测搜「黑子的篮球 第1季」前四条全是主题曲专辑，
     * 而搜「黑子的篮球」第一条就是动画片。所以先把尾巴剥掉再查。
     */
    private fun searchName(name: String): String {
        val s = TAIL.replace(name, " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (s.length >= 2) s else name.trim()
    }

    /**
     * 从搜索结果里挑第一条对得上的。
     *
     * 只认电影/剧集（`uri` 形如 `douban://douban.com/movie/123` 或 `/tv/123`）：
     * 搜「黑冰」时书和唱片也会排前面，配成封面就闹笑话了。
     * 标题规范化后相等、或者包含且长度差 ≤4 才算对上（「空枪」和「空枪2」不认）。
     */
    private fun pickPoster(arr: JSONArray, name: String): String? {
        val n = norm(name)
        if (n.isBlank()) return null
        for (i in 0 until minOf(arr.length(), 6)) {
            val o = runCatching { arr.getJSONObject(i).getJSONObject("target") }.getOrNull() ?: continue
            val uri = o.optString("uri")
            if (uri.isNotBlank() && !uri.contains("/movie/") && !uri.contains("/tv/")) continue
            val t = norm(o.optString("title"))
            if (t.isBlank()) continue
            val ok = t == n ||
                    (t.contains(n) && t.length - n.length <= 4) ||
                    (n.contains(t) && n.length - t.length <= 4)
            if (!ok) continue
            val url = posterUrl(o.optString("cover_url"))
            if (url.isNotBlank()) return url
        }
        return null
    }

    // ---------------------------------------------------------------- 工具

    private val PIC_ID = Regex("""p\d+\.(?:jpg|jpeg|webp|png)""", RegexOption.IGNORE_CASE)

    /**
     * 把豆瓣给的封面地址统一成「长期有效」的那一种。
     *
     * rexxar 给的是签名 CDN 地址（`qnmob3-sign.doubanio.com/...?sa_cv=...`），
     * 签名带创建时间，落进磁盘缓存过几天就 403 —— 用户会看到「明明缓存了图却加载失败」。
     * 经典地址 `img3.doubanio.com/view/photo/m_ratio_poster/public/p<id>.jpg`
     * 不要签名、不会过期，实测 85KB / 78ms。从签名地址里能抠出 `p2625650550.jpg`。
     */
    private fun posterUrl(raw: String): String {
        if (raw.isBlank()) return ""
        PIC_ID.find(raw)?.value?.let { id ->
            return "https://img3.doubanio.com/view/photo/m_ratio_poster/public/$id"
        }
        if (!raw.startsWith("http")) return ""
        return raw.replace("/s_ratio_poster/", "/m_ratio_poster/")
    }

    /**
     * 片名尾巴：季/部/期、语言、清晰度、版本说明。
     * 采集站和豆瓣写法经常不一样（「第1季」vs「第一季」），剥掉之后才对得上。
     */
    private val TAIL = Regex(
        "(第[一二三四五六七八九十0-9]+[季部期]|国语版?|粤语版?|英语版?|中字版?|中文字幕|" +
                "高清版?|超清版?|蓝光|BD版?|HD版?|4K|2160P|1080P|720P|完整版|未删减版?|" +
                "抢先版|TC版?|HDTV|WEB-?DL|DVD版?)",
        RegexOption.IGNORE_CASE
    )

    /** 去空格、标点、各种括号和片名尾巴，只留可比的字；大小写不敏感 */
    private fun norm(s: String): String = TAIL.replace(s, "")
        .replace(Regex("[\\s\\p{Punct}·・：:、，,。.！!？?《》〈〉【】\\[\\]（）()「」\"'“”‘’]"), "")
        .lowercase()
}

/** 已经是豆瓣图床的地址：不用再补 */
private fun isDoubanPic(url: String): Boolean =
    url.contains("doubanio.com") || url.contains("douban.com")

/**
 * 给列表批量补封面，补到一张就回调一张。
 *
 * 只挑没图（或者图不是豆瓣图床）的条目，按片名去重，一次最多 [limit] 部 ——
 * 列表往下翻会再触发，不用一口气把上百部全查了。
 */
suspend fun boostPosters(
    items: List<VodItem>,
    limit: Int = 20,
    onBoost: (vodId: String, pic: String) -> Unit
) {
    val targets = items
        .asSequence()
        .filter { it.name.length >= 2 && !isDoubanPic(it.pic) }
        .distinctBy { it.name }
        // 先补一条图都没有的：有图的（哪怕慢）至少还能显示，空白格才是用户眼里的「坏了」
        .sortedBy { if (it.pic.isBlank()) 0 else 1 }
        .take(limit)
        .toList()
    if (targets.isEmpty()) return
    coroutineScope {
        targets.map { item ->
            async {
                val url = PosterBoost.resolve(item) ?: return@async
                onBoost(item.vodId, url)
            }
        }.awaitAll()
    }
}
