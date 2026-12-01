package com.libretv.tv.cast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * 投屏相关界面。手机上用，竖屏也要好看，所以：
 * - 设备列表是从底部升起的面板（[Dialog] 独立窗口，不会被播放页上层的控制条盖住）
 * - 投屏中是一条窄横条，不占画面
 * 电视端不显示这些入口。
 */

/** 播放页角落的投屏按钮：没在投屏时点开设备列表 */
@Composable
fun CastEntryButton(
    casting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color(0x66000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Filled.Cast,
            contentDescription = "投屏",
            tint = if (casting) Color(0xFF4ADE80) else Color.White,
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 投屏中：片名 + 设备名 + 暂停 + 停止，横在画面顶部 */
@Composable
fun CastStatusBar(
    playing: CastState.Playing,
    onTogglePause: () -> Unit,
    onSeek: (Long) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val duration = playing.durationMs
    // 拖动时用草稿值，松手才真的 seek；不拖动时永远跟着轮询回来的进度走
    var dragging by remember(playing.device.key) { mutableStateOf(false) }
    var draft by remember(playing.device.key) { mutableStateOf(0f) }
    val shownPos = if (dragging) draft else playing.positionMs.coerceAtLeast(0).toFloat()

    Column(
        modifier = modifier
            .width(300.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xE6141619))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.Tv,
                contentDescription = null,
                tint = Color(0xFF4ADE80),
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    playing.title.ifBlank { "正在投屏" },
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    playing.device.name + if (playing.relayed) " · 手机中转" else "",
                    color = Color(0xFF9AA3AE),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onTogglePause),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (playing.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onStop),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "停止投屏",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // 进度：能拿到总时长才给拖，直播/未知时长就只显示一行说明
        if (duration > 0) {
            Spacer(Modifier.height(2.dp))
            Slider(
                value = shownPos.coerceIn(0f, duration.toFloat()),
                onValueChange = {
                    dragging = true
                    draft = it
                },
                onValueChangeFinished = {
                    dragging = false
                    onSeek(draft.toLong())
                },
                valueRange = 0f..duration.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color(0xFF4ADE80),
                    inactiveTrackColor = Color(0x33FFFFFF)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmt(shownPos.toLong()), color = Color(0xFF9AA3AE), fontSize = 10.sp)
                Text(fmt(duration), color = Color(0xFF9AA3AE), fontSize = 10.sp)
            }
        } else {
            Text(
                "直播 / 时长未知",
                color = Color(0xFF9AA3AE),
                fontSize = 10.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/** 设备列表：从底部升起的面板 */
@Composable
fun CastDeviceSheet(
    visible: Boolean,
    state: CastState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onPick: (CastDevice) -> Unit
) {
    if (!visible) return

    /*
     * 打开面板就搜。
     *
     * 以前这里只是「把面板显示出来」，设备列表要用户自己去点右上角「重新搜索」——
     * 点投屏按钮的人预期是「弹出来就该在找设备」，看到的却是一句「没搜到设备」
     * 加一个刷新按钮，很容易误以为投屏坏了（2026-11-15 反馈）。
     * 每次打开都重搜一遍：上次的列表可能早就过时（电视关机、换了 WiFi）。
     */
    LaunchedEffect(visible) {
        if (visible) onRefresh()
    }

    val searching = state is CastState.Searching
    val devices = (state as? CastState.Searching)?.devices.orEmpty()
    val connecting = state as? CastState.Connecting
    val failed = state as? CastState.Failed

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = true,
            /*
             * 关键：让弹窗窗口本身铺满全屏且背景透明。
             *
             * 之前只设了 usePlatformDefaultWidth = false，但没关掉系统默认的变暗——
             * Dialog 自带一层 dim，我又在 Box 上铺了 0x99000000，两层叠起来就是
             * 「一大片黑幕」（2026-11-26 反馈的截图）。窗口不铺满还会在左右留黑边。
             */
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            Modifier
                .fillMaxSize()
                /*
                 * 蒙层改淡：只留一点压暗，能看清后面的画面。
                 *
                 * 0x99 是 60% 黑，叠上 Dialog 默认 dim 之后接近全黑，
                 * 用户会以为界面崩了。0x4D（30%）刚好够把注意力引到面板上。
                 */
                .background(Color(0x4D000000))
                // 点空白处收起
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                ),
            contentAlignment = Alignment.BottomCenter
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(Color(0xFF16181D))
                    // 吞掉面板上的点击，避免穿透到蒙层被关掉
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "投屏到电视",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.weight(1f))
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onRefresh)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            tint = Color(0xFF9AA3AE),
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("重新搜索", color = Color(0xFF9AA3AE), fontSize = 12.sp)
                    }
                }

                Spacer(Modifier.height(10.dp))

                when {
                    connecting != null -> {
                        HintLine("正在连接「${connecting.device.name}」…")
                    }

                    devices.isEmpty() && searching -> {
                        HintLine("正在搜索同一网络下的电视…")
                    }

                    devices.isEmpty() -> {
                        HintLine(
                            if (failed != null) failed.message
                            else "没搜到可投屏的设备。确认手机和电视连同一个 WiFi，电视上打开投屏接收（DLNA）后再试。"
                        )
                    }

                    else -> {
                        LazyColumn(Modifier.fillMaxWidth()) {
                            items(devices, key = { it.key }) { d ->
                                DeviceRow(d) { onPick(d) }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "提示：源站要求鉴权时，画面会经手机中转，手机别息屏太久。",
                    color = Color(0xFF6B7280),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun DeviceRow(device: CastDevice, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color(0xFF23262C)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.Tv,
                contentDescription = null,
                tint = Color(0xFF9AA3AE),
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                device.name,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val sub = listOf(device.model, device.host).filter { it.isNotBlank() }.joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(
                    sub,
                    color = Color(0xFF6B7280),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 全局投屏小条，给播放页以外的界面用。
 *
 * 触发场景不常见但很要命：投屏中手机内存紧张，系统把 Activity 回收重建，
 * 导航栈回到首页 —— 电视还在放，手机界面上却找不到任何"停止投屏"的地方
 * （通知栏那条是兜底，但用户不会想到去下拉通知栏）。
 */
@Composable
fun CastMiniBar(
    playing: CastState.Playing,
    onOpen: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .padding(horizontal = 14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xE6141619))
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Filled.Tv,
            contentDescription = null,
            tint = Color(0xFF4ADE80),
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                playing.title.ifBlank { "正在投屏" },
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "正在投屏到 ${playing.device.name}",
                color = Color(0xFF9AA3AE),
                fontSize = 11.sp,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "停止",
            color = Color(0xFFF87171),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onStop)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun HintLine(text: String) {    Text(
        text,
        color = Color(0xFF9AA3AE),
        fontSize = 13.sp,
        lineHeight = 20.sp,
        modifier = Modifier.padding(vertical = 18.dp)
    )
}

private fun fmt(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s)
    else String.format("%02d:%02d", m, s)
}
