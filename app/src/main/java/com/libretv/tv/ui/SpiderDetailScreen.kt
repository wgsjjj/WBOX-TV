package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.libretv.tv.data.VodDetail
import com.libretv.tv.data.VodItem
import com.libretv.tv.data.spider.SpiderBridge
import com.libretv.tv.data.spider.SpiderSearch
import com.libretv.tv.data.spider.SpiderSites
import com.libretv.tv.shared.OthersCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TVBox 站专属详情页。
 *
 * ## 为什么不能复用采集站的 [com.libretv.tv.ui.DetailScreen]
 *
 * 那一页的核心是「多源测速 + 自动换源」：拿片名去二十多个采集站并发探测，
 * 谁快用谁。TVBox 站的语义完全不同 —— 一个条目只属于它自己那个站，
 * 换源等于换到另一个站的另一条记录上，测速结果毫无意义；
 * 而且它真正的「多路」是**站内的线路**（4K 线路 / m3u8 线路 / 网盘线路），
 * 这层东西在采集站的详情页里根本没有对应概念。
 *
 * 硬塞进老页面会出两种事故：
 * 1. 测速把 spider 站和采集站混在一起排名，用户点了 TVBox 条目却被切到采集站（2.9.0 前的老毛病）
 * 2. 选集网格挂到错误源的 playUrls 上，点开就「换不出播放地址」
 *
 * 所以这一页单独写：只认一个站、只列这个详情自己带来的 lines、点集就走
 * [SpiderBridge.playTarget] 去问那个站换地址。
 *
 * ## 版面
 *
 * 1. **背景**：用海报本身放大 + 虚化铺满整屏，上下叠一层深色渐变压住，
 *    比纯黑底好看得多，也不会让海报之外的地方空得发凉。
 * 2. **简介放在线路上方**：先给剧情，再给线路和选集 ——
 *    以前简介被挤到最底部、只能看 5 行，等于没有。
 * 3. **线路全部紧挨选集上方**（2026-11-28 改）：当前线路 + 其他线路合成一整块，
 *    **紧贴选集上沿**，当前那条高亮。以前是「当前线路 → 选集 → 其他线路在底部」，
 *    线路被拆成两处、选集夹在中间，用户找不到换线的地方。
 *
 * 最终结构：
 * ```
 * 顶栏（返回 / 站名 / 片名）
 * 简介
 * 线路（N 条）—— 当前高亮，点任意一条切过去
 * 选集网格（占满剩余高度）
 * ```
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SpiderDetailScreen(
    item: VodItem,
    /**
     * 正在播的那一集（从播放页退回来时用）。
     *
     * 传进来就说明「用户刚在看这一集」，焦点直接落回它身上，
     * 而不是跑到顶栏的功能按键上（用户 2026-11-28 反馈）。
     * 空串表示不是从播放页回来的，按默认规则聚焦「← 返回」。
     */
    playingEp: String = "",
    onPlay: (item: VodItem, title: String, epName: String, url: String, headers: Map<String, String>) -> Unit,
    /**
     * 切到「其他资源站」里的某一条。
     *
     * 用户 2026-11-28 要求「详情界面的相关站点 5 条，和手机端一样」——
     * 手机端（[com.libretv.tv.phone.PhoneSpiderDetailScreen]）有一个「其他资源站」区块，
     * 列出同一部片在别的 TVBox 站里也能播的条目，点一下就地切过去。
     *
     * 这里交给宿主去换 `currentSpiderItem`：详情页会按新的 `item.sourceApi/vodId`
     * 重新加载，和从列表点进来完全同一条路径。
     */
    onSwitchSite: (VodItem) -> Unit = {},
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    /*
     * 详情状态：初始值直接从缓存取（和手机端同一处理，用户 2026-11-30 反馈）。
     *
     * 否则「从播放页返回详情」时 `remember` 归零、`loading` 又变回 true，
     * 哪怕下面立刻命中缓存，界面也会闪一下「正在读这个站的详情…」。
     */
    val cachedDetail = remember(item.sourceApi, item.vodId) {
        SpiderBridge.peekDetail(item.sourceApi, item.vodId)
    }
    var detail by remember(item.sourceApi, item.vodId) { mutableStateOf<VodDetail?>(cachedDetail) }
    var loading by remember(item.sourceApi, item.vodId) { mutableStateOf(cachedDetail == null) }
    var err by remember(item.sourceApi, item.vodId) { mutableStateOf("") }
    var lineIdx by remember(item.sourceApi, item.vodId) { mutableIntStateOf(0) }
    var resolving by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }

    /*
     * 其他资源站：同一部片在别的 TVBox 站里也有。
     *
     * 和手机端逻辑一致（`PhoneSpiderDetail` 的 `others`）：
     * 后台并行搜其余站，最多 6 秒，**边收边显示**，不阻塞详情本身。
     * 用 `OthersCache` 按「片名 + 当前站」缓存，从播放页回来不重复搜。
     *
     * 条数：手机端 `take(6)`，这里按用户要求取 **5** 条。
     */
    /* 换源列表是否展开（用户 2026-12-01：要一个「换源」按钮，点开在同一位置展开） */
    var showSources by remember(item.sourceApi, item.vodId) { mutableStateOf(false) }

    var others by remember(item.sourceApi, item.vodId) {
        mutableStateOf(OthersCache.get(OthersCache.key(item.name, item.sourceApi)).orEmpty())
    }

    LaunchedEffect(item.sourceApi, item.vodId) {
        /*
         * 占位阶段（按片名进来的第一次）不搜「其他资源站」：
         * 那时 `sourceApi` 是空的，`excludeApi` 排除不了任何站，
         * 等于把全部站再搜一遍 —— 和主流程的 searchAll 完全重复，
         * 白白占掉带宽和线程。
         *
         * 等主流程定下站点（onSwitchSite 重新进来）再搜，那时 `excludeApi` 才有意义。
         */
        if (item.sourceApi.isBlank() || item.vodId.isBlank()) return@LaunchedEffect
        val cacheKey = OthersCache.key(item.name, item.sourceApi)
        // 搜过就复用，不再发请求（从播放页返回时最常见）
        OthersCache.get(cacheKey)?.let {
            if (others.isEmpty()) others = it
            return@LaunchedEffect
        }
        val found = withContext(Dispatchers.IO) {
            runCatching {
                SpiderSearch.otherSites(
                    ctx, item.name, item.sourceApi,
                    /*
                     * 串行 + 最多 5 条（用户 2026-12-01）：
                     * 一个站一个站找，凑够 5 个就停，不再同时打十几个站。
                     */
                    perSiteMs = 5_000L, totalMs = 30_000L, serial = true, limit = 5,
                    onHit = { hit ->
                        /*
                         * 必须切回主线程再改状态：onHit 在 IO 线程回调，
                         * 直接改会和主线程的 LazyVerticalGrid 测量撞车
                         * （手机端实测过 IndexOutOfBounds）。
                         */
                        scope.launch(Dispatchers.Main.immediate) {
                            others = (others + hit)
                                .distinctBy { it.second.sourceApi }
                                .take(5)
                        }
                    }
                )
            }.getOrDefault(emptyList())
        }
        others = found.take(5)
        if (found.isNotEmpty()) {
            OthersCache.put(cacheKey, found)
            com.libretv.tv.data.DebugLog.log(
                "详情", "TV 其他资源站 ${found.size} 个：${found.joinToString { it.first }}"
            )
        }
    }

    /*
     * 返回按钮的焦点 requester。
     *
     * 进页面就聚焦到它（用户 2026-11-28 要求）：以前进来焦点落在「第一个可聚焦的东西」，
     * 常常直接是某颗选集按钮，用户想退出得先按方向键摸回左上角。
     * 现在进入即落在「← 返回」，符合「进来先能退」的预期。
     *
     * **例外**：从播放页退回来（`playingEp` 非空）时不聚焦返回，
     * 而是聚焦到刚才播的那一集 —— 见下面选集的 effect。
     */
    val backFocus = remember { FocusRequester() }
    // 选集格子的 requester：key 是集名，回来时用它把焦点送回原处
    val epFocus = remember { mutableMapOf<String, FocusRequester>() }
    // 只自动聚焦一次，避免用户手动挪了焦点又被抢回去
    var focusDone by remember(item.sourceApi, item.vodId) { mutableStateOf(false) }

    LaunchedEffect(item.sourceApi, item.vodId) {
        // 等这一帧真的画出来，否则 requestFocus 会落空（和设置页同一套做法）
        kotlinx.coroutines.delay(120)
        /*
         * 从播放页回来：聚焦到刚才那一集。
         *
         * 这时候 `detail` 可能还没加载完（选集是空的），所以不在这个 effect 里做，
         * 交给下面「选集渲染好之后」那个 effect。这里只处理「没有在播的集」的情况。
         */
        if (playingEp.isBlank() && !focusDone) {
            runCatching { backFocus.requestFocus() }
            focusDone = true
        }
    }

    /*
     * 站名：和手机端 [com.libretv.tv.phone.PhoneSpiderDetailScreen] 完全同一套取法。
     *
     * 以前这里只取 `key`（配置里的标识符，像 csp_XbJz / csp_Dbku 这种），
     * 界面上就露出一串代码；手机端是优先 `displayName`（「🍊橘汁 • 4K🍊」这种），
     * 为空才退回 `key`。现在两端一致。
     */
    val siteName = remember(item.sourceApi) {
        /*
         * `sourceApi` 为空 = 「按片名进来、还没定站点」（主页点卡片走这条）。
         * 这时显示「搜索中」而不是空串 —— 顶栏那个蓝色徽章空着很难看，
         * 而且用户也需要知道「现在正在找站」。
         */
        if (item.sourceApi.isBlank()) {
            "搜索中"
        } else {
            SpiderSites.siteOf(ctx, item.sourceApi)
                ?.let { it.displayName.ifBlank { it.key } }
                ?: SpiderBridge.siteTitle(item.sourceApi).ifBlank {
                    item.sourceApi.removePrefix("csp_")
                }
        }
    }

    LaunchedEffect(item.sourceApi, item.vodId) {
        /*
         * 有缓存就别把 loading 打回 true（否则从播放页返回会闪一下转圈）。
         * 有 vodId 时才谈得上缓存 —— 按片名现搜的那条路径本来就没有缓存。
         */
        if (item.vodId.isNotBlank()) {
            SpiderBridge.keepDetail(item.sourceApi, item.vodId)
            val peek = SpiderBridge.peekDetail(item.sourceApi, item.vodId)
            if (peek != null) {
                detail = peek
                loading = false
            } else {
                loading = true
            }
        } else {
            loading = true
        }
        err = ""
        /*
         * ===== 秒开：`vodId` 为空时，详情页自己按片名搜（用户 2026-11-28 要求）=====
         *
         * 场景：主页是豆瓣榜单 / 分类列表，卡片上只有片名和豆瓣 id，没有 TVBox 站的 vodId。
         * 以前的流程是「点了 → toast 正在找 → 后台 searchAll 最多 6 秒 → 找到才进详情页」，
         * 用户盯着一个 toast 干等，体感很慢。
         *
         * 现在改成：**立刻进详情页**（标题海报简介都是现成的），
         * 页面自己在后台搜索，用 `onBatch` 边收边填 ——
         * 第一个站返回就能出线路，通常 1~2 秒，而不是等全部 6 秒跑完。
         */
        if (item.vodId.isBlank() && item.sourceApi.isBlank()) {
            val kw = item.name.trim()
            if (kw.isBlank()) {
                loading = false
                err = "片名是空的，没法搜"
                return@LaunchedEffect
            }
            val hit = withContext(Dispatchers.IO) {
                runCatching {
                    /*
                     * `onBatch` 是并行的：哪个站先回来就先回调。
                     * 这里只认**第一个名字对得上的**命中 —— 后续批次可能还会来更多，
                     * 但详情页只需要一个能用的入口，早点出线路比收全更重要。
                     *
                     * **不传 `limit`**（用户 2026-11-29 反馈「茉莉 1080 搜不到」）：
                     * 之前这里写死 `limit = 8`，等于只问前 8 个站。
                     * 而 WBOX.json 有 27 个可搜站，排在后面的（茉莉第 27 位）
                     * 连搜索请求都发不出去。现在用默认的 `AGG_MAX_SITES`（40），
                     * 全部站都参与，谁先回来用谁。
                     */
                    var first: VodItem? = null
                    com.libretv.tv.data.spider.SpiderBridge.searchAll(
                        keyword = kw,
                        timeoutMs = 8_000,
                        onBatch = { batch ->
                            if (first == null) {
                                first = batch.firstOrNull {
                                    it.name.contains(kw.take(4)) && it.vodId.isNotBlank()
                                }
                            }
                        }
                    )
                    first
                        ?: com.libretv.tv.data.spider.SpiderBridge.searchAll(
                            keyword = kw, timeoutMs = 8_000
                        ).firstOrNull { it.vodId.isNotBlank() }
                }.getOrNull()
            }
            if (hit == null) {
                loading = false
                err = "TVBox 站里没找到这部片，换个片名搜搜看"
                return@LaunchedEffect
            }
            /*
             * 搜到了：把这条交给宿主换 item（详情页会按新的 sourceApi/vodId 重进一次），
             * 同时用 `onSwitchSite` 复用已有的「换站」通道 —— 一轮就够，不会死循环
             * （宿主换了 item 之后 vodId 非空，不会再进这个分支）。
             */
            onSwitchSite(hit)
            loading = false
            return@LaunchedEffect
        }
        val d = withContext(Dispatchers.IO) {
            runCatching { SpiderBridge.detail(item.sourceApi, item.vodId) }.getOrNull()
        }
        detail = d
        loading = false
        if (d == null) {
            err = "这个站没返回详情（可能已下架，或站点暂时不可用）"
        } else if (d.lines.isEmpty() && d.playUrls.isEmpty()) {
            err = "这个站没有给出任何播放线路"
        }
        lineIdx = 0
    }

    val lines = detail?.lines.orEmpty()
    val episodes: List<Pair<String, String>> = remember(detail, lineIdx) {
        val fromLines = lines.getOrNull(lineIdx)?.episodes.orEmpty()
        if (fromLines.isNotEmpty()) fromLines
        else detail?.playUrls?.toList().orEmpty()
    }

    // 海报地址：详情里给的通常比列表项那张更准，取到就用它
    val poster = remember(item.pic, detail) {
        detail?.pic?.takeIf { it.isNotBlank() } ?: item.pic
    }

    fun playEpisode(epName: String, epValue: String) {
        if (resolving) return
        val lineName = lines.getOrNull(lineIdx)?.name.orEmpty()
        resolving = true
        hint = ""
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { SpiderBridge.playTarget(item.sourceApi, lineName, epValue) }.getOrNull()
            }
            resolving = false
            when {
                info == null || info.url.isBlank() ->
                    hint = "这个站换不出地址，换一条线路或换个站试试"

                info.parse ->
                    hint = "这条线路要网页嗅探，暂时播不了，换一条线路试试"

                else -> onPlay(
                    item,
                    "${item.name} $epName",
                    epName,
                    info.url,
                    info.headers
                )
            }
        }
    }

    /*
     * 根节点：**把焦点圈死在这个页面里**（用户 2026-11-28 反馈「按右键跑到公告栏」）。
     *
     * 详情页是 `return` 出来的独立页，顶栏（品牌 logo / 公告栏）没参与组合，
     * 但 Compose 的方向键搜索在「本页该方向上没有节点」时会**向外回退搜索**整棵树，
     * 于是光标漏到外层顶栏上。
     *
     * 上一版只给返回按钮加了 `up = self`，按 ↑ 停住了；但**→ 没管**，
     * 所以从返回按钮按右又跑出去了。
     *
     * 现在两层防护：
     * 1. `focusGroup()` 把本页所有可聚焦节点聚成一个组，组内优先导航
     * 2. 返回按钮把 `up` / `right` 都钉在自己身上 —— 顶栏只有它一颗可聚焦节点，
     *    右边没有任何可去的地方，按右停在原地是正确行为
     *
     * 下方的线路 / 选集按钮同属这个组，它们的 ←/→/↑ 在组内自然可达，不会漏出去。
     */
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF070B12))
            .focusGroup()
    ) {
        // ===== 背景：海报放大虚化 + 深色渐变压暗 =====
        if (poster.isNotBlank()) {
            AsyncImage(
                model = poster,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    // 放大一点，避免虚化后边缘露白
                    .blur(38.dp)
            )
            // 两段渐变：上面稍透保留海报色感，下面快速压到接近纯黑保证文字可读
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0xCC070B12),
                            0.35f to Color(0xE6070B12),
                            1.0f to Color(0xFA070B12)
                        )
                    )
            )
        }

        Column(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 18.dp)) {
            // 顶栏：返回 + 站名 + 片名
            Row(verticalAlignment = Alignment.CenterVertically) {
                /*
                 * 返回按钮：
                 * 1. **进页面自动聚焦到它** —— 以前进来焦点落在「第一个可聚焦的东西」，
                 *    常常直接是某颗选集按钮，想退出得先按方向键摸回左上角。
                 * 2. **↑ / → 都不许越界** —— 用户 2026-11-28 先报「按 ↑ 跑到 logo/公告栏」，
                 *    补了 `up = self`；接着又报「按 → 跑到公告栏」。
                 *    顶栏这一行只有它一颗可聚焦节点（站名和片名都是纯 Text），
                 *    右边本来就没有落点，所以 `right = self` 停在原地是正确行为，
                 *    而不是让焦点漏到外层页面的公告栏上。
                 *
                 * 下方（线路 / 选集）按下键正常进入，那是同组内的合法移动。
                 */
                TvChip(
                    "← 返回",
                    modifier = Modifier
                        .focusRequester(backFocus)
                        .focusProperties {
                            up = backFocus
                            right = backFocus
                        },
                    onClick = onBack
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    siteName,
                    color = Color(0xFF0B0F16),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color(0xFF7BC8FF), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    item.name,
                    color = IosText,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(16.dp))

            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在读这个站的详情…", color = IosTextDim, fontSize = 16.sp)
                }

                else -> Row(Modifier.fillMaxSize()) {
                    // ===== 左：海报 + 基本信息（固定宽，不出滚动）=====
                    Column(Modifier.width(190.dp)) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x1AFFFFFF))
                        ) {
                            if (poster.isNotBlank()) {
                                AsyncImage(
                                    model = poster,
                                    contentDescription = item.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        item.name.take(1),
                                        color = IosTextDim,
                                        fontSize = 44.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        val d = detail
                        Text(
                            listOfNotNull(
                                d?.typeName?.takeIf { it.isNotBlank() },
                                d?.year?.takeIf { it.isNotBlank() },
                                d?.area?.takeIf { it.isNotBlank() }
                            ).joinToString(" · ").ifBlank { "—" },
                            color = IosTextDim,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                        if (!d?.score.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "评分 ${d?.score}",
                                color = Color(0xFFFFD479),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(Modifier.width(22.dp))

                    // ===== 右：简介 → 线路 → 选集 =====
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (err.isNotBlank() && detail == null) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .background(Color(0x1AFFB020), RoundedCornerShape(14.dp))
                                    .padding(16.dp)
                            ) {
                                Text(err, color = Color(0xFFFFB020), fontSize = 14.sp, lineHeight = 21.sp)
                            }
                        } else {
                            /*
                             * 注意：这里**不能** `return@Column`。
                             * Column 的 content 是 composable group，提前 return 会跳过 endGroup，
                             * 组合栈不平衡，下一次重组直接崩在 Stack.pop（index=-1）。
                             */

                            // ===== 简介：放在线路上方（用户要求）=====
                            val content = detail?.content.orEmpty()
                            if (content.isNotBlank()) {
                                Text(
                                    content.trim(),
                                    color = IosTextDim,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    // 没限行：上面留了可滚区域，长简介也能看完
                                    maxLines = 6,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0x99101A2A))
                                        .padding(horizontal = 14.dp, vertical = 11.dp)
                                )
                                Spacer(Modifier.height(14.dp))
                            }

                            /*
                             * ===== 线路：**全部紧挨在选集上方**（用户 2026-11-28 要求）=====
                             *
                             * 以前的排法是「当前线路一行 → 选集 → 其他线路放页面最底部」，
                             * 线路被拆成两处、选集夹在中间。用户的原话是
                             * 「线路应该在集数上面，下面紧挨着集数」——
                             * 现在把**当前线路 + 其他线路**合并成一整块，紧贴选集上沿：
                             *
                             * ```
                             * 简介
                             * ┌ 线路 ─────────────┐
                             * │ [线路1] [线路2] [线路3] │   ← 当前那条高亮
                             * └──────────────────┘
                             * 选集网格
                             * ```
                             *
                             * 当前线路用 `selected = true` 高亮，其余用普通态；
                             * 点任意一颗就切过去，选集区立刻重算。
                             */
                            if (lines.isNotEmpty()) {
                                /*
                                 * 区块标题：**放大到 17sp 加粗白色**（用户 2026-11-28 反馈）。
                                 *
                                 * 原来这里是 12sp 的暗灰字，坐在沙发上看基本等于没有标题 ——
                                 * 用户的原话是「只有线路显示没有剧集显示标题，标题大一点不然看不见」。
                                 * 现在线路和选集都给了明确的区块标题，字号按「区块级」来。
                                 */
                                Text(
                                    "线路（${lines.size} 条）",
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(10.dp))
                                FlowRow(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    lines.forEachIndexed { i, l ->
                                        // 当前线路高亮（selected），其余普通态
                                        TvChip(
                                            "${l.name}（${l.episodes.size}）",
                                            selected = i == lineIdx
                                        ) {
                                            if (i != lineIdx) {
                                                lineIdx = i
                                                hint = ""
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(16.dp))
                            }

                            /*
                             * ===== 其他资源站（用户 2026-11-28 要求）=====
                             *
                             * 和手机端「其他资源站」同一个功能、同一套数据源
                             * （`SpiderSearch.otherSites` + `OthersCache`）：
                             * 同一部片在别的 TVBox 站里也有，点一下就切过去，
                             * 详情按新的 `sourceApi/vodId` 重新加载。
                             *
                             * 放在**线路下面、选集上面**：这里不挤占选集的滚动空间
                             * （选集是 weight(1f) 的 LazyVerticalGrid，放它下面就没高度了），
                             * 语义上也顺 —— 先选线路，再考虑换站。
                             *
                             * 最多 5 条（手机端是 6 条，这里按用户要求收成 5）。
                             * 搜索是后台并行的、边收边显示，不阻塞详情。
                             */
                            /*
                             * 其他资源站：**就在这个位置直接铺出来**（用户 2026-12-01）。
                             *
                             * 不做弹窗、不折叠 —— 用户要的就是「一眼看到这部片还有哪些站」。
                             * 最多 5 条，由串行搜索凑够即停（见 SpirderSearch.otherSites 的 serial 参数）。
                             */
                            if (others.isNotEmpty()) {
                                /*
                                 * 换源按钮：点一下在**同一位置**展开站点列表（不弹窗）。
                                 */
                                TvChip(if (showSources) "收起换源" else "换源（${others.size} 个可用）") {
                                    showSources = !showSources
                                }
                                Spacer(Modifier.height(10.dp))
                            }
                            if (showSources && others.isNotEmpty()) {
                                Text(
                                    "其他资源站（${others.size} 个）",
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(10.dp))
                                FlowRow(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    others.take(5).forEach { pair ->
                                        val siteLabel = pair.first
                                        val target = pair.second
                                        TvChip(
                                            "$siteLabel${if (target.remark.isNotBlank()) " · ${target.remark}" else ""}"
                                        ) {
                                            lineIdx = 0
                                            hint = ""
                                            onSwitchSite(target)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(16.dp))
                            }

                            /*
                             * ===== 选集 =====
                             *
                             * **必须有自己的标题**（用户 2026-11-28 反馈）：
                             * 上一版我合并线路时把选集标题弄丢了，界面上只剩「线路（2 条）」
                             * 下面直接跟一排按钮，用户根本分不清哪排是线路、哪排是剧集。
                             *
                             * 现在「选集（N 集）」用 18sp 加粗 —— 比线路标题再大一档，
                             * 因为选集才是用户真正要点的地方。
                             */
                            Text(
                                if (episodes.isEmpty()) "选集" else "选集（${episodes.size} 集）",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(10.dp))
                            if (episodes.isEmpty()) {
                                Text("这个站没给选集", color = IosTextFaint, fontSize = 13.sp)
                            } else {
                                /*
                                 * 从播放页回来时，把焦点送回「刚才播的那一集」（用户 2026-11-28 要求）。
                                 *
                                 * key 里带上 `playingEp` 和 `lineIdx`：选集渲染完 / 换了线路都会重跑，
                                 * 但 `focusDone` 保证只自动聚焦一次 —— 否则用户手动挪走焦点，
                                 * 一重组又被抢回去。
                                 *
                                 * 匹配不上（换了线路、集名变了）就退而聚焦返回按钮，不至于焦点悬空。
                                 */
                                LaunchedEffect(episodes.size, lineIdx, playingEp, loading) {
                                    if (playingEp.isBlank() || focusDone || loading) return@LaunchedEffect
                                    if (episodes.isEmpty()) return@LaunchedEffect
                                    kotlinx.coroutines.delay(160)
                                    val ok = runCatching {
                                        epFocus[playingEp]?.requestFocus()
                                    }.isSuccess
                                    if (!ok) {
                                        // 找不到那一集（换线/换源了）：落到返回，别让焦点悬空
                                        runCatching { backFocus.requestFocus() }
                                    }
                                    focusDone = true
                                }
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    LazyVerticalGrid(
                                        columns = GridCells.Adaptive(104.dp),
                                        modifier = Modifier.fillMaxSize(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        itemsIndexed(
                                            episodes,
                                            key = { i, e -> "$lineIdx|$i|${e.first}" }
                                        ) { idx, ep ->
                                            val epName = ep.first.ifBlank { "第 ${idx + 1} 集" }
                                            TvChip(
                                                epName,
                                                modifier = Modifier.focusRequester(
                                                    epFocus.getOrPut(epName) { FocusRequester() }
                                                )
                                            ) {
                                                playEpisode(ep.first, ep.second)
                                            }
                                        }
                                    }
                                }
                            }

                            if (resolving) {
                                Spacer(Modifier.height(8.dp))
                                Text("正在向这个站换播放地址…", color = IosTextDim, fontSize = 13.sp)
                            }
                            if (hint.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    hint,
                                    color = Color(0xFFFFB020),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
