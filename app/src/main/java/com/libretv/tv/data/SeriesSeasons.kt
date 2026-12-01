package com.libretv.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 季数识别 + 「同一部剧的其他季」查找。
 *
 * 原来这套逻辑（[splitSeriesName] / [seriesSignature] / [seasonLabel]）写在
 * HomeScreen.kt 里、是 private 的，只有电视端详情页能用。手机端详情页因此完全没有
 * 「相关剧集」这一块 —— 用户在手机上看「余罪」只能看到进来时那一季，
 * 想换第二季得自己回搜索页再找一遍（2026-11-11 报的）。
 *
 * 现在统一挪到 data 层，电视和手机共用同一份判断，两边认出来的季号不会对不上。
 */

private val SEASON_CN = Regex("第\\s*([0-9]{1,2}|[一二三四五六七八九十]{1,3})\\s*[季部]")
private val SEASON_EN = Regex("(?i)\\bseason\\s*([0-9]{1,2})")
private val SEASON_S = Regex("(?i)(?:^|[\\s._\\-])s([0-9]{1,2})(?=$|[\\s._\\-])")

/** 系列指纹：主名去掉空白和标点再比，免得「死城 第三季」和「死城第三季」认成两部 */
private val SERIES_STRIP = Regex("""[\s\-—–_.·・:：,，、!！?？()（）\[\]【】《》"'“”]""")

/** 「第三季」里的中文数字 → 阿拉伯数字（够 1~99 用） */
private fun cnNumber(s: String): Int {
    if (s.isEmpty()) return 0
    s.toIntOrNull()?.let { return it }
    val digits = mapOf(
        '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10
    )
    // 只处理到「二十」「二十三」这种量级，电视剧季数再多也用不上
    val idx = s.indexOf('十')
    if (idx < 0) return digits[s[0]] ?: 0
    val high = if (idx == 0) 1 else digits[s[0]] ?: 0
    val low = if (idx == s.length - 1) 0 else digits[s[idx + 1]] ?: 0
    return high * 10 + low
}

/**
 * 片名拆成「系列主名 + 季号」。
 * 「行尸走肉：死城第三季」→ ("行尸走肉：死城", 3)
 * 「The Walking Dead S03」→ ("The Walking Dead", 3)
 * 认不出来（电影、年番之类）就返回 (原名, 0)。
 */
fun splitSeriesName(raw: String): Pair<String, Int> {
    var name = raw.trim()
    var season = 0
    SEASON_CN.findAll(name).lastOrNull()?.let { m ->
        season = cnNumber(m.groupValues[1])
        name = name.removeRange(m.range).toString()
    }
    if (season == 0) {
        SEASON_EN.findAll(name).lastOrNull()?.let { m ->
            season = m.groupValues[1].toIntOrNull() ?: 0
            name = name.removeRange(m.range).toString()
        }
    }
    if (season == 0) {
        SEASON_S.findAll(name).lastOrNull()?.let { m ->
            season = m.groupValues[1].toIntOrNull() ?: 0
            name = name.replace(m.value, " ")
        }
    }
    return name.trim() to season
}

/** 系列指纹：主名归一化 + 季号。「余罪 第二季」→ ("余罪", 2) */
fun seriesSignature(raw: String): Pair<String, Int> {
    val (base, season) = splitSeriesName(raw)
    return base.lowercase().replace(SERIES_STRIP, "") to season
}

/** 季号 → 按钮文字 */
fun seasonLabel(season: Int): String = when (season) {
    1 -> "第一季"
    2 -> "第二季"
    3 -> "第三季"
    4 -> "第四季"
    5 -> "第五季"
    6 -> "第六季"
    7 -> "第七季"
    8 -> "第八季"
    9 -> "第九季"
    10 -> "第十季"
    else -> "第${season}季"
}

/**
 * 找到「同一部剧的其他季」，按季号升序返回（**不含当前这一条**）。
 *
 * 采集站里每一季是独立条目、独立 vodId，片名只差一个「第X季」。
 * 拿剥掉季号的主名去所有源搜一遍，再把「系列指纹」相同的挑出来，就得到第一季/第二季…
 *
 * **必须跨源搜**：同一个源经常只有其中一季。只在 detail.sourceApi 里找的话，
 * 详情要是恰好从「只有第一季」的站点进来，就永远看不到第二季。
 * 同一季在多个源都有时只留一条，优先保留和当前详情同源的（切过去不用换源）。
 *
 * 返回空列表 = 这不是多季剧（电影、单季），或者搜索没回来 —— 调用方不显示这一块即可。
 */
suspend fun findRelatedSeasons(
    name: String,
    sourceApi: String,
    sources: List<VodSource>,
    perSourceMs: Long = 2_500,
    totalMs: Long = 4_500,
    /*
     * 边搜边给：每回来一个源就把当前能确定的季推一次。
     *
     * 这一排按钮只是详情页上的一块附加内容，却要等所有源里最慢的那个 ——
     * 用户看到的就是「上面都播上了，下面那排季按钮过几秒才冒出来」（2026-11-11 反馈）。
     * 有了这个回调，最快的源一回来就有东西可点，剩下的慢慢补。
     */
    onPartial: ((List<VodItem>) -> Unit)? = null
): List<VodItem> {
    val (baseName, _) = splitSeriesName(name)
    val sig = seriesSignature(name).first
    // 主名太短（一两个字）搜出来全是无关片，不放出来
    if (baseName.length < 2 || sig.length < 2) return emptyList()
    if (sources.isEmpty()) return emptyList()

    // 同一部片刚找过就直接给：详情↔播放来回、或者退出再进来，那一排是瞬出的
    val cacheKey = "$sig#${sources.size}"
    SeasonCache.get(cacheKey)?.let { return it }

    fun pick(items: List<VodItem>): List<VodItem> {
        val others = items.filter {
            // 「自己」两条一起比：跨源时别的站的 vodId 可能撞车，
            // 又因为这里只拿到片名，同名同源的就当自己
            !(it.sourceApi == sourceApi && it.name == name)
        }
        if (others.isEmpty()) return emptyList()
        // 第一档：系列主名完全一致 —— 这才是真正的「同一部剧的其它季」
        val exact = others.filter { seriesSignature(it.name).first == sig }
        val picked = if (exact.isNotEmpty()) exact else {
            // 第二档（兜底）：同系列但主名写法有出入时（「死亡之城」被写成「死城」），
            // 只收「带季号」的同前缀条目，免得把整片无关列表塞进来
            val head = baseName.split("：", ":", " - ", "（", "(").firstOrNull()?.trim().orEmpty()
            val headSig = seriesSignature(head).first
            if (headSig.length < 3) emptyList()
            else others.filter { item ->
                val (b, s) = seriesSignature(item.name)
                s > 0 && (b.startsWith(headSig) || headSig.startsWith(b))
            }
        }
        return picked
            // 先把同源的排前面，下面 distinct 时留下的就是它
            .sortedBy { if (it.sourceApi == sourceApi) 0 else 1 }
            // 同一季在好几个站都有：只留一条，按「主名 + 季号」去重
            .distinctBy { item ->
                val (b, s) = seriesSignature(item.name)
                "$b#$s"
            }
            .sortedBy { item -> seriesSignature(item.name).second.let { if (it == 0) 99 else it } }
            .take(12)
    }

    return withContext(Dispatchers.IO) {
        val outcome = searchAllSources(
            sources = sources,
            keyword = baseName,
            perSourceMs = perSourceMs,
            totalMs = totalMs,
            maxConcurrent = 6,
            withDetails = false,
            priorityApi = sourceApi,
            onProgress = if (onPartial == null) null else { partial ->
                val sofar = pick(partial)
                if (sofar.isNotEmpty()) onPartial(sofar)
            }
        )
        val result = pick(outcome.items)
        if (result.isNotEmpty()) SeasonCache.put(cacheKey, result)
        result
    }
}

/**
 * 「相关剧集」的内存缓存。
 *
 * 只活在进程里，不落盘：换源 / 加源之后结果可能变，所以 key 里带上源数量，
 * 并且 10 分钟自然过期。作用只有一个 —— 从播放页退回详情、或同一部片反复进出时，
 * 那一排「第一季/第二季」是瞬出的，不用再等一轮多源搜索。
 */
private object SeasonCache {
    private const val TTL_MS = 10 * 60_000L
    private const val MAX = 60
    private val map = object : LinkedHashMap<String, Pair<Long, List<VodItem>>>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Pair<Long, List<VodItem>>>?
        ) = size > MAX
    }

    fun get(key: String): List<VodItem>? {
        val hit = synchronized(map) { map[key] } ?: return null
        if (System.currentTimeMillis() - hit.first > TTL_MS) {
            synchronized(map) { map.remove(key) }
            return null
        }
        return hit.second
    }

    fun put(key: String, items: List<VodItem>) {
        synchronized(map) { map[key] = System.currentTimeMillis() to items }
    }
}
