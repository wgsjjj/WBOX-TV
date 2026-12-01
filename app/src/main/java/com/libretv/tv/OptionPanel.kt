package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 播放页通用的「选项面板」：右侧滑出，垂直列出所有可选项。
 *
 * 版式照电视上常见的样子：
 * - 面板本身是半透明磨砂，左边沿渐变到透明，画面不会被整块盖住
 * - 光标所在项是白色胶囊 + 右侧橙色圆勾，其余项是灰白文字
 * - 底部一行说明，最后可以挂一句「应用到全局」
 *
 * 焦点放在选项列表这一层（不是每个选项一个焦点），遥控器按 ↑↓ 只改 cursor，
 * 不会被焦点系统抢去乱跳；也支持鼠标 / 触屏直接点某一项。
 */
@Composable
fun OptionPanel(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    hint: String = "所有影片 / 频道共用，下次开播自动应用",
    footer: String? = null,
    onPick: (Int) -> Unit,
    onClose: () -> Unit
) {
    val last = (options.size - 1).coerceAtLeast(0)
    var cursor by remember(title) { mutableStateOf(selectedIndex.coerceIn(0, last)) }
    val focus = remember { FocusRequester() }

    // 面板自己接返回键：不用等宿主那一层的分发，
    // 焦点在哪一层都能一下关掉，不会出现「按返回没反应、只能点一项才退出」。
    androidx.activity.compose.BackHandler { onClose() }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { focus.requestFocus() }
    }

    Box(Modifier.fillMaxSize()) {
        // 左侧轻轻压暗一点，视线自然落到右边的面板上，但不至于看不见画面
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color(0x00000000),
                        0.45f to Color(0x33000000),
                        1f to Color(0x8C000000)
                    )
                )
        )

        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .width(360.dp)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(
                        0f to Color(0x00101620),
                        0.28f to Color(0xC8101620),
                        1f to Color(0xE6101620)
                    )
                )
                .padding(start = 42.dp, end = 30.dp, top = 34.dp, bottom = 26.dp)
        ) {
            Text(
                title,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(26.dp))

            Column(
                Modifier
                    .focusRequester(focus)
                    .focusable()
                    .onKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (ev.key) {
                            Key.DirectionUp -> {
                                cursor = (cursor - 1).coerceIn(0, last); true
                            }
                            Key.DirectionDown -> {
                                cursor = (cursor + 1).coerceIn(0, last); true
                            }
                            Key.DirectionCenter, Key.Enter -> {
                                onPick(cursor)
                                onClose()
                                true
                            }
                            Key.Back, Key.Escape -> {
                                onClose(); true
                            }
                            else -> false
                        }
                    }
            ) {
                options.forEachIndexed { i, label ->
                    val focused = i == cursor
                    val active = i == selectedIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (focused) Color.White else Color.Transparent)
                            .clickable {
                                onPick(i)
                                onClose()
                            }
                            .padding(start = if (focused) 22.dp else 6.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label,
                            color = when {
                                focused -> Color(0xFF1A2131)
                                active -> Color.White
                                else -> Color(0xFFA6B0C0)
                            },
                            fontSize = 17.sp,
                            fontWeight = if (focused || active) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        if (active) {
                            // 橙色圆勾：截图里就是这么标的「当前生效」
                            Box(
                                Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFE8792B)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "✓",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            if (footer != null) {
                Text(footer, color = Color(0xFF6B7280), fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
            }
            Text(hint, color = Color(0xFF8A97AC), fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text("↑↓ 选择 · OK 确认 · 返回关闭", color = Color(0xFF5B6679), fontSize = 12.sp)
        }
    }
}

/** 选项面板里的一条分隔线，多个分组时用得上 */
@Composable
fun PanelDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .height(1.dp)
            .background(Color(0x1FFFFFFF))
    )
}
