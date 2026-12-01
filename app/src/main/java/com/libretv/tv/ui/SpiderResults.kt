package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.libretv.tv.data.VodItem
import com.libretv.tv.data.spider.SiteHits

/**
 * TVBox 站的搜索结果：**按站分组**，一站一块，每张海报带站名角标。
 *
 * ## 为什么不做成和采集源一样的一整片网格
 *
 * 采集站片库重合度高，同一部片 20 个站返回 20 条一样的标题，去重成一条才干净。
 * TVBox 站是另一回事：同样搜「狂飙」，
 * 「多多4K」给的是 4K 网盘，「豆瓣」给的是豆瓣条目，「App99」只认 VIP 线路……
 * 合并成一条的话，用户点进去根本不知道会播哪个站的东西、能不能播。
 * 所以这里一条都不合并 —— 一个站一块，标题就是站名，海报上再压一个角标，
 * 用户一眼就知道「这条是哪家的」。
 *
 * ## 空结果的站
 *
 * 不放空区块占地方。搜完后顶部一行小字汇总「N 个站有结果 · M 个站没搜到」，
 * 想看得细就展开（[showEmpty]）。
 */
@Composable
fun SpiderGroupedResults(
    groups: List<SiteHits>,
    loading: Boolean,
    modifier: Modifier = Modifier,
    showEmpty: Boolean = false,
    onOpen: (VodItem) -> Unit
) {
    /*
     * 去重：
     * - 站点按 api 去重 —— 同一个站被重复加进列表时，`items(key = site.api)` 会撞 key
     * - 条目不在这里去重（下面按 index 拼 key），但展示时按 vodId 去一次
     *
     * 这两个 key 都是**必须唯一**的：Compose 的 Lazy 列表遇到重复 key
     * 会直接抛 `IllegalArgumentException: Key ... was already used`，
     * 而这是一次**未捕获异常 → 整个搜索页闪退**。
     *
     * 用户 2026-12-01 反馈「TV 端搜索会崩溃、蜂蜜那边不会」，最可能就是这里：
     * TV 端参与的站点多、返回的结果也多，某个站吐出两条相同 vodId
     * （或者 vodId 全是空串）就必崩。
     */
    val withHits = groups.filter { it.hasResult }.distinctBy { it.site.api }
    val failed = groups.filter { it.state == SiteHits.STATE_FAIL }
    val empty = groups.filter { it.state == SiteHits.STATE_EMPTY }
    val running = groups.filter { it.state == SiteHits.STATE_LOADING }

    if (loading && groups.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("正在问各站…", color = IosTextDim, fontSize = 16.sp)
        }
        return
    }

    if (withHits.isEmpty() && running.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (failed.size == groups.size && groups.isNotEmpty()) {
                        "所有站都没响应"
                    } else {
                        "这些站都没有找到这部片"
                    },
                    color = IosTextDim,
                    fontSize = 16.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "共 ${groups.size} 个站 · 失败 ${failed.size} 个 · 空 ${empty.size} 个",
                    color = IosTextFaint,
                    fontSize = 12.sp
                )
            }
        }
        return
    }

    /*
     * 外层从 LazyColumn 改成 Column：现在一次只渲染**一个站**，
     * 而站内是一张 `fillMaxSize` 的纵向网格 —— 网格放进 LazyColumn 会拿到
     * 无限高度约束，直接崩在测量阶段。
     */
    Column(modifier.fillMaxSize().padding(bottom = 20.dp)) {
        run {
            Text(
                buildString {
                    append("${withHits.size} 个站有结果")
                    append(" · 共 ${withHits.sumOf { it.items.size }} 条")
                    if (running.isNotEmpty()) append(" · ${running.size} 个站搜索中")
                    if (failed.isNotEmpty()) append(" · ${failed.size} 个站没响应")
                },
                color = IosTextFaint,
                fontSize = 12.sp
            )
        }

        val g = withHits.firstOrNull()
        if (g != null) {
            Column(Modifier.weight(1f)) {
                // 站点标题行：站名 + 条数 + 本轮耗时（耗时能让用户判断这个站快不快）
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        g.site.displayName.ifBlank { g.site.key },
                        color = IosText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${g.items.size} 条",
                        color = IosTextFaint,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${g.elapsedMs}ms",
                        color = IosTextFaint,
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                /*
                 * 一页只显示一个站（用户 2026-12-01）。
                 *
                 * 原来每个站固定一行、横向滚动，一屏里挤着好几个站的海报，
                 * 很难看出哪张属于哪个站。现在由上层按站点分页，这里只渲染
                 * **当前这一个站**，用纵向网格铺满整屏。
                 *
                 * key 里带序号：`vodId` 不保证唯一（有的站返回一堆空串，
                 * 或者同一部片重复出现两次），加序号后无论上游返回什么都不会撞 key。
                 */
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(
                        count = g.items.size,
                        key = { i -> "${g.site.api}|${g.items[i].vodId}|$i" }
                    ) { i ->
                        val item = g.items[i]
                        SpiderPosterCard(item, g.site.displayName.ifBlank { g.site.key }) { onOpen(item) }
                    }
                }
            }
        }

        if (showEmpty && (empty.isNotEmpty() || failed.isNotEmpty())) {
            Column {
                Text("没结果的站", color = IosTextFaint, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    (empty.map { "${it.site.displayName.ifBlank { it.site.key }}（空）" } +
                            failed.map { "${it.site.displayName.ifBlank { it.site.key }}（${it.error.ifBlank { "失败" }}）" })
                        .joinToString("  ·  "),
                    color = IosTextFaint,
                    fontSize = 11.sp,
                    lineHeight = 17.sp
                )
            }
        }
    }
}

/**
 * 带站名角标的海报卡。
 *
 * 不复用首页那张 [PosterCard]：那张的角标位置被评分占着，
 * 这里要压的是「哪个站的数据」，而且 spider 条目常常没海报、没评分，
 * 单独画一张反而更省事。
 */
@Composable
private fun SpiderPosterCard(
    item: VodItem,
    siteName: String,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .width(132.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(3.dp)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .background(Color(0x1AFFFFFF), RoundedCornerShape(10.dp))
                .then(
                    if (focused) Modifier.border(2.5.dp, Color.White, RoundedCornerShape(10.dp))
                    else Modifier
                )
        ) {
            if (item.pic.isNotBlank()) {
                AsyncImage(
                    model = item.pic,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip10()
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        item.name.take(1),
                        color = IosTextDim,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            // 站名角标压在海报左下角：不占正文宽度，扫一眼就知道这条是哪家的
            Text(
                siteName,
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            )
            if (item.remark.isNotBlank()) {
                Text(
                    item.remark,
                    color = Color.White,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .background(Color(0x99000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            item.name,
            color = if (focused) Color.White else IosText,
            fontSize = 13.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 圆角裁切单独抽出来，避免在链式 modifier 里反复写形状 */
private fun Modifier.clip10(): Modifier = this.clip(RoundedCornerShape(10.dp))
