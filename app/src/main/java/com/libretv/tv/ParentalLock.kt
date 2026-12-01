package com.libretv.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.libretv.tv.data.ParentalConfig
import com.libretv.tv.data.SourceManager
import com.libretv.tv.push.PushServer
import com.libretv.tv.push.QrUtil
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.delay

/**
 * 家长锁 / PIN 输入 / 家长控制设置。
 *
 * 键盘是「自己画 + 自己收键」的，不走 Compose 焦点系统：
 * 电视遥控器只有方向键和 OK 的机型很常见，焦点在 12 个格子之间乱跳最容易出事，
 * 这里直接用光标索引 + onPreviewKeyEvent 统一处理，数字键也照收。
 */

/** 键盘格子：3 列 × 4 行，最后一行是 ⌫ 0 确定 */
private const val PAD_DEL = 9
private const val PAD_ZERO = 10
private const val PAD_OK = 11

private fun digitOfKey(key: Key): Char? = when (key) {
    Key.Zero -> '0'
    Key.One -> '1'
    Key.Two -> '2'
    Key.Three -> '3'
    Key.Four -> '4'
    Key.Five -> '5'
    Key.Six -> '6'
    Key.Seven -> '7'
    Key.Eight -> '8'
    Key.Nine -> '9'
    else -> null
}

/**
 * 数字键盘卡片。
 *
 * @param exactLen true = 必须输满 [maxLen] 位才自动提交（PIN）；false = 输够就能按「确定」
 * @param onSubmit 返回 false 表示这次输入不认，键盘自己清空并提示
 */
@Composable
private fun KeypadCard(
    title: String,
    hint: String,
    maxLen: Int,
    secret: Boolean,
    exactLen: Boolean,
    wrongText: String,
    // onCancel 要放在 onSubmit 前面：Kotlin 的尾随 lambda 只认最后一个参数，
    // 顺序反了的话 `KeypadCard(...) { pin -> }` 会绑到 onCancel 上，编译直接报错
    onCancel: (() -> Unit)? = null,
    onSubmit: (String) -> Boolean
) {
    var typed by remember { mutableStateOf("") }
    var cursor by remember { mutableStateOf(0) }
    var wrong by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(90)
        runCatching { focus.requestFocus() }
    }

    fun submit() {
        val okLen = if (exactLen) typed.length == maxLen else typed.isNotEmpty()
        if (!okLen) return
        if (onSubmit(typed)) {
            typed = ""
        } else {
            typed = ""
            wrong = wrongText
        }
    }

    fun press(idx: Int) {
        when {
            idx <= 8 -> if (typed.length < maxLen) typed += ('1' + idx)
            idx == PAD_DEL -> if (typed.isNotEmpty()) typed = typed.dropLast(1)
            idx == PAD_ZERO -> if (typed.length < maxLen) typed += '0'
            else -> submit()
        }
    }

    // PIN 输满最后一位就自动提交，少按一次「确定」
    LaunchedEffect(typed) {
        if (exactLen && typed.length == maxLen) {
            delay(140)
            submit()
        }
    }

    Column(
        Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF141A26))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(20.dp))
            .padding(horizontal = 30.dp, vertical = 24.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // 返回键要单独放行：这个 Column 在预览阶段把所有键都吞掉，
                // 不特判的话弹窗自身的 dismissOnBackPress 永远收不到返回 —— 设置 PIN 时按返回没反应。
                // 锁屏（onCancel 为空）时仍然吃掉，不能靠返回键绕过家长锁。
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    val cancel = onCancel
                    if (cancel != null) cancel()
                    return@onPreviewKeyEvent true
                }
                // 锁屏时把键全部吃掉：一个都不能漏到底下的页面去
                when (ev.key) {
                    Key.DirectionLeft -> if (cursor % 3 > 0) cursor--
                    Key.DirectionRight -> if (cursor % 3 < 2) cursor++
                    Key.DirectionUp -> if (cursor >= 3) cursor -= 3
                    Key.DirectionDown -> if (cursor < 9) cursor = (cursor + 3).coerceAtMost(PAD_OK)
                    Key.DirectionCenter, Key.Enter -> press(cursor)
                    Key.Backspace, Key.Delete -> if (typed.isNotEmpty()) typed = typed.dropLast(1)
                    else -> {
                        val d = digitOfKey(ev.key)
                        if (d != null && typed.length < maxLen) {
                            typed += d
                            // 打数字键时把光标带到对应格子上，视觉上对得上
                            cursor = when (d) {
                                '0' -> PAD_ZERO
                                else -> (d - '1').toInt()
                            }
                        }
                    }
                }
                true
            }
            .focusRequester(focus)
            .focusable(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(hint, color = Color(0xFF8A97AC), fontSize = 13.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))

        // 输入回显：PIN 显示圆点，时长直接显示数字
        if (secret) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(maxLen) { i ->
                    Box(
                        Modifier
                            .size(if (i < typed.length) 16.dp else 14.dp)
                            .clip(CircleShape)
                            .background(
                                if (i < typed.length) Color(0xFF60A5FA) else Color(0xFF2A3446)
                            )
                            .border(1.dp, Color(0x33FFFFFF), CircleShape)
                    )
                }
            }
        } else {
            Text(
                typed.ifEmpty { "—" },
                color = Color(0xFF60A5FA),
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            wrong.ifEmpty { " " },
            color = Color(0xFFF87171), fontSize = 13.sp
        )
        Spacer(Modifier.height(10.dp))

        for (row in 0 until 4) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (col in 0 until 3) {
                    val idx = row * 3 + col
                    val label = when (idx) {
                        PAD_DEL -> "⌫"
                        PAD_ZERO -> "0"
                        PAD_OK -> "确定"
                        else -> ((idx + 1).toString())
                    }
                    val on = idx == cursor
                    Box(
                        Modifier
                            .width(if (idx == PAD_OK) 92.dp else 84.dp)
                            .height(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (on) Color(0xFF2563EB) else Color(0xFF1B2638))
                            .then(
                                if (on) Modifier.border(2.dp, Color(0x66FFFFFF), RoundedCornerShape(12.dp))
                                else Modifier
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
                            color = if (on) Color.White else Color(0xFFD4DCE8),
                            fontSize = if (idx == PAD_OK) 16.sp else 22.sp,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        Text(
            "方向键选择格子 · OK 确认 · 也可以直接按数字键",
            color = Color(0xFF566274), fontSize = 11.sp
        )
        // 这里原来是「取消」按钮，但键盘这层自己持有焦点、方向键全被吃掉，
        // 那个按钮根本选不到 —— 改成提示文案，返回键已经能关（见上面的 onPreviewKeyEvent）
        if (onCancel != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "按「返回」键取消",
                color = Color(0xFF566274), fontSize = 11.sp
            )
        }
    }
}

/**
 * 锁屏：全屏对话框，盖住所有内容（包括已经弹着的其它弹窗）。
 *
 * 用 Dialog 而不是普通浮层，是因为 Dialog 自带窗口层级和焦点，
 * 底下的播放页/设置页一个键都收不到，也不怕漏一层。
 */
@Composable
fun ParentalLockScreen(
    cfg: ParentalConfig,
    timeUp: Boolean,
    onUnlocked: () -> Unit
) {
    Dialog(
        onDismissRequest = { /* 点外面、按返回都不关，只能输 PIN */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            Modifier.fillMaxSize().background(Color(0xFF060A12)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1A2131)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    if (timeUp) "使用时间到了" else "家长锁",
                    color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (timeUp) "今天的可用时长已用完，输入 PIN 码继续观看"
                    else "输入 4 位 PIN 码解锁",
                    color = Color(0xFF8A97AC), fontSize = 14.sp
                )
                Spacer(Modifier.height(20.dp))
                KeypadCard(
                    title = "PIN 码",
                    hint = "家长设置的 4 位数字",
                    maxLen = ParentalConfig.PIN_LENGTH,
                    secret = true,
                    exactLen = true,
                    wrongText = "PIN 码不对，再试一次"
                ) { pin ->
                    if (cfg.verify(pin)) {
                        onUnlocked()
                        true
                    } else false
                }
            }
        }
    }
}

/** 设置页里用的 PIN / 数字输入弹窗 */
@Composable
fun PinInputDialog(
    title: String,
    hint: String,
    maxLen: Int = ParentalConfig.PIN_LENGTH,
    secret: Boolean = true,
    wrongText: String = "输入不对，再试一次",
    onCancel: () -> Unit,
    onSubmit: (String) -> Boolean
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        // 双保险：键盘那层已经在预览阶段特判返回了，
        // 万一某些机顶盒的返回不走按键事件（只走 onBackPressed），这里兜住
        BackHandler { onCancel() }
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            KeypadCard(
                title = title,
                hint = hint,
                maxLen = maxLen,
                secret = secret,
                exactLen = secret,
                wrongText = wrongText,
                onSubmit = onSubmit,
                onCancel = onCancel
            )
        }
    }
}

/**
 * 设置 → 家长控制。
 *
 * 所有涉及 PIN 的动作（开、关、改）都要先验一次 PIN：
 * 否则小孩自己进设置把「家长控制」一关就白设了。
 * 设 PIN 用电视键盘和手机扫码两条路都行 —— 遥控器上按数字容易被旁边人看见，
 * 所以扫码那条在文案里是主推的。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ParentalSettingsSection(
    cfg: ParentalConfig,
    sourceManager: SourceManager,
    onLockNow: () -> Unit
) {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var hasPin by remember { mutableStateOf(cfg.hasPin()) }
    var limit by remember { mutableStateOf(cfg.limitMinutes) }
    var msg by remember { mutableStateOf("") }
    // null / set1 / set2 / verifyOff / verifyChange / custom
    var stage by remember { mutableStateOf<String?>(null) }
    var pendingPin by remember { mutableStateOf("") }
    var showQr by remember { mutableStateOf(false) }

    fun reload() {
        enabled = cfg.enabled
        hasPin = cfg.hasPin()
        limit = cfg.limitMinutes
    }

    Text("家长控制", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(
        "开启后每次打开 App 都要输 PIN 码；设了可用时长的话，解锁后看满这个时长会自动锁屏，" +
                "再输 PIN 解锁后重新计时。PIN 只存加密指纹，忘了只能清 App 数据重新设。",
        color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
    )
    Spacer(Modifier.height(8.dp))
    Text(
        when {
            !hasPin -> "当前：未设置 PIN"
            enabled -> "当前：已开启" + if (limit > 0) " · 每次解锁后可用 $limit 分钟" else " · 不限时长"
            else -> "当前：已关闭（PIN 已保留）"
        },
        color = when {
            !hasPin -> Color(0xFF9CA3AF)
            enabled -> Color(0xFF34D399)
            else -> Color(0xFF9CA3AF)
        },
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium
    )

    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (enabled) {
            TvChip("关闭家长控制") { stage = "verifyOff" }
        } else {
            TvChip("开启家长控制") {
                if (hasPin) {
                    cfg.enabled = true
                    reload()
                    msg = "已开启：退出 App 或到时间会自动锁屏"
                } else {
                    // 没 PIN 就先设一个，设完顺手开启
                    stage = "set1"
                }
            }
        }
        TvChip(if (hasPin) "重设 PIN" else "设置 PIN") {
            stage = if (hasPin) "verifyChange" else "set1"
        }
        TvChip("立即锁定") {
            if (enabled && hasPin) onLockNow() else msg = "先开启家长控制并设好 PIN，才能锁定"
        }
        TvChip("扫码设置") { showQr = true }
    }

    Spacer(Modifier.height(20.dp))
    Text("每次解锁后可用时长", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(4.dp))
    Text(
        "到点自动锁屏，输 PIN 解锁后重新计时。选「不限」就只在打开 App 时要 PIN。",
        color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
    )
    Spacer(Modifier.height(8.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        listOf(0 to "不限", 30 to "30 分钟", 60 to "60 分钟", 90 to "90 分钟", 120 to "120 分钟")
            .forEach { (m, label) ->
                TvChip(label, selected = limit == m) {
                    limit = m
                    cfg.limitMinutes = m
                    msg = if (m == 0) "已设为不限时长" else "已设为 $m 分钟"
                }
            }
        val isCustom = limit > 0 && limit !in listOf(30, 60, 90, 120)
        TvChip(if (isCustom) "自定义 $limit 分钟" else "自定义…") { stage = "custom" }
    }

    if (msg.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Text(msg, color = Color(0xFF93C5FD), fontSize = 12.sp)
    }

    Spacer(Modifier.height(8.dp))
    Text(
        "扫码设置：电视和手机连同一个 WiFi，用手机网页改 PIN 和时长，" +
                "不用在电视上一个个按数字，也不怕旁边人看见。",
        color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
    )

    when (stage) {
        "set1" -> PinInputDialog(
            title = "设置 PIN 码",
            hint = "输入 4 位数字（遥控器上有数字键就直接按）",
            onCancel = { stage = null },
            onSubmit = { v ->
                pendingPin = v
                stage = "set2"
                true
            }
        )

        "set2" -> PinInputDialog(
            title = "再输一次",
            hint = "确认刚才那 4 位 PIN",
            onCancel = { stage = null; pendingPin = "" },
            onSubmit = { v ->
                if (v == pendingPin) {
                    cfg.setPin(v)
                    cfg.enabled = true
                    pendingPin = ""
                    stage = null
                    reload()
                    msg = "PIN 已设置，家长控制已开启"
                } else {
                    pendingPin = ""
                    stage = "set1"
                    msg = "两次输入不一致，请重新设置"
                }
                true
            }
        )

        "verifyOff" -> PinInputDialog(
            title = "关闭家长控制",
            hint = "输入当前 PIN 才能关闭",
            onCancel = { stage = null },
            onSubmit = { v ->
                if (cfg.verify(v)) {
                    cfg.enabled = false
                    stage = null
                    reload()
                    msg = "已关闭，下次打开不再锁屏"
                    true
                } else false
            }
        )

        "verifyChange" -> PinInputDialog(
            title = "验证当前 PIN",
            hint = "验证通过后再设置新的 PIN",
            onCancel = { stage = null },
            onSubmit = { v ->
                if (cfg.verify(v)) {
                    stage = "set1"
                    true
                } else false
            }
        )

        "custom" -> PinInputDialog(
            title = "自定义时长",
            hint = "输入分钟数（0 - 720），0 表示不限制",
            maxLen = 3,
            secret = false,
            wrongText = "只能填 0 - 720 之间的数字",
            onCancel = { stage = null },
            onSubmit = { v ->
                val m = v.toIntOrNull() ?: -1
                if (m in 0..ParentalConfig.MAX_LIMIT_MIN) {
                    limit = m
                    cfg.limitMinutes = m
                    stage = null
                    msg = if (m == 0) "已设为不限时长" else "已设为 $m 分钟"
                    true
                } else false
            }
        )
    }

    if (showQr) {
        val server = remember { PushServer.obtain(ctx, sourceManager) }
        val url = server?.parentalUrl.orEmpty()
        val qr = remember(url) { if (url.isBlank()) null else QrUtil.make(url, 520) }
        Dialog(onDismissRequest = { showQr = false; reload() }) {
            Column(
                Modifier
                    .width(370.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF1A2131))
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("用手机设置 PIN", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "手机连同一个 WiFi 扫码，在网页里设置 PIN 和可用时长",
                    color = Color(0xFF8A97AC), fontSize = 12.sp, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(14.dp))
                when {
                    server == null -> Text(
                        "服务启动失败，可能端口被占用，稍后再试",
                        color = Color(0xFFF09595), fontSize = 13.sp, textAlign = TextAlign.Center
                    )
                    qr == null -> Text("正在生成二维码…", color = Color(0xFF8A97AC), fontSize = 13.sp)
                    else -> {
                        Box(
                            Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White)
                                .padding(10.dp)
                        ) {
                            Image(
                                bitmap = qr.asImageBitmap(),
                                contentDescription = "家长控制设置二维码",
                                modifier = Modifier.size(200.dp)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            url,
                            color = Color(0xFF60A5FA), fontSize = 11.sp, textAlign = TextAlign.Center
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                TvChip("完成", modifier = Modifier.width(120.dp)) {
                    showQr = false
                    reload()
                }
            }
        }
    }
}

/**
 * 锁屏宿主：把「返回键失效 + 弹锁屏」这两件事打包。
 *
 * 为什么不直接在 HomeScreen 末尾写一次？因为 HomeScreen 里有几个提前 return 的分支
 * （播放页、收藏页、历史页），末尾的代码在那些分支里根本不会执行 ——
 * 播放中到点该锁的时候会锁不住。所以每个分支都要挂一份，
 * 挂在分支末尾就能保证它比分支自己的返回键处理更晚注册（优先级更高）。
 */
@Composable
fun ParentalLockHost(
    locked: Boolean,
    cfg: ParentalConfig,
    timeUp: Boolean,
    onUnlocked: () -> Unit
) {
    if (!locked) return
    BackHandler { /* 锁屏期间返回键无效 */ }
    ParentalLockScreen(cfg = cfg, timeUp = timeUp, onUnlocked = onUnlocked)
}
