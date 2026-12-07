package com.libretv.tv.data.spider

import android.content.Context
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.VodSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一条 TVBox / 蜂蜜影视 订阅（就是那种返回 `{"sites":[...],"parses":[...],"spider":"..."}`
 * 的 JSON 配置地址）。
 *
 * ## 为什么单独做一个订阅层
 *
 * 3.1.0 之前的导入是「一份配置，整体覆盖」：`SpiderSites.save()` 一调，上一份配置的站全没了。
 * 用户手里常常有好几份（官方合集、某个站单独维护的、朋友发的一份），
 * 覆盖式导入等于每次切换都要重新找地址。现在：
 *
 * - 每条订阅单独存，各自可以启用/停用/删除
 * - 刷新时把所有**启用中**的订阅拉一遍，按站点 `api`（`csp_xxx` 类名）去重后合并
 * - 每条订阅记着自己的站数、上次刷新时间、上次失败原因，页面上直接看得出来是哪条挂了
 *
 * 去重按 `api` 而不是按订阅：两份配置里都有 `csp_Douban` 时它本来就是同一个站，
 * 留两条只会在搜索时把同一个站问两遍。
 */
data class SpiderSub(
    /** 稳定 id，用毫秒时间戳当种子，删掉再加不会跟旧记录串上 */
    val id: String,
    /** 用户看得懂的名字；留空时用 URL 的主机名 */
    val name: String,
    /** 配置 JSON 地址 */
    val url: String,
    val enabled: Boolean = true,
    /** 上次成功导入的站数（可搜的另记一个） */
    val siteCount: Int = 0,
    val searchableCount: Int = 0,
    /** 上次刷新时间戳，0 表示还没刷过 */
    val lastAt: Long = 0L,
    /** 上次结果说明；失败时是原因，成功时是「85 个站（可搜 62 个）」 */
    val lastMsg: String = "",
    /**
     * 这条订阅里的苹果CMS采集站（`type=1`）。
     *
     * 导入时会被加进「点播源」：一份 TVBox 配置常常是「几个采集站 + 一两个 spider 站」
     * 混着写，只收 spider 站等于把大半配置丢掉（用户会问「配置里 5 个源怎么只认出 1 个」）。
     * 记在这里是为了两件事：刷新时做增删对比，删除订阅时把它带来的采集站一起摘掉。
     */
    val cmsSites: List<SpiderSites.CmsSite> = emptyList(),
    /** 这份配置指定的 spider.jar 地址（同一条订阅的站类就靠它，删订阅时要一起清） */
    val jarUrl: String = "",
    val jarMd5: String = ""
) {
    val host: String
        get() = runCatching {
            java.net.URI(url).host?.removePrefix("www.").orEmpty()
        }.getOrDefault("")

    /** 页面上显示的名字：用户填的 > 主机名 > 地址本身 */
    val title: String
        get() = name.ifBlank { host.ifBlank { url } }

    /**
     * 这条是不是**内置的体育订阅**。
     *
     * 用户 2026-11-27 明确：体育订阅应该是隐藏的，不该出现在 TVBox 订阅列表里 ——
     * 它由 VIP 激活时自动带入，对用户来说「本来就有」，不是一个可管理的订阅。
     * （之前它明晃晃列在列表里，还带「停用 / 删除」按钮，
     * 用户删掉后体育页就白了，下次激活 VIP 又会冒出来，很怪。）
     *
     * 判断按 URL 而不是名字：用户可能把它改过名。
     *
     * **三条镜像 + 全部历史地址都算体育订阅**。
     * 这点很重要：内置地址现在是「三选一探测」（[SpiderSites.SPORTS_CONFIG_URLS]），
     * 上次存下来的可能是任意一条；只认当前那条的话，
     * 换镜像后会误判成「没有体育订阅」，然后补一条新的，列表里就出现两份。
     */
    val isSports: Boolean
        get() =
            url in SpiderSites.SPORTS_CONFIG_URLS ||
                    url in LEGACY_SPORTS_URLS ||
                    /*
                     * 名字兜底（用户 2026-12-01：开 VIP 后崩）。
                     *
                     * 只比对地址的话，一旦内置地址再换一次、而旧地址又没登记进
                     * [LEGACY_SPORTS_URLS]，这条体育订阅就会被当成**普通点播订阅**：
                     * 它的 k88 / 咖啡直播会进搜索池，然后拿体育站的 `detailContent`
                     * 去走点播解析 —— 那是今天闪退最可能的原因。
                     *
                     * 名字是我们自己写进去的（VIP 体育），加一条判据成本几乎为零。
                     */
                    name.trim() == VipSub.NAME_SPORTS
}

/**
 * 历史上的内置**点播**订阅地址。
 *
 * 点播内置地址也换过：最早是 `xiaobai666.json`（小白那份 85 站），
 * 后来换成自己维护的 `WBOX.json`（先 GitHub 单条，再 Gitee 优先 + GitHub 备份）。
 *
 * 老用户本地存的可能是其中任意一份。登记在这里，供 [SpiderSubs.alignBuiltinUrls] 用：
 * 刷新前把地址对齐到当前首选，用户点一次刷新就能走新的 Gitee 镜像。
 *
 * **只增不删**：删掉一条，就等于让还停在那版地址的用户失去迁移路径。
 */
val LEGACY_VOD_URLS: Set<String> = setOf(
    // 最早：小白那份 85 站配置
    "https://gitee.com/xiaobainiubi666/vip/raw/main/xiaobai666.json",
    // 中间：只有 GitHub 那条
    "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json",
    "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json",
    "https://ghproxy.net/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json",
    /*
     * Gitee 那条带 `?v=1` 的旧形式（2026-11-30 用户统一成不带参数的形式）。
     *
     * 缓存刷新参数在代码里已经不再用了，但**装过 3.0.53 及更早版本的设备**
     * 本地存的订阅地址带 `?v=1`。不登记进历史地址的话：
     * - `isBuiltinSub` 认不出来 → TVBox 订阅页会把这条内置订阅**显示出来**
     * - `alignBuiltinUrls` 不会把它升级成新形式 → 一直停在旧地址
     *
     * 实测带不带这个参数都能正常返回（都是 200），所以迁移本身没有副作用。
     */
    "https://gitee.com/WBOX8888/wbox/raw/v1/WBOX.json?v=1"
)

/**
 * 历史上的内置体育订阅地址。
 *
 * 内置地址换过好几次（2026-11-27 一天内就换了三轮），
 * 老用户本地存的可能是其中任意一份。这里集中登记，供两处用：
 * - [SpiderSub.isSports]：历史地址同样按体育订阅对待，不在列表里露出来；
 * - [SpiderSubs.migrateSportsUrl]：就地换成当前可用镜像，避免新旧两份并存。
 *
 * **注意当前在用的三条镜像不写在这里** —— 它们是「有效地址」，
 * 统一放在 [SpiderSites.SPORTS_CONFIG_URLS]，这里只收**已经作废**的。
 *
 * **只增不删**：删掉一条历史地址，就等于让还停在那版地址的用户失去迁移路径。
 */
val LEGACY_SPORTS_URLS: Set<String> = setOf(
    // 最初的内置配置
    "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/guazi-nba.json",
    "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/guazi-nba.json",
    "https://ghproxy.net/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/guazi-nba.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/guazi-nba.json",
    // 第二代（88看球排前面、jar 换成 gs2.jar）
    "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    "https://ghproxy.net/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    /*
     * 第三代（k88-1/2/3.json，只有 88看球）。
     *
     * 2026-11-29 上游把 2、3 号改名成 `k88-2b.json` / `k88-3b.json`
     * （同时加了「☕ 咖啡直播」站，它走独立 jar `kfzb2.jar`）。
     */
    "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-1.json",
    "https://ghproxy.net/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-2.json",
    "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-3.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-1.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-2.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-3.json",
    /*
     * 第四代之前的那批 GitHub 镜像（2026-11-29 晚换成 Gitee 主镜像后的历史地址）。
     *
     * 现在 `SPORTS_CONFIG_URLS` 第一优先是 Gitee 直连，这几条降级成**备用**。
     * 已存过它们的订阅会自动迁移到 Gitee 那条，列表里不会出现两份赛事订阅。
     *
     * 注意：`k88-3b` / `k88-2b` 仍在 `SPORTS_CONFIG_URLS` 里当备用，
     * **不能**放进这里，否则 `isSports` 判定会和新地址混在一起。
     */
    "https://ghproxy.net/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    "https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-guazi2.json",
    /*
     * Gitee 那条带 `?v=1` 的旧形式（2026-11-30 统一成不带参数）。
     *
     * 装过 3.0.53 及更早版本的设备本地存的是带参数的，不登记进来会认不出是内置订阅，
     * 订阅页就把它显示出来了。带不带参数服务端都返回 200，迁移无副作用。
     */
    "https://gitee.com/WBOX8888/wbox/raw/v1/k88-1.json?v=1"
)

/** 一次刷新所有订阅的结果 */
class SubRefreshReport(
    /** 合并去重后的站总数 */
    val totalSites: Int,
    /** 可参与搜索的站数 */
    val searchableSites: Int,
    /** 成功刷到的订阅条数 */
    val okSubs: Int,
    /** 失败的订阅条数 */
    val failedSubs: Int,
    /** 给页面看的一行总结 */
    val message: String
)

object SpiderSubs {

    private const val TAG = "订阅"
    private const val PREF = "libretv_sources"
    private const val KEY = "spider_subs_json"

    @Volatile
    private var cache: List<SpiderSub>? = null

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun list(context: Context): List<SpiderSub> {
        cache?.let { return it }
        val raw = prefs(context).getString(KEY, "") ?: ""
        val out = runCatching { parse(raw) }.getOrElse {
            DebugLog.log(TAG, "订阅列表解析失败：${it.javaClass.simpleName}: ${it.message}")
            emptyList()
        }
        cache = out
        return out
    }

    private fun parse(raw: String): List<SpiderSub> {
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url")
            if (url.isBlank()) return@mapNotNull null
            SpiderSub(
                id = o.optString("id").ifBlank { url.hashCode().toString() },
                name = o.optString("name"),
                url = url,
                enabled = o.optBoolean("enabled", true),
                siteCount = o.optInt("siteCount", 0),
                searchableCount = o.optInt("searchableCount", 0),
                lastAt = o.optLong("lastAt", 0L),
                lastMsg = o.optString("lastMsg"),
                cmsSites = o.optJSONArray("cms")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        val c = arr.optJSONObject(i) ?: return@mapNotNull null
                        val api = c.optString("api")
                        if (api.isBlank()) null
                        else SpiderSites.CmsSite(c.optString("name"), api)
                    }
                }.orEmpty(),
                jarUrl = o.optString("jarUrl"),
                jarMd5 = o.optString("jarMd5")
            )
        }
    }

    fun save(context: Context, subs: List<SpiderSub>) {
        val arr = JSONArray()
        subs.forEach { s ->
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("url", s.url)
                    .put("enabled", s.enabled)
                    .put("siteCount", s.siteCount)
                    .put("searchableCount", s.searchableCount)
                    .put("lastAt", s.lastAt)
                    .put("lastMsg", s.lastMsg)
                    .put("jarUrl", s.jarUrl)
                    .put("jarMd5", s.jarMd5)
                    .put(
                        "cms",
                        org.json.JSONArray().apply {
                            s.cmsSites.forEach { c ->
                                put(JSONObject().put("name", c.name).put("api", c.api))
                            }
                        }
                    )
            )
        }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
        cache = subs
        DebugLog.log(TAG, "已保存 ${subs.size} 条订阅")
    }

    /** 同一条地址不重复添加；返回 false 表示已经在列表里 */
    fun add(context: Context, url: String, name: String = ""): Boolean {
        val u = url.trim()
        if (u.isBlank()) return false
        val cur = list(context)
        if (cur.any { it.url == u }) return false
        val sub = SpiderSub(
            id = System.currentTimeMillis().toString(),
            name = name.trim(),
            url = u
        )
        save(context, cur + sub)
        return true
    }

    /**
     * 找出 VIP 那条订阅（没有就返回 null）。
     *
     * ## 为什么要单独开一个方法
     *
     * 「是不是 VIP 订阅」要同时看**地址和名字**：老数据被
     * `alignBuiltinUrls` 改写过地址，只看 URL 认不出来
     * （详见 [VipSub.matchesVip] 的注释，这是「点停止删不掉」的根因）。
     *
     * 这判断散落在 5 个地方（手机端「我的」、手机订阅页、电视订阅页、
     * 首页两处），各自写一遍必然漏改。统一收在这里，
     * 以后调整判据只改一个地方。
     */
    fun findVip(context: Context): SpiderSub? = runCatching {
        list(context).firstOrNull { VipSub.matchesVip(it.url, it.name) }
    }.getOrNull()

    fun remove(context: Context, id: String) {        val gone = list(context).firstOrNull { it.id == id }
        save(context, list(context).filterNot { it.id == id })
        // 这条订阅带来的采集站也一起摘掉，否则「删了订阅，点播源里还留着几个站」
        if (gone != null && gone.cmsSites.isNotEmpty()) {
            syncCmsSources(context, before = gone.cmsSites, after = emptyList())
        }
        // 立刻把这条订阅带来的站摘掉，不然「删了订阅还能搜到它的站」
        SpiderSites.removeSubSites(context, id)
        // 它带来的站类组件也一起清掉，别越攒越多
        if (gone != null && gone.jarUrl.isNotBlank()) {
            SpiderJars.forget(context, gone.jarUrl, gone.jarMd5)
            SpiderRuntime.reset()
        }
    }

    /**
     * 清掉历史遗留的空订阅（`legacy` + 0 个站 + 默认地址）。
     *
     * 2.9.58~2.9.63 那几版会在全新安装时补出这么一条，用户反馈「每次重装都有」。
     */
    fun dropEmptyLegacy(context: Context) {
        val cur = list(context)
        val kept = cur.filterNot {
            it.siteCount == 0 && (it.id == "legacy" || it.url.contains("xiaobai666"))
        }
        if (kept.size != cur.size) {
            save(context, kept)
            DebugLog.log(TAG, "已清理空的默认订阅（${cur.size - kept.size} 条）")
        }
    }

    fun setEnabled(context: Context, id: String, on: Boolean) {
        save(context, list(context).map { if (it.id == id) it.copy(enabled = on) else it })
    }

    fun rename(context: Context, id: String, name: String) {
        save(context, list(context).map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /**
     * 老版本只有一份全局配置（`SpiderSites.savedConfigUrl`）。
     *
     * 升级上来时如果不补这一步，用户的站点还在、但订阅页是空的，
     * 看起来像「源丢了」，点刷新还会把站点洗成默认那份。所以把老地址补成一条订阅，
     * 且标记成「已导入」——不重新拉，避免升级后第一次打开就卡一次网络。
     */
    fun migrateIfNeeded(context: Context) {
        if (list(context).isNotEmpty()) return
        val oldUrl = SpiderSites.savedConfigUrl(context)
        /*
         * **内置站不算「老用户有配置」。**
         *
         * 2.9.58 把瓜子内置进来之后，全新安装的站列表里也有 1 条（subId=builtin），
         * 于是这里的迁移逻辑误判成「升级上来的老用户」，凭空补出一条
         * 「默认订阅（0 个站）」—— 用户每次重装都会看到它，还以为是我预置的垃圾。
         */
        val sites = SpiderSites.list(context).filter { it.subId != "builtin" }
        if (oldUrl.isBlank() && sites.isEmpty()) return
        val sub = SpiderSub(
            id = "legacy",
            name = "默认订阅",
            /*
             * 只用「用户以前真的用过的地址」。以前这里是 oldUrl.ifBlank { 默认地址 }，
             * 于是全新安装也会凭空冒出一条指向 xiaobai666.json 的「默认订阅」。
             * 用户明确要求：不要任何预置订阅。
             */
            url = oldUrl,
            enabled = true,
            siteCount = sites.size,
            searchableCount = sites.count { it.searchable },
            lastAt = System.currentTimeMillis(),
            lastMsg = "从旧版本迁移，${sites.size} 个站"
        )
        save(context, listOf(sub))
        DebugLog.log(TAG, "已把旧配置迁移成 1 条订阅（${sites.size} 个站）")
    }

    /**
     * 把**旧的内置体育订阅地址**换成当前 [SpiderSites.SPORTS_CONFIG_URL]。
     *
     * ## 为什么需要这一步
     *
     * [SpiderSubs.add] 会把地址原样存进 SharedPreferences。内置地址一旦改过
     * （2026-11-27 一天内从 `guazi-nba.json` 换到 `k88-guazi2.json`、
     * 再换成三条镜像 k88-1/2/3.json），老用户的本地记录还指着旧地址 ——
     * 只改代码里的地址对他们**完全无效**：
     *
     * 1. 进体育页时按地址判断「有没有体育订阅」会不成立，
     *    于是再 `add` 一条新的，列表里同时存在新旧两份；
     * 2. 旧那份还带着老 jar 的 md5，`refreshAll` 每次都会拉一份过时配置。
     *
     * 所以这里把「所有历史内置地址」就地换成**当前探测可用的那条镜像**，
     * 并且**只改体育那一条**，用户自己加的订阅一律不碰。
     *
     * 注意：地址已经是三条镜像之一的不动 —— 它们都有效，
     * 具体用哪条由 [SpiderSites.resolveSportsConfigUrl] 在拉取时决定。
     *
     * 幂等：没有历史地址时什么都不做，可以在启动时无脑调用。
     * **阻塞**（要探测镜像），调用方必须在 IO 线程。
     */
    fun migrateSportsUrl(context: Context) {
        val all = list(context)
        if (all.isEmpty()) return
        if (all.none { it.url in LEGACY_SPORTS_URLS }) return

        // 只在确实需要迁移时才探测镜像，避免每次启动都多发一轮请求
        val cur = runCatching { SpiderSites.resolveSportsConfigUrl(context = context) }
            .getOrDefault(SpiderSites.SPORTS_CONFIG_URLS.first())

        var changed = 0
        val next = all.map { sub ->
            if (sub.url in LEGACY_SPORTS_URLS) {
                changed++
                /*
                 * 站点要跟着作废：旧配置给的站 key 可能和新配置不一致，
                 * 留着会和后面刷新出来的新站重名。清掉让 refreshAll 重建。
                 */
                sub.copy(url = cur, siteCount = 0, searchableCount = 0, lastMsg = "")
            } else {
                sub
            }
        }
        if (changed == 0) return

        save(context, next)
        DebugLog.log(TAG, "体育订阅地址已迁移到 $cur（$changed 条）")
    }

    /**
     * 把「内置订阅」的地址同步成当前代码里的首选镜像。
     *
     * ## 为什么需要（用户 2026-11-30 反馈「日志里没有从 Gitee 拉取」）
     *
     * `refreshAll` 用的是**订阅记录里存下来的那个 url**（`sub.url`），
     * 而订阅一旦保存过就不会自己变。所以哪怕代码里把 Gitee 排到了第一优先，
     * 老用户本地存的还是上次那个 ghfast 地址 —— 刷新永远走老地址，
     * `resolveVodConfigUrl` 根本不会被调用，日志里自然也看不到 Gitee。
     *
     * 这里在刷新前先「对齐」：如果这条订阅**属于内置的那几类**
     * （点播内置地址、赛事内置地址、以及它们的历史地址），
     * 就把 url 换成当前解析出来的首选镜像。
     *
     * **只动内置的**：用户自己粘进来的第三方订阅地址一概不碰 ——
     * 那是用户自己维护的，改了就把他的源弄没了。
     *
     * 幂等，阻塞（要探测镜像），调用方必须在 IO 线程。
     *
     * @return 迁移后的订阅列表（可能和传入的同一个对象）
     */
    fun alignBuiltinUrls(
        context: Context,
        subs: List<SpiderSub>,
        /**
         * 是否连 VIP 订阅一起对齐。
         *
         * TVBox 订阅页的「刷新全部」传 false —— 用户 2026-11-30 明确要求
         * 「TVBox 里的刷新全部不能去刷新 VIP 订阅的配置」。
         * 连地址都不该动：VIP 的地址变更只应该由「我的 → VIP 订阅 → 更新」
         * （要过密码校验）那一处负责，否则 TVBox 页随手一刷就改了 VIP 的记录。
         */
        includeVip: Boolean = true
    ): List<SpiderSub> {
        if (subs.isEmpty()) return subs
        val vodUrls = SpiderSites.VOD_CONFIG_URLS.toSet()
        val sportsUrls = SpiderSites.SPORTS_CONFIG_URLS.toSet()
        // 内置的当前地址 + 历史地址，都算「内置」
        val allVod = vodUrls + LEGACY_VOD_URLS
        val allSports = sportsUrls + LEGACY_SPORTS_URLS

        var changed = 0
        var vodTarget: String? = null
        var sportsTarget: String? = null

        val next = subs.map { sub ->
            when {
                /*
                 * **VIP 订阅走单独的迁移**，不参与点播那套「地址对齐」。
                 *
                 * 之前这里是直接 `-> sub`（放行不改），解决了「停止删不掉」——
                 * 因为点播对齐会把 VIP 地址改写成 `gitee.com/…/WBOX.json`，
                 * 改完 `isVipUrl` 就认不出来，停止按钮的 remove 不执行。
                 *
                 * 但放行带来另一个问题：用户在老版本上存的 `gh-proxy` 地址
                 * **永远停在 GitHub 上**，用户看日志问「不是 gitee 优先吗」。
                 *
                 * 所以这里改成：只把老的 GitHub 地址**升级成新的 Gitee 首选**，
                 * 目标地址从 `VipSub` 自己的候选列表取（不碰点播那套），
                 * 升级后仍然是标准的 VIP 候选地址，`matchesVip` 照样认得出。
                 */
                VipSub.matchesVip(sub.url, sub.name) -> {
                    /*
                     * `includeVip = false` 时**原样返回，连地址都不动**。
                     *
                     * 用户 2026-11-30 要求「TVBox 的刷新全部不能去刷新 VIP 订阅的配置」。
                     * 光跳过拉取还不够 —— 对齐这一步也会 `sub.copy(url = ...)` 并写回，
                     * 等于 TVBox 页一刷就改了 VIP 的记录。这里直接放行。
                     */
                    if (!includeVip) return@map sub
                    val target = VipSub.preferredUrl()
                    if (target.isBlank() || sub.url == target) sub
                    else {
                        changed++
                        DebugLog.log(TAG, "VIP 订阅地址升级：${sub.url} → $target")
                        sub.copy(url = target)
                    }
                }
                sub.url in allVod -> {
                    // 已经是当前首选那条就不用动
                    if (sub.url in vodUrls) return@map sub
                    val t = vodTarget ?: runCatching {
                        SpiderSites.resolveVodConfigUrl(context = context)
                    }.getOrDefault(SpiderSites.VOD_CONFIG_URLS.first()).also { vodTarget = it }
                    changed++
                    DebugLog.log(TAG, "点播订阅地址对齐：${sub.url} → $t")
                    sub.copy(url = t)
                }
                sub.url in allSports -> {
                    if (sub.url in sportsUrls) return@map sub
                    val t = sportsTarget ?: runCatching {
                        SpiderSites.resolveSportsConfigUrl(context = context)
                    }.getOrDefault(SpiderSites.SPORTS_CONFIG_URLS.first()).also { sportsTarget = it }
                    changed++
                    DebugLog.log(TAG, "赛事订阅地址对齐：${sub.url} → $t")
                    sub.copy(url = t)
                }
                else -> sub
            }
        }
        if (changed == 0) return subs
        DebugLog.log(TAG, "内置订阅地址已对齐（$changed 条）")
        return next
    }

    /**
     * 把所有启用中的订阅刷一遍，合并去重后整份写进 [SpiderSites]。
     *
     * **同步阻塞**，调用方必须放在 IO 线程。单条订阅失败不影响其它订阅 ——
     * 一份地址挂了就把用户的全部源清空，是这几版里最容易踩的坑。
     *
     * 全部订阅都失败时**保留原来的站列表**不动，只更新订阅状态；
     * 否则断网状态下打开一次订阅页，站就全没了。
     *
     * ## VIP 订阅的刷新权限（用户 2026-11-30 明确）
     *
     * > 「VIP 订阅的配置刷新只能靠 VIP 订阅的更新按钮或者开启按钮来重新下载更新」
     *
     * `includeVip` 全项目**只允许两个地方传 true**：
     *
     * | 位置 | 场景 |
     * |---|---|
     * | `PhoneMine.VipPwdDialog` | 手机端「我的 → VIP 订阅」的启用 / 更新 |
     * | `HomeScreen.TvVipPwdDialog` | 电视端同一个弹窗 |
     *
     * 这两处都必须先过密码校验才会走到刷新。
     *
     * 其余所有入口（TVBox 订阅页的刷新全部、启动时的补站名迁移、
     * 首页下拉刷新）一律用默认值 false —— **连 VIP 的地址对齐也不做**，
     * 见 `alignBuiltinUrls(includeVip = ...)`。
     *
     * @param includeVip 是否把 VIP 订阅也算进去，默认 false
     */
    fun refreshAll(
        context: Context,
        includeVip: Boolean = false,
        onEach: (SubRefreshReport) -> Unit = {}
    ): SubRefreshReport {
        val raw = list(context)
        if (raw.isEmpty()) {
            return SubRefreshReport(0, 0, 0, 0, "还没有订阅，先添加一条")
        }
        /*
         * ===== 先把内置订阅的地址对齐到当前首选镜像（2026-11-30）=====
         *
         * 用户反馈「日志里没有从 Gitee 拉取」。
         *
         * 根因：下面拉取用的是 `sub.url` —— **订阅记录里存下来的那个地址**，
         * 存过之后就不会自己变。所以哪怕代码里把 Gitee 排到第一优先，
         * 老用户本地存的是上次那个 ghfast 地址，刷新永远走老地址，
         * `resolveVodConfigUrl`（以及它的 Gitee 优先逻辑）根本不会被调用。
         *
         * 这里在拉取前先对齐一次，只动**内置的那几类**（点播/赛事 +
         * 它们的历史地址），用户自己粘的第三方订阅一概不碰。
         * 对齐结果会写回，下次就不用再探测。
         */
        val subs = alignBuiltinUrls(context, raw, includeVip = includeVip)
        if (subs !== raw) {
            // 地址变了：写回订阅表，让界面上的地址也跟着更新
            runCatching { save(context, subs) }
                .onFailure { DebugLog.log(TAG, "对齐后的订阅写回失败：${it.javaClass.simpleName}") }
        }
        val jarsBefore = SpiderJars.list(context).map { it.name }.sorted()
        val merged = LinkedHashMap<String, SpiderSite>()
        var ok = 0
        var failed = 0
        val updated = ArrayList<SpiderSub>(subs.size)

        subs.forEach { sub ->
            /*
             * **VIP 订阅不参与这里的「刷新全部」。**
             *
             * 用户反馈这是个 bug：在 TVBox 订阅页点刷新，把 VIP 源也一起拉了。
             * VIP 的刷新只应该由「我的 → VIP 订阅 → 更新」触发（还要先过密码校验）。
             */
            if (!includeVip && VipSub.matchesVip(sub.url, sub.name)) {
                /*
                 * VIP 不在这次刷新范围内，但**它已有的站必须原样带进合并结果**。
                 *
                 * 2.9.95 我只写了 `updated.add(sub); return@forEach` —— 站点没进 merged，
                 * 最后 `save(merged)` 就把 VIP 的站从列表里洗掉了，
                 * 表现就是「点刷新全部，VIP 源消失」。
                 */
                updated.add(sub)
                DebugLog.log(TAG, "VIP 订阅不在本次刷新范围内（只由「我的 → VIP」更新），已有站原样保留")
                SpiderSites.list(context)
                    .filter { it.subId == sub.id }
                    .forEach { merged.putIfAbsent(it.api, it) }
                return@forEach
            }
            if (!sub.enabled) {
                // 停用的订阅：站点照样留在合并结果里？不。停用就是「这次别用它」，
                // 但历史站点仍要保留可读信息，这里把它的站重新塞回去没有意义，
                // 所以直接从合并集里排除，只保留记录本身。
                updated.add(sub)
                return@forEach
            }
            val r = SpiderSites.fetchAndParse(sub.url)
            if (!r.ok || r.sites.isEmpty()) {
                failed++
                val msg = r.message.ifBlank { "拉取失败" }
                DebugLog.log(TAG, "订阅「${sub.title}」刷新失败：$msg")
                updated.add(sub.copy(lastAt = System.currentTimeMillis(), lastMsg = msg))
                // 这条订阅上次成功过：保留它原来的站点，别因为这次超时把它抹掉。
                // 老版本迁移来的站没有 subId（空串），所以 legacy 那条要把空串的也认回来。
                if (sub.siteCount > 0) {
                    SpiderSites.list(context)
                        .filter { it.subId == sub.id || (sub.id == "legacy" && it.subId.isBlank()) }
                        .forEach { merged.putIfAbsent(it.api, it) }
                }
            } else {
                ok++
                /*
                 * 配置指定的 jar 先落地。
                 *
                 * 这是「站能识别但搜不到」的头号原因：配置里的站类（如 csp_HeTun4K）
                 * 只存在于作者自己那份 jar 里，内置 jar 里根本没有这个类 ——
                 * 建站返回 null，搜索自然永远是空的。
                 * 下载失败不算整体失败（内置 jar 里的站照样能用），只记日志。
                 */
                if (r.spiderJar.isNotBlank()) {
                    val jar = SpiderJars.ensure(context, r.spiderJar, r.spiderJarMd5, kind = "c")
                    if (jar == null) {
                        DebugLog.log(TAG, "订阅「${sub.title}」的 jar 没拉下来：${r.spiderJar}")
                        // 后台自动重试：下到就热生效，用户不用重启、也不用干等
                        scheduleJarRetry(context, r.spiderJar, r.spiderJarMd5, "c")
                    }
                }
                /*
                 * 站点自带的 jar（TVBox「独立 jar 站」写法）。
                 *
                 * 这类配置的每个站各带一份 jar（`"jar": ".../dbku.jar"`），
                 * 类只在那份 jar 里 —— 顶层的 `spider` 字段根本管不到它。
                 * 不下载就永远是「能识别、搜不到、蜂蜜能播」。
                 * 同一 md5 只存一份，几十个站共用同一 jar 时不会重复下。
                 */
                var siteJars = 0
                var skipped = 0
                /*
                 * 站点级 jar 只下前若干个，剩下的**留到真正用到时再下**。
                 *
                 * 一份配置里可能有几十个站各带 jar；全下完才能刷新完的话，
                 * 网络差时用户看到的就是「一直处理中」（实测）。站点 jar 只有在
                 * 建站找不到类时才需要，所以懒加载完全够用。
                 */
                /*
                 * **站点 jar 一律丢到后台下，刷新本身立刻返回。**
                 *
                 * 实测：几十个 jar 串行下要 3~5 分钟，用户只看到「一直处理中」。
                 * 站点列表已经解析好了，jar 什么时候下载完不影响「加订阅成功」这件事；
                 * 真正用到某个站时（SpiderRuntime.newSite）会先懒加载一次，
                 * 后台这份只是提前预热。
                 */
                val pending = r.sites.filter { it.jarUrl.isNotBlank() }
                if (pending.isNotEmpty()) {
                    Thread {
                        pending.forEach { st ->
                            runCatching {
                                SpiderJars.ensure(context, st.jarUrl, st.jarMd5, kind = "s")
                            }
                        }
                        DebugLog.log(TAG, "订阅「${sub.title}」的 ${pending.size} 个站点 jar 已在后台下载完")
                    }.apply { isDaemon = true; name = "jar-prefetch" }.start()
                    skipped = pending.size
                }
                if (siteJars > 0) {
                    DebugLog.log(TAG, "订阅「${sub.title}」另带 $siteJars 个站点级 jar")
                }
                if (skipped > 0) {
                    DebugLog.log(TAG, "订阅「${sub.title}」的 $skipped 个站点 jar 改为后台下载")
                }
                /*
                 * 订阅里出现的域名全部登记，刷新完立刻预热。
                 * 这样「装好 → 加订阅 → 点影片」不用等，也不必去别的 App 蹭缓存。
                 */
                runCatching {
                    val sb = StringBuilder()
                    r.sites.forEach { st ->
                        sb.append(st.ext).append(' ')
                        sb.append(st.jarUrl).append(' ')
                        sb.append(st.cfgJarUrl).append(' ')
                    }
                    SpiderBridge.collectHosts(sb.toString())
                    SpiderBridge.warmNow()
                }

                val searchable = r.sites.count { it.searchable }
                /*
                 * ===== 去重键必须是 `api + ext`，不能只用 api（2026-11-29 修）=====
                 *
                 * 用户反馈「订阅里加了『🌼茉莉 • 1080🌼』，重新获取了也搜不到」。
                 *
                 * 查日志：配置里 27 个可搜站，实际只搜了 23 个，茉莉完全没出现。
                 * 根因就是这一行 —— 用 `api` 当 map 的 key 做去重：
                 *
                 * | api | 先到（保留） | 后到（被丢） |
                 * |---|---|---|
                 * | `csp_AppGet` | 🐧咕咕 | 🌼**茉莉** |
                 * | `csp_MxOne` | 🐤叽哔 | 🍅**番茄** |
                 * | `csp_XYQHiker` | 🍎红果 | 🍚**去看吧** |
                 * | `csp_App99` | 🍚半日 | 🎬**剧圈** |
                 *
                 * 同一个 spider 类（如 `AppGet`）可以服务**多个不同站点**，
                 * 靠构造时传进去的 `ext`（url / dataKey / host…）区分。
                 * 只看 api 就把这些站当成重复，等于后 4 个站永远进不了列表 ——
                 * 连搜索请求都发不出去，用户看到的就是「搜不到」。
                 *
                 * 现在用 `api|ext|key` 组合键：
                 * - 茉莉(ext有url) 和 咕咕(ext有url但url不同) → 两个不同 key，都保留 ✅
                 * - 「🍎红果」和「🍚去看吧」api 和 ext 都一样（都是空 ext），
                 *   只靠 key 区分 —— 光比 api+ext 还是会吃掉一个，所以要带 key ✅
                 * - 同一份配置重复导入 → 三样全同，正常去重 ✅
                 */
                r.sites.forEach { s ->
                    val dedupKey = s.api + "|" + (s.ext ?: "") + "|" + s.key
                    merged.putIfAbsent(dedupKey, s.copy(subId = sub.id))
                }
                updated.add(
                    sub.copy(
                        siteCount = r.sites.size,
                        searchableCount = searchable,
                        lastAt = System.currentTimeMillis(),
                        lastMsg = r.message.ifBlank { "${r.sites.size} 个站（可搜 $searchable 个）" },
                        cmsSites = r.cmsSites,
                        jarUrl = r.spiderJar,
                        jarMd5 = r.spiderJarMd5
                    )
                )
            }
        }

        val report = if (ok == 0 && failed > 0) {
            // 一条都没成功：站列表原样不动
            val cur = SpiderSites.list(context)
            SubRefreshReport(
                cur.size, cur.count { it.searchable }, 0, failed,
                "全部订阅都没拉到（$failed 条失败），已保留原来的 ${cur.size} 个站"
            )
        } else {
            /*
             * ===== 把「不属于任何订阅」的站原样带上（2026-12-01 修）=====
             *
             * 这里原本是 `val sites = merged.values.toList()` —— 站列表**完全由订阅重建**。
             * 于是任何没有归属订阅的站都会被这一次刷新悄悄洗掉：
             * - 老版本 `autoImportOnce` / 手工导入留下的站（`subId` 为空）
             * - 订阅被删掉、但它的站还在的时候
             *
             * 洗掉之后的表现是「刷新了一次全部，源就没了，
             * `searchable()` 返回空 → 搜什么都搜不到」，用户完全看不出是哪一步弄丢的。
             *
             * 现在把这些孤儿站按同样的去重键并回来：它们不是任何订阅的，
             * 刷新就没有资格删它们。真要删，走 `removeSubSites` / 删订阅。
             */
            val ownedIds = subs.map { it.id }.toSet()
            val orphans = SpiderSites.list(context).filter {
                it.subId.isBlank() || it.subId !in ownedIds
            }
            orphans.forEach { s ->
                merged.putIfAbsent(s.api + "|" + (s.ext ?: "") + "|" + s.key, s)
            }
            val sites = merged.values.toList()
            val total = sites.size
            val searchable = sites.count { it.searchable }
            SpiderSites.save(context, sites, updated.firstOrNull { it.enabled }?.url.orEmpty())
            val cmsCount = updated.filter { it.enabled }.sumOf { it.cmsSites.size }
            SubRefreshReport(
                total, searchable, ok, failed,
                buildString {
                    append("共 $total 个站（可搜 $searchable 个）")
                    if (cmsCount > 0) append(" + $cmsCount 个采集站")
                    if (failed > 0) append("，$failed 条订阅失败")
                }
            )
        }

        /*
         * jar 集合变了就重建引擎（多了/少了组件）。
         *
         * 不重建的话，DexClassLoader 还是老的那一份 —— 新下载的 jar 里的站
         * 依然「类找不到」，用户会以为刷新没生效。重建要把站实例一起丢掉，
         * 否则旧实例和新加载器的 Spider 基类不是同一个 Class（详见 SpiderRuntime.reset）。
         */
        val jarsAfter = SpiderJars.list(context).map { it.name }.sorted()
        if (jarsAfter != jarsBefore) {
            SpiderRuntime.reset()
            DebugLog.log(TAG, "引擎组件变化：${jarsBefore.size} → ${jarsAfter.size} 个 jar，已重建运行时")
        }

        // 采集站：随订阅一起增删（详见 syncCmsSources 的注释）
        syncCmsSources(
            context,
            before = subs.flatMap { it.cmsSites },
            after = updated.filter { it.enabled }.flatMap { it.cmsSites }
        )

        save(context, updated)
        onEach(report)
        DebugLog.log(TAG, "刷新完成：${report.message}")

        /*
         * 订阅刷新完就预热赛事页（用户 2026-11-30 要求「获取到订阅后就开始预热」）。
         *
         * 这时候 jar 刚下载/更新完，站点列表也是最新的 —— 正是预热的时机。
         * warmup 内部自己有 90 秒节流，而且在后台线程跑，不会拖慢这次刷新返回。
         * 没有赛事站时它直接 return，不会有网络请求。
         */
        runCatching { com.libretv.tv.data.sports.SportsSpider.warmup(context) }
            .onFailure { DebugLog.log(TAG, "赛事预热启动失败：${it.javaClass.simpleName}") }

        return report
    }

    /**
     * 把订阅里的苹果CMS采集站同步进「点播源」。
     *
     * 只动订阅带来的那批（[before]），不碰用户自己手输的站：
     * - 配置里已经删掉的采集站 → 从点播源移除
     * - 新出现的 → 加入（同地址不重复）
     *
     * 不做这一步的后果很直白：171751.xyz 那份配置有 4 个采集站 + 1 个 spider 站，
     * 只导入 spider 站的话用户看到「5 个源只认出 1 个」。
     */
    private fun syncCmsSources(
        context: Context,
        before: List<SpiderSites.CmsSite>,
        after: List<SpiderSites.CmsSite>
    ) {
        val beforeApis = before.map { it.api }.toSet()
        val afterApis = after.map { it.api }.toSet()
        if (beforeApis == afterApis) return
        runCatching {
            val sm = com.libretv.tv.data.SourceManager(context)
            val cur = sm.getVodSources().toMutableList()
            val drop = beforeApis - afterApis
            if (drop.isNotEmpty()) cur.removeAll { it.apiUrl in drop }
            var added = 0
            after.forEach { c ->
                if (cur.none { it.apiUrl == c.api }) {
                    cur.add(VodSource(c.name.ifBlank { c.api }, c.api))
                    added++
                }
            }
            if (drop.isNotEmpty() || added > 0) {
                sm.saveVodSources(cur)
                DebugLog.log(TAG, "采集站同步：新增 $added 个，移除 ${drop.size} 个")
            }
        }.onFailure {
            DebugLog.log(TAG, "采集站同步失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 页面用：不加网络请求，只数一下当前站列表里属于这条订阅的站 */
    fun siteCountIn(context: Context, subId: String): Int =
        SpiderSites.list(context).count { it.subId == subId }

    /**
     * 配置 jar 下载失败后**后台自动重试**。
     *
     * 以前是「失败就退回内置 jar、等下次刷新才可能好」，用户体感就是
     * 「要等很久才恢复正常」。现在按 30s / 60s / 120s / 240s 退避重试 4 次，
     * 拿到新 jar 立刻调用 [SpiderRuntime.reset] 让加载器重建 —— 不用重启 App。
     */
    private fun scheduleJarRetry(context: android.content.Context, url: String, md5: String, kind: String) {
        Thread {
            val delays = longArrayOf(30_000L, 60_000L, 120_000L, 240_000L)
            for ((i, d) in delays.withIndex()) {
                try {
                    Thread.sleep(d)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                val f = runCatching { SpiderJars.ensure(context, url, md5, kind) }.getOrNull()
                if (f != null) {
                    DebugLog.log(TAG, "配置 jar 重试成功（第 ${i + 1} 次），加载器已重置")
                    runCatching { SpiderRuntime.reset() }
                    return@Thread
                }
            }
            DebugLog.log(TAG, "配置 jar 重试 4 次仍失败，继续使用内置版本")
        }.apply { isDaemon = true; name = "jar-retry" }.start()
    }
}
