package com.libretv.tv.data.sports

import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.spider.SpiderBridge
import org.json.JSONObject

/**
 * 通过 **spider 站点**取体育数据（用户 2026-11-27 要求）。
 *
 * ## 为什么要有这个，而不是继续用 [GuaziSports]
 *
 * [GuaziSports] 是照瓜子接口硬写的一套直连实现：地址、参数、字段名、分类
 * 全部写死在代码里。用户要求「加载脚本自带的分类，不要在 app 里写死分类」。
 *
 * 订阅 `guazi-nba.json` 里两个站（`csp_GuaziSports` / `csp_K88Sports`）
 * 都是标准 TVBox spider，反编译 `guazi-sports.jar` 确认：
 * - `homeContent()` 吐出 `CATS` 静态数组里的分类
 *   （直播中 / 📅 全部 / 🏀 NBA / ⚽ 欧冠 …，名字自带 emoji）
 * - `categoryContent(tid,pg,filter,extend)` 返回 `{list:[...], page, pagecount, total}`
 *
 * ## 字段名：**是标准点播字段，不是体育专用字段**
 *
 * 这一点我一开始猜错了，导致界面上一排「? 01-01 08:00」（队名空、时间戳 0）。
 * 反编译 `GuaziSports.categoryContent` 的拼装代码（dexdump 实证）：
 * ```
 * const-string "vod_id"        → mid
 * const-string "vod_name"      → 队名（如「湖人 vs 勇士」）
 * const-string "vod_pic"       → cover(obj)      队标/封面
 * const-string "vod_content"   → 多行简介：
 *                                赛事：… 对阵：… 开赛：… 状态：… 比分：… 线路：共 N 条
 * const-string "vod_remarks"   → remark(obj, t)  时间/状态文案
 * const-string "vod_play_from" → "瓜子"
 * const-string "vod_play_url"  → 播放地址
 * ```
 * 所以 `mid` / `home` / `visiting` 这些**根本不存在**，得按 vod_* 取。
 */
object SportsSpider {

    private const val TAG = "Sports"

    /**
     * 分类缓存：api → (分类列表, 缓存时间)。
     *
     * ## 为什么要缓存（2026-11-28 用户反馈）
     *
     * 「从详情界面退出后返回，分类显示这个站点没给出任何分类」
     *
     * 详情/播放会把体育那一屏挤出组合，返回时是**重建**的，会重新走一次
     * `categories()` —— 而它内部是 `homeContent()` 网络请求（1~3 秒）。
     * 这段时间分类区是空的，用户以为坏了；网络稍差或站点抽风就直接空着。
     *
     * 分类本身**极少变**（脚本里的 `CATS` 静态数组），缓存 10 分钟完全够。
     * 进程内缓存，退出 App 自然失效。
     */
    private val catCache = java.util.concurrent.ConcurrentHashMap<String, Pair<List<Category>, Long>>()
    private const val CAT_TTL_MS = 10 * 60_000L

    /**
     * 每个站「见过的最多分类数」，用来判断这次是不是拉残缺了。
     *
     * ## 为什么不能用固定数字（用户 2026-11-30 指出）
     *
     * 我第一版写的是「少于 3 个就重试」—— 那是照着咖啡直播的情况硬编码的。
     * 用户立刻指出问题：**换个站点、换个分类，App 又显示不出来就很尴尬**。
     *
     * 确实如此。不同脚本给的分类数天差地别：
     *
     * | 站点 | 分类数 |
     * |---|---|
     * | 88看球 | 2~3 个（NBA 预告 / 欧冠 / 英超） |
     * | 咖啡直播 | 2~5 个（直播中 / NBA / NBA预告 / 英超 / 英超预告） |
     * | 其它脚本 | 可能只有 1 个，也可能十几个 |
     *
     * 任何固定阈值都会在某个站上误判：设 3 会让本来只有 2 个分类的站**每次**都多打一次
     * 无谓的请求；设 1 又救不了咖啡直播。
     *
     * ## 所以改成自适应的
     *
     * 记录**这个站历史上拿到过的最多分类数**（进程内）。判据变成：
     *
     * - 从没见过（首次请求）→ 拿到多少算多少，不重试（无从比较）
     * - 见过的最大值是 N → 这次明显少于 N（掉了 2 个以上）才认为残缺、重试
     *
     * 最大值只增不减：分类偶尔少一个可能是「今天没有那个比赛日」
     * （`nba_next` 这种本来就是条件出现的），不该因此下调基线。
     *
     * 进程内存储，退出 App 重置 —— 和 [catCache] 一致。
     */
    private val catHighWater = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * 每个站的「正在拉分类」锁（**single-flight，2026-11-30**）。
     *
     * ## 为什么需要
     *
     * 用户日志里同一秒出现了 4 条：
     * ```
     * 15:45:16  站点「☕ 咖啡直播」自带 2 个分类：🔴 直播中 / 🏀 NBA 12-01
     * 15:45:16  站点「☕ 咖啡直播」自带 2 个分类：🔴 直播中 / 🏀 NBA 12-01
     * ...
     * ```
     *
     * 说明有 4 个调用方（详情页返回、列表刷新、预热、分类切换）**同时**在要分类。
     * 每个都独立进 `homeContent` → jar 内部 `loadAll()` 每次都起 3 个线程去拉赛程，
     * 4 个调用方就是 12 个线程并发打同一个接口，还都往同一个静态 `cache` 列表里写。
     *
     * 结果就是：**数据互相打架，谁都可能读到半截** —— 这是「有时候只有 1 个分类」
     * 的另一个来源（不只是冷启动）。
     *
     * ## 蜂蜜怎么做的
     *
     * 反编译它的运行时 `catvod.dex`，`com.github.catvod.net.NetCache` 里有
     * `pending` 字段 —— 它对**在途请求做合并**（相同请求只发一次，其余等结果），
     * 同时按字节上限缓存响应。所以它不管脚本怎么改都不会被并发搞乱。
     *
     * 这里用最简单的等价做法：按 api 加锁，同一时刻只允许一个线程去拉，
     * 其余排队等它拉完、直接看缓存。
     */
    private val catLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun lockOf(api: String): Any = catLocks.computeIfAbsent(api) { Any() }

    /**
     * 站点声明的分类。直接来自 `homeContent().class`，**不加工、不写死**。
     *
     * ## 超时给到 30 秒（用户 2026-11-30 反馈「咖啡直播只出直播中和NBA，
     * 英超没加载出来，蜂蜜那边正常」）
     *
     * 反编译 `kfzb6.jar` 看 `homeContent` 做了什么：
     *
     * ```
     * loadAll()  →  并发拉 3 页 /api/v1/schedule（每页 50 场，60KB+，实测 2.6 秒）
     *            →  computeDays() 算 NBA_D0 / NBA_D1 / EPL_D0 / EPL_D1
     *            →  按字段是否为 null 拼分类
     * ```
     *
     * 分类是**条件拼接**的：`NBA_D0`、`EPL_D0` 这些静态字段有值才加进 class 数组。
     * 而它们由 `computeDays(loadAll())` 算出 —— **数据没拉全，字段就是 null，
     * 对应分类直接消失**。
     *
     * 实测这份配置当前的状态（2026-11-30 14:50）：
     * - NBA 7 场，全在 12/01 → `NBA_D0` 有值、`NBA_D1` 为 null（数据本身如此，正常）
     * - 英超 1 场，在 12/02 → `EPL_D0` 本该有值
     *
     * 也就是说**英超分类出不来，只能是因为 loadAll 的数据没拉全**。
     * 而 3 页 60KB + 建站 + jar 加载，原来的 15 秒很容易卡在边缘 ——
     * 被 `callWithTimeoutOn` 掐断后 `homeContent` 只拼出了前两个分类
     * （`live` 是硬编码的、`nba` 紧接着），后面的还没来得及拼就没了。
     *
     * 所以：超时提到 30 秒；分类数量明显少于该站的历史水平时自动重试
     * （判据见 [catHighWater]）。
     *
     * @param force 跳过缓存强制重拉（用户点「刷新」时用）
     */
    fun categories(
        api: String,
        timeoutMs: Long = 30_000L,
        force: Boolean = false,
        /**
         * 结果要不要写进本类的 [catCache]。
         *
         * **预热（[warmup]）必须传 false**（用户 2026-11-30）。
         *
         * 原因：预热在 App 启动时跑，那会儿网络和 jar 都是冷的，
         * `homeContent` 很容易只拼出「🔴 直播中」一个分类。这个残缺结果一旦
         * 写进 10 分钟缓存，用户进体育页就是「一个分类都没有／只有直播中」，
         * 得手动点刷新才出来 —— 用户日志里就是这个现象：
         *
         * ```
         * 预热跳过（83 秒前刚跑过）        ← 83 秒前预热写了个残缺缓存
         * 分类命中缓存：csp_KFZB（1 个）   ← 用户进页面直接吃这个
         * 该站分类数基线更新：1 → 2        ← 其实这时能拿到 2 个
         * ```
         *
         * 而预热的目的本来就是「把 jar 捂热」—— jar 内部自己有 5 分钟数据缓存，
         * 预热调用过一次之后，用户真去点体育页时那次 `homeContent` 是走 jar 缓存的，
         * **既快又完整**。所以预热只要保证「jar 里数据齐了」就够，
         * 完全没必要（也不应该）替用户把结果定下来。
         */
        cacheResult: Boolean = true
    ): List<Category> {
        /*
         * ===== 快路径：缓存命中直接返回，不抢锁 =====
         *
         * 绝大多数调用（进页面、切分类、列表刷新）都走这里，
         * 没必要为它们排队。
         */
        if (!force) {
            cacheOrNull(api)?.let { return it }
        }
        /*
         * ===== 慢路径：single-flight =====
         *
         * 同一时刻只让一个线程真去 `homeContent`，其余在这里排队。
         * 排到之后再看一次缓存（前一个线程刚填进去的），避免重复劳动。
         *
         * 为什么必须这么做：jar 的 `loadAll()` 每次都会起 3 个线程拉赛程、
         * 写同一个静态列表。4 个调用方并发就是 12 个线程抢同一份数据，
         * 谁都可能读到半截 —— 这是「分类时多时少」的重要来源，详见 [catLocks]。
         */
        synchronized(lockOf(api)) {
            if (!force) {
                cacheOrNull(api)?.let { return it }
            }
            return fetchCategoriesLocked(api, timeoutMs, cacheResult)
        }
    }

    /**
     * 读缓存：有效且**不残缺**才返回，否则返回 null（让调用方去重拉）。
     *
     * 「残缺」判据见下：明显少于该站的历史水平，或者只剩 1 个但历史上有 2 个以上。
     */
    private fun cacheOrNull(api: String): List<Category>? {
        val (cached, at) = catCache[api] ?: return null
        if (System.currentTimeMillis() - at >= CAT_TTL_MS) return null
        if (cached.isEmpty()) return null
        /*
         * 缓存也要过一遍「是不是明显偏少」的检查（用户 2026-11-30）。
         *
         * 用户日志里就是这一行惹的祸：
         * ```
         * 分类命中缓存：csp_KFZB（1 个）      ← 只有直播中
         * 该站分类数基线更新：1 → 2           ← 2 秒后其实能拿到 2 个
         * ```
         * 缓存命中的残缺结果被当成最终答案直接返回，界面只出一个分类，
         * 而用户以为「一个都没出来」。
         *
         * **只在「有基线可比」时才丢弃**：没有基线（knownNow == 0）
         * 说明这个站还没学出水平，硬说它残缺会误伤单分类站点。
         */
        val knownNow = catHighWater[api] ?: 0
        val stale = knownNow > 0 &&
                (cached.size < knownNow - 1 || (cached.size <= 1 && knownNow >= 2))
        if (!stale) {
            DebugLog.log(TAG, "分类命中缓存：${api.take(60)}（${cached.size} 个）")
            return cached
        }
        DebugLog.log(
            TAG,
            "缓存里的分类只有 ${cached.size} 个，偏少，丢弃重拉（基线 $knownNow）"
        )
        catCache.remove(api)
        return null
    }

    /** 真正去拉分类并做完整性校验。**必须已持有 [lockOf] 的锁**。 */
    private fun fetchCategoriesLocked(
        api: String,
        timeoutMs: Long,
        cacheResult: Boolean
    ): List<Category> {
        val bundle = runCatching { SpiderBridge.home(api, timeoutMs) }.getOrNull() ?: return emptyList()
        var list = bundle.classes.map { Category(it.typeId, it.typeName) }

        /*
         * ===== 自适应重试 =====
         *
         * 判据（详见 catHighWater 注释）：
         *
         * - `known == 0`：这个站第一次请求 → 见下面「首次只有 1 个」分支
         * - `list.size >= known - 1`：只少 0~1 个，正常
         * - `list.size < known - 1`：掉了 2 个以上 → 重试
         *
         * 用「掉 2 个以上」而不是「少 1 个就重试」，是因为咖啡直播的
         * `nba_next` / `epl_next` 天然依赖「今天之后还有下一场比赛日」，
         * 一天赛程时它们本来就该消失 —— 少 1 个不能算故障。
         *
         * **例外：只剩 1 个（`list.size == 1`）时不适用上面的宽容**。
         * 只剩「🔴 直播中」这一条意味着 `loadAll()` 基本没拉到数据 ——
         * 直播中是最先拼进去的硬编码项，其他全靠赛程数据算出来。
         * 用户日志里正是这种情况：只出「直播中」，点刷新才有两个。
         */
        val known = catHighWater[api] ?: 0
        val onlyLiveLeft = list.size <= 1 && known >= 2
        if (known > 0 && (list.size < known - 1 || onlyLiveLeft)) {
            DebugLog.log(
                TAG,
                "分类只有 ${list.size} 个（${list.joinToString { it.name }}），" +
                        "少于该站历史 ${known} 个，重试一次"
            )
            runCatching { Thread.sleep(400) }
            val retry = runCatching { SpiderBridge.home(api, timeoutMs) }.getOrNull()
            if (retry != null) {
                val again = retry.classes.map { Category(it.typeId, it.typeName) }
                if (again.size > list.size) {
                    DebugLog.log(TAG, "重试后拿到 ${again.size} 个分类")
                    list = again
                }
            }
        } else if (known == 0 && list.size == 1) {
            /*
             * ===== 首次就只拿到 1 个：不写缓存、当场再试一次 =====
             *
             * 用户 2026-11-30 反馈：改完自适应之后，咖啡直播**一个分类都没出来**，
             * 点刷新才出来两个。日志里是这几行：
             *
             * ```
             * 分类命中缓存：csp_KFZB（1 个）
             * 站点「咖啡直播」自带 1 个分类：🔴 直播中
             * 该站分类数基线更新：1 → 2      ← 就在 2 秒后
             * ```
             *
             * 说明那次 `homeContent` 只拼出了 `live`（它是硬编码的第一个），
             * `loadAll()` 还没跑完/只跑了一半。而因为 `known == 0`（首次），
             * 上面那个分支不会触发重试 —— 于是这个「只有直播中」的结果
             * 被当成正常结果**缓存了 10 分钟**，用户怎么点都不出来。
             *
             * 只有 1 个分类是极可疑的：即使是最简单的体育脚本，
             * 只要有比赛也该至少给出「直播中 + 某个联赛」。所以首次遇到 1 个时，
             * 给它一次机会重新拉，拿到更多就用新的。
             */
            DebugLog.log(TAG, "首次只拿到 1 个分类（${list.firstOrNull()?.name}），再试一次")
            runCatching { Thread.sleep(600) }
            val retry = runCatching { SpiderBridge.home(api, timeoutMs) }.getOrNull()
            if (retry != null) {
                val again = retry.classes.map { Category(it.typeId, it.typeName) }
                if (again.size > list.size) {
                    DebugLog.log(TAG, "再试拿到 ${again.size} 个分类")
                    list = again
                }
            }
        }

        /*
         * 更新这个站的历史最高水位。
         *
         * 只增不减：分类偶尔少一个是正常的（没有下一个比赛日），
         * 不该因此把基线调低 —— 否则下次真残缺时就判断不出来了。
         */
        if (list.size > known) {
            catHighWater[api] = list.size
            if (known > 0) {
                DebugLog.log(TAG, "该站分类数基线更新：$known → ${list.size}")
            }
        }

        /*
         * 写缓存：**残缺结果不缓存**。
         *
         * 原来只要非空就缓存 10 分钟 —— 一次网络抖动拿到 1 个分类，
         * 用户接下来 10 分钟看到的都是「怎么点都不出来」。
         *
         * 判据和重试一致：明显少于已学到的基线就不缓存，让下次调用重新拉。
         *
         * 首次（known == 0）**只要试过一次**就照常缓存 —— 上面那个「只拿到 1 个」
         * 分支已经给过一次机会了，两次都只有 1 个，说明这个站此刻真的只有一个分类
         * （有的脚本就是只给「直播中」）。这种情况再不缓存，就等于
         * 每次进体育页都要多打两次网络请求。
         *
         * 注意：不缓存不等于不返回 —— 本次仍然把结果给界面，
         * 用户至少能看到「直播中」而不是一片空白。
         */
        val looksIncomplete = known > 0 &&
                (list.size < known - 1 || (list.size <= 1 && known >= 2))
        if (list.isNotEmpty()) {
            when {
                // 预热不写缓存：只把 jar 捂热，结果留给用户那次真正打开时去取
                !cacheResult -> {
                    DebugLog.log(
                        TAG,
                        "预热取到 ${list.size} 个分类（只加热 jar，不写缓存）"
                    )
                }
                looksIncomplete -> {
                    DebugLog.log(
                        TAG,
                        "分类结果偏少（${list.size} 个 vs 基线 $known），不写缓存，下次重新拉"
                    )
                    catCache.remove(api)
                }
                else -> catCache[api] = list to System.currentTimeMillis()
            }
        }
        return list
    }

    /**
     * 比赛详情缓存：`api|mid` → (详情, 缓存时间)。
     *
     * 同样是「从播放页返回详情」的场景：详情页每次重建都会重新拉线路，
     * 而线路在几分钟内基本不变。缓存 3 分钟，既省一次请求，
     * 又不会让「刷新拿最新线路」这个诉求失效（用户点重试会传 force）。
     */
    /**
     * 详情（含线路）缓存。
     *
     * TTL 从 3 分钟提到 **10 分钟**（用户 2026-11-30 要求「获取到订阅就开始预热」）。
     *
     * 预热好不容易把那场几十秒的 room 请求 + 死链探活跑完，
     * 只留 3 分钟太短 —— 用户随便看两场别的、切出去接个电话，回来就过期了，
     * 又要重新等。10 分钟覆盖「一场比赛看到一半切来切去」这个真实场景。
     *
     * 用户点「重试」会传 `force = true` 强制重拉，所以缓存不会挡住「要最新线路」的诉求。
     * 线路地址本身带时效签名，但 10 分钟内基本还有效（真失效了播放会报错，重试即可）。
     */
    private val detailCache = java.util.concurrent.ConcurrentHashMap<String, Pair<GuaziSports.Detail, Long>>()
    private const val DETAIL_TTL_MS = 10 * 60_000L

    /**
     * 清空赛事页的两份缓存（设置里的「清除缓存」用，用户 2026-11-29 要求）。
     *
     * 分类缓存 10 分钟、详情缓存 3 分钟，平时用来避免重复请求；
     * 但上游脚本换 jar、加了新分类之后，旧缓存会让新分类一直不出现 ——
     * 所以需要一个手动清空的入口。
     */
    fun clearCaches() {
        val a = catCache.size
        val b = detailCache.size
        val c = listCache.size
        val d = catHighWater.size
        catCache.clear()
        detailCache.clear()
        listCache.clear()
        /*
         * 分类数基线也要清。
         *
         * 上游换 jar、改分类结构之后，旧基线会让「新常态」被判成「残缺」，
         * 每次进体育页都白重试一次。清掉之后重新学。
         */
        catHighWater.clear()
        lastWarmAt = 0L
        DebugLog.log(
            TAG,
            "赛事缓存已清空（分类 $a 条、详情 $b 条、列表 $c 条、分类基线 $d 个站）"
        )
    }

    // ---------------------------------------------------------------- 预热

    /** 上次完整预热的时间（同一进程 90 秒内不重复跑，避免反复切页签时猛打接口） */
    @Volatile
    private var lastWarmAt = 0L
    private const val WARM_GAP_MS = 90_000L

    /** 预热是否正在跑（避免并发两轮） */
    private val warmRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 预热赛事页数据（用户 2026-11-30 要求「获取到订阅后就开始预热，
     * 每次打开 APP 也是」）。
     *
     * ## 为什么要预热
     *
     * `kafeizhibo.cc` 那条链路的耗时分布极不均匀（实测同一时刻连测 7 场）：
     *
     * | 环节 | 耗时 |
     * |---|---|
     * | `/api/v1/schedule` 列表 | 0.4~**14 秒** |
     * | `/api/v1/room/{id}` | 0.4~**20 秒** |
     * | jar 内 `AliveProbe` 探活死链 | **12 秒**（404 也要等满） |
     *
     * 冷缓存时点进赛事页要等几十秒，热了就 0.4 秒。所以提前把三样东西拉一遍：
     *
     * 1. **分类**（`homeContent`）→ 进页面瞬间就有页签
     * 2. **「直播中」列表**（`categoryContent`）→ 进页面瞬间就有比赛卡片
     * 3. **每场正在直播的 room 详情**（`detailContent`）→ 点进去瞬间就有线路
     *
     * 第 3 步是关键：那一步最慢（room + 探活），而「正在打的」通常只有几场，
     * 并行拉一遍代价可控，换来的是「点哪场都秒出线路」。
     *
     * ## 调用时机
     *
     * - APP 启动（拿到订阅、jar 就绪后）
     * - 订阅刷新完成
     * - 进赛事页前
     *
     * 有 90 秒节流 + 单实例锁，反复调用不会猛打接口。
     *
     * **不阻塞、不抛异常**，纯后台。调用方直接调即可（内部自己开线程）。
     */
    fun warmup(context: android.content.Context) {
        val now = System.currentTimeMillis()
        if (now - lastWarmAt < WARM_GAP_MS) {
            DebugLog.log(TAG, "预热跳过（${(now - lastWarmAt) / 1000} 秒前刚跑过）")
            return
        }
        if (!warmRunning.compareAndSet(false, true)) {
            DebugLog.log(TAG, "预热跳过（上一轮还在跑）")
            return
        }
        lastWarmAt = now
        Thread({
            val t0 = System.currentTimeMillis()
            try {
                /*
                 * 找赛事站：优先看订阅带来的那些（subId 非空且 api 像赛事站）。
                 * 找不到就直接退出 —— 没装赛事订阅的用户不该被这步拖累。
                 */
                val sites = runCatching {
                    com.libretv.tv.data.spider.SpiderSites.list(context)
                        .filter {
                            it.api.contains("Sports", true) ||
                                    it.api.contains("K88", true) ||
                                    it.api.contains("KFZB", true)
                        }
                }.getOrDefault(emptyList())
                if (sites.isEmpty()) {
                    DebugLog.log(TAG, "预热跳过（没有赛事站）")
                    return@Thread
                }

                sites.forEach { site ->
                    val api = site.api
                    // ① 分类
                    /*
                     * 分类：**只加热 jar，不写缓存**（`cacheResult = false`）。
                     *
                     * 详见 categories() 的参数注释 —— 启动时网络冷、jar 冷，
                     * 拿到的分类经常是残缺的，写进缓存就会让用户
                     * 「进体育页一个分类都没有，点刷新才出来」。
                     *
                     * 预热跑完之后 jar 内部已有 5 分钟数据缓存，用户真正打开时
                     * 那次 homeContent 走 jar 缓存，又快又完整。
                     */
                    val cats = runCatching {
                        categories(api, 40_000L, cacheResult = false)
                    }.getOrDefault(emptyList())
                    DebugLog.log(TAG, "预热 ${site.key}：分类 ${cats.size} 个")

                    // ② 「直播中」列表 —— 拿不到就试第一个分类
                    val liveId = cats.firstOrNull { it.id == "live" }?.id
                        ?: cats.firstOrNull()?.id
                        ?: return@forEach
                    val matches = runCatching { list(api, liveId, 40_000L) }.getOrDefault(emptyList())
                    val playing = matches.filter { it.state == 1 }   // 1 = 直播中
                    DebugLog.log(
                        TAG,
                        "预热 ${site.key}：$liveId 共 ${matches.size} 场，其中直播中 ${playing.size} 场"
                    )

                    // ③ 每场正在直播的详情（线路）—— 并行，最慢的那场决定总耗时
                    if (playing.isEmpty()) return@forEach
                    val pool = java.util.concurrent.Executors.newFixedThreadPool(
                        playing.size.coerceAtMost(6)
                    ) { r -> Thread(r, "sports-warm").apply { isDaemon = true } }
                    try {
                        val futures = playing.map { m ->
                            pool.submit {
                                runCatching {
                                    detail(api, m.mid, 60_000L)
                                }.onSuccess { d ->
                                    if (d != null) {
                                        DebugLog.log(
                                            TAG,
                                            "预热详情 ${m.mid}（${m.homeName}）：${d.lines.size} 条线路"
                                        )
                                    }
                                }
                            }
                        }
                        futures.forEach { runCatching { it.get(70, java.util.concurrent.TimeUnit.SECONDS) } }
                    } finally {
                        pool.shutdownNow()
                    }
                }
                DebugLog.log(
                    TAG,
                    "预热完成，总耗时 ${(System.currentTimeMillis() - t0) / 1000} 秒"
                )
            } catch (e: Throwable) {
                DebugLog.log(TAG, "预热失败：${e.javaClass.simpleName}: ${e.message}")
            } finally {
                warmRunning.set(false)
            }
        }, "sports-warmup").apply { isDaemon = true }.start()
    }

    data class Category(
        /** 脚本里的 type_id，原样透传给 `categoryContent` */
        val id: String,
        /** 脚本里的 type_name，**原样显示**（自带 emoji，如「🏀 NBA」） */
        val name: String
    )

    /**
     * 比赛列表缓存（用户 2026-11-30 要求预热后能真正省掉这次请求）。
     *
     * 原来 `list()` **完全没缓存**：每次切分类、每次从详情返回列表，
     * 都要重新走一遍 `categoryContent`（实测 0.4~14 秒）。
     *
     * 预热跑完了却因为没缓存而用不上，等于白预。这里补上：
     * - key 是 `api|catId`
     * - TTL 5 分钟：比分要能刷新，但也不用每切一次就重拉
     * - 空结果**不缓存**（和详情一致：站点抽风时缓存空列表会让用户一直看空页）
     * - 用户点「刷新/重试」走 `force = true` 跳过
     */
    private val listCache = java.util.concurrent.ConcurrentHashMap<String, Pair<List<GuaziSports.Match>, Long>>()
    private const val LIST_TTL_MS = 5 * 60_000L

    /**
     * 拉某个分类的比赛列表。
     *
     * 不用 `SpiderBridge.category()` 是因为要拿原始 JSON 自己按 vod_* 解析，
     * 而且体育站的 `vod_name` 里已经带了「A vs B」，不需要再拆主客队。
     *
     * @param force 跳过缓存强制重拉（用户点「刷新/重试」时用）
     */
    fun list(
        api: String,
        catId: String,
        timeoutMs: Long = 20_000L,
        force: Boolean = false
    ): List<GuaziSports.Match> {
        val cacheKey = "$api|$catId"
        if (!force) {
            listCache[cacheKey]?.let { (cached, at) ->
                if (System.currentTimeMillis() - at < LIST_TTL_MS && cached.isNotEmpty()) {
                    DebugLog.log(TAG, "分类 $catId 命中缓存（${cached.size} 场）")
                    return cached
                }
            }
        }
        val json = runCatching { SpiderBridge.categoryRaw(api, catId, "1", timeoutMs) }.getOrNull()
        if (json.isNullOrBlank()) {
            DebugLog.log(TAG, "分类 $catId 无返回（$api）")
            return emptyList()
        }
        val arr = runCatching { JSONObject(json).optJSONArray("list") }.getOrNull()
        if (arr == null) {
            DebugLog.log(TAG, "分类 $catId 返回里没有 list：${json.take(120)}")
            return emptyList()
        }
        val out = ArrayList<GuaziSports.Match>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            runCatching { out.add(parse(o, i)) }.onFailure {
                DebugLog.log(TAG, "第 $i 条解析失败：${it.javaClass.simpleName}")
            }
        }
        if (out.isNotEmpty()) {
            // 只缓存有结果的：空列表多半是站点抽风，缓存住会让用户一直看空页
            listCache[cacheKey] = out to System.currentTimeMillis()
            val s = out.first()
            DebugLog.log(
                TAG,
                "分类 $catId 拉到 ${out.size} 场，样例：「${s.homeName}」" +
                        "图=${s.homeLogo.take(48).ifBlank { "空" }} 备注=${s.status}"
            )
        }
        return out
    }

    /**
     * 拉某场比赛的详情（含线路）。
     *
     * ## 超时要给够（用户 2026-11-30 反馈「咖啡直播有 NBA 场次拿不到线路，
     * 同一份订阅放蜂蜜正常」）
     *
     * 实测 `kafeizhibo.cc` 这条链路的耗时构成：
     *
     * | 环节 | 实测 |
     * |---|---|
     * | `/api/v1/room/{id}` | 0.4~**20 秒**（忽快忽慢，同一时刻连测 7 场差别巨大） |
     * | jar 内 `AliveProbe` 并发探活每条线路 | 好线 1.9 秒，**死链 11.9 秒**（404 也要等满） |
     *
     * 两段叠加最坏 **32 秒**，而原来给 20~25 秒 —— 慢的那几场直接被
     * `callWithTimeoutOn` 的 `f.cancel(true)` 掐断，用户看到「拿不到线路」。
     *
     * 蜂蜜没有这个总超时，它让 jar 自己跑完，所以同一份订阅在它那边是正常的。
     *
     * 所以默认值提到 60 秒：慢但能出线路，好过直接报错。
     * 调用方如果自己有更紧的预算，可以显式传更小的值。
     *
     * ## 88看球 为什么 NBA 出不来线路（2026-11-30 反编译 gs14.jar 定位）
     *
     * `k88Detail(mid)` 的取数方式是**先查进程内缓存**：
     * ```
     * const-string "K88_1" / "K88_12" / "K88_8"   ← 三个分类的缓存 key
     * cacheGet(key) → 遍历找 mid 匹配 → k88Links(mid) → k88Resolve(url)
     * ```
     * 这三个缓存是 `GuaziSports.init()` 里起的 **`Warmup` 守护线程**写入的
     * （同时预热两个播放域名 `play.sportsteam368.com` / `demo.songzenet.com`）。
     *
     * `init()` 返回时预热线程**可能还没跑完**。蜂蜜那边不会撞上，是因为它
     * 从首页→分类→详情有足够时间；我们是直接进体育页点详情，经常赶在预热前面，
     * `cacheGet` 拿到空数组 → 找不到 mid → 线路为空。
     *
     * 所以这里加兜底：**拿到空线路就补喂一次缓存再重试**（见下面 `retryWithWarmCache`）。
     *
     * @param force 跳过缓存强制重拉（用户点「重试」时用）
     */
    fun detail(
        api: String,
        mid: String,
        timeoutMs: Long = 60_000L,
        force: Boolean = false
    ): GuaziSports.Detail? {
        val key = "$api|$mid"
        if (!force) {
            detailCache[key]?.let { (cached, at) ->
                if (System.currentTimeMillis() - at < DETAIL_TTL_MS) {
                    DebugLog.log(TAG, "详情命中缓存：${cached.match.homeName}（${cached.lines.size} 条线路）")
                    return cached
                }
            }
        }
        val json = runCatching { SpiderBridge.detailRaw(api, mid, timeoutMs) }.getOrNull()
        if (json.isNullOrBlank()) {
            DebugLog.log(TAG, "详情无返回：$api / $mid")
            return null
        }
        val result = runCatching {
            val o = JSONObject(json)
            val item = o.optJSONArray("list")?.optJSONObject(0) ?: o
            val m = parse(item)

            val lines = ArrayList<GuaziSports.Line>()
            val playUrl = item.optString("vod_play_url")
            if (playUrl.isNotBlank()) {
                playUrl.split('#').forEachIndexed { idx, seg ->
                    if (seg.isBlank()) return@forEachIndexed
                    val parts = seg.split('$')
                    val name = if (parts.size >= 2) parts[0] else "线路${idx + 1}"
                    val url = if (parts.size >= 2) parts[1] else parts[0]
                    if (url.isNotBlank()) lines.add(GuaziSports.Line(name, url))
                }
            }
            DebugLog.log(TAG, "详情「${m.homeName}」线路 ${lines.size} 条")

            /*
             * 拿到线路后**立刻并行预热所有线路域名**（2026-11-28 加）。
             *
             * 88看球 的线路分散在 sportsteam368 / 88player / rtmpcdn / hello.ooo0ooo…
             * 好几个 CDN，用户点第一条时才做 DNS+TLS，首包 1~2 秒。
             * 这里在详情刚解析完就把域名丢给解析器热一遍，点的时候通常已就绪。
             *
             * 同时这步能**暴露 DNS 解析失败的域名**（见 prewarmHosts 里的兜底逻辑）——
             * 实测有些网络下 `www.rtmpcdn.com` 解析失败（公共 DNS 都能解），
             * 不处理的话探测阶段会一直等到超时上限，用户看到的就是「非常慢」。
             */
            prewarmHosts(lines)

            GuaziSports.Detail(match = m, lines = lines, liveUrl = "")
        }.onFailure {
            DebugLog.log(TAG, "详情解析失败：$api / $mid → ${it.javaClass.simpleName}")
        }.getOrNull()

        /*
         * ===== 空线路兜底：补喂缓存再重试一次 =====
         *
         * `k88Detail` 是先查缓存（`K88_1` / `K88_12` / `K88_8`）再取线路的，
         * 那三个缓存由 `init()` 里起的 `Warmup` 守护线程异步写入
         * 并顺带探活两个播放域名（`play.sportsteam368.com` / `demo.songzenet.com`）。
         *
         * 我们进体育页后很快点详情时，预热经常还没跑完 → 缓存空 → 线路空。
         * 蜂蜜不会撞上是因为它首页→分类→详情之间有足够时间。
         *
         * 所以这里：**第一次空就不再干等，主动补一次 `categoryContent`
         * 把缓存喂上，然后重新调一次 detail**。
         * 只在真的空的时候做，正常有线路时完全不产生额外请求。
         */
        if (result != null && result.lines.isEmpty() && !force) {
            DebugLog.log(TAG, "详情线路为空，补喂缓存后重试：$mid")
            runCatching { SpiderBridge.categoryRaw(api, "live", "1", timeoutMs) }
            // 预热线程可能刚好在跑，给它一点时间落缓存
            runCatching { Thread.sleep(600) }
            val retryJson = runCatching { SpiderBridge.detailRaw(api, mid, timeoutMs) }.getOrNull()
            if (!retryJson.isNullOrBlank()) {
                val retried = runCatching {
                    val o = JSONObject(retryJson)
                    val item = o.optJSONArray("list")?.optJSONObject(0) ?: o
                    val lines = ArrayList<GuaziSports.Line>()
                    val playUrl = item.optString("vod_play_url")
                    if (playUrl.isNotBlank()) {
                        playUrl.split('#').forEachIndexed { idx, seg ->
                            if (seg.isBlank()) return@forEachIndexed
                            val parts = seg.split('$')
                            val name = if (parts.size >= 2) parts[0] else "线路${idx + 1}"
                            val url = if (parts.size >= 2) parts[1] else parts[0]
                            if (url.isNotBlank()) lines.add(GuaziSports.Line(name, url))
                        }
                    }
                    if (lines.isEmpty()) null
                    else {
                        DebugLog.log(TAG, "补喂缓存后拿到 ${lines.size} 条线路")
                        prewarmHosts(lines)
                        result.copy(lines = lines)
                    }
                }.getOrNull()
                if (retried != null) {
                    detailCache[key] = retried to System.currentTimeMillis()
                    return retried
                }
            }
            DebugLog.log(TAG, "补喂缓存后仍然没有线路：$mid（站方这条数据可能真没给）")
        }

        // 只缓存有线路的结果：拉到空线路多半是站点抽风，缓存住会让用户一直看空列表
        if (result != null && result.lines.isNotEmpty()) {
            detailCache[key] = result to System.currentTimeMillis()
        }
        return result
    }

    // ==================== 域名预热 / DNS 兜底 ====================

    /** 已预热过的域名 → 时间戳，5 分钟内不重复解析 */
    private val warmedHosts = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * 预热线路域名，并对**解析失败的主机做兜底补救**。
     *
     * ## 为什么需要（2026-11-28 实测）
     *
     * 我本机查 `www.rtmpcdn.com` → **本地 DNS 无法解析**；
     * 但 `223.5.5.5` / `8.8.8.8` / `119.29.29.29` **全都能解到 `104.18.42.163`**。
     * 也就是说部分网络环境（运营商 DNS 污染 / 被劫持）下这个域名解析不了，
     * 探测阶段就会一直等到超时上限 —— 用户感知就是「加载线路非常慢」。
     *
     * 这里做两件事：
     * 1. 正常解析一遍（命中系统缓存，让后面点线路时不必再等）
     * 2. 解析失败的，**去掉 `www.` 再试**（很多 CDN 裸域能解、www 解不了）
     *
     * 全程后台线程、不阻塞详情返回。
     */
    private fun prewarmHosts(lines: List<GuaziSports.Line>) {
        val hosts = lines.mapNotNull { l ->
            runCatching { java.net.URI(l.url.trim()).host }.getOrNull()
        }.filter { it.isNotBlank() && !it.matches(Regex("^[0-9.]+$")) }.distinct()
        if (hosts.isEmpty()) return

        Thread {
            hosts.forEach { h ->
                val last = warmedHosts[h] ?: 0L
                if (System.currentTimeMillis() - last < 5 * 60_000L) return@forEach
                val ok = runCatching { java.net.InetAddress.getAllByName(h).isNotEmpty() }
                    .getOrDefault(false)
                /*
                 * ===== 不再做「去掉 www. 再试」的补救（2026-11-28 修正）=====
                 *
                 * 之前这里对解析失败的域名会去掉 `www.` 再试一次，理由是
                 * 「实测 www.rtmpcdn.com 解不了、裸域能解」。
                 *
                 * 但脚本作者 2026-11-28 的实证推翻了这个判断：
                 *   www.rtmpcdn.com → source.rtmpcdn.win → www.shopify.com
                 *   （DNS 被指向 shopify）解析失败率 4/6，成功时请求也全军覆没。
                 * 也就是说**这个内容域整个已废弃**，不是「子域有问题、裸域可用」。
                 *
                 * 我们的裸域兜底在这种场景下是**帮倒忙**：它会把一个死域名
                 * 当成「可用」记进缓存，让后面的探测/播放白等超时。
                 *
                 * 现在只做纯粹的预热：解析成功就记下来，失败就只写日志。
                 * 真正该剔除的废弃域名由上游脚本的 DIRECT_BLACKLIST 负责。
                 */
                if (ok) {
                    warmedHosts[h] = System.currentTimeMillis()
                } else {
                    DebugLog.log(TAG, "域名预热 $h：解析失败（跳过，不做裸域补救）")
                }
            }
        }.apply { isDaemon = true; name = "sports-warm" }.start()
    }

    /**
     * 把站点返回的一条记录翻成界面用的 [GuaziSports.Match]。
     *
     * ## 字段映射（反编译实证，见类注释）
     *
     * | 站点字段 | 这里 |
     * |---|---|
     * | `vod_id` | [GuaziSports.Match.mid] |
     * | `vod_name` | [GuaziSports.Match.homeName]（整串「A vs B」直接用，不拆） |
     * | `vod_pic` | [GuaziSports.Match.homeLogo] |
     * | `vod_remarks` | [GuaziSports.Match.status] |
     * | `vod_content` 里的「赛事：」行 | [GuaziSports.Match.event] |
     */
    private fun parse(o: JSONObject, index: Int = -1): GuaziSports.Match {
        val vodId = o.optString("vod_id")
        val name = o.optString("vod_name")
        val pic = o.optString("vod_pic")
        val remarks = o.optString("vod_remarks")
        val content = o.optString("vod_content")

        /*
         * `vod_content` 是多行文本，带「赛事：英超 开赛：2026-11-28 03:00 状态：未开赛 …」。
         * 从中抽赛事名和开赛时间 —— 站点没给独立的分类字段。
         */
        val event = fieldOf(content, "赛事")
        val kickoff = fieldOf(content, "开赛")
        val stateText = fieldOf(content, "状态").ifBlank { remarks }

        /*
         * mid 必须**唯一非空**：列表那边拿它拼 key，
         * 2026-11-27 就是因为两条都空导致 `Key "" was already used` 崩溃。
         */
        val mid = vodId.ifBlank {
            val synthetic = "auto:$name:$kickoff"
            if (index >= 0) "$synthetic#$index" else synthetic
        }

        return GuaziSports.Match(
            mid = mid,
            event = event,
            stage = "",
            homeName = name.ifBlank { "未知比赛" },
            homeLogo = pic,
            homeScore = "",
            awayName = "",
            awayLogo = "",
            awayScore = "",
            matchTime = parseKickoff(kickoff),
            ballType = 0,
            status = stateText.ifBlank { remarks },
            state = stateOf(stateText, remarks),
            lineCount = 0
        )
    }

    /** 从 `vod_content` 里取「赛事：xxx」这种行的值。 */
    private fun fieldOf(content: String, label: String): String {
        if (content.isBlank()) return ""
        val key = "$label："
        return content.lineSequence()
            .firstOrNull { it.startsWith(key) }
            ?.removePrefix(key)
            ?.trim()
            .orEmpty()
    }

    /**
     * 把「2026-11-28 03:00」解析成**毫秒**时间戳。
     *
     * 单位必须是毫秒：`Match.matchTime` 全项目统一毫秒
     * （原 `GuaziSports` 是 `optLong("match_time") * 1000L`，
     * `byStatus()` 的「今日/明日」也是按 `dayEnd + 86_400_000L` 算的）。
     * 这里要是给秒，「今日/明日」筛选会全部落空。
     *
     * 解析失败返回 0 —— 界面显示「待定」，而不是 `1970-01-01 08:00`。
     */
    private fun parseKickoff(text: String): Long {
        if (text.isBlank()) return 0L
        val s = text.trim()

        // 1) 完整日期：2026-11-28 03:00[:ss]
        for (p in listOf("yyyy-MM-dd HH:mm", "yyyy-MM-dd HH:mm:ss")) {
            val t = tryParse(s, p)
            if (t > 0) return t
        }

        /*
         * 2) 缺年份：11-28 03:00。
         * SimpleDateFormat 会把它补成 1970 —— 必须手动换成本年，
         * 否则界面上就会出现「01-01 08:00」那种假日期。
         */
        val md = tryParse(s, "MM-dd HH:mm")
        if (md > 0) {
            val got = java.util.Calendar.getInstance().apply { timeInMillis = md }
            val now = java.util.Calendar.getInstance()
            now.set(java.util.Calendar.MONTH, got.get(java.util.Calendar.MONTH))
            now.set(java.util.Calendar.DAY_OF_MONTH, got.get(java.util.Calendar.DAY_OF_MONTH))
            now.set(java.util.Calendar.HOUR_OF_DAY, got.get(java.util.Calendar.HOUR_OF_DAY))
            now.set(java.util.Calendar.MINUTE, got.get(java.util.Calendar.MINUTE))
            now.set(java.util.Calendar.SECOND, 0)
            now.set(java.util.Calendar.MILLISECOND, 0)
            return now.timeInMillis
        }
        return 0L
    }

    /** 按指定 pattern 解析成毫秒；失败返回 0（不用 runCatching 是为了能直接 return）。 */
    private fun tryParse(s: String, pattern: String): Long = try {
        java.text.SimpleDateFormat(pattern, java.util.Locale.CHINA).parse(s)?.time ?: 0L
    } catch (e: Throwable) {
        0L
    }

    /**
     * 状态文案 → 0 未开赛 / 1 进行中 / 2 已结束。
     *
     * 判断依据是 `vod_content` 的「状态：」行和 `vod_remarks`，
     * 因为站点给的是中文文案，不是数字枚举。
     */
    private fun stateOf(stateText: String, remarks: String): Int {
        val all = "$stateText $remarks"
        return when {
            all.contains("进行中") || all.contains("上半") || all.contains("下半") ||
                    all.contains("第一节") || all.contains("第二节") || all.contains("第三节") ||
                    all.contains("第四节") || all.contains("中场") || all.contains("直播") -> 1
            all.contains("完场") || all.contains("结束") || all.contains("已完") ||
                    all.contains("已结束") -> 2
            else -> 0
        }
    }
}
