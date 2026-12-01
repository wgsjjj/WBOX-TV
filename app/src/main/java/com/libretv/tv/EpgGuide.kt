package com.libretv.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.libretv.tv.data.EpgProgram
import com.libretv.tv.data.EpgStore
import com.libretv.tv.data.LiveChannel
import com.libretv.tv.data.LiveExtras
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 节目单。
 *
 * 版式照电视上常见的做法：左侧一块半透明的浅色面板盖在画面上，
 * 一行一个节目 —— 左边日期（今天 / 11-05 两行）、中间时间、节目名、
 * 右边状态（回放 / 预约 / 正在播的黑色三角）。
 *
 * 以前是整页盖住、左边一列频道、右边一条时间轴，机关太多；
 * 现在整页背景保持透出画面，只占左半边。
 *
 * 交互：↑↓ 选节目，←→ 换台，OK 播放当前台，返回直接关闭。
 */
@Composable
fun EpgGuideScreen(
    channels: List<LiveChannel>,
    initialIndex: Int,
    liveExtras: LiveExtras,
    onPlay: (Int) -> Unit,
    onBack: () -> Unit
) {
    // 自己接返回键：播放页根节点的按键拦截可能吃掉返回，
    // 也会出现「必须点一个台才能退出去」，这里兜住。
    BackHandler { onBack() }

    if (channels.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color(0xCC0A0F17)), contentAlignment = Alignment.Center) {
            Text("还没有频道，先在直播页加载直播源", color = TextGray, fontSize = 15.sp)
        }
        return
    }

    val last = channels.lastIndex
    var chCursor by remember { mutableStateOf(initialIndex.coerceIn(0, last)) }
    var cursor by remember { mutableStateOf(0) }
    var clockTick by remember { mutableStateOf(0L) }

    val rootFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    // EPG 可能在进这个页面前还没加载：进来先补一次
    var epgRev by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        if (!EpgStore.isLoaded && liveExtras.epgEnabled) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                EpgStore.load(liveExtras.appContext, liveExtras.epgUrl)
            }
        }
        epgRev++
        // 半分钟刷一次：正在播的那条要跟着时间走
        while (true) {
            delay(30_000)
            clockTick = System.currentTimeMillis()
        }
    }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { rootFocus.requestFocus() }
    }

    val ch = channels[chCursor]
    val now = if (clockTick == 0L) System.currentTimeMillis() else clockTick

    // 只排「刚播完的几条 ~ 后天」这一段，并且在这里再排一次序。
    // 不依赖上层是否有序：数据层出任何纰漏，最多是少几行，不会出现日期乱跳的节目单。
    val timeline = remember(ch.name, epgRev) {
        val nowMs = System.currentTimeMillis()
        val from = nowMs - 6 * 3_600_000L
        val to = nowMs + 48 * 3_600_000L
        EpgStore.programsOf(ch.name)
            .asSequence()
            .filter { it.stopAt > from && it.startAt < to }
            .sortedBy { it.startAt }
            .distinctBy { it.startAt / 60_000L }
            .take(72)
            .toList()
    }
    val nowIdx = timeline.indexOfFirst { now >= it.startAt && now < it.stopAt }

    // 换台 / EPG 刚加载完：光标回到正在播的那条
    LaunchedEffect(chCursor, epgRev) {
        val target = nowIdx.coerceAtLeast(0)
        cursor = target
        runCatching { listState.scrollToItem(target) }
    }
    // 光标移动时保持可见
    LaunchedEffect(cursor) {
        runCatching { listState.animateScrollToItem(cursor) }
    }

    Box(
        Modifier
            .fillMaxSize()
            // 不再整页刷成不透明：右边留出画面，跟在播时看到的东西一致
            .background(
                Brush.horizontalGradient(
                    0f to Color(0x38000000),
                    0.55f to Color(0x14000000),
                    1f to Color(0x00000000)
                )
            )
            .focusRequester(rootFocus)
            .focusable()
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        if (cursor > 0) cursor -= 1
                        true
                    }
                    Key.DirectionDown -> {
                        if (cursor < timeline.lastIndex) cursor += 1
                        true
                    }
                    // 左右换台：节目单里想切别的台不用先退出去
                    Key.DirectionLeft -> {
                        chCursor = (chCursor - 1).coerceAtLeast(0); true
                    }
                    Key.DirectionRight -> {
                        chCursor = (chCursor + 1).coerceAtMost(last); true
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        onPlay(chCursor); true
                    }
                    // Key.Back 交给 BackHandler，这里不要吃
                    else -> false
                }
            }
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                // 左半边：宽屏电视上差不多是截图那个比例
                .fillMaxWidth(0.52f)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0xF2F4F6FA), Color(0xD9E8EDF5), Color(0xB3DDE5EF))
                    )
                )
                .padding(start = 36.dp, end = 28.dp, top = 30.dp, bottom = 22.dp)
        ) {
            // 标题行
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "节目单",
                    color = Color(0xFF111827),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    ch.name,
                    color = Color(0xFF4B5563),
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${chCursor + 1}/${channels.size}",
                    color = Color(0xFF6B7280),
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.height(18.dp))

            if (timeline.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (!liveExtras.epgEnabled) "节目单功能已关闭"
                            else if (!EpgStore.isLoaded) "节目单还在加载…"
                            else "这个台没有节目单",
                            color = Color(0xFF4B5563),
                            fontSize = 15.sp
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "EPG 里匹配不到「${ch.name}」，可以在设置 → 直播源 → 节目单里换个 EPG 地址",
                            color = Color(0xFF9CA3AF),
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(timeline) { i, p ->
                        GuideRow(
                            program = p,
                            now = now,
                            focused = i == cursor,
                            current = i == nowIdx
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "↑↓ 选节目  ·  ←→ 换台  ·  OK 播放  ·  返回 关闭",
                color = Color(0xFF9CA3AF),
                fontSize = 12.sp
            )
        }
    }
}

/**
 * 节目单一行：日期 / 时间 / 节目名 / 状态。
 *
 * 光标所在行整条白底并加一条蓝色竖条，跟截图里「今天」那一行一样；
 * 正在播的那条状态位显示黑色三角。
 */
@Composable
private fun GuideRow(
    program: EpgProgram,
    now: Long,
    focused: Boolean,
    current: Boolean
) {
    val playing = now >= program.startAt && now < program.stopAt
    val past = now >= program.stopAt

    val date = SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(program.startAt))
    // 按「自然日」算差几天，不能直接拿时间戳除 —— 昨天 20:00 相对今天 08:00 只有 -12 小时，
    // 整数除法会算成 0，日期栏就全显示「今天」了
    val diffDays = remember(program.startAt) { dayOffset(program.startAt) }
    val upText = when (diffDays) {
        0 -> "今天"
        1 -> "明天"
        -1 -> "昨天"
        else -> date
    }
    val downText = if (diffDays in -1..1) date else weekdayOf(program.startAt)
    val hhmm = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(program.startAt))

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    focused -> Color.White
                    current -> Color(0x59FFFFFF)
                    else -> Color(0x1AFFFFFF)
                }
            )
            .then(
                if (focused) Modifier.border(2.dp, Color(0xFF3B82F6), RoundedCornerShape(8.dp))
                else Modifier
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 日期：上行（今天/明天/MM-dd）+ 下行（MM-dd 或 周X）
        Column(Modifier.width(76.dp)) {
            Text(
                upText,
                color = if (focused) Color(0xFF111827) else Color(0xFF374151),
                fontSize = 15.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1
            )
            Text(
                downText,
                color = if (focused) Color(0xFF4B5563) else Color(0xFF6B7280),
                fontSize = 12.sp,
                maxLines = 1
            )
        }
        Text(
            hhmm,
            color = if (focused) Color(0xFF111827) else Color(0xFF1F2937),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(58.dp)
        )
        Text(
            program.title,
            color = when {
                focused -> Color(0xFF111827)
                past -> Color(0xFF5B6679)
                else -> Color(0xFF1F2937)
            },
            fontSize = 16.sp,
            fontWeight = if (playing || focused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(12.dp))
        when {
            playing -> Text(
                "▶",
                color = Color(0xFF111827),
                fontSize = 15.sp,
                modifier = Modifier.width(34.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            past -> Text(
                "回放", color = Color(0xFF6B7280), fontSize = 13.sp,
                modifier = Modifier.width(34.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            else -> Text(
                "预约", color = Color(0xFF6B7280), fontSize = 13.sp,
                modifier = Modifier.width(34.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

/** 周几：节目单左侧第二行用 */
private fun weekdayOf(ms: Long): String {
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

/** 这条节目是今天 / 明天 / 昨天（-1、0、1），按自然日算 */
private fun dayOffset(ms: Long): Int {
    val a = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return Math.round((a - today).toDouble() / 86_400_000.0).toInt()
}

/** 某一天的 00:00 时间戳（offset=0 今天，-1 昨天） */
internal fun dayStartMs(offset: Int): Long {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0)
    c.set(Calendar.MINUTE, 0)
    c.set(Calendar.SECOND, 0)
    c.set(Calendar.MILLISECOND, 0)
    c.add(Calendar.DAY_OF_MONTH, offset)
    return c.timeInMillis
}
