package com.libretv.tv.data.spider

import android.content.Context
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.HttpClient
import com.libretv.tv.data.VodSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * TVBox 配置里的 `type=3` 站点（spider 站）。
 *
 * 和 CMS 采集站（`type=1`，apiUrl 是 `https://xxx/api.php/provide/vod/`）不同，
 * 这种站的 `api` 是 `csp_Douban` 这种类名，真正干活的是 jar 里的那个类。
 * 所以它的 `api` 不能当 URL 用 —— 在项目里我把它原样塞进 [VodSource.apiUrl]，
 * 靠 `csp_` 前缀在 [com.libretv.tv.data.VodApi] 里分流（见那边注释）。
 *
 * **显示名必须用 `key`，不能用 `name`**：这份配置的 `name` 是给 TVBox 首页
 * 当"提示文案"用的，实际内容是一堆群号/更新日期（`🐮小白免费分享 • Q群595262500🐮`、
 * `🔄更新日期•11月11日🔄`），拿来当站名用户根本认不出是哪个站。
 */
data class SpiderSite(
    /** 干净的站名，如「豆瓣」「多多4K」 */
    val key: String,
    /**
     * 配置里的原始站名，可能带表情/特殊符号，如「🌀咕噜 • 4K🌀」。
     *
     * 界面上显示这个（和蜂蜜一致），[key] 留作内部标识/排序/日志。
     * 空串时退回 [key]。
     */
    val displayName: String = "",
    /** 原值，如 `csp_Douban` */
    val api: String,
    /** 原样保存的 JSON 文本，站点 init 时按需自己解析；空串表示这个站不要参数 */
    val ext: String = "",
    /** 配置里 `searchable` 不为 0 才参与多源聚合搜索（0 是给 TVBox 首页留的导航站） */
    val searchable: Boolean = true,
    /** 配置里 `quickSearch` 为 1：支持轻量快搜，搜索时可以少拉详情 */
    val quickSearch: Boolean = false,
    /** 支持分类筛选参数（filters），分类页要展开筛选条时才用得上 */
    val filterable: Boolean = false,
    /** 配置里给的单站超时（秒），0 表示用全局默认 */
    val timeout: Int = 0,
    /**
     * 这条站来自哪条订阅（[SpiderSubs] 里的 id）。
     *
     * 多订阅合并之后，页面上要能回答「这个站是哪份配置带来的」；
     * 空串表示老版本单配置时代留下的站，或者手工加的站。
     */
    val subId: String = "",
    /**
     * 站点自带的 jar（TVBox 的「独立 jar 站」写法）。
     *
     * 有的配置不给整份 `spider`，而是每个站自带一个 jar：
     * `"jar": "http://xxx/jar/dbku.jar;md5;561b…"`。这类站点的类**只**在那个 jar 里，
     * 内置 jar 和配置顶层 jar 都没有 —— 不下载它就永远「建站返回 null、搜索空」。
     */
    val jarUrl: String = "",
    val jarMd5: String = "",
    /**
     * 它所属订阅的顶层 `spider` jar（配置级）。
     *
     * 蜂蜜影视是「一个 jar 一个 ClassLoader」，站点类从自己那份 jar 里加载；
     * 我们也照这个来 —— 不把多份 jar 混进同一个 loader，否则同名类（Proxy 之类）
     * 互相顶替，就会出现「这个站能搜不能播」。
     */
    val cfgJarUrl: String = "",
    val cfgJarMd5: String = ""
) {
    /** 类名，去掉 `csp_` 前缀 */
    val simple: String get() = api.removePrefix("csp_")

    fun toVodSource(): VodSource = VodSource(key, api)
}

/**
 * 站列表的解析、持久化。
 *
 * 存在 SharedPreferences 里而不是数据库：几十个站而已，启动时一次性读进内存，
 * 比每次搜索都查库快，也不会因为多线程读写引入一致性问题。
 */
object SpiderSites {

    private const val TAG = "SpiderSite"
    private const val PREF = "libretv_sources"
    private const val KEY_LIST = "spider_sites_json"

    /**
     * **建站就会把进程搞崩的站 —— 一律不拉起**（2026-12-01 实测）。
     *
     * `csp_Apple4K`（🍎苹果 • 4K）：唯一子类是 `AppDrama`，它的 `init` 会走 jar 里
     * 混淆合并过的 `mgz` 包，在 GC 阶段触发 ART 的 `LogHeapCorruption` 直接 abort。
     * 单站可 100% 复现，跟并发、内存、JIT、QuickJS 都无关。详见 [searchable] 的注释。
     *
     * 加新条目之前**务必单独验证**：把它设为唯一可搜站跑一次，确认是它造成的。
     * 不要因为"某个站搜不到"就往这里塞 —— 这里只放会让进程 abort 的。
     */
    val CRASH_SITES: Set<String> = emptySet()
    /*
     * 现在是空的：`csp_Apple4K` 已随「换干净版 catvod 引擎」一起修好。
     *
     * 它当初必崩的原因不是站点本身，而是仓库里那份**混淆版 catvod.dex**：
     * 8262 个类里 5 个用 sun.misc.Unsafe 直接写对象字段，绕过 GC 写屏障 →
     * 并发复制式 GC 下出现悬垂引用 → ART 在标记阶段 LogHeapCorruption 直接 abort。
     * 换成 FongMi `catvod` 源码编的 `catvod-clean.dex`（230 类 / 0 处 Unsafe）后，
     * 该站可正常搜索。完整证据链见 LibreTV-Native 仓库 docs/APPLE4K-CRASH.md 第七、八节。
     *
     * 加新条目之前必须单站验证：设成唯一可搜站跑一次，确认是它导致进程 abort。
     */
    private const val KEY_URL = "spider_config_url"

    /**
     * 上次探测成功的赛事订阅镜像地址（跨进程持久化）。
     *
     * 用户 2026-11-29 反馈「首次进隐藏界面站点加载太慢」：
     * 每次冷启动都要把三条镜像**同时探一遍**，最慢那条要 8 秒才放弃，
     * 用户就得对着加载中干等。
     *
     * 把上次成功的镜像记下来，下次启动直接用，立刻开始拉配置；
     * 同时在后台静默验证一次，真的挂了再换下一条 —— 用户全程无感。
     */
    private const val KEY_SPORTS_MIRROR = "sports_mirror_last_ok"

    /** 上次「启动自动导入」尝试的时间点；失败后 24 小时内不再重试 */
    private const val KEY_AUTO_TRY = "spider_auto_import_at"
    private const val AUTO_RETRY_GAP_MS = 24L * 60 * 60 * 1000

    /**
     * 点播订阅的镜像列表，**按优先级排列**。
     *
     * ## 为什么两条（用户 2026-11-30 要求）
     *
     * - ① Gitee：国内直连，不受 GitHub 抽风影响，是**首选**
     * - ② GitHub + ghfast：Gitee 挂了或者被限流时兜底
     *
     * 原来只有一个 `DEFAULT_CONFIG_URL` 常量写到 GitHub，
     * Gitee 那条虽然早就存在却没被用上。
     *
     * 探测策略和赛事订阅一致（见 [resolveSportsConfigUrl]）：
     * 上次成功的镜像记在 prefs 里，冷启动直接用，后台静默复验。
     *
     * 注意：Gitee 的 raw 地址会 302 跳到 `raw.giteeusercontent.com`，
     * 我们的 OkHttp 默认 `followRedirects=true`，会自动跟随，不用特殊处理。
     */
    /**
     * 点播内置配置地址（**VIP 订阅也直接复用这份**）。
     *
     * ## 为什么只有一份（用户 2026-11-30 指出重复）
     *
     * 用户问：「VIP 订阅地址不就是点播内置吗，怎么重复在写？」
     *
     * 对，就是同一个资源：VIP 订阅和点播内置指向**同一份 `WBOX.json`**，
     * 同一个 Gitee 仓库、同一个文件、27 个站、同一个 allspider.jar。
     * 区别只在业务语义 —— VIP 那条要密码才能启用。
     *
     * 以前 `VipSub` 自己维护了一套 base64 候选列表，后果是：
     * - 改成 Gitee 优先时只改了这里，VIP 那边忘了 → 日志还在走 GitHub
     * - 两份列表内容不一致 → VIP 地址被对齐逻辑改写成点播地址后认不出来 →
     *   点「停止」不删订阅
     *
     * 现在 `VipSub.candidates()` 直接返回这份列表，改一处两边同时生效。
     *
     * ## 顺序即优先级
     *
     * Gitee（自建、最可控）→ gh-proxy → ghfast → ghproxy.net。
     * 2026-11-30 凌晨 GitHub 那份配置被删过一次，所以 Gitee 必须排第一。
     */
    /*
     * 用户 2026-12-01 指定：**只用这一条**。
     *
     * 原来是「Gitee 优先 + ghfast + jsDelivr」三选一探测。现在统一到
     * ghfast 加速的 GitHub raw，一条到底 —— 好处是行为可预期，
     * 不会再出现「不同用户拉到的配置不一致」这种难查的问题。
     */
    val VOD_CONFIG_URLS: List<String> = listOf(
        "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json"
    )

    /**
     * 内置默认配置（兼容老调用点）。
     *
     * 语义是「首选那条」而不是「唯一那条」——需要处理镜像回退的地方
     * 请用 [VOD_CONFIG_URLS] 或 [resolveVodConfigUrl]。
     */
    const val DEFAULT_CONFIG_URL =
        "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json"

    /** 上次成功的点播镜像（跨进程持久化） */
    private const val KEY_VOD_MIRROR = "vod_mirror_last_ok"

    /**
     * 选一条可用的点播订阅地址。
     *
     * 顺序：
     * 1. 上次成功的镜像（prefs，命中就直接用 + 后台静默复验）
     * 2. 按 [VOD_CONFIG_URLS] 顺序逐个探测
     * 3. 全挂 → 返回第一条（让上层拿到明确的失败，而不是空串）
     *
     * **同步阻塞**，调用方必须在 IO 线程。
     */
    fun resolveVodConfigUrl(timeoutSec: Long = 8, context: Context? = null): String {
        vodResolved?.let { return it }
        val urls = VOD_CONFIG_URLS

        // ① 上次成功的镜像
        if (context != null) {
            val saved = runCatching {
                prefs(context).getString(KEY_VOD_MIRROR, "")
            }.getOrNull().orEmpty()
            if (saved.isNotBlank() && saved in urls) {
                vodResolved = saved
                Thread({
                    val ok = runCatching {
                        val body = com.libretv.tv.data.HttpClient.getWithCallTimeout(saved, timeoutSec)
                        !body.isNullOrBlank() && body.contains("\"sites\"")
                    }.getOrDefault(false)
                    if (!ok) {
                        DebugLog.log("点播订阅", "缓存镜像已失效，后台重新探测")
                        vodResolved = null
                        resolveVodConfigUrl(timeoutSec, context)
                    }
                }, "vod-verify").apply { isDaemon = true }.start()
                return saved
            }
        }

        // ② 逐个探测（两条，串行就够快；并行收益不大反而多占线程）
        for ((i, u) in urls.withIndex()) {
            val ok = runCatching {
                val body = com.libretv.tv.data.HttpClient.getWithCallTimeout(u, timeoutSec)
                !body.isNullOrBlank() && body.contains("\"sites\"")
            }.getOrDefault(false)
            // 日志带上完整地址：用户排查「到底走了哪条镜像」时一眼能看出来
            DebugLog.log("点播订阅", "镜像 ${i + 1}/${urls.size}：${if (ok) "可用" else "不可用"}（$u）")
            if (ok) {
                vodResolved = u
                if (context != null) {
                    runCatching { prefs(context).edit().putString(KEY_VOD_MIRROR, u).apply() }
                }
                DebugLog.log("点播订阅", "采用镜像：$u")
                return u
            }
        }

        // ③ 全挂
        DebugLog.log("点播订阅", "两条镜像都不可用，退回第一条")
        return urls.first()
    }

    @Volatile
    private var vodResolved: String? = null

    /**
     * 体育订阅（内置）：**三份镜像全部预制，逐个探测，哪个通用哪个**。
     *
     * ## 2026-11-28 脚本连续更新（gs3 → gs9 → gs11）
     *
     * 上游配置只剩**一个站**：`csp_K88Sports`「📺 88看球」。
     * 瓜子体育（`csp_GuaziSports`）已从配置里移除 —— jar 里的实现还在，但不再是内置站点。
     *
     * 当前 jar：`gs11.jar`，19,659 字节，md5 `c95f949b62b3f80bcb7547366d4ee661`。
     * 三条镜像都指向它（实测三条 HTTP 200、md5 一致）。
     *
     * 上游这次的核心改动：
     *
     * 1. **`rtmpcdn.com` 直链拉黑** —— 该域名已废弃：
     *    `www.rtmpcdn.com → source.rtmpcdn.win → www.shopify.com`（DNS 被指向 shopify），
     *    解析失败率 4/6，成功时请求也全失败。这类线路点进去必然黑屏，所以直接不给。
     * 2. **国内线路全部保留，不限条数** —— 实测最稳（最终走 hlsz.yjjcfw.com，H264，分片正常）
     * 3. **其他直链保留**，开赛前探通过的排最前（`PreWarm` 后台预热，
     *    只在「开赛前 10 分钟 ~ 开赛后 4 小时」窗口跑，探测结果缓存 90 秒）
     * 4. `paps.html` 不加 `_t` 参数：它的 `J_get()` 读到字符串末尾（不按 `&` 切分），
     *    会把 `&_t=...` 吞进 id 里导致解析失败
     *
     * ## 为什么做成三条
     *
     * 这几个 GitHub 加速镜像**没有一个长期稳定**：
     * 2026-11-27 当天就先后换过 gh-proxy → ghfast → ghproxy.net，
     * 每次都因为某条挂掉要发版才能救回来。现在三条一起内置，
     * 用 [resolveSportsConfigUrl] 按顺序探，谁通就用谁 ——
     * 某条挂了用户完全无感，也不必等发版。
     *
     * 排序即优先级：gh-proxy 最稳 → ghproxy.net → ghfast。
     * 每条指向**不同的文件名**（k88-1/2/3.json），这样某条镜像挂掉时
     * 不会因为「同名文件被 CDN 缓存住」而影响到另外两条。
     */
    /**
     * 赛事订阅（内置）：**只保留这一条**（用户 2026-11-29 明确要求）。
     *
     * 之前内置三条 GitHub 镜像轮着探，是为了「某条挂了不用发版」。
     * 用户后来自己维护了一份订阅，要求统一走这一条，其余加速链接全部去掉 ——
     * 那就只留它：少一层探测，冷启动也快一点。
     *
     * 配置内容：2 个站
     * - `csp_K88Sports`「📺 88看球」→ 站级 jar `gs14.jar`（英超 / 欧冠 / NBA 分类）
     * - `csp_KFZB`「☕ 咖啡直播」→ 站级 jar `kfzb3.jar`
     *
     * 备用镜像已经没配了。真挂了的话 `resolveSportsConfigUrl` 会退回这一条并让上层报错，
     * 用户在设置里换地址即可。
     */
    /*
     * 用户 2026-12-01 指定：**只用这一条**（与点播同一套镜像规则）。
     */
    val SPORTS_CONFIG_URLS: List<String> = listOf(
        "https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-1.json"
    )

    /**
     * 当前**已确认可用**的那条镜像（进程内缓存）。
     *
     * 探到一条通的就记住，之后不用每次都从第一条重试 ——
     * 否则主镜像挂掉时，每次进体育页都要白等一次超时。
     */
    @Volatile
    private var sportsResolved: String? = null

    /**
     * 体育订阅地址：返回当前可用的那一条。
     *
     * ## 并行探测（2026-11-29 改）
     *
     * 原来是**串行**逐条试：一条挂了要等满 `timeoutSec` 才试下一条。
     * 实测 `ghproxy.net` 那条有时要 22 秒才回 —— 串行的话用户进体育页
     * 要干等 8 秒（超时）再等 8 秒（下一条超时）才能拿到地址。
     *
     * 现在三条**同时发**，然后按列表顺序取第一个可用的：
     * - 总耗时 ≈ 最慢那条（≤ timeoutSec），不再是各条相加
     * - 仍然保持优先级（gh-proxy 最稳，它在就优先用它）
     *
     * **同步阻塞**，调用方必须在 IO 线程。
     * 三条都不通时退回第一条（让后续拉取报错给用户看，而不是给个空地址）。
     */
    fun resolveSportsConfigUrl(timeoutSec: Long = 8, context: Context? = null): String {
        sportsResolved?.let { return it }
        val urls = SPORTS_CONFIG_URLS

        /*
         * ===== 先看上次成功的镜像（跨进程），命中就直接用 =====
         *
         * 用户 2026-11-29 反馈「首次进隐藏界面站点加载太慢」——
         * 每次冷启动都要把三条镜像同时探一遍，最慢那条要 8 秒才放弃，
         * 这段等待完全花在「确认哪条能用」上，而绝大多数时候答案和上次一样。
         *
         * 现在记下上次成功的地址直接用，探测挪到后台：
         * - 镜像没变 → 用户完全感觉不到这次「探测」
         * - 镜像真挂了 → 后台换到可用的那条并写回 prefs，下次就对了；
         *   本次如果拉取失败，上层本来就会报错并允许重试
         */
        if (context != null) {
            val saved = runCatching {
                prefs(context).getString(KEY_SPORTS_MIRROR, "")
            }.getOrNull().orEmpty()
            if (saved.isNotBlank() && saved in urls) {
                sportsResolved = saved
                // 后台静默复验，不阻塞
                /*
                 * 注意写法：`Thread { }` 是「尾随 lambda」，后面不能再接 `, "名字"` ——
                 * 那会被解析成 `Thread(runnable) , "名字"` 直接语法错误。
                 * 要带线程名必须 `Thread({ ... }, "名字")`，和下面探测那几行保持一致。
                 */
                Thread({
                    val ok = runCatching {
                        val body = com.libretv.tv.data.HttpClient.getWithCallTimeout(saved, timeoutSec)
                        !body.isNullOrBlank() && body.contains("\"sites\"")
                    }.getOrDefault(false)
                    if (!ok) {
                        DebugLog.log("体育订阅", "缓存镜像已失效，后台重新探测")
                        sportsResolved = null
                        resolveSportsConfigUrl(timeoutSec, context)
                    }
                }, "sports-verify").apply { isDaemon = true }.start()
                return saved
            }
        }

        // 每条的结果：url → 是否可用。没跑完的不会出现在这里，按不可用处理
        /*
         * ===== 串行探测（2026-11-30 改回串行）=====
         *
         * 之前内置三条镜像时要并行，是因为 `ghproxy.net` 那条偶尔卡 22 秒，
         * 串行会把三条的超时累加。
         *
         * 现在只剩两条（Gitee 优先 + GitHub 备份），而且 Gitee 实测 0.7 秒就回 ——
         * 串行反而更快：**第一条通了就不用发第二条**，比「同时发两条再等比」还省。
         * 只有 Gitee 真挂了，才会多花一次探测等 GitHub。
         */
        for ((i, u) in urls.withIndex()) {
            val ok = runCatching {
                val body = com.libretv.tv.data.HttpClient.getWithCallTimeout(u, timeoutSec)
                !body.isNullOrBlank() && body.contains("\"sites\"")
            }.getOrDefault(false)
            com.libretv.tv.data.DebugLog.log(
                "体育订阅",
                "镜像 ${i + 1}/${urls.size}：${if (ok) "可用" else "不可用"}（$u）"
            )
            if (ok) {
                sportsResolved = u
                // 记住这次结果，下次启动直接用
                if (context != null) {
                    runCatching {
                        prefs(context).edit().putString(KEY_SPORTS_MIRROR, u).apply()
                    }
                }
                com.libretv.tv.data.DebugLog.log("体育订阅", "采用镜像：$u")
                return u
            }
        }
        // 全挂：退回第一条，让上层拿到明确的拉取失败，而不是空串
        com.libretv.tv.data.DebugLog.log("体育订阅", "${urls.size} 条镜像都不可用，退回第一条")
        return urls.first()
    }

    /**
     * 默认（首选的）体育订阅地址。
     *
     * 只用于「判断某条订阅是不是体育订阅」这类**不需要联网**的场景。
     * 真正要拉配置请用 [resolveSportsConfigUrl]，它会探测可用镜像。
     */
    val SPORTS_CONFIG_URL: String get() = sportsResolved ?: SPORTS_CONFIG_URLS.first()

    /**
     * 网盘站：这一版**不做**（用户 2026-11-17 明确：不需要网盘类代码和配置中心）。
     *
     * 这类站要靠扫码登录拿 cookie、还要能写 `/sdcard/TVBox/`，登录态一失效就
     * 「搜得到、放不了」。与其留一堆点了没反应的入口，不如导入时直接跳过 ——
     * 配置里剩下的直连站（4K / m3u8 站）才是这一版要用的。
     *
     * 按类名匹配，不按显示名：显示名会被配置作者改成各种花名。
     */
    private val NETDISK = Regex(
        "(?i)quark|\\buc\\b|ucdrive|baidu|aliyun|aliyundrive|xunlei|thunder|115|189|tianyi|weiyun" +
                /*
                 * 盘搜类（觅盘 / 盘搜 / DT盘4K / KK盘4K / 盘杜比4K / 花卷4K…）也一并排除。
                 *
                 * 这些站首页就是「网盘搜索」，出来的线路全是网盘分享 id ——
                 * 不登录网盘就放不了。用户明确要求「默认不加载网盘站」，
                 * 留着只会占搜索结果、点了还播不动。
                 */
                "|pan" +
                /*
                 * 再加一批「名字里没写盘、但都是网盘搜索/分享」的站。
                 * 这些是这套配置里实际存在的（玩偶哥哥、勾勾、多多4K…），
                 * 它们的线路给的是网盘分享 id，不登录放不了。
                 */
                "|wogg|jjsou|duoduo"
    )

    /** 建站类名是不是网盘站 */
    fun isNetdisk(api: String): Boolean = NETDISK.containsMatchIn(api.removePrefix("csp_"))

    private const val KEY_HITS = "site_hits"

    @Volatile
    private var cache: List<SpiderSite>? = null

    fun attach(context: Context) {
        // 提前把上次导入的站读进来：搜索页第一次跑的时候不用等磁盘
        cache = load(context)
    }

    fun attachIfNeeded(context: Context) {
        if (cache == null) attach(context)
    }

    fun list(context: Context): List<SpiderSite> {
        cache?.let { return it }
        val l = load(context)
        cache = l
        return l
    }

    /** 参与多源聚合搜索的站 */
    /**
     * 可搜站点，按「上次搜到几条」排序。
     *
     * 一份配置动辄 90+ 个可搜站，一次全问要几十秒，只能搜前一批。
     * 以前是按配置里的顺序取前 24 —— 结果「新咕噜4K」排第 29 位，永远轮不到
     * （用户反馈「配置里有这个站，App 里没有」就是这个原因）。
     * 现在按上次的命中数从多到少排：有货的站长期留在前排，空手/超时的自然沉底。
     * 从没搜过的站按配置顺序排在中间，第一轮不会漏。
     *
     * ## 排除体育订阅带来的站（用户 2026-11-30 反馈）
     *
     * 用户搜点播片名「峡湾」时，站点列表里出现「☕ 咖啡直播」并超时。
     *
     * 原因：体育配置（`k88-1.json`）里的「咖啡直播」写了 `"searchable": 1`，
     * 而这里原来**只看这个标志、不看站从哪来**，于是体育站混进了点播搜索池。
     * 它是个直播导航站，搜点播片名当然什么都搜不到，还白占一次 8 秒超时。
     *
     * 现在按 `subId` 反查所属订阅，**体育订阅带来的站一律不进点播搜索池**。
     * 体育页有自己的一套数据来源，两边互不影响。
     */
    fun searchable(context: Context): List<SpiderSite> {
        /*
         * 先拿到「哪些订阅是体育订阅」的 id 集合。
         *
         * 用 `isSports` 判断（比对当前内置地址 + 历史地址），
         * 老版本的旧地址也认得出来。
         */
        val sportsSubIds = runCatching {
            SpiderSubs.list(context).filter { it.isSports }.map { it.id }.toSet()
        }.getOrDefault(emptySet())

        val all = list(context).filter { site ->
            site.searchable &&
                    /*
                     * 排除「会拖垮整个进程」的站（2026-12-01 实测定位）。
                     *
                     * ## `csp_Apple4K`「🍎苹果 • 4K」为什么必须挡住
                     *
                     * 单站复现：把它设为唯一可搜站，搜一次必崩；其他 16 个站两两/六个一起搜都不崩。
                     *
                     * 崩溃不是 Java 异常，是 **ART 在 GC 标记阶段报
                     * `art::gc::Verification::LogHeapCorruption` 然后 abort(SIGABRT)**，
                     * 崩在 HeapTaskDaemon —— 所以 `filesDir/crash/` 里一份报告都不会有。
                     * 崩溃瞬间的业务线程栈：
                     *
                     * ```
                     * Apple4K.init → AppDrama.init → AppDrama.i → AppDrama.h
                     *   → Str.d → Base64.decode → String.getBytes
                     * ```
                     *
                     * 反汇编确认：`Apple4K` 是 `AppDrama` 的**唯一子类**，
                     * 而 `AppDrama.i()` 走的是 jar 里那套混淆合并代码（`mgz` 包）——
                     * 那个包的类名大面积冲突，`mergefix.dex` 就是为它打的补丁。
                     * 也就是说这是**第三方引擎自身合并后不完整的类结构**问题，
                     * 我们既不能改 jar，也不能改 ART，唯一能做的就是别在宿主里拉起它。
                     *
                     * 挡在 `searchable()` 和 [com.libretv.tv.data.spider.SpiderBridge.site] 两处：
                     * 搜索不会问它，详情/换源也不会建它 —— 反正建它就等于把进程写崩。
                     */
                    site.api !in CRASH_SITES &&
                    /*
                     * 排除「来自体育订阅」的站。
                     *
                     * `subId` 为空的是老版本迁移来的站或手工添加的 —— 那都是点播，
                     * 不能因为查不到来源就误伤，所以只排除**明确**属于体育订阅的。
                     */
                    site.subId !in sportsSubIds
        }
        val score = hitScores(context)
        return all.sortedByDescending { score[it.api] ?: 0 }
    }

    /**
     * 记一轮搜索里各站命中多少条，下次排序用。
     *
     * 只记「有没有货」，不记时间戳：目标是让常出结果的站排在前面，
     * 一个整数足够，也不用担心过期。
     */
    fun noteHits(context: Context, hits: Map<String, Int>) {
        if (hits.isEmpty()) return
        runCatching {
            val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val cur = org.json.JSONObject(prefs.getString(KEY_HITS, "{}") ?: "{}")
            hits.forEach { (api, n) ->
                // 轻微平滑：这次 0 条不至于把长期有货的站直接打到队尾
                val old = cur.optInt(api, 0)
                cur.put(api, if (n > 0) n else (old / 2))
            }
            prefs.edit().putString(KEY_HITS, cur.toString()).apply()
        }
    }

    private fun hitScores(context: Context): Map<String, Int> = runCatching {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val o = org.json.JSONObject(prefs.getString(KEY_HITS, "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.optInt(it, 0) }
    }.getOrDefault(emptyMap())

    /**
     * 按 api 或 `api#key` 定位站点。
     *
     * ## 为什么需要 `#key` 后缀（2026-11-29）
     *
     * 一个 spider 类可以服务**多个不同站点**，靠构造时传入的 `ext` 区分。
     * 例如 WBOX.json 里有 4 组这种情况：
     *
     * | api | 站点 A | 站点 B |
     * |---|---|---|
     * | `csp_AppGet` | 🐧咕咕 | 🌼茉莉 |
     * | `csp_MxOne` | 🐤叽哔 | 🍅番茄 |
     * | `csp_XYQHiker` | 🍎红果 | 🍚去看吧 |
     * | `csp_App99` | 🍚半日 | 🎬剧圈 |
     *
     * 如果只按 api 找，永远只能拿到第一个（咕咕），
     * 后一个站（茉莉）的 `ext` 拿不到、接口打不到、搜索也是空。
     *
     * 所以搜索结果里的 `sourceApi` 写成 `csp_AppGet#茉莉`，
     * 这里按 `#` 后面的 `key` 精确定位。
     *
     * `isSpider()` 只看 `csp_` 前缀，带后缀依然判定为 spider 站，不影响既有逻辑。
     */
    fun siteOf(context: Context, apiOrKey: String): SpiderSite? {
        val list = list(context)
        val hash = apiOrKey.indexOf('#')
        if (hash > 0) {
            val api = apiOrKey.substring(0, hash)
            val key = apiOrKey.substring(hash + 1)
            // 优先按 key 精确匹配；key 撞不上再退回 api（老数据兼容）
            list.firstOrNull { it.api == api && it.key == key }?.let { return it }
            return list.firstOrNull { it.api == api }
        }
        return list.firstOrNull { it.api == apiOrKey }
    }

    fun extOf(context: Context, api: String): String =
        siteOf(context, api)?.ext.orEmpty()

    /**
     * 取站点在搜索结果里用的 `sourceApi`。
     *
     * 同一个 api 有多个站时（见 [siteOf] 的说明）带 `#key` 后缀，
     * 保证后续「查详情 / 播放」能定位回**具体那一个站**，而不是永远第一个。
     *
     * 只有一个站用这个 api 时保持原样（`csp_XXX`），不改变既有数据和缓存。
     */
    fun scopedApi(context: Context, site: SpiderSite): String {
        val sameApi = list(context).count { it.api == site.api }
        return if (sameApi > 1) "${site.api}#${site.key}" else site.api
    }

    /**
     * 这个站该用哪个 jar：站点自带的优先，其次配置顶层那份。
     *
     * 和蜂蜜影视的 `qp1.m(File)` 对应：每个 jar 单独一个 ClassLoader。
     */
    fun jarFor(context: Context, api: String): java.io.File? {
        val site = siteOf(context, api) ?: return null
        if (site.jarUrl.isNotBlank()) {
            SpiderJars.fileFor(context, site.jarUrl, site.jarMd5)?.let { return it }
        }
        if (site.cfgJarUrl.isNotBlank()) {
            SpiderJars.fileFor(context, site.cfgJarUrl, site.cfgJarMd5)?.let { return it }
        }
        /*
         * 老数据没存 cfgJar 字段（升级上来的用户），按它所属订阅现查一次。
         *
         * 不补这个兜底的话，升级后这些站会回落到内置的旧 666 jar，
         * 又变成「能搜不能播 / NoSuchMethodError」。
         */
        if (site.subId.isNotBlank()) {
            SpiderSubs.list(context).firstOrNull { it.id == site.subId }?.let { sub ->
                if (sub.jarUrl.isNotBlank()) {
                    SpiderJars.fileFor(context, sub.jarUrl, sub.jarMd5)?.let { return it }
                }
            }
        }
        return null
    }

    fun isEmpty(context: Context): Boolean = list(context).isEmpty()

    fun savedConfigUrl(context: Context): String =
        prefs(context).getString(KEY_URL, "") ?: ""

    /** 覆盖式保存（导入配置就是整体替换，不做增量合并） */

    /**
     * 立刻摘掉某条订阅带来的站。
     *
     * 以前删订阅只是删记录，站还留在合并列表里 —— 用户看到的就是
     * 「订阅都删了，还能搜到上一个订阅的站」（要等下一次「刷新全部」才消失）。
     */
    fun removeSubSites(context: Context, subId: String) {
        val cur = load(context)
        val kept = cur.filterNot { it.subId == subId }
        if (kept.size == cur.size) return
        cache = kept
        save(context, kept, savedConfigUrl(context))
        DebugLog.log(TAG, "已随订阅移除 ${cur.size - kept.size} 个站")
        SpiderRuntime.reset()
    }

    fun save(context: Context, sites: List<SpiderSite>, configUrl: String = "") {
        val arr = JSONArray()
        sites.forEach { s ->
            arr.put(
                JSONObject()
                    .put("key", s.key)
                    .put("api", s.api)
                    .put("ext", s.ext)
                    .put("searchable", s.searchable)
                    .put("quickSearch", s.quickSearch)
                    .put("filterable", s.filterable)
                    .put("timeout", s.timeout)
                    .put("subId", s.subId)
                    .put("displayName", s.displayName)
                    .put("jarUrl", s.jarUrl)
                    .put("jarMd5", s.jarMd5)
                    .put("cfgJarUrl", s.cfgJarUrl)
                    .put("cfgJarMd5", s.cfgJarMd5)
            )
        }
        prefs(context).edit()
            .putString(KEY_LIST, arr.toString())
            .apply {
                if (configUrl.isNotBlank()) putString(KEY_URL, configUrl)
            }
            .apply()
        cache = sites
        DebugLog.log(TAG, "已保存 ${sites.size} 个 spider 站（可搜 ${sites.count { it.searchable }} 个）")
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_LIST).apply()
        cache = emptyList()
        DebugLog.log(TAG, "已清空 spider 站列表")
    }

    /**
     * 启动时自动导入一份默认配置。
     *
     * 以前这一步要用户自己翻到调试页点「导入站」—— 绝大多数人根本不知道有这个地方，
     * 结果就是「我把 TVBox 源导进来了，怎么搜不到任何东西」。现在装完就能用。
     *
     * 只在站列表为空时调用。失败也记时间戳：配置源挂了的话，每次启动都卡 20 秒
     * 超时没有任何意义，24 小时内只试一次。返回 true 表示这次真导进去了。
     */
    fun autoImportOnce(context: Context): Boolean {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        if (now - p.getLong(KEY_AUTO_TRY, 0L) < AUTO_RETRY_GAP_MS) return false
        p.edit().putLong(KEY_AUTO_TRY, now).apply()
        /*
         * 用 resolveVodConfigUrl 而不是写死 DEFAULT_CONFIG_URL：
         * 这样 Gitee 挂了会自动落到 GitHub 备份那条（用户 2026-11-30 要求）。
         * 记住的那条会写进 prefs，下次冷启动直接命中，不再重复探测。
         */
        val url = resolveVodConfigUrl(context = context)
        val r = fetchAndParse(url)
        if (!r.ok || r.sites.isEmpty()) {
            DebugLog.log(TAG, "启动自动导入失败（$url）：${r.message}")
            return false
        }
        save(context, r.sites, url)
        DebugLog.log(
            TAG,
            "启动自动导入 ${r.sites.size} 个站（可搜 ${r.sites.count { it.searchable }} 个）来源：$url"
        )
        return true
    }

    /** 只添加 / 删除单个站时用：覆盖式保存之外的一条增量路径 */
    fun addOne(context: Context, site: SpiderSite): Boolean {
        val cur = list(context)
        if (cur.any { it.api == site.api }) return false
        save(context, cur + site, savedConfigUrl(context))
        return true
    }

    fun removeOne(context: Context, api: String): Boolean {
        val cur = list(context)
        val next = cur.filterNot { it.api == api }
        if (next.size == cur.size) return false
        save(context, next, savedConfigUrl(context))
        return true
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun load(context: Context): List<SpiderSite> {
        val raw = prefs(context).getString(KEY_LIST, "") ?: ""
        val parsed = if (raw.isBlank()) emptyList() else runCatching { parseSaved(raw) }.getOrElse {
            DebugLog.log(TAG, "站列表解析失败：${it.javaClass.simpleName}: ${it.message}")
            emptyList()
        }
        return parsed
    }



    private fun parseSaved(raw: String): List<SpiderSite> {
        val arr = JSONArray(raw)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val api = o.optString("api")
            if (!api.startsWith("csp_")) return@mapNotNull null
            // 老列表里可能存着网盘站，读的时候一并丢掉
            if (isNetdisk(api)) return@mapNotNull null
            SpiderSite(
                key = o.optString("key").ifBlank { api.removePrefix("csp_") },
                api = api,
                ext = o.optString("ext"),
                searchable = o.optBoolean("searchable", true),
                quickSearch = o.optBoolean("quickSearch", false),
                filterable = o.optBoolean("filterable", false),
                timeout = o.optInt("timeout", 0),
                subId = o.optString("subId"),
                displayName = o.optString("displayName"),
                jarUrl = o.optString("jarUrl"),
                jarMd5 = o.optString("jarMd5"),
                cfgJarUrl = o.optString("cfgJarUrl"),
                cfgJarMd5 = o.optString("cfgJarMd5")
            )
        }
    }

    /**
     * 配置里的 `type=1` 站点 —— 就是普通的苹果CMS采集站。
     *
     * 它们和 spider 站（`type=3`）长得完全不一样：`api` 直接是
     * `https://xxx/api.php/provide/vod/`，本应用本来就能原生跑，不需要 jar。
     *
     * 为什么要从订阅里解析出来：一份 TVBox 配置经常是「几个采集站 + 一两个 spider 站」
     * 混着写（171751.xyz 那份就是 4 个采集站 + 1 个 4K 站）。只认 type=3 的话，
     * 用户看着配置里有 5 个源，App 里却只冒出来 1 个 —— 剩下 4 个不是不能用，
     * 是被丢掉了。
     */
    data class CmsSite(val name: String, val api: String)

    /** 下载结果 */
    class FetchResult(
        val ok: Boolean,
        val sites: List<SpiderSite> = emptyList(),
        val spiderJar: String = "",
        /** 配置里 `spider` 字段第二段给的 md5（可能为空） */
        val spiderJarMd5: String = "",
        val message: String = "",
        /** 同一份配置里的苹果CMS采集站，导入时一起加到「点播源」 */
        val cmsSites: List<CmsSite> = emptyList()
    )

    /**
     * 拉一份 TVBox 配置并解析出 spider 站。
     *
     * 只认 `type == 3` 且 `api` 以 `csp_` 开头的条目：
     * - `type=1` 是 CMS 采集站，项目本来就有原生支持，走 [com.libretv.tv.data.VodApi] 的 HTTP 路径
     * - `type=4` 是外部播放器（`webview`/`json` 之类），没有可执行代码
     * - `api` 不以 `csp_` 开头说明它不是 jar 里的类，跑不起来
     *
     * 同一份配置里会重复出现同一个 api（这份配置里 `csp_Douban` 就出现了 3 次，
     * 用来在首页摆几个不同入口）。**按 api 去重**，否则搜索时会同一个站被问三遍。
     */
    fun fetchAndParse(url: String, timeoutSec: Long = 20): FetchResult {
        val body = runCatching { HttpClient.getWithCallTimeout(url, timeoutSec) }
            .getOrElse {
                return FetchResult(false, message = "下载失败：${it.javaClass.simpleName}: ${it.message}")
            }
        if (body.isNullOrBlank()) return FetchResult(false, message = "下载失败：拿到空内容（可能需要 User-Agent 或链接已失效）")
        return runCatching { parseConfig(body) }.getOrElse {
            FetchResult(false, message = "解析失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 解析配置 JSON 文本。抽出来单独一个函数，方便单元测试和"导入本地文件"复用。 */
    fun parseConfig(json: String): FetchResult {
        val root = JSONObject(json)
        // spider 字段格式是 `地址;md5;哈希`：第一段是 jar 地址，第三段是哈希
        val spiderField = root.optString("spider")
        val spiderParts = spiderField.split(";")
        val jar = spiderParts.getOrNull(0).orEmpty().trim()
        val jarMd5 = if (spiderParts.size >= 3) spiderParts[2].trim() else ""
        val arr = root.optJSONArray("sites")
            ?: return FetchResult(false, message = "配置里没有 sites 数组")

        val out = LinkedHashMap<String, SpiderSite>()
        val cms = LinkedHashMap<String, CmsSite>()
        var notSpider = 0
        var netdisk = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optInt("type", 0)
            if (type == 1) {
                // 苹果CMS 采集站：原生支持，收进 cmsSites 交给「点播源」
                val api = o.optString("api")
                if (api.startsWith("http://") || api.startsWith("https://")) {
                    if (!cms.containsKey(api)) {
                        cms[api] = CmsSite(
                            name = o.optString("key").ifBlank { o.optString("name") },
                            api = api
                        )
                    }
                } else {
                    notSpider++
                }
                continue
            }
            if (type != 3) {
                notSpider++
                continue
            }
            val api = o.optString("api")
            if (!api.startsWith("csp_") || api.length <= 4) {
                notSpider++
                continue
            }
            if (isNetdisk(api)) {
                netdisk++
                DebugLog.log("Spider", "排除网盘站：${o.optString("key")}（$api）")
                continue
            }
            /*
             * ===== 去重键必须是 `api|ext`，不能只用 api（2026-11-29 修「茉莉搜不到」）=====
             *
             * 用户反馈「订阅里加了『🌼茉莉 • 1080🌼』，重新获取了也搜不到」。
             * 上一版只改了 `SpiderSubs.refreshAll` 里那层合并去重，
             * 但**配置解析这一层就用 api 当 key 把站丢了** —— 根本走不到后面。
             *
             * 一个 spider 类可以服务多个站，靠 `ext` 区分，WBOX.json 里有 4 组：
             *
             * | api | 先到（保留） | 后到（被丢） |
             * |---|---|---|
             * | `csp_AppGet` | 🐧咕咕 | 🌼**茉莉** |
             * | `csp_MxOne` | 🐤叽哔 | 🍅**番茄** |
             * | `csp_XYQHiker` | 🍎红果 | 🍚**去看吧** |
             * | `csp_App99` | 🍚半单 | 🎬**剧圈** |
             *
             * 27 个站被削成 23 个，日志里「搜了 23 个站」就是这么来的。
             *
             * 现在先算 ext（原本在下面才算，挪上来），再用 `api|ext|key` 做键：
             * - 同 api 不同 ext → 不同的键，都保留 ✅
             * - **同 api 同 ext（都没写 ext）但 key 不同** → 仍然都保留 ✅
             *   实例：`csp_XYQHiker` 同时给「🍎红果」和「🍚去看吧」用，
             *   配置里两个都没写 `ext`，只靠 key 区分。只比 api+ext 还是会吃掉一个。
             * - 完全相同的站（api+ext+key 全一致，重复导入）→ 去重 ✅
             */
            // ext 在配置里可能是对象、数组或字符串，统一转成 JSON 文本交给站点自己解析
            val ext = when (val raw = o.opt("ext")) {
                null, JSONObject.NULL -> ""
                is String -> raw
                else -> raw.toString()
            }
            val dedupKey = api + "|" + ext + "|" + o.optString("key")
            if (out.containsKey(dedupKey)) continue
            // 站点自带 jar：`地址;md5;哈希`，和顶层 spider 字段同一个格式
            val siteJarRaw = o.optString("jar")
            val siteJarParts = siteJarRaw.split(";")
            val siteJarUrl = siteJarParts.getOrNull(0).orEmpty().trim()
            val siteJarMd5 = if (siteJarParts.size >= 3) siteJarParts[2].trim() else ""
            val display = o.optString("name").trim().ifBlank { o.optString("key") }
            out[dedupKey] = SpiderSite(
                key = o.optString("key").ifBlank { api.removePrefix("csp_") },
                // 原样保留配置里的站名（可能带 🌀 之类的符号），界面显示用这个
                displayName = o.optString("name").trim()
                    .ifBlank { o.optString("key").ifBlank { api.removePrefix("csp_") } },
                api = api,
                ext = ext,
                // searchable 缺省视为可搜；显式写 0 才排除
                searchable = o.optInt("searchable", 1) != 0,
                quickSearch = o.optInt("quickSearch", 0) == 1,
                filterable = o.optInt("filterable", 0) == 1,
                timeout = o.optInt("timeout", 0),
                jarUrl = siteJarUrl,
                jarMd5 = siteJarMd5,
                cfgJarUrl = jar,
                cfgJarMd5 = jarMd5
            )
        }
        if (out.isEmpty() && cms.isEmpty()) {
            return FetchResult(false, message = "配置里 ${arr.length()} 个站点没有可用的（既没有 spider 站，也没有采集站）")
        }
        val sites = out.values.toList()
        return FetchResult(
            ok = true,
            sites = sites,
            spiderJar = jar,
            spiderJarMd5 = jarMd5,
            cmsSites = cms.values.toList(),
            message = buildString {
                append("${sites.size} 个站（可搜 ${sites.count { it.searchable }} 个）")
                if (cms.isNotEmpty()) append(" + ${cms.size} 个采集站")
                if (netdisk > 0) append("，跳过 $netdisk 个网盘站（本版不支持）")
                if (notSpider > 0) append("，跳过 $notSpider 个不支持的站")
            }
        )
    }
}
