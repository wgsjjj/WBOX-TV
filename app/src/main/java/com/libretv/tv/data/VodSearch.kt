package com.libretv.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * 多源并发搜索 —— TV 端和手机端共用同一套。
 *
 * 为什么必须多源：采集站之间片库不一样，A 站有「余罪」没有「余罪 第二季」，
 * B 站反过来。以前 TV 搜索只打「测速最快的那一个源」，用户搜「余罪」只出一条，
 * 而手机推送网页（走 [com.libretv.tv.PushServer] 的多源聚合）能出两条 —— 就是这个差别。
 */

/** 一轮多源搜索的结果 */
class MultiSearchOutcome(
    /** 已去重、已按相关度排好序的结果 */
    val items: List<VodItem>,
    /** 到点还没回来的源数量（用来区分「源没响应」和「真没有这部片」） */
    val timedOutSources: Int,
    /** 这一轮一共问了多少个源 */
    val totalSources: Int,
    /** 真正返回了数据的源数量 */
    val answeredSources: Int = 0
)

/**
 * 搜索结果去重键。
 *
 * **注意：这里必须保留「第X季」**。原来的实现复用了详情页的 [normalizeTitle]，
 * 那个函数会把「第X季」整段删掉 —— 于是「余罪」和「余罪 第二季」归一到同一个 key，
 * 后者在去重阶段就被扔了。手机上「搜不全」的真正原因就是这一行。
 * 详情页用它是为了「拿这个名字去匹配同一条」，搜索去重不能沿用那个语义。
 */
fun vodSearchKey(name: String): String = name
    .replace(Regex("[（(【\\[][^)）】\\]]*[)）】\\]]"), "")
    .replace(Regex("\\s+"), "")
    .trim()
    .lowercase()

/** 片名里的季号，认不出来算 0（电影/单季剧） */
private val SEASON_NO_CN = Regex("第\\s*([0-9]{1,2}|[一二三四五六七八九十]{1,3})\\s*[季部]")
private val SEASON_NO_EN = Regex("(?i)\\bseason\\s*([0-9]{1,2})")

private val CN_DIGITS = mapOf(
    '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
    '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10
)

private fun cnToInt(s: String): Int {
    s.toIntOrNull()?.let { return it }
    if (s.isEmpty()) return 0
    val idx = s.indexOf('十')
    if (idx < 0) return CN_DIGITS[s[0]] ?: 0
    val high = if (idx == 0) 1 else CN_DIGITS[s[0]] ?: 0
    val low = if (idx == s.length - 1) 0 else CN_DIGITS[s[idx + 1]] ?: 0
    return high * 10 + low
}

/** 「余罪 第二季」→ 2，「余罪」→ 0 */
fun vodSeasonNo(name: String): Int {
    SEASON_NO_CN.find(name)?.let { return cnToInt(it.groupValues[1]) }
    SEASON_NO_EN.find(name)?.let { return it.groupValues[1].toIntOrNull() ?: 0 }
    return 0
}

/** 去掉季号之后的键：「余罪第二季」→「余罪」，用来判断「这是不是就是我要的那部剧」 */
fun vodBaseKey(name: String): String {
    var s = vodSearchKey(name)
    SEASON_NO_CN.findAll(s).lastOrNull()?.let { s = s.removeRange(it.range) }
    SEASON_NO_EN.findAll(s).lastOrNull()?.let { s = s.removeRange(it.range) }
    return s.trim()
}

/**
 * 按「和关键词的贴合度」排序，同一部剧的季数按从小到大。
 *
 * 分档（越小越靠前）：
 *   0 完全同名
 *   1 去掉季号之后同名 —— 搜「余罪」时「余罪第一季」「余罪第二季」都落这一档
 *   2 以关键词开头（「余罪难逃」这种别的剧）
 *   3 包含关键词
 *   4 其它
 *
 * 同档内再按季号升序：用户搜「余罪」时先看到第一季，而不是第二季。
 *
 * 关键词是纯字母（电视虚拟键盘只能打字母，用户实际打的是拼音）时走拼音分档：
 * 首字母/全拼完全一致排最前，其次是前缀、包含。这一档很重要 ——
 * 源站对「yz」这种两字母拼音是按自己的顺序返回的（1091 条里「余罪」不在前几页），
 * 本地按首字母精确重排之后，「余罪」这种真正想要的才会浮到第一屏。
 */
fun vodRankResults(keyword: String, items: List<VodItem>): List<VodItem> {
    val kw = vodSearchKey(keyword)
    if (kw.isBlank()) return items
    // 纯字母/数字才算拼音输入；「余罪」「spider」这种原样匹配
    val pinyinMode = kw.length >= 2 && kw.all { it in 'a'..'z' || it in '0'..'9' }

    // 拼音计算很贵（要过一遍 ICU），先算好再排，避免比较函数里重复调用
    val scored = items.map { item ->
        val n = vodSearchKey(item.name)
        val tier = if (pinyinMode) {
            val ini = PinyinUtils.initials(item.name)
            val full = PinyinUtils.fullPinyin(item.name)
            when {
                ini == kw || full == kw -> 0
                ini.startsWith(kw) || full.startsWith(kw) -> 1
                ini.contains(kw) || full.contains(kw) -> 2
                n.contains(kw) -> 3
                else -> 4
            }
        } else {
            val base = vodBaseKey(item.name)
            when {
                n == kw -> 0
                base == kw -> 1
                n.startsWith(kw) || base.startsWith(kw) -> 2
                n.contains(kw) -> 3
                else -> 4
            }
        }
        Triple(item, tier, vodSeasonNo(item.name))
    }
    return scored.sortedWith(
        compareBy<Triple<VodItem, Int, Int>> { it.second }
            .thenBy { it.third }
            .thenBy { it.first.name.length }
    ).map { it.first }
}

/**
 * 所有源并发搜一轮。
 *
 * @param perSourceMs 单个源的硬上限，传给 [VodApi.search] 的 callTimeout。
 *   `withTimeoutOrNull` 掐不断阻塞的 execute()，只有 callTimeout 能真正断开。
 * @param totalMs 整轮上限，到点就把还没回来的源丢掉，**已经到达的结果照用**。
 * @param maxConcurrent 同时问几个源。弱网下 20 个请求一起甩出去谁也快不了。
 * @param withDetails true 走 [VodApi.searchDetails]（带回播放地址，详情页秒开）；
 *   false 走轻量的 [VodApi.search]（TV 遥控器这边只要名字和海报）。
 * @param priorityApi 主源，排在最前面先发、也先上屏。
 * @param onProgress 每到一个源回调一次当前累计结果，页面能边搜边显示。
 */
suspend fun searchAllSources(
    sources: List<VodSource>,
    keyword: String,
    perSourceMs: Long = 5_000,
    totalMs: Long = 12_000,
    maxConcurrent: Int = 6,
    withDetails: Boolean = false,
    priorityApi: String = "",
    onProgress: ((List<VodItem>) -> Unit)? = null
): MultiSearchOutcome {
    if (sources.isEmpty() || keyword.isBlank()) {
        return MultiSearchOutcome(emptyList(), 0, sources.size)
    }
    val started = System.currentTimeMillis()
    val acc = ArrayList<VodItem>()
    val timedOut = AtomicInteger(0)
    val answered = AtomicInteger(0)

    // 主源排到最前面：并发名额有限，让用户当前用的那条线路先出结果
    val ordered = if (priorityApi.isBlank()) sources
    else sources.sortedBy { if (it.apiUrl == priorityApi) 0 else 1 }

    coroutineScope {
        val channel = Channel<List<VodItem>>(Channel.UNLIMITED)
        val gate = Semaphore(maxConcurrent)

        val workers = ordered.map { src ->
            launch(Dispatchers.IO) {
                // 单个源出任何问题都只影响它自己
                val batch = runCatching {
                    gate.withPermit {
                        val t0 = System.currentTimeMillis()
                        val list = withTimeoutOrNull(perSourceMs) {
                            runCatching {
                                if (withDetails) {
                                    VodApi.searchDetails(
                                        src.apiUrl, keyword, timeoutSec = perSourceMs / 1000
                                    ).map { it.toVodItem(src.apiUrl) }
                                } else {
                                    VodApi.search(
                                        src.apiUrl, keyword, 1, timeoutSec = perSourceMs / 1000
                                    )
                                }
                            }.getOrDefault(emptyList())
                        }
                        if (list == null) {
                            timedOut.incrementAndGet()
                        } else if (list.isNotEmpty()) {
                            answered.incrementAndGet()
                        }
                        DebugLog.d(LOG_TAG_SEARCH) {
                            "「$keyword」@${src.name} ${list?.size ?: 0} 条 " +
                                    "${System.currentTimeMillis() - t0}ms"
                        }
                        list.orEmpty()
                    }
                }.getOrDefault(emptyList())
                runCatching { channel.send(batch) }
            }
        }

        val collector = launch {
            // 片名 → 在 acc 里的下标。用下标而不是 Set，是为了后面能「换成主源那条」
            val indexOf = HashMap<String, Int>()
            for (batch in channel) {
                var added = false
                batch.forEach { item ->
                    if (item.name.isBlank() || item.vodId.isBlank()) return@forEach
                    val key = vodSearchKey(item.name)
                    if (key.isBlank()) return@forEach
                    val at = indexOf[key]
                    if (at == null) {
                        indexOf[key] = acc.size
                        acc.add(item)
                        added = true
                    } else if (priorityApi.isNotBlank() &&
                        item.sourceApi == priorityApi &&
                        acc[at].sourceApi != priorityApi
                    ) {
                        /*
                         * 同名片已经在别的源上收到过，但这一条来自用户当前的主源。
                         * 换成主源这条：详情页加载、换源、播放都打在用户选定的线路上，
                         * 比留着「最先撞进来」的那个弱源稳。顺序保持不变，不会跳。
                         */
                        acc[at] = item
                        added = true
                    }
                }
                // 一到就排一次序再推给页面，用户看到的顺序才是稳定的
                if (added) onProgress?.invoke(vodRankResults(keyword, acc.toList()))
            }
        }

        withTimeoutOrNull(totalMs) { workers.forEach { it.join() } }
        workers.forEach { it.cancel() }
        channel.close()
        collector.join()
    }

    val ranked = vodRankResults(keyword, acc.toList())
    DebugLog.log(
        LOG_TAG_SEARCH,
        "搜索「$keyword」${sources.size} 个源共 ${ranked.size} 条，超时 ${timedOut.get()} 个，" +
                "${System.currentTimeMillis() - started}ms"
    )
    return MultiSearchOutcome(ranked, timedOut.get(), sources.size, answered.get())
}

/** 详情 → 列表条目。搜索走 searchDetails 时用它把结果摊平，顺便记下来源源。 */
fun VodDetail.toVodItem(apiUrl: String): VodItem = VodItem(
    vodId = vodId,
    name = name,
    pic = pic,
    remark = remarks,
    typeId = "",
    typeName = typeName,
    area = area,
    year = year,
    score = score,
    time = updateTime,
    sourceApi = apiUrl
)

private const val LOG_TAG_SEARCH = "多源搜索"
