package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.libretv.tv.data.EpgStore
import com.libretv.tv.data.LiveChannel
import com.libretv.tv.data.LiveSpeed
import com.libretv.tv.data.LiveSpeedProbe
import com.libretv.tv.data.LiveSpeedStore
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 磨砂玻璃底。
 *
 * Compose 没有「背景模糊」（BackdropFilter），普通 App 里也拿不到视频那一层的像素，
 * 所以这里用「低透明度深色 + 上亮下暗的渐变 + 一道极淡的高光边」来仿：后面是画面时，
 * 看上去就是一层糊住的半透明玻璃，而不是一块死黑的板子。
 */
fun Modifier.frostedGlass(
    shape: Shape = RoundedCornerShape(0.dp),
    tint: Color = Color(0xFF1B2433),
    alpha: Float = 0.62f
): Modifier = this
    .clip(shape)
    .background(
        Brush.verticalGradient(
            listOf(
                tint.copy(alpha = (alpha - 0.12f).coerceAtLeast(0f)),
                tint.copy(alpha = alpha)
            )
        )
    )
    .background(
        Brush.verticalGradient(
            listOf(Color(0x1FFFFFFF), Color(0x00FFFFFF))
        )
    )
    .border(1.dp, Color(0x1FFFFFFF), shape)

/**
 * 直播频道列表浮层（照电视上的样子重做）。
 *
 * 左边一列导航：全部频道 + 各个分组 + 全天节目单；
 * 中间是竖排频道，光标所在的那一行是白色胶囊，右端带一根信号柱（实测延迟）；
 * 右上角是时间和日期。
 *
 * 焦点由浮层自己持有：方向键不再走播放页的按键绑定，
 * 免得「按上下换台」和「选频道」两套逻辑打架。
 */
@Composable
fun ChannelListOverlay(
    channels: List<LiveChannel>,
    currentIndex: Int,
    logoUrls: (String) -> List<String>,
    onPick: (Int) -> Unit,
    onOpenGuide: (Int) -> Unit,
    onClose: () -> Unit
) {
    if (channels.isEmpty()) return

    val groups = remember(channels) {
        channels.flatMap { if (it.groups.isEmpty()) listOf(it.group) else it.groups }.distinct().filter { it.isNotBlank() }
    }
    // nav：0=全部频道，1..n=分组，最后一项=全天节目单
    val navTitles = remember(groups) { listOf("全部频道") + groups }
    val guideNavIndex = navTitles.size

    var groupIdx by remember { mutableStateOf(0) }
    var zone by remember { mutableStateOf(0) }   // 0=频道列 1=导航列
    var navCursor by remember { mutableStateOf(0) }

    // 过滤后的频道 + 它在完整列表里的下标
    val shown = remember(channels, groupIdx, groups) {
        if (groupIdx == 0 || groupIdx - 1 !in groups.indices) {
            channels.mapIndexed { i, c -> i to c }
        } else {
            val g = groups[groupIdx - 1]
            channels.mapIndexedNotNull { i, c -> if (c.inGroup(g)) i to c else null }
        }
    }
    var cursor by remember { mutableStateOf(shown.indexOfFirst { it.first == currentIndex }.coerceAtLeast(0)) }

    LaunchedEffect(groupIdx) {
        cursor = shown.indexOfFirst { it.first == currentIndex }.coerceAtLeast(0)
    }

    val listState = rememberLazyListState()
    val navState = rememberLazyListState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(50)
        runCatching { focus.requestFocus() }
        runCatching { listState.scrollToItem(cursor) }
    }
    LaunchedEffect(cursor, zone) {
        if (zone == 0) runCatching { listState.animateScrollToItem(cursor) }
    }
    LaunchedEffect(navCursor, zone) {
        if (zone == 1) runCatching { navState.animateScrollToItem(navCursor) }
    }

    // 光标停在哪个台就测哪个台：信号柱是真的测出来的，不是画着玩。
    //
    // 但这里必须克制：这类面板按**并发会话**分配上游通道，划列表时一个台一个请求
    // 会跟正在播的那一路抢通道，用户看到的就是「刚测完速就播不了了」。
    // 所以：停住 1.2 秒才发一次；全局同时只允许一个探测在飞（LiveSpeedProbe 里管）；
    // 被限流/让路的情况不给红点，就当没测，别让用户以为这个台是死源。
    //
    // 结果同时写进 LiveSpeedStore：列表页那边已经测过的直接显示，这里测的也回流给列表。
    val overlayContext = androidx.compose.ui.platform.LocalContext.current
    val cursorChannel = shown.getOrNull(cursor)?.second
    var speed by remember { mutableStateOf<LiveSpeed?>(null) }
    LaunchedEffect(cursorChannel?.url) {
        val url = cursorChannel?.url
        // 已有结果就直接显示，不用再连一次服务器
        val cached = url?.let { LiveSpeedStore.results[it] }
        speed = cached
        val c = cursorChannel ?: return@LaunchedEffect
        if (cached != null) return@LaunchedEffect
        delay(1200)
        val r = LiveSpeedProbe.probe(c.url, c.headers)
        if (r.message == LiveSpeedProbe.MSG_THROTTLED || r.message == LiveSpeedProbe.MSG_SKIPPED) {
            speed = null
        } else {
            speed = r
            LiveSpeedStore.put(overlayContext, r)
        }
    }

    // 时钟
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    0f to Color(0xE00A0F17),
                    0.55f to Color(0xB30A0F17),
                    1f to Color(0x400A0F17)
                )
            )
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                // 返回键：任何区域都先关列表，别只能按 OK 选台
                if (ev.key == Key.Back) {
                    onClose()
                    return@onKeyEvent true
                }
                if (zone == 0) {
                    when (ev.key) {
                        Key.DirectionUp -> {
                            cursor = (cursor - 1).coerceAtLeast(0); true
                        }
                        Key.DirectionDown -> {
                            cursor = (cursor + 1).coerceAtMost(shown.lastIndex); true
                        }
                        Key.DirectionLeft -> {
                            zone = 1; navCursor = groupIdx; true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            shown.getOrNull(cursor)?.let { onPick(it.first) }; true
                        }
                        else -> false
                    }
                } else {
                    when (ev.key) {
                        Key.DirectionUp -> {
                            navCursor = (navCursor - 1).coerceAtLeast(0); true
                        }
                        Key.DirectionDown -> {
                            navCursor = (navCursor + 1).coerceAtMost(guideNavIndex); true
                        }
                        Key.DirectionRight -> {
                            zone = 0; true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            if (navCursor == guideNavIndex) {
                                val target = shown.getOrNull(cursor)?.first ?: currentIndex
                                onOpenGuide(target)
                            } else {
                                groupIdx = navCursor
                                zone = 0
                            }
                            true
                        }
                        else -> false
                    }
                }
            }
    ) {
        Row(Modifier.fillMaxSize()) {
            // ---------- 左：导航 ----------
            Column(
                Modifier
                    .width(200.dp)
                    .fillMaxHeight()
                    .padding(start = 38.dp, top = 34.dp, bottom = 26.dp)
            ) {
                LazyColumn(state = navState, modifier = Modifier.weight(1f)) {
                    itemsIndexed(navTitles) { i, title ->
                        NavItemRow(
                            title = title,
                            selected = i == groupIdx,
                            focused = zone == 1 && i == navCursor
                        )
                    }
                    item {
                        Spacer(Modifier.height(10.dp))
                        NavItemRow(
                            title = "全天节目单",
                            selected = false,
                            focused = zone == 1 && guideNavIndex == navCursor,
                            accent = true
                        )
                    }
                }
            }

            // ---------- 中：频道竖排 ----------
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(2f, fill = false)
                    .widthIn(max = 470.dp)
                    .fillMaxHeight()
                    .padding(top = 28.dp, bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(shown) { i, pair ->
                    val idx = pair.first
                    val c = pair.second
                    val sel = i == cursor
                    val playing = idx == currentIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChannelLogo(
                            logoUrls(c.name),
                            width = 52.dp,
                            height = 34.dp,
                            fallback = c.name
                        )
                        Spacer(Modifier.width(14.dp))
                        Row(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (sel) Color.White else Color.Transparent)
                                .padding(horizontal = if (sel) 18.dp else 6.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                c.name,
                                color = if (sel) Color(0xFF1A2131) else Color(0xFFD6DEEB),
                                fontSize = 17.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (playing && !sel) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF0A84FF))
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            if (sel) SignalBars(speed, onLight = true)
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            // ---------- 右上角：时间 ----------
            Column(
                Modifier.padding(top = 30.dp, end = 34.dp),
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    SimpleDateFormat("MM/dd", Locale.CHINA).format(Date(now)) + "  " +
                            weekdayCn(now),
                    color = Color(0xFFB8C4D9),
                    fontSize = 13.sp
                )
                Text(
                    SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date(now)),
                    color = Color.White,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Light
                )
            }
        }

        // 底部提示
        Text(
            "↑↓ 选频道  ·  ← 分类  ·  OK 换台  ·  分类里选「全天节目单」看节目  ·  返回 关闭",
            color = Color(0xFF6B7280),
            fontSize = 12.sp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 38.dp, bottom = 10.dp)
        )
    }
}

@Composable
private fun NavItemRow(
    title: String,
    selected: Boolean,
    focused: Boolean,
    accent: Boolean = false
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) Color(0x1FFFFFFF) else Color.Transparent)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 选中项左侧一道蓝短竖条（截图里的高亮方式）
        Box(
            Modifier
                .width(3.dp)
                .height(14.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(
                    when {
                        selected -> Color(0xFF0A84FF)
                        focused -> Color(0x66FFFFFF)
                        else -> Color.Transparent
                    }
                )
        )
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            color = when {
                focused -> Color.White
                selected -> Color.White
                accent -> Color(0xFF93C5FD)
                else -> Color(0xFF8A97AC)
            },
            fontSize = 15.sp,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 信号柱：4 根，按实测延迟点亮。
 * 没测出结果时是空心灰；连不上是 1 根红；「测不出」（协议层抽风，不代表不能播）同样留空心，
 * 不判死刑 —— 用户点进去很可能照样能看。
 */
@Composable
fun SignalBars(speed: LiveSpeed?, onLight: Boolean, modifier: Modifier = Modifier) {
    val empty = if (onLight) Color(0x33000000) else Color(0x33FFFFFF)
    val (lit, color) = when {
        speed == null -> 0 to empty
        speed.uncertain -> 0 to empty
        !speed.ok -> 1 to Color(0xFFEF4444)
        speed.latencyMs in 0L..300L -> 4 to Color(0xFF22C55E)
        speed.latencyMs in 301L..800L -> 3 to Color(0xFF84CC16)
        speed.latencyMs in 801L..2000L -> 2 to Color(0xFFF59E0B)
        else -> 1 to Color(0xFFEF4444)
    }
    Row(
        modifier.height(16.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        listOf(6, 9, 12, 15).forEachIndexed { i, h ->
            Box(
                Modifier
                    .width(3.dp)
                    .height(h.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (i < lit) color else empty)
            )
        }
    }
}

/**
 * 进入 / 切换频道时底部弹出的信息条（照截图做的）。
 *
 * 台标、频道号 + 台名、线路 / 清晰度 / 声轨 / 码率 四个小标签，
 * 第二行是当前节目时段和节目名。半透明磨砂底，压在画面上不挡视线。
 */
@Composable
fun LiveInfoBar(
    channel: String,
    channelNo: Int,
    logoUrls: List<String>,
    lineIndex: Int,
    lineTotal: Int,
    quality: String,
    audioTag: String,
    bitrateKbps: Int,
    progText: String,
    modifier: Modifier = Modifier,
    bare: Boolean = false
) {
    Row(
        (if (bare) modifier.fillMaxWidth()
        else modifier.fillMaxWidth().frostedGlass(RoundedCornerShape(16.dp), alpha = 0.66f))
            .padding(horizontal = 26.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChannelLogo(logoUrls, width = 96.dp, height = 64.dp, fallback = channel)
        Spacer(Modifier.width(22.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "$channelNo",
                    color = Color(0xFFD6DEEB),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Light
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    channel,
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(16.dp))
                if (lineTotal > 1) {
                    InfoTag("${lineIndex + 1}/$lineTotal")
                    Spacer(Modifier.width(8.dp))
                }
                if (quality.isNotEmpty()) {
                    InfoTag(quality, accent = true)
                    Spacer(Modifier.width(8.dp))
                }
                InfoTag(audioTag)
                if (bitrateKbps > 0) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (bitrateKbps >= 1000) String.format(Locale.US, "%.1fMB/s", bitrateKbps / 1024f)
                        else "${bitrateKbps}KB/s",
                        color = Color(0xFF9AA8BD),
                        fontSize = 12.sp
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                progText,
                color = Color(0xFFB8C4D9),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun InfoTag(text: String, accent: Boolean = false) {
    Text(
        text,
        color = if (accent) Color(0xFFFBBF24) else Color(0xFFE5E7EB),
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (accent) Color(0x33F59E0B) else Color(0x2EFFFFFF))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

private fun weekdayCn(ms: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return when (c.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> "周一"
        Calendar.TUESDAY -> "周二"
        Calendar.WEDNESDAY -> "周三"
        Calendar.THURSDAY -> "周四"
        Calendar.FRIDAY -> "周五"
        Calendar.SATURDAY -> "周六"
        else -> "周日"
    }
}

/** 频道清晰度标签：名字里带 4K/8K/HD 就写上，看不出来给个 HD */
internal fun qualityTag(name: String): String = when {
    name.contains("8K", true) -> "8K"
    name.contains("4K", true) -> "4K"
    name.contains("高清", true) || name.contains("HD", true) -> "HD"
    name.contains("超清", true) -> "HD"
    else -> "HD"
}

/** 当前节目文案：「00:00 — 23:59  精彩节目」，EPG 没有就说清楚 */
internal fun epgLine(channel: String): String {
    val p = EpgStore.currentProgram(channel) ?: return "暂无节目信息"
    val f = SimpleDateFormat("HH:mm", Locale.CHINA)
    return f.format(Date(p.startAt)) + "  —  " + f.format(Date(p.stopAt)) + "   " + p.title
}

/**
 * 磨砂功能栏里用的按钮。
 *
 * 跟主界面的 TvChip 不一样：那边底色是实心卡片灰，这里必须能透出后面的画面，
 * 所以平常是「一层白 8% 的玻璃」，聚焦时变蓝，选中时变白底黑字。
 */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Color(0xFF0A84FF)
        selected -> Color.White
        else -> Color(0x26FFFFFF)
    }
    val fg = when {
        focused -> Color.White
        selected -> Color(0xFF1A2131)
        else -> Color(0xFFE5E7EB)
    }
    Text(
        text,
        color = fg,
        fontSize = 15.sp,
        fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1,
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .background(bg, RoundedCornerShape(50))
            .then(
                if (focused) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(50))
                else Modifier.border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(50))
            )
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

