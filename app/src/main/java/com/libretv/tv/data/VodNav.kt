package com.libretv.tv.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 分类导航的共享逻辑 —— TV 端和手机端必须走同一套。
 *
 * 以前两边各写一份：白名单两份、子分类匹配两份、选源策略两份、连接口都不一样。
 * 结果同一个「电影」分类，电视上和手机上出来的是两批完全不同的片：
 *
 * | | TV 端 | 手机端（v2.6.3 之前） |
 * |---|---|---|
 * | 用哪个源 | 暴风优先，最多试 3 个源 | `sources.first()`，永远只用第一个 |
 * | 子分类 | 白名单命中全部，白名单顺序 | 按分类表顺序，`take(9)` 截断，还把父分类塞进末尾 |
 * | 父分类 | 只当兜底 | 和子分类一起拉（父分类下几乎没片，白占一个请求） |
 *
 * **源不同是主要差异**：采集站之间片库本来就不一样，同一个「电影」分类，
 * 暴风和某个小站能差出几十上百部。手机端固定第一个源，两边就永远对不上。
 * 详情页也跟着慢 —— 列表项的 sourceApi 就是那个源，点进去要等它回话。
 *
 * **子分类集合不同是次要差异**：`take(9)` 在「电影」上正好把最后一个子分类截掉
 * （白名单命中 10 个），所以手机上还会少一整类片。
 *
 * 注意：`ac=videolist` 和 `ac=detail` 在暴风这类标准站上返回**完全一致**（实测第 1 页
 * 20/20 交集），所以接口本身不是差异来源。但两边必须用同一个，这里统一成 `detail`：
 * 它带全字段，详情页和预取都能直接用。
 *
 * 所以这里把「哪些 Classification 属于哪个大类」「哪个源优先」「拉哪一页」三件事收上来，
 * 页面只管怎么画。今后改分类规则只改这一个文件。
 */

// ==================== 分类白名单 ====================

/** 各导航项对应的分类名白名单（按采集站实际分类名） */
internal val MOVIE_CATS = listOf(
    "电影片", "动作片", "喜剧片", "恐怖片", "科幻片",
    "爱情片", "剧情片", "战争片", "纪录片", "理论片"
)
internal val TV_CATS = listOf(
    "连续剧", "国产剧", "欧美剧", "香港剧", "韩国剧",
    "台湾剧", "日本剧", "海外剧", "泰国剧"
)
internal val ANIME_CATS = listOf(
    "动漫片", "国产动漫", "日韩动漫", "欧美动漫", "港台动漫", "海外动漫", "动画片"
)
internal val VARIETY_CATS = listOf(
    "综艺片", "大陆综艺", "港台综艺", "日韩综艺", "欧美综艺"
)

/**
 * 按导航项取白名单。
 *
 * TV 端的导航叫「热门电影 / 热门电视 / 热门动漫 / 热门综艺」，
 * 手机首页的快捷入口叫「电影 / 剧集 / 综艺 / 动漫」——
 * 一个精确 when 只能认其中一套，另一套就整片漏掉。所以先精确、再按关键字归类。
 */
internal fun catWhitelist(nav: String): List<String> = when (nav) {
    "热门电影" -> MOVIE_CATS
    "热门电视" -> TV_CATS
    "热门动漫" -> ANIME_CATS
    "热门综艺" -> VARIETY_CATS
    else -> when {
        nav.contains("电影") -> MOVIE_CATS
        nav.contains("剧") || nav.contains("电视") -> TV_CATS
        nav.contains("动漫") || nav.contains("动画") -> ANIME_CATS
        nav.contains("综艺") -> VARIETY_CATS
        else -> emptyList()
    }
}

/** 主分类同义词：同一个大类，不同采集站的叫法不一样 */
internal fun navAliases(name: String): List<String> = when (name) {
    "电影片" -> listOf("电影")
    "连续剧" -> listOf("电视剧", "电视")
    "综艺片" -> listOf("综艺")
    "动漫片" -> listOf("动漫", "动画")
    else -> emptyList()
}

/**
 * 分类名归一。
 * 各源对同类分区的起名不统一：香港剧/港剧、韩国剧/韩剧、日本剧/日剧、台湾剧/台剧、泰国剧/泰剧，
 * 还有把「纪录片」写成「记录片」的。归一再比，子分类才不会整片漏掉。
 */
internal fun normCatName(s: String): String = s.trim()
    .replace("香港", "港")
    .replace("韩国", "韩")
    .replace("日本", "日")
    .replace("台湾", "台")
    .replace("泰国", "泰")
    .replace("记录片", "纪录片")

/** 找出该导航项的主分类（白名单顺序优先） */
internal fun findNavCategory(cats: List<VodCategory>, nav: String): VodCategory? {
    val wl = catWhitelist(nav)
    if (wl.isEmpty()) return null
    // 精确
    for (name in wl) {
        cats.firstOrNull { it.typeName == name }?.let { return it }
    }
    // 别名：电影片→电影、连续剧→电视剧、综艺片→综艺、动漫片→动漫。
    // 「最大」这类源一张「电影 / 电视剧 / 综艺 / 动漫」，精确匹配一条都中不了。
    for (name in wl) {
        for (alias in navAliases(name)) {
            cats.firstOrNull { it.typeName == alias }?.let { return it }
        }
    }
    // 归一后再比：香港剧 / 港剧 这类写法差异
    for (name in wl) {
        cats.firstOrNull { normCatName(it.typeName) == normCatName(name) }?.let { return it }
    }
    // 兜底：双向包含。「电影片」对不上「电影」时，得靠 name.contains(typeName) 才接得住
    for (name in wl) {
        cats.firstOrNull {
            it.typeName.isNotBlank() && (it.typeName.contains(name) || name.contains(it.typeName))
        }?.let { return it }
    }
    return null
}

/**
 * 该导航项下真正的子分类（排除主分类本身）。
 *
 * 采集站里「电影片」「连续剧」这种父分类下几乎没有直属影片，片子全挂在
 * 「动作片」「国产剧」里。所以列表要按子分类拉，父分类只在整轮空的时候兜底。
 */
internal fun navSubCategories(cats: List<VodCategory>, nav: String): List<VodCategory> {
    val wl = catWhitelist(nav)
    if (wl.isEmpty()) {
        // 入口名不在四大类里（从搜索结果点了某个分类）：退回「名字里带入口名」的那些
        return cats.filter { it.typeName.isNotBlank() && it.typeName.contains(nav) }
    }
    val parentId = findNavCategory(cats, nav)?.typeId
    val wlNorm = wl.mapTo(HashSet(), ::normCatName)
    val hit = cats.filter { it.typeName.isNotBlank() && normCatName(it.typeName) in wlNorm }
        .filter { it.typeId != parentId }
    if (hit.isNotEmpty()) return hit.distinctBy { it.typeId }
    // 精确一条没中（源把「电影片」写成「电影」）：双向包含兜底
    return cats.filter { c ->
        c.typeName.isNotBlank() && c.typeId != parentId &&
            wl.any { name -> c.typeName.contains(name) || name.contains(c.typeName) }
    }.distinctBy { it.typeId }
}

/**
 * 把这批子分类的 typeId 排成加载顺序。
 *
 * 白名单顺序在前：白名单是按「片量大、常点」排的，动作片/喜剧片排在前面，
 * 第一批回来就能铺满一屏。源分类表里多出来的（4K电影、解说片…）接在后面：
 * 它们数量不多，但漏掉就会「电视上有、手机上少一批」。
 */
internal fun orderedSubCategories(cats: List<VodCategory>, nav: String): List<VodCategory> {
    val subs = navSubCategories(cats, nav)
    val wl = catWhitelist(nav).map(::normCatName)
    return subs.sortedBy { c ->
        val idx = wl.indexOf(normCatName(c.typeName))
        if (idx < 0) Int.MAX_VALUE else idx
    }
}

// ==================== 源健康 ====================

/**
 * 源可用性短期记忆。
 *
 * 候补链路的每一跳都要花掉一个「分类表 4 秒 + 片单 5 秒」，源挂了三跳就是 27 秒。
 * 记 5 分钟，这段时间里已经失败过的源直接跳过；下次成功立刻清掉。
 */
internal object VodSourceHealth {
    private const val TTL_MS = 5 * 60_000L
    private val dead = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun markDead(api: String) {
        if (api.isNotBlank()) dead[api] = System.currentTimeMillis()
    }

    fun markAlive(api: String) {
        if (api.isNotBlank()) dead.remove(api)
    }

    fun isDead(api: String): Boolean {
        val t = dead[api] ?: return false
        if (System.currentTimeMillis() - t > TTL_MS) {
            dead.remove(api)
            return false
        }
        return true
    }
}

// ==================== 选源 ====================

/** 一个源是不是「暴风」这类主力源（分类全、片量大、接口标准） */
internal fun isPrimarySource(src: VodSource): Boolean =
    src.name.contains("暴风") || src.apiUrl.contains("bfzyapi")

/**
 * 按优先级排出的候选源。
 *
 * 顺序：**用户定过的当前源 → 主力源（暴风）→ 其余按导入顺序**。
 *
 * 「当前源」放最前面是 2.7.5 修的：以前主力源排在它前面，只要清单里有暴风，
 * 用户在「点播源」里怎么点「设为当前」都没用 —— 下次进首页又被拽回暴风。
 * 用户明确指定过的意图必须压过自动规则，否则这个设置等于摆设。
 *
 * 已经标记为挂掉的源跳过（全挂了就照原顺序试，不能因为健康表把候补清空）。
 *
 * **TV 端和手机端都必须用这个**。手机端原来是 `sources.first()`，
 * 用户导入的 txt 里第一个要是小源，同一分类出来的片就和电视上对不上。
 *
 * [preferApi] 默认读用户设的「当前源」：首页、分类、详情、换源这条链路上
 * 有七八个调用点，逐个传参总会漏一个，漏的那个就是「怎么设置都不记住」。
 */
internal fun candidateApis(
    sources: List<VodSource>,
    preferApi: String = SourceManager.activeVodApi(),
    limit: Int = 3
): List<String> {
    val primary = sources.firstOrNull(::isPrimarySource)?.apiUrl
    val all = buildList {
        if (preferApi.isNotBlank()) add(preferApi)
        if (!primary.isNullOrBlank()) add(primary)
        sources.forEach { add(it.apiUrl) }
    }.filter { it.isNotBlank() }.distinct()
    if (all.isEmpty()) return emptyList()
    val alive = all.filter { !VodSourceHealth.isDead(it) }
    return (alive.ifEmpty { all }).take(limit.coerceAtLeast(1))
}

/**
 * 拉一页分类列表。
 *
 * 统一走 `ac=detail`，和 TV 端完全同一行代码。
 *
 * 实测（2026-11-10，暴风）：`ac=videolist&t=21&pg=1` 与 `ac=detail&t=21&pg=1`
 * 的 total、条目、顺序**完全一致**（第 1 页 20/20 交集）。所以接口不是「两边内容不一样」
 * 的原因 —— 原因是源不同。统一成 detail 只是为了：① 两边代码只此一条路径；
 * ② detail 带全字段（播放地址、简介、演员），详情页和预取都能直接复用。
 *
 * 只有整轮一条都拿不到时才由调用方退回 `VodApi.list`（极少数老站只认 videolist）。
 */
internal fun listPage(
    apiUrl: String,
    typeId: String,
    page: Int,
    area: String = "",
    year: String = "",
    order: String = "",
    timeoutSec: Long = 5
): List<VodItem> = VodApi.listDetail(apiUrl, typeId, page, area, year, order, timeoutSec)

// ==================== 豆瓣不通时的兜底 ====================

/**
 * 豆瓣拉空之后退到采集站的同一大类。
 *
 * 手机首页和分类页在 2.7.4 之后整页走豆瓣。豆瓣一旦对这台手机的出口 IP 限流
 * （或者被运营商挡），表现就是首页只剩一排、分类页一句「豆瓣暂时没有响应」，
 * 而搜索、直播明明都是通的 —— 用户会直接判定「这个版本坏了」。
 *
 * 这里按大类名去采集站的分类表里找对应 typeId，拉第一页顶上。
 * 分类名各站写法不一样，先精确匹配，再退到包含匹配（和首页快捷入口同一套）。
 *
 * **按候选源逐个试**（2026-11-14 改）：以前只试第一个源，那个站挂了就整页空，
 * 而用户日志里根本看不出是「没导源」「源挂了」还是「分类名对不上」。现在每一步都写日志。
 *
 * @param apis 按优先级排好的候选源（[candidateApis]），逐个试到有内容为止
 * @param nav [DoubanCategory.NAVS] 里的导航名，比如「热门电影」
 */
internal suspend fun sourceBrowseFallback(apis: List<String>, nav: String): List<VodItem> {
    val usable = apis.filter { it.startsWith("http://") || it.startsWith("https://") }.distinct()
    if (usable.isEmpty()) {
        DebugLog.log(FB_LOG, "兜底「$nav」跳过：还没导入点播源")
        return emptyList()
    }
    for (api in usable) {
        val key = "$api|$nav"
        // 刚拉过就直接给：豆瓣熔断之后首页三排全靠它，不能每进一次都等采集站往返
        val cached = synchronized(fbCache) {
            fbCache[key]?.takeIf { System.currentTimeMillis() - it.first < FB_TTL_MS }?.second
        }
        if (!cached.isNullOrEmpty()) return cached
        val host = hostOf(api)
        val cats = runCatching { VodApi.categories(api, timeoutSec = 4) }.getOrDefault(emptyList())
        if (cats.isEmpty()) {
            DebugLog.log(FB_LOG, "兜底「$nav」$host 分类表空（连不上或不是苹果CMS）")
            VodSourceHealth.markDead(api)
            continue
        }
        val typeId = navTypeId(cats, nav)
        if (typeId.isNullOrBlank()) {
            // 站是通的，只是没有这一大类（小站常见）：别记成「死源」，换下一个
            DebugLog.log(FB_LOG, "兜底「$nav」$host 没有对应分类（分类表 ${cats.size} 项）")
            continue
        }
        val got = runCatching { listPage(api, typeId, page = 1, timeoutSec = 6) }
            .getOrDefault(emptyList())
        if (got.isEmpty()) {
            DebugLog.log(FB_LOG, "兜底「$nav」$host typeId=$typeId 第一页空")
            VodSourceHealth.markDead(api)
            continue
        }
        VodSourceHealth.markAlive(api)
        synchronized(fbCache) { fbCache[key] = System.currentTimeMillis() to got }
        DebugLog.log(FB_LOG, "兜底「$nav」$host ${got.size} 条")
        return got
    }
    // 全挂：把上一次成功的那屏拿出来（总比空白强），一条都没有才是真空
    val stale = usable.mapNotNull { staleFallback("$it|$nav") }.maxByOrNull { it.size }
    if (stale.isNullOrEmpty()) DebugLog.log(FB_LOG, "兜底「$nav」${usable.size} 个源全空")
    else DebugLog.log(FB_LOG, "兜底「$nav」全部失败，用过期缓存 ${stale.size} 条")
    return stale.orEmpty()
}

/**
 * 大类名 → 采集站 typeId：先精确匹配，再退到包含匹配。
 * 各站对「电影」的叫法不统一（电影片/电影/动作片），和首页快捷入口同一套规则。
 */
internal fun navTypeId(cats: List<VodCategory>, nav: String): String? {
    val keys = when (nav) {
        "热门电影" -> listOf("电影片", "电影", "动作片")
        "热门电视" -> listOf("连续剧", "电视剧", "国产剧")
        "热门综艺" -> listOf("综艺片", "综艺")
        "热门动漫" -> listOf("动漫", "动画", "日韩动漫")
        else -> return null
    }
    return keys.firstNotNullOfOrNull { k -> cats.firstOrNull { it.typeName == k }?.typeId }
        ?: keys.firstNotNullOfOrNull { k -> cats.firstOrNull { it.typeName.contains(k) }?.typeId }
}

/**
 * 采集站某个大类的第 [page] 页（分类页补量用）。
 *
 * 和 [sourceBrowseFallback] 的分工：
 *  · 那个是「豆瓣整站不通，整页换源」，只取第一页，带 10 分钟缓存；
 *  · 这个是「豆瓣片单只有 30 条，用片源接着往后补齐」，按页码翻，不缓存。
 *
 * 返回空表示这个源已经没有这一页了，调用方据此收尾（别再无限翻）。
 */
internal suspend fun sourceBrowsePage(
    apis: List<String>,
    nav: String,
    page: Int
): List<VodItem> {
    if (page < 1) return emptyList()
    val usable = apis.filter { it.startsWith("http://") || it.startsWith("https://") }.distinct()
    for (api in usable) {
        val cats = runCatching { VodApi.categories(api, timeoutSec = 4) }.getOrDefault(emptyList())
        if (cats.isEmpty()) continue
        /*
         * 必须按**子分类**拉，不能按父分类。
         *
         * 苹果CMS 里父分类（「电影片」）只挂直属的那十几条，片量全在子类下：
         * 实测暴风 t=20「电影片」total=14，而 t=21「动作片」5146、t=22「喜剧片」7560。
         * 拿父分类补量，翻十页也只有十几部 —— 用户看到的还是「只有二十来部」。
         */
        val ids = navSubCategories(cats, nav).map { it.typeId }.distinct().take(6)
            .ifEmpty { listOfNotNull(navTypeId(cats, nav)) }
        if (ids.isEmpty()) continue
        val got = coroutineScope {
            ids.map { id ->
                async {
                    runCatching { listPage(api, id, page = page, timeoutSec = 6) }
                        .getOrDefault(emptyList())
                }
            }.awaitAll().flatten().distinctBy { it.vodId }
        }
        if (got.isNotEmpty()) {
            VodSourceHealth.markAlive(api)
            return got
        }
    }
    return emptyList()
}

private const val FB_LOG = "兜底"

/** 日志里只写主机名：完整接口地址很长，日志面板放不下 */
private fun hostOf(api: String): String =
    api.substringAfter("://").substringBefore("/").ifBlank { api.take(24) }

/** 兜底内容缓存：10 分钟内直接命中 */
private const val FB_TTL_MS = 10 * 60_000L

private val fbCache = HashMap<String, Pair<Long, List<VodItem>>>()

/** 过期了也比空白强：源站这次没答上来，先把上次那屏给出去 */
private fun staleFallback(key: String): List<VodItem> =
    synchronized(fbCache) { fbCache[key]?.second }.orEmpty()
