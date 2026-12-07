package com.libretv.tv.data.spider

import android.content.Context
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.VodItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一个站这一轮搜出来的东西。
 *
 * 为什么要按站分组，而不是像采集站那样合并去重：
 *
 * 采集站之间片库高度重合，同一部片在 20 个站上返回 20 条一模一样的标题，
 * 合并成一条是合理的。TVBox 站完全是另一回事 —— 它们背后是网盘、4K 站、
 * 专用资源站，同一部片不同站给的**线路、清晰度、能不能播**都不一样。
 * 合并之后用户只看到一条「狂飙」，点进去是哪个站、有没有 4K 线路、要不要登录网盘，
 * 全都看不出来。所以这里坚持「一站一条一条列出来 + 角标标站名」，
 * 让用户自己挑（这也是 TVBox 类软件本来的交互）。
 *
 * [state] 用 int 而不是枚举，是为了让页面能直接用 when 判断并复用同一份快照。
 */
class SiteHits(
    val site: SpiderSite,
    val items: List<VodItem> = emptyList(),
    /** [STATE_LOADING] / [STATE_OK] / [STATE_EMPTY] / [STATE_FAIL] */
    val state: Int = STATE_LOADING,
    val elapsedMs: Long = 0L,
    /** 失败时的一句话原因，页面折叠显示 */
    val error: String = ""
) {
    val hasResult: Boolean get() = items.isNotEmpty()

    companion object {
        const val STATE_LOADING = 0
        const val STATE_OK = 1
        const val STATE_EMPTY = 2
        const val STATE_FAIL = 3
    }
}

/**
 * TVBox 站的多站搜索 —— 只服务于「TVBox 专属搜索页」，不参与采集源那条链路。
 *
 * ## 与 [SpiderBridge.searchAllDetails] 的区别
 *
 * 那个是给虚拟源 `csp_all` 用的：把十几个站的结果**打平成一个列表**，
 * 交给 `searchAllSources` 去做全站去重排序。那边关心的是「这部片有没有」。
 *
 * 这里关心的是「哪个站有，各有什么」。所以：
 * - 不跨站去重
 * - 保留每个站自己的顺序（站方按相关度排过，比自己重排准）
 * - 每个站的成败单独给状态，某个站超时不影响别的站上屏
 *
 * ## 流式返回
 *
 * [onUpdate] 每回来一个站就回调一次整份快照（已按站名排序，加载中的排在后面）。
 * 回调发生在调用方的协程上下文里（页面从 LaunchedEffect 调就是主线程），
 * 所以可以直接写 Compose 状态。
 */
object SpiderSearch {

    private const val TAG = "TVBox搜索"

    suspend fun searchGrouped(
        context: Context,
        keyword: String,
        perSiteMs: Long = 8_000L,
        totalMs: Long = 18_000L,
        maxSites: Int = 48,
        onUpdate: ((List<SiteHits>) -> Unit)? = null
    ): List<SiteHits> {
        val kw = keyword.trim()
        if (kw.isBlank()) return emptyList()
        val sites = SpiderSites.searchable(context).take(maxSites)
        if (sites.isEmpty()) return emptyList()

        /*
         * 内存轨迹：release 包搜索闪退且没有崩溃报告（进程被系统直接干掉），
         * 只能靠「边跑边记」把死亡现场的堆用量/线程数留下来。
         * 详见 [com.libretv.tv.data.MemTrace]。
         */
        runCatching {
            com.libretv.tv.data.MemTrace.begin(
                context,
                "TVBox 搜索「$kw」：${sites.size} 个站（并发 6，单站 ${perSiteMs}ms，整轮 ${totalMs}ms）"
            )
        }

        // 初始快照：全部处于「搜索中」，页面先把分组标题铺出来，
        // 用户能看见「正在问哪几个站」，而不是一片空白
        val snapshot = LinkedHashMap<String, SiteHits>(sites.size)
        sites.forEach { snapshot[it.api] = SiteHits(it, state = SiteHits.STATE_LOADING) }
        onUpdate?.invoke(ordered(snapshot.values.toList()))

        /*
         * **不挂在调用方的 coroutineScope 上**。
         *
         * 各站的 searchDetails 是阻塞调用（内部 Future.get 限时），被取消也不会真的停；
         * 挂在 coroutineScope 里的话，「到点收口」只是收集协程停了，函数还要等所有子任务
         * 自己跑完才返回 —— 用户看到的就是「一直在搜索」，而播放其实早就好了。
         * 这里用独立作用域：到点直接 cancelChildren 走人。
         */
        val bgJob = kotlinx.coroutines.SupervisorJob()
        val bgScope = kotlinx.coroutines.CoroutineScope(bgJob + Dispatchers.IO)
        // 同时只问 10 个站：24 个一起上会把线程池和 IO 调度器一起挤爆，
        // 反而每个站都变慢，还拖累播放
        val permits = kotlinx.coroutines.sync.Semaphore(6)
        val channel = Channel<SiteHits>(Channel.UNLIMITED)

        /*
         * ===== 同 api 的多个站必须用 `api#key` 区分（2026-11-29 修）=====
         *
         * 用户反馈「🌼茉莉」搜不到。日志里 `@茉莉 0 条`，但直接请求它的接口
         * 搜「谷雨」明明返回 6 条 —— 说明搜的根本不是茉莉。
         *
         * 原因：这里传的是 `site.api`（纯 api）。`SpiderBridge.site(api)` 内部
         * `siteOf(api)` 只按 api 找，永远返回**第一个**同 api 的站（咕咕）。
         * 所以「茉莉」和「咕咕」两次搜索其实都打在咕咕的接口上，
         * 而咕咕确实没有这部片 → 两条都是 0 条。
         *
         * 现在按「这个 api 有几个站」决定要不要加 `#key` 后缀：
         * - 只有一个站 → 保持纯 api，不动既有行为
         * - 有多个站 → `csp_AppGet#茉莉`，`siteOf` 按 key 精确定位到茉莉自己的 ext
         *
         * 返回条目的 `sourceApi` 也用同一个值，后面查详情/播放能回到同一个站。
         */
        val apiCount = sites.groupingBy { it.api }.eachCount()
        fun scopedOf(s: SpiderSite): String =
            if ((apiCount[s.api] ?: 0) > 1) "${s.api}#${s.key}" else s.api

        sites.forEach { site ->
            val api = scopedOf(site)
            bgScope.launch {
                permits.withPermit {
                    val t0 = System.currentTimeMillis()
                    val r = runCatching {
                        withTimeoutOrNull(perSiteMs) {
                            SpiderBridge.searchDetails(api, kw, perSiteMs)
                        }
                    }
                    val cost = System.currentTimeMillis() - t0
                    val hits = when {
                        r.isFailure -> SiteHits(
                            site,
                            state = SiteHits.STATE_FAIL,
                            elapsedMs = cost,
                            error = SpiderBridge.describeShort(r.exceptionOrNull() ?: RuntimeException())
                        )
                        r.getOrNull() == null -> SiteHits(
                            site,
                            state = SiteHits.STATE_FAIL,
                            elapsedMs = cost,
                            error = "超时（${perSiteMs / 1000} 秒没返回）"
                        )
                        else -> {
                            // 同一个站内部偶尔也会重复（不同分类条目指向同一条），按 vodId 去一遍
                            val uniq = r.getOrNull().orEmpty()
                                .filter { it.name.isNotBlank() && it.vodId.isNotBlank() }
                                .distinctBy { it.vodId }
                                .map { it.toItem(api) }
                            if (uniq.isEmpty()) {
                                // 空结果分两种：真没有 / 这个站挂了。后者要把原因带出去，
                                // 否则用户只看到「搜不到河豚4K」，永远不知道是缺组件
                                val err = SpiderBridge.lastSearchErrorOf(api)
                                if (err.isNotBlank()) {
                                    SiteHits(site, state = SiteHits.STATE_FAIL, elapsedMs = cost, error = err)
                                } else {
                                    SiteHits(site, state = SiteHits.STATE_EMPTY, elapsedMs = cost)
                                }
                            } else {
                                SiteHits(site, uniq, SiteHits.STATE_OK, cost)
                            }
                        }
                    }
                    DebugLog.d(TAG) {
                        "「$kw」@${site.key} ${hits.items.size} 条 ${cost}ms state=${hits.state}"
                    }
                    // 每完成一个站记一行：崩了以后最后一行就是「死在第几个站、当时堆多少」
                    runCatching {
                        com.libretv.tv.data.MemTrace.step(
                            "@${site.key} ${hits.items.size} 条 ${cost}ms state=${hits.state}" +
                                    (hits.error.takeIf { it.isNotBlank() }?.let { " err=$it" } ?: "")
                        )
                    }
                    runCatching { channel.send(hits) }
                }
            }
        }

        // 在调用方协程里收口：到点就退，不等还在跑的站
        val deadline = System.currentTimeMillis() + totalMs
        while (true) {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 0) break
            val hits = withTimeoutOrNull(remain) { channel.receiveCatching().getOrNull() } ?: break
            snapshot[hits.site.api] = hits
            onUpdate?.invoke(ordered(snapshot.values.toList()))
        }
        channel.close()
        bgJob.cancelChildren()
        // 记下这轮各站命中数，下次排序把有货的站顶到前面
        runCatching {
            SpiderSites.noteHits(context, snapshot.values.associate { it.site.api to it.items.size })
        }

        // 收口后仍然处于「搜索中」的 = 整轮到点还没回来
        val finalList = ordered(
            snapshot.values.map {
                if (it.state == SiteHits.STATE_LOADING) {
                    SiteHits(it.site, state = SiteHits.STATE_FAIL, error = "整体超时，已跳过")
                } else it
            }
        )
        onUpdate?.invoke(finalList)
        DebugLog.log(
            TAG,
            "「$kw」${sites.size} 个站，" +
                    "有结果 ${finalList.count { it.hasResult }} 个，" +
                    "空 ${finalList.count { it.state == SiteHits.STATE_EMPTY }} 个，" +
                    "失败 ${finalList.count { it.state == SiteHits.STATE_FAIL }} 个"
        )
        runCatching {
            com.libretv.tv.data.MemTrace.end(
                "本轮结束：有结果 ${finalList.count { it.hasResult }} / " +
                        "空 ${finalList.count { it.state == SiteHits.STATE_EMPTY }} / " +
                        "失败 ${finalList.count { it.state == SiteHits.STATE_FAIL }}"
            )
        }
        return finalList
    }

    /**
     * 排序：有结果的站排前面（条数多的靠前），然后是空结果的，最后是失败/加载中的。
     *
     * 用户扫一眼就要看见「哪些站有货」，把「搜索中」摆最上面会一直在跳。
     */
    private fun ordered(list: List<SiteHits>): List<SiteHits> =
        list.sortedWith(
            compareBy<SiteHits> {
                when {
                    it.hasResult -> 0
                    it.state == SiteHits.STATE_LOADING -> 1
                    it.state == SiteHits.STATE_EMPTY -> 2
                    else -> 3
                }
            }.thenByDescending { it.items.size }.thenBy { it.site.key }
        )

    private fun com.libretv.tv.data.VodDetail.toItem(api: String) = VodItem(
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
        sourceApi = api
    )
    /**
     * 片名匹配打分。
     *
     * 以前用 `name.contains(kw)` 就收，结果点「两京十五日」被塞了
     * 「两京十五日历史背景解读」（纪录片）—— 名字包含不等于同一部片。
     *
     * 3 = 去掉标点后完全一致
     * 2 = 前面一致且只多了很短的后缀（第N季 / 全 / 更新至…）
     * 1 = 包含，但明显更长（多半是解说/花絮）
     * 0 = 不相关
     */
    /**
     * 后缀里出现这些词的，基本是解说/花絮/衍生内容或另一季，不是同一部片。
     *
     * 只在「关键词之后多出来的那一段」里判断 —— 放到整个片名里判会误伤
     * （比如《推荐一首歌》这种正常片名）。
     */
    private val DERIVED_WORDS = listOf(
        "解说", "解读", "背景", "花絮", "预告", "速看", "盘点", "混剪", "影评",
        "片段", "彩蛋", "推荐", "合集", "季"
    )

    /**
     * 可以安全丢掉的「画质/语言」尾巴。
     *
     * 这些词只说明版本，不改变是哪部片：`八仙 4K`、`八仙HD`、`八仙 国语` 都还是「八仙」。
     * 但 `八仙传`、`八仙过海` 里的那个字是**片名的一部分**，必须当成另一部片 ——
     * 用户反馈「主页是《八仙！》，点进去成了《八仙传》」就是后缀放太宽造成的。
     */
    private val NOISE_SUFFIX = listOf(
        "4k", "8k", "hd", "fhd", "uhd", "1080p", "2160p", "720p", "480p",
        "蓝光", "超清", "高清", "标清", "原画",
        "国语", "粤语", "英语", "中字", "中文字幕", "双语", "无字",
        "完整版", "修复版", "重制版", "加长版", "未删减", "无删减", "免费", "在线"
    )

    private fun stripNoise(x: String): String {
        var out = x
        var changed = true
        while (changed) {
            changed = false
            NOISE_SUFFIX.forEach { tag ->
                if (out.endsWith(tag) && out.length > tag.length) {
                    out = out.dropLast(tag.length)
                    changed = true
                }
            }
        }
        return out
    }

    private fun titleScore(name: String, kw: String): Int {
        fun norm(x: String) = x.filter { it.isLetterOrDigit() }.lowercase()
        val a = norm(name)
        val b = norm(kw)
        if (b.isEmpty()) return 0
        if (a == b) return 3

        val an = stripNoise(a)
        val bn = stripNoise(b)
        if (an == bn) return 3                     // 只是多了「4K / HD / 国语」这类尾巴

        if (!an.startsWith(bn)) return 0
        val extra = an.substring(bn.length)
        // 衍生内容一律不算（哪怕只多一两个字）
        if (DERIVED_WORDS.any { extra.contains(it) }) return 0
        // 纯数字尾巴（年份/评分）算弱匹配；其它多出来的字一律当另一部片
        return if (extra.all { it.isDigit() }) 1 else 0
    }

    /** 备注里写着集数/期数/全集，说明这家大概率有可播的集 */
    private fun looksPlayable(remark: String): Boolean =
        remark.contains("集") || remark.contains("期") || remark.contains("全")

    /**
     * 同名条目里挑一条。
     *
     * 除了片名匹配，还优先挑**备注带集数**的 —— 用户反馈「点进去才发现这个站没集数」，
     * 与其进去再自动切，不如一开始就挑一家看起来有货的。
     */
    private fun bestMatch(
        list: List<com.libretv.tv.data.VodDetail>,
        kw: String
    ): com.libretv.tv.data.VodDetail? {
        val scored = list.map { it to titleScore(it.name, kw) }
        val cands = scored.filter { it.second >= 2 }
        if (cands.isEmpty()) {
            // 全被丢时留个痕：能看出是「站里没有」还是「名字差异太大被过滤」
            DebugLog.d("Spider") {
                "「$kw」被过滤的候选：" + scored.take(3).joinToString { "${it.first.name}(${it.second})" }
            }
            return null
        }
        return cands.filter { looksPlayable(it.first.remarks) }.maxByOrNull { it.second }?.first
            ?: cands.maxByOrNull { it.second }?.first
    }

    /**
     * 只为「首页点海报」用：在 TVBox 站里找最快出结果的那一部。
     *
     * 首页的海报来自豆瓣，没有 vodId，也没有采集源可用。以前没导入采集源时点海报
     * 只会弹「去导入点播源」——可用户明明已经加了 TVBox 订阅。
     *
     * 这里并发问前 N 个站，**谁先返回有效条目就用谁**（不是等全部），
     * 拿到的 VodItem 带着自己的 sourceApi，可以直接进那个站的详情页。
     */
    suspend fun quickBest(
        context: Context,
        keyword: String,
        perSiteMs: Long = 6_000L,
        totalMs: Long = 12_000L,
        maxSites: Int = 24
    ): com.libretv.tv.data.VodItem? {
        val kw = keyword.trim()
        if (kw.isBlank()) return null
        val sites = SpiderSites.searchable(context).take(maxSites)
        if (sites.isEmpty()) return null

        val ch = Channel<com.libretv.tv.data.VodItem>(Channel.UNLIMITED)
        val job = kotlinx.coroutines.SupervisorJob()
        val scope = kotlinx.coroutines.CoroutineScope(job + Dispatchers.IO)
        val permits = kotlinx.coroutines.sync.Semaphore(10)

        sites.forEach { site ->
            scope.launch {
                permits.withPermit {
                    val r = runCatching {
                        withTimeoutOrNull(perSiteMs) {
                            SpiderBridge.searchDetails(site.api, kw, perSiteMs)
                        }
                    }.getOrNull().orEmpty()
                    if (r.isEmpty()) return@withPermit
                    // 只要名字对得上的；「XX解读 / 预告」这类不算
                    val picked = bestMatch(r, kw) ?: return@withPermit
                    runCatching { ch.send(picked.toItem(site.api)) }
                }
            }
        }

        val hit = withTimeoutOrNull(totalMs) { ch.receiveCatching().getOrNull() }
        runCatching { ch.close() }
        job.cancelChildren()
        return hit
    }

    /**
     * 「这部片还有哪些站有」——详情页底部那排资源站卡片用。
     *
     * 和 [quickBest] 的区别：不是拿到第一个就走，而是在限定时间内尽可能多收几家，
     * 但每家只留**一条**（详情页只需要知道「有这个站、点进去能看」，不需要整页结果）。
     */
    suspend fun otherSites(
        context: Context,
        keyword: String,
        excludeApi: String,
        perSiteMs: Long = 6_000L,
        totalMs: Long = 6_000L,
        maxSites: Int = 16,
        /**
         * 串行模式（用户 2026-12-01）。
         *
         * 详情页的「其他资源站」要求**一个站一个站找**，凑够 [limit] 条就停。
         * 并行的做法会同时打十几个站，抢带宽也抢线程池 —— 串行反而更快出前几条。
         */
        serial: Boolean = false,
        /** 串行模式下的目标条数，凑够即停 */
        limit: Int = Int.MAX_VALUE,
        /** 每收到一个新站就回调一次：详情页可以边收边显示、也能立刻自动换站 */
        onHit: ((Pair<String, com.libretv.tv.data.VodItem>) -> Unit)? = null
    ): List<Pair<String, com.libretv.tv.data.VodItem>> {
        val kw = keyword.trim()
        if (kw.isBlank()) return emptyList()
        /*
         * 排除当前站时要比 **纯 api**：调用方传进来的可能是 `csp_AppGet#茉莉`（带 key 后缀），
         * 直接和 `it.api`（`csp_AppGet`）比永远不等，结果「其他资源站」里会出现当前站自己。
         */
        val excludePure = excludeApi.substringBefore('#')
        val sites = SpiderSites.searchable(context)
            .filter { it.api != excludePure }
            .take(maxSites)
        if (sites.isEmpty()) return emptyList()

        /*
         * ===== 串行分支：逐个站找，凑够 limit 就停 =====
         *
         * 放在并行逻辑前面，开关由调用方决定，两条路互不影响。
         */
        if (serial) {
            val out = LinkedHashMap<String, Pair<String, com.libretv.tv.data.VodItem>>()
            for (site in sites) {
                if (out.size >= limit) break
                val r = runCatching {
                    withTimeoutOrNull(perSiteMs) {
                        SpiderBridge.searchDetails(site.api, kw, perSiteMs)
                    }
                }.getOrNull().orEmpty()
                if (r.isEmpty()) continue
                val picked = bestMatch(r, kw) ?: continue
                val show = site.displayName.ifBlank { site.key }
                val hit = show to picked.toItem(site.api)
                if (out.putIfAbsent(show, hit) == null) {
                    runCatching { onHit?.invoke(hit) }
                }
            }
            return out.values.toList()
        }

        val ch = Channel<Pair<String, com.libretv.tv.data.VodItem>>(Channel.UNLIMITED)
        val job = kotlinx.coroutines.SupervisorJob()
        val scope = kotlinx.coroutines.CoroutineScope(job + Dispatchers.IO)
        val permits = kotlinx.coroutines.sync.Semaphore(10)

        sites.forEach { site ->
            scope.launch {
                permits.withPermit {
                    val r = runCatching {
                        withTimeoutOrNull(perSiteMs) {
                            SpiderBridge.searchDetails(site.api, kw, perSiteMs)
                        }
                    }.getOrNull().orEmpty()
                    if (r.isEmpty()) return@withPermit
                    // 必须名字对得上（不接受「XX解读」这类衍生内容）
                    val picked = bestMatch(r, kw) ?: return@withPermit
                    val show = site.displayName.ifBlank { site.key }
                    runCatching { ch.send(show to picked.toItem(site.api)) }
                }
            }
        }

        val out = LinkedHashMap<String, Pair<String, com.libretv.tv.data.VodItem>>()
        val deadline = System.currentTimeMillis() + totalMs
        while (true) {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 0) break
            val got = withTimeoutOrNull(remain) { ch.receiveCatching().getOrNull() } ?: break
            if (out.putIfAbsent(got.first, got) == null) {
                // 边收边通知：详情页不用等 6 秒才看到第一个站
                runCatching { onHit?.invoke(got) }
            }
        }
        runCatching { ch.close() }
        job.cancelChildren()
        return out.values.toList()
    }

}