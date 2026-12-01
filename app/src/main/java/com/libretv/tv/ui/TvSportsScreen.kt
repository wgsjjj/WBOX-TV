package com.libretv.tv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.libretv.tv.data.sports.GuaziSports
import com.libretv.tv.data.sports.SportsSpider
import com.libretv.tv.data.spider.SpiderSites
import com.libretv.tv.data.spider.SpiderSite
import com.libretv.tv.data.spider.SpiderSubs
import com.libretv.tv.data.spider.SpiderWebSniffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 电视端体育界面。
 *
 * ## 数据来源：**只有订阅站点，没有本地兜底**（用户 2026-11-27 明确要求）
 *
 * 分类、比赛、线路全部由订阅里的体育站（`guazi-sports.jar` 的两个实现：
 * `csp_GuaziSports` / `csp_K88Sports`）提供：
 *
 * - 分类 ← `homeContent().class`（脚本的 `CATS` 数组，名字自带 emoji）
 * - 列表 ← `categoryContent(tid, pg)`，字段按 `vod_*` 解析（见 [SportsSpider]）
 * - 线路 ← `detailContent` 的 `vod_play_url`
 *
 * **App 里没有写死任何一个分类名**：脚本改分类，这里自动跟着变。
 * 订阅没导入 / 站点为空时直接显示错误提示，不退回任何本地实现 ——
 * 兜底会让用户以为一切正常，实际上一直在看旧数据。
 *
 * ## 播放：进详情页，不弹窗（用户 2026-11-27 要求）
 *
 * 以前点一场比赛是弹一个 Dialog 现拉线路 —— 遥控器上弹层焦点容易跑、也看不到
 * 赛事信息。现在改成和影视条目一致的**独立详情页** [TvSportsDetailScreen]：
 * 顶部是这场比赛的完整信息，下面是线路列表，点线路才起播。
 */
@Composable
fun TvSportsScreen(
    /** 起播回调：标题 + 真实地址 + 请求头 */
    onPlay: (title: String, url: String, headers: Map<String, String>) -> Unit,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current

    var sites by remember { mutableStateOf<List<SpiderSite>>(emptyList()) }
    /*
     * 站点下标 / 分类下标 / 上次停留的分类 id 用 `rememberSaveable`。
     *
     * 用户 2026-11-30 反馈「从详情页退出来，分类总是回到『直播中』」。
     *
     * 根因是详情页在 `if (openMatch != null) { ...; return }` 上——那个 return
     * 把列表整棵组合树拆掉，回来时所有 `remember` 全部归零，`catIdx` 回到 0。
     * 普通 `remember` 在这种「整页替换」下是救不回来的，必须用 `rememberSaveable`
     * （它走 SavedStateRegistry，组件被移出组合再放回来也能恢复）。
     *
     * 三个都一起存：
     * - `siteIdx`：换过站的用户回来还在那个站
     * - `catIdx`：**核心**，回来还在那个分类
     * - `lastCatId`：分类列表重建后按 id 找位置（顺序可能变，纯 index 会指错）
     */
    var siteIdx by rememberSaveable { mutableIntStateOf(0) }
    var cats by remember { mutableStateOf<List<SportsSpider.Category>>(emptyList()) }
    var catIdx by rememberSaveable { mutableIntStateOf(0) }
    var matches by remember { mutableStateOf<List<GuaziSports.Match>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf("") }
    /*
     * 分类是否正在拉取（用户 2026-11-29 反馈切换站点时会闪错误/白屏）。
     *
     * 切站时分类被清空、`curCat` 变 null，而分类要联网拉 1~3 秒。
     * 没有这个标志，界面会把「过渡态」当成「这个站没分类」。
     */
    var catsLoading by remember { mutableStateOf(false) }
    /*
     * 「刷新」按钮专用的计数器（用户 2026-11-29 反馈切站不刷新分类、反而很慢）。
     *
     * 原来切站和刷新共用 [tick]：点一下站点就 `tick++`，于是
     * 1) 第一步 effect 里那句 `if (tick > 0) SpiderSubs.refreshAll(ctx)` 被触发 ——
     *    只是换个站点却把整份订阅重新拉一遍（好几秒），
     * 2) refreshAll 之后站点列表可能重排，`siteIdx` 指到别的站，
     * 3) 分类 effect 的 key 也跟着抖，用户看到的是「还停在上一个站的分类，得手动点刷新」。
     *
     * 拆成两个计数器后：
     * - 切站只改 `siteIdx`（下面分类 effect 因 api 变化自然重拉，并跳过缓存）
     * - 只有点「刷新」才 `refreshTick++`，才会重新拉订阅配置
     */
    var refreshTick by remember { mutableIntStateOf(0) }
    // 上一次拉分类用的 api：判断「是不是换站了」，换站必须跳过缓存
    var lastCatApi by remember { mutableStateOf("") }
    /*
     * 上次停留的分类 id（用户 2026-11-30 反馈「从详情返回后总是回到直播中」）。
     *
     * ## 为什么会丢
     *
     * 详情页是**整页替换**：`if (openMatch != null) { TvSportsDetailScreen(...); return }`。
     * 那个 `return` 让列表整棵组合树被拆掉，回来时 `remember` 全部归零、
     * `catIdx` 回到 0（也就是第一个分类「直播中」）。
     *
     * 光靠 remember 救不回来 —— 它就是要被销毁的。所以把「用户停在哪个分类」
     * 单独记在这个变量里：它在同一个 `TvSportsScreen` 调用内、详情分支之前，
     * 而且**记的是 id 不是 index**（分类列表重建后顺序可能变，index 会指错）。
     *
     * 分类加载完后按这个 id 找回位置；找不到（比如分类被上游删了）才回落到第一个。
     */
    var lastCatId by rememberSaveable { mutableStateOf("") }

    // 展开了哪一场（null = 停在列表）—— 详情做成整页而不是弹窗
    var openMatch by remember { mutableStateOf<GuaziSports.Match?>(null) }

    val curSite = sites.getOrNull(siteIdx)
    val curCat = cats.getOrNull(catIdx)

    /*
     * 第一步：把订阅里的体育站读出来。
     *
     * 订阅不存在就当场补一次（和手机端一致）—— 用户的「隐藏入口」预期是
     * 点进去直接能用，不该先去设置里手动加订阅。
     */
    LaunchedEffect(refreshTick) {
        loading = true
        err = ""
        /*
         * 进赛事页也触发一次预热（用户 2026-11-30 要求）。
         *
         * 放在读站点列表**之前**：warmup 内部会先查有没有赛事站，
         * 没有就立即返回；有就并行跑「分类 → 直播中列表 → 每场线路」。
         * 这样下面真正读列表时，分类缓存往往已经热了。
         */
        runCatching { com.libretv.tv.data.sports.SportsSpider.warmup(ctx) }
        val list = withContext(Dispatchers.IO) {
            runCatching {
                // 三份镜像逐个探，谁通用谁（阻塞，已在 IO）
                val builtin = SpiderSites.resolveSportsConfigUrl(context = ctx)
                val subs = SpiderSubs.list(ctx)
                // 用 isSports 判断：它会认所有内置/历史镜像地址，
                // 只比全等会在镜像切换后再补一条，列表里出现两份体育订阅
                val mine = subs.firstOrNull { it.isSports }
                if (mine == null) {
                    SpiderSubs.add(ctx, builtin, "体育订阅")
                    SpiderSubs.refreshAll(ctx)
                } else {
                    /*
                     * ===== 用户点「刷新」时必须重拉订阅配置（2026-11-29 修）=====
                     *
                     * 用户反馈「脚本更新了，埃弗顿 vs 利物浦 看不见，直播中也没有比赛」。
                     *
                     * 根因：上游把 jar 从 gs12 换成 gs14（新增了英超/英超预告两个分类），
                     * 但**体育页的「刷新」按钮只重拉分类和比赛列表，不重拉订阅配置** ——
                     * 订阅里存的 jar 地址还是上一次刷到的那份，DexClassLoader 加载的仍是旧 jar，
                     * 新分类永远出不来。
                     *
                     * 现在 tick > 0（用户手动刷新）就先 refreshAll：
                     * 重新拉配置文件 → 拿到新 jar 地址 → 下载新 jar → 下次建站用新类。
                     * 之后那个 `categories(force = tick > 0)` 才能拉到新分类。
                     */
                    if (refreshTick > 0) {
                        com.libretv.tv.data.DebugLog.log("Sports", "手动刷新：重拉体育订阅配置（可能带新 jar）")
                        SpiderSubs.refreshAll(ctx)
                    } else if (SpiderSites.list(ctx).none { it.subId == mine.id }) {
                        // 首次进入且站点为空（上次刷新失败）→ 补刷一次
                        SpiderSubs.refreshAll(ctx)
                    }
                }
                /*
                 * `mine` 是 val，刚「自动添加订阅」那条路走完它还是 null。
                 * 这里重新查一次拿真实 id，否则下面的 subId 匹配退化成 api 名兜底。
                 */
                val sportsSubId = mine?.id
                    ?: SpiderSubs.list(ctx).firstOrNull { it.isSports }?.id
                /*
                 * 只挑体育订阅带来的站。
                 *
                 * ## 为什么改成按 subId 判断（2026-11-29）
                 *
                 * 原来靠 api 名硬匹配 `sports` / `k88`。上游这次加了「☕ 咖啡直播」
                 * （`csp_KFZB`，独立 jar `kfzb2.jar`），两个关键字都不沾 ——
                 * 站明明在订阅里、jar 和类也都正常，却被这里的过滤条件**静默丢掉**，
                 * 用户看到的体育页还是只有 88看球 一个站。
                 *
                 * 站本来就记着「我来自哪条订阅」（`SpiderSite.subId`），
                 * 直接拿它跟体育订阅的 id 比，比猜 api 名可靠得多：
                 * 上游以后再加新站，不管叫什么名字都能自动带出来。
                 *
                 * api 名匹配保留作为兜底 —— 老版本装升级上来的站 `subId` 可能是空的。
                 */
                SpiderSites.list(ctx).filter { s ->
                    if (sportsSubId != null && s.subId == sportsSubId) return@filter true
                    val a = s.api.lowercase()
                    a.contains("sports") || a.contains("k88") || a.contains("kfzb")
                }
            }.getOrDefault(emptyList())
        }
        sites = list
        if (siteIdx > list.lastIndex) siteIdx = 0
        if (list.isEmpty()) {
            err = "没有体育站点。请确认体育订阅已启用后重试"
            loading = false
        }
    }

    // 第二步：切站就重新拉分类（先清空，避免旧分类赖在界面上）
    // key 用 api + refreshTick：换站必然重拉，点「刷新」也重拉
    LaunchedEffect(curSite?.api, refreshTick) {
        val api = curSite?.api ?: return@LaunchedEffect
        cats = emptyList()
        matches = emptyList()
        /*
         * ===== 分类下标不要无条件归零（用户 2026-11-30 反馈）=====
         *
         * 原来这里硬写 `catIdx = 0`：从详情页返回时 effect 会重跑
         * （整树重建 → `curSite` 从 null 变成实际 api），于是每次都跳回「直播中」。
         *
         * 现在的规则：
         * - **换站了**（api 和上次不同）→ 归零，新站的分类本来就不同
         * - **同站**（从详情返回、或重进页面）→ 按 [lastCatId] 找回原来那个分类
         */
        val switched = api != lastCatApi
        lastCatApi = api
        if (switched) {
            catIdx = 0
            lastCatId = ""
        }
        /*
         * 切站期间要让界面显示「加载中」，不能停在空白/旧错误上
         * （用户 2026-11-29：手机端会先闪一下「这个站没给出任何分类」，
         *  TV 端则是白屏一会儿 —— 根因都是「清空分类」和「拉分类」之间有 1~3 秒空窗）。
         */
        catsLoading = true
        loading = true
        err = ""
        /*
         * 是否跳过分类缓存：
         * - **换站了**（api 和上次不同）→ 必须跳过。否则 `SportsSpider` 里
         *   按 api 做的缓存可能把上一个站的结果交回来（同 api 多站时更明显）
         * - **点了刷新** → 必须跳过
         * - 只是重进这个页面、站的 api 没变 → 用缓存，进得快
         */
        val forceCat = switched || refreshTick > 0
        val list = try {
            withContext(Dispatchers.IO) {
                runCatching {
                    SportsSpider.categories(api, 30_000L, force = forceCat)
                }.getOrDefault(emptyList())
            }
        } finally {
            catsLoading = false
        }
        cats = list
        /*
         * 恢复分类位置：
         * 1. 有 [lastCatId] → 按 id 找（分类顺序变了也能对上）
         * 2. 找不到 / 没有 → 回落 0
         * 3. 一定夹到合法范围，避免越界（分类数量变少时）
         */
        val restored = if (lastCatId.isNotBlank()) {
            list.indexOfFirst { it.id == lastCatId }
        } else {
            -1
        }
        catIdx = when {
            restored >= 0 -> restored
            catIdx in list.indices -> catIdx
            else -> 0
        }
        // 记下最终停在哪个分类，下次回来要用
        list.getOrNull(catIdx)?.let { lastCatId = it.id }
        if (list.isEmpty()) {
            err = "这个站没给出任何分类，点刷新重试"
            loading = false
        }
    }

    // 第三步：切分类就拉比赛
    LaunchedEffect(curCat?.id, refreshTick, catsLoading) {
        val api = curSite?.api
        val cid = curCat?.id
        if (api.isNullOrBlank()) return@LaunchedEffect
        /*
         * 分类还没拉到（cid 空）时：
         * - `catsLoading` = true → 只是切站过渡，保持加载中，别报错也别停
         * - `catsLoading` = false → 分类拉完了确实一个都没有，交给上面的 effect 报错
         */
        if (cid.isNullOrBlank()) {
            if (catsLoading) {
                loading = true
                err = ""
            }
            return@LaunchedEffect
        }
        loading = true
        err = ""
        val r = withContext(Dispatchers.IO) {
            runCatching { SportsSpider.list(api, cid, 20_000L, force = refreshTick > 0) }.getOrNull()
        }
        matches = r.orEmpty()
        when {
            r == null -> err = "这个分类没拉到数据，点刷新重试"
            r.isEmpty() -> err = "现在没有比赛"
        }
        loading = false
    }

    // ===== 详情页：整页替换列表 =====
    val m = openMatch
    if (m != null) {
        TvSportsDetailScreen(
            match = m,
            siteApi = curSite?.api.orEmpty(),
            onPlay = { title, url, headers -> onPlay(title, url, headers) },
            onBack = { openMatch = null }
        )
        return
    }

    // focusGroup：把本页焦点圈死，别让方向键漏到外层顶栏的品牌 logo / 公告栏上
    Box(Modifier.fillMaxSize().background(Color(0xFF070B12)).focusGroup()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 18.dp)) {

            // ===== 顶栏 =====
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvChip("← 返回", onClick = onBack)
                Spacer(Modifier.width(14.dp))
                Text(
                    "体育",
                    color = IosText,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(Modifier.width(12.dp))
                if (sites.size > 1) {
                    sites.forEachIndexed { i, s ->
                        TvChip(s.displayName.ifBlank { s.key }, selected = i == siteIdx) {
                            // 只切站，不动 refreshTick —— 不重新拉订阅配置
                            if (i != siteIdx) siteIdx = i
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                } else {
                    curSite?.let {
                        Text(it.displayName.ifBlank { it.key }, color = IosTextFaint, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.weight(1f))
                TvChip("刷新") { refreshTick++ }
            }

            Spacer(Modifier.height(14.dp))

            // ===== 分类行（脚本自带，名字原样显示）=====
            if (cats.isNotEmpty()) {
                LazyRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(cats) { c ->
                        val i = cats.indexOf(c)
                        TvChip(c.name, selected = i == catIdx) {
                            if (i != catIdx) {
                                catIdx = i
                                // 记住用户点了哪个分类：从详情返回时要按它恢复
                                lastCatId = c.id
                                matches = emptyList()
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            // ===== 主体 =====
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在加载…", color = IosTextDim, fontSize = 16.sp)
                }

                err.isNotBlank() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            err,
                            color = Color(0xFFFFB020),
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(14.dp))
                        // 主列表的重试 = 重拉订阅 + 重拉分类/比赛
                        TvChip("重试") { refreshTick++ }
                    }
                }

                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    itemsIndexed(matches, key = { _, it -> it.mid }) { _, it ->
                        // 点一下进详情页，不在列表这里现拉线路
                        MatchCard(it) { openMatch = it }
                    }
                }
            }
        }
    }
}

/**
 * 一场比赛。三列网格里的一格，遥控器焦点时高亮。
 *
 * 「队名」这一列直接显示 `vod_name`（`国王 vs 鹈鹕`）——
 * 走订阅的站返回的就是整串对阵，`homeName` 装它、`awayName` 为空，
 * 所以这里不做左右分栏，避免右边挂一个空的「?」占位圆圈。
 */
@Composable
private fun MatchCard(m: GuaziSports.Match, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    /*
     * 聚焦放大（用户 2026-11-29 反馈「体育页聚焦不够明显」）。
     *
     * 卡片是整行宽，只放大 3% —— 再大会和上下卡片挤到一起。
     * 配合更亮的底色和加粗边框，光标位置足够一眼看出。
     */
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = androidx.compose.animation.core.tween(110),
        label = "cardScale"
    )
    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                shadowElevation = if (focused) 6.dp.toPx() else 0f
                shape = RoundedCornerShape(14.dp)
                clip = false
            }
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) Color(0x3D2F6FED) else Color(0x14FFFFFF))
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color(0xFF7BC8FF) else Color(0x14FFFFFF),
                shape = RoundedCornerShape(14.dp)
            )
            .focusable()
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                m.event.ifBlank { "比赛" },
                color = if (focused) Color.White else IosTextFaint,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            StateBadge(m)
        }
        Spacer(Modifier.height(9.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            TeamLogo(m.homeLogo, m.homeName)
            Spacer(Modifier.width(10.dp))
            Text(
                m.homeName.ifBlank { "待定" },
                color = if (focused) Color.White else IosText,
                fontSize = 15.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 20.sp,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(9.dp))

        Text(
            // 未开赛摆 0-0 会让人以为已经在打，这里显示开赛时间
            if (m.state == 0) fmtKickoff(m.matchTime) else m.scoreText,
            color = if (m.state == 1) Color(0xFFFF5B5B) else IosTextDim,
            fontSize = if (m.state == 0) 13.sp else 18.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/**
 * 队徽：加载失败退回首字，避免空圆圈。
 *
 * ## 2026-11-29 两点改造（用户：先出文字列表，图片慢慢加载）
 *
 * ### 1. `SubcomposeAsyncImage` → `AsyncImage`
 *
 * `SubcomposeAsyncImage` 是 Coil 里**性能最差的**一个 API：它为了渲染
 * loading/error 插槽，每一帧都要走一次 subcompose 布局。
 * 在 LazyColumn 里几十个队徽一起用，滚动和首屏都会被明显拖慢 ——
 * 用户看到的「列表出来得很慢」主要就是它。
 *
 * `AsyncImage` 用普通绘制 + `placeholderPainter` / `errorPainter`，
 * 不参与 subcompose，开销小一个量级。
 *
 * ### 2. 图片延迟加载
 *
 * 列表刚出来时所有队徽同时发起请求，会和列表数据、后面要用的线路请求抢带宽。
 * 这里延迟 [LOGO_DELAY_MS] 再开始请求：文字（队名、比分、状态）先上屏，
 * 图片随后补齐。视觉上是「文字立刻有，图标渐次出现」，比一起等快得多。
 */
private const val LOGO_DELAY_MS = 350L

@Composable
internal fun TeamLogo(url: String, name: String) {
    // 延迟放行图片请求（列表先出文字）
    var allowImage by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        if (url.isBlank()) return@LaunchedEffect
        kotlinx.coroutines.delay(LOGO_DELAY_MS)
        allowImage = true
    }
    // 图片是否已经画出来了：没画出来时下面垫首字
    var loaded by remember(url) { mutableStateOf(false) }

    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Color(0x1AFFFFFF)),
        contentAlignment = Alignment.Center
    ) {
        /*
         * 首字垫在底层：图片没到 / 加载失败 / 还没开始加载时都能看见，
         * 不用等 Coil 走一次 loading 回调（那正是 SubcomposeAsyncImage 慢的地方）。
         */
        if (!loaded) LogoFallback(name, if (url.isBlank()) 1f else 0.55f)
        if (url.isNotBlank() && allowImage) {
            /*
             * 用 AsyncImage 而不是 SubcomposeAsyncImage：
             * 后者为了渲染 loading/error 插槽，每帧都要 subcompose 一次，
             * 在网格里几十个队徽同时存在时开销明显。AsyncImage 用普通绘制，
             * 加载状态通过 `onState` 回调拿，不影响布局性能。
             */
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(30.dp),
                onState = { st -> loaded = st is coil.compose.AsyncImagePainter.State.Success }
            )
        }
    }
}

@Composable
private fun LogoFallback(name: String, alpha: Float) {
    Text(
        name.trim().take(1).ifBlank { "?" },
        color = Color(0xCCFFFFFF).copy(alpha = alpha),
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold
    )
}

/** 状态角标：直播中红底，其余灰底 */
@Composable
internal fun StateBadge(m: GuaziSports.Match) {
    val (text, bg, fg) = when (m.state) {
        1 -> Triple(m.status.ifBlank { "直播中" }, Color(0x33FF453A), Color(0xFFFF6B6B))
        2 -> Triple(m.status.ifBlank { "已结束" }, Color(0x14FFFFFF), Color(0xFF8B98AB))
        else -> Triple(m.status.ifBlank { "未开赛" }, Color(0x1A2F6FED), Color(0xFF7BC8FF))
    }
    Text(
        text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

/**
 * 开赛时间。
 *
 * `matchTime` 是**毫秒**（[SportsSpider.parseKickoff] 已经统一过），
 * 0 表示站点没给时间 —— 显示「待定」，不要显示 1970。
 */
internal fun fmtKickoff(ts: Long): String {
    if (ts <= 0L) return "时间待定"
    val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
    return fmt.format(java.util.Date(ts))
}

/**
 * 一场比赛的详情页（整页，不是弹窗）。
 *
 * ## 为什么做成整页（用户 2026-11-27 要求）
 *
 * 以前点比赛弹 `Dialog` 现拉线路：遥控器上弹层里焦点会漏到底下的网格、
 * 赛事信息挤在两行里看不全，出了问题（拉不到线路）也只能看到一句错误。
 * 现在和影视条目一样进独立页 —— 左侧完整赛事信息，右侧线路列表。
 *
 * ## 网页嗅探：**这里必须接**（用户 2026-11-27 要求）
 *
 * 体育是**直播**，和点播还不一样：点播站给的是集 id，站内 `playerContent`
 * 大多能换出直链；体育站的线路经常是一个**播放页地址**，真实 m3u8 由页面
 * JavaScript 现算，站自己的接口又常常超时。手机端 [com.libretv.tv.phone.PhoneSpiderDetail]
 * 早就用 [com.libretv.tv.data.spider.SpiderWebSniffer] 兜这一层，TV 端此前完全没有。
 *
 * 触发条件严格对齐手机端：
 * 1. 线路值本身就是 http → 先试嗅探（播放页才需要，直链 m3u8 嗅探也能直接命中）
 * 2. `playerContent` 返回 `parse = 1` → 必须嗅探
 * 3. `playerContent` 换不出地址（null / 空串）→ 拿线路值当播放页再嗅一次
 *
 * 嗅探是**兜底**，不是每次都跑：能直接换出地址的线路完全不碰 WebView，不拖慢起播。
 */
@Composable
fun TvSportsDetailScreen(
    match: GuaziSports.Match,
    siteApi: String,
    onPlay: (title: String, url: String, headers: Map<String, String>) -> Unit,
    onBack: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var loading by remember(match.mid, siteApi) { mutableStateOf(true) }
    var detail by remember(match.mid, siteApi) { mutableStateOf<GuaziSports.Detail?>(null) }
    var err by remember(match.mid, siteApi) { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    // 正在处理哪条线路（显示「正在换地址…」），空表示空闲
    var busyLine by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }

    LaunchedEffect(match.mid, siteApi, tick) {
        loading = true
        err = ""
        hint = ""
        val t0 = System.currentTimeMillis()
        val d = withContext(Dispatchers.IO) {
            runCatching {
                /*
                 * 超时给到 45 秒（用户 2026-11-30 反馈「咖啡直播有 NBA 场次拿不到线路，
                 * 同一份订阅放蜂蜜正常」）。
                 *
                 * 实测 `kafeizhibo.cc` 的 `/api/v1/room/{id}` 是**忽快忽慢**的：
                 * 有的场 0.5 秒就回，有的场要 **15 秒**（同一时刻连测 7 场：
                 * 49748=15.4s / 49749=15.5s / 49750=0.5s / 49751=0.5s / 49752=0.4s …）。
                 *
                 * 原来给 25 秒，看着够，但 jar 里除了拉 room 还要跑 `AliveProbe`
                 * 并发探活每条线路 —— 15 秒 + 探活就逼近 25 秒上限，
                 * 慢的那几场直接被 `callWithTimeoutOn` 掐断，用户看到「拿不到线路」。
                 *
                 * 蜂蜜那边没有这个总超时（它让 jar 自己跑完），所以同一份订阅它是正常的。
                 */
                SportsSpider.detail(siteApi, match.mid, 60_000L, force = tick > 0)
            }.onFailure {
                com.libretv.tv.data.DebugLog.log(
                    "Sports", "详情异常 ${match.mid}：${it.javaClass.simpleName}: ${it.message}"
                )
            }.getOrNull()
        }
        val cost = System.currentTimeMillis() - t0
        detail = d
        com.libretv.tv.data.DebugLog.log(
            "Sports",
            "详情 ${match.mid}（${match.homeName}）${cost}ms → " +
                    if (d == null) "无返回" else "${d.lines.size} 条线路"
        )
        // 拿到线路后并行预热域名：点线路时不用再做 DNS/TLS
        d?.lines?.forEach { l ->
            val u = l.url.trim()
            if (u.startsWith("http", true)) {
                runCatching { com.libretv.tv.data.spider.SpiderBridge.warmHost(u) }
            }
        }
        when {
            d == null -> err = "详情拉取超时（${cost / 1000} 秒），点重试"
            d.lines.isEmpty() -> err = "这场还没出线路，开赛前再看"
        }
        loading = false
    }

    fun playLine(line: GuaziSports.Line) {
        if (busyLine.isNotBlank()) return
        busyLine = line.name
        hint = ""
        scope.launch {
            /*
             * 先把线路值洗干净：可能是 base64 的 JSON，里面裹着播放页地址。
             * 这类站「一条不通就全不通」，能拿到播放页就绕过它自己的接口。
             */
            val raw = line.url.trim()
            val pageUrl = runCatching {
                if (raw.startsWith("http", true)) raw
                else {
                    val decoded = String(
                        android.util.Base64.decode(raw, android.util.Base64.DEFAULT),
                        Charsets.UTF_8
                    )
                    Regex("\"https?://[^\"]+\"").find(decoded)?.value?.trim('"')
                }
            }.getOrNull()

            // 1) 先问站自己的 playerContent（能出直链就不用嗅探）
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    com.libretv.tv.data.spider.SpiderBridge
                        .playTarget(siteApi, line.name, raw, 30_000L)
                }.getOrNull()
            }

            // 2) 直链且不需要 parse：直接播
            if (info != null && info.url.isNotBlank() && !info.parse) {
                busyLine = ""
                onPlay("${match.homeName} ${line.name}", info.url, info.headers)
                return@launch
            }

            /*
             * 3) 需要嗅探的三种情况，统一在这里兜：
             *    - info == null（换不出来）
             *    - info.parse == true（站明说要网页解析）
             *    - info.url 空（只给了 parse 标记）
             */
            val sniffTarget = pageUrl?.takeIf { it.startsWith("http", true) }
            if (sniffTarget == null) {
                busyLine = ""
                hint = if (info?.parse == true) "这条线路要网页解析，但没给播放页地址，换一条试试"
                else "这条线路换不出地址，换一条试试"
                return@launch
            }

            /*
             * **先就地解包**：88看球那 5 条国内线路本身就是包装页，
             * 真地址直接写在 `url=` 参数里，不用起 WebView 就能拿到 —— 0 延迟。
             * （嗅探内部也会做这一步，这里提前做是为了不占 WebView、不走 15 秒超时）
             */
            val fromWrapper = withContext(Dispatchers.IO) {
                runCatching { SpiderWebSniffer.unwrapInline(sniffTarget) }.getOrNull()
            }
            if (fromWrapper != null) {
                busyLine = ""
                onPlay("${match.homeName} ${line.name}", fromWrapper, emptyMap())
                return@launch
            }

            hint = "正在网页嗅探…"
            val sniffed = withContext(Dispatchers.IO) {
                runCatching {
                    com.libretv.tv.data.spider.SpiderWebSniffer
                        // 8 秒：jsjiami 混淆页实测整页渲染 6.1 秒，
                        // 15 秒只会让注定失败的线路白等一倍（2026-11-28）
                        .sniffWithHeaders(ctx, sniffTarget, 8_000L)
                }.getOrNull()
            }
            if (sniffed == null || sniffed.url.isBlank()) {
                busyLine = ""
                hint = "这条线路嗅探超时，换一条试试"
                return@launch
            }

            /*
             * **起播前校验一次**：确认拿到的真是 m3u8 播放列表。
             *
             * 不校验的话，某些站会返回一个「看着像 m3u8 的 HTML」，
             * 播放器收到只会黑屏、还看不出原因。校验不通过就明确告诉用户。
             */
            /*
             * **起播前校验：只对「看起来是 m3u8」的地址做。**
             *
             * 踩过的坑（2026-11-27，用户反馈「瓜子体育线路全是已过期」）：
             * 体育站很大比例的线路是**播放页**（`/play/kbs/?id=…`），
             * 页面返回 HTML、开头是 `<!DOCTYPE html>` 而不是 `#EXTM3U`。
             * 无条件校验会把每一条能播的线路都判成失败，整个详情页看起来全废。
             *
             * 所以：地址本身以 .m3u8 结尾（或含 /m3u8/）才验；
             * 播放页地址直接交给播放器，它自己能处理。
             */
            val looksM3u8 = sniffed.url.substringBefore('?').lowercase().let {
                it.endsWith(".m3u8") || it.contains("/m3u8/")
            }
            if (looksM3u8) {
                hint = "正在校验播放地址…"
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        com.libretv.tv.data.spider.SpiderWebSniffer.verifyStream(sniffed.url)
                    }.getOrDefault(true)
                }
                busyLine = ""
                if (!ok) {
                    hint = "这条线路的地址失效了，换一条试试"
                    return@launch
                }
            } else {
                busyLine = ""
            }
            onPlay("${match.homeName} ${line.name}", sniffed.url, sniffed.headers)
        }
    }

    // focusGroup：把本页焦点圈死，别让方向键漏到外层顶栏的品牌 logo / 公告栏上
    Box(Modifier.fillMaxSize().background(Color(0xFF070B12)).focusGroup()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 18.dp)) {
            // ===== 顶栏 =====
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvChip("← 返回", onClick = onBack)
                Spacer(Modifier.width(14.dp))
                Text(
                    match.homeName.ifBlank { "比赛" },
                    color = IosText,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                StateBadge(match)
                Spacer(Modifier.width(10.dp))
                TvChip("重试") { tick++ }
            }

            Spacer(Modifier.height(16.dp))

            Row(Modifier.fillMaxSize()) {
                // ===== 左：赛事信息 =====
                Column(Modifier.width(280.dp).fillMaxHeight()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x14FFFFFF))
                            .padding(16.dp)
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TeamLogo(match.homeLogo, match.homeName)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    match.homeName.ifBlank { "待定" },
                                    color = IosText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 20.sp
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            InfoRow("赛事", match.event.ifBlank { "—" })
                            if (match.stage.isNotBlank()) InfoRow("阶段", match.stage)
                            InfoRow("开赛", fmtKickoff(match.matchTime))
                            InfoRow("状态", match.status.ifBlank { "—" })
                            if (match.state != 0) InfoRow("比分", match.scoreText)
                        }
                    }
                }

                Spacer(Modifier.width(22.dp))

                // ===== 右：线路 =====
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Text(
                        "播放线路",
                        color = IosTextFaint,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(10.dp))

                    when {
                        loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("正在获取线路…", color = IosTextDim, fontSize = 15.sp)
                        }

                        err.isNotBlank() -> Column {
                            Text(err, color = Color(0xFFFFB020), fontSize = 14.sp, lineHeight = 21.sp)
                            Spacer(Modifier.height(12.dp))
                            TvChip("重试") { tick++ }
                        }

                        else -> {
                            val lines = detail?.lines.orEmpty()
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(180.dp),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                itemsIndexed(lines, key = { i, l -> "$i|${l.name}" }) { _, l ->
                                    val expired = runCatching {
                                        GuaziSports.isExpired(l.url)
                                    }.getOrDefault(false)
                                    if (expired) {
                                        TvChip("${l.name}（已过期）", enabled = false) {}
                                    } else {
                                        // 必须嗅探的线路标出来（sportsteam368 那批，
                                        // 真实地址要跑 JS，实测 6 秒左右）——
                                        // 不标的话用户点了就转圈，以为坏了
                                        val label = when {
                                            busyLine == l.name -> "${l.name} · 处理中…"
                                            l.needsSniff -> "${l.name} · 嗅探"
                                            else -> l.name
                                        }
                                        /*
                                         * ===== 不要用 enabled=false 挡重复点击（用户 2026-11-29）=====
                                         *
                                         * 原来写的是 `enabled = busyLine.isBlank()`：
                                         * 一点线路，**所有**线路按钮当场变灰、失去焦点，
                                         * 光标直接消失，用户得从「返回」重新按回来。
                                         *
                                         * 现在按钮**始终可用、始终可聚焦**，
                                         * 由 `playLine` 自己在开头判断「正在处理中就忽略」。
                                         * 这样光标稳稳停在刚点的那一条上，
                                         * 处理完直接就能再按 OK 重试或左右换线。
                                         */
                                        TvChip(label) { playLine(l) }
                                    }
                                }
                            }
                            if (hint.isNotBlank()) {
                                Spacer(Modifier.height(10.dp))
                                Text(hint, color = Color(0xFFFFB020), fontSize = 13.sp, lineHeight = 19.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "能直接换出地址的线路会立刻起播；换不出来的会自动走网页嗅探。",
                                color = Color(0xFF6B7280),
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = Color(0xFF6B7280), fontSize = 12.sp, modifier = Modifier.width(42.dp))
        Text(
            value,
            color = IosTextDim,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
