package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * iOS 深色风格的设计令牌。
 *
 * 全部集中在这里，界面只引用这些名字，以后想统一调整色调只改这一个文件。
 * 风格取自 iOS 的控制中心 / Apple TV：深色渐变底 + 半透明玻璃层 + 大圆角 + 胶囊。
 *
 * 注意不要把这里的颜色换回 Material 的灰阶 —— 那套偏冷硬，
 * 电视上看是「后台管理界面」的味道，不是消费级影音界面的味道。
 */

// ===== 底色：上深下浅的三段渐变，模拟 iOS 的柔和氛围光 =====
val IosBgTop = Color(0xFF070A12)
val IosBgMid = Color(0xFF0F1626)
val IosBgBottom = Color(0xFF080C15)

/** 右上角的蓝色氛围光，透明度很低，只是让画面不死板 */
private val IosGlowBlue = Color(0x2E0A84FF)
/** 左下角的紫光，和蓝光对冲，避免整屏偏蓝 */
private val IosGlowViolet = Color(0x1F6D4AFF)

// ===== 玻璃层：靠"极低透明度白"叠在深色上做出磨砂感 =====
// 不用 blur：RenderEffect 要 API 31+，盒子上一大半是安卓 9/10，直接糊不出来
val IosGlass = Color(0x14FFFFFF)        // 8%   —— 顶栏、次级面板
val IosGlassRaise = Color(0x1FFFFFFF)   // 12%  —— 悬浮层、弹窗
val IosHairline = Color(0x24FFFFFF)     // 14%  —— 1dp 描边，代替生硬的边框

// ===== 文字：三档层次，别再多 =====
val IosText = Color(0xFFF3F6FA)
val IosTextDim = Color(0xFFA7B0BF)
val IosTextFaint = Color(0xFF6B7486)

// ===== 强调色：iOS 系统蓝 =====
val IosBlue = Color(0xFF0A84FF)
val IosBlueDeep = Color(0xFF0060DF)

// ===== 卡片底 =====
val IosCard = Color(0xFF1A2131)
val IosCardHi = Color(0xFF232C40)

// ===== 圆角梯度：卡片 18 / 面板 24 / 芯片胶囊 =====
val IosShapeCard = RoundedCornerShape(18.dp)
val IosShapePanel = RoundedCornerShape(24.dp)
val IosShapeChip = RoundedCornerShape(12.dp)
val IosShapePill = RoundedCornerShape(50)

/**
 * 全屏 iOS 风格背景。
 *
 * 三层：垂直渐变底 → 右上蓝光 → 左下紫光。光晕用径向渐变画，
 * 比叠一张渐变图省内存，也不会在低端盒子上解码失败。
 */
@Composable
fun IosBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(IosBgTop, IosBgMid, IosBgBottom)))
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(IosGlowBlue, Color.Transparent),
                        center = Offset(size.width * 0.82f, -size.height * 0.12f),
                        radius = size.width * 0.72f
                    )
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(IosGlowViolet, Color.Transparent),
                        center = Offset(size.width * 0.08f, size.height * 1.05f),
                        radius = size.width * 0.62f
                    )
                )
            },
        content = content
    )
}

/**
 * 给现有根容器直接挂背景的版本。
 *
 * 界面根节点是个 Column，不方便套 IosBackground 的 Box 结构，
 * 所以做成 Modifier 扩展，替换原来那一句 `.background(BgColor)` 就能生效。
 */
fun Modifier.iosScreenBg(): Modifier = this
    .background(Brush.verticalGradient(listOf(IosBgTop, IosBgMid, IosBgBottom)))
    .drawBehind {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(IosGlowBlue, Color.Transparent),
                center = Offset(size.width * 0.82f, -size.height * 0.12f),
                radius = size.width * 0.72f
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(IosGlowViolet, Color.Transparent),
                center = Offset(size.width * 0.08f, size.height * 1.05f),
                radius = size.width * 0.62f
            )
        )
    }

/**
 * 玻璃面板：半透明填充 + 1dp 发丝描边。
 *
 * 描边一定要跟着 shape 一起裁，否则圆角处会露出直角。
 */
fun Modifier.iosGlass(
    shape: Shape = IosShapePanel,
    fill: Color = IosGlass,
    hairline: Color = IosHairline
): Modifier = this
    .clip(shape)
    .background(fill, shape)
    .border(1.dp, hairline, shape)

/**
 * 聚焦态：iOS 的做法是"外圈柔光 + 白色描边"，而不是整块变蓝。
 *
 * 电视上隔着两米看，纯白色 2.5dp 描边比蓝色 3dp 更清楚，
 * 也不会把海报本身的颜色盖掉。
 */
fun Modifier.iosFocus(
    focused: Boolean,
    shape: Shape = IosShapeCard,
    width: Dp = 2.5.dp
): Modifier = if (focused) {
    this.border(width, Color.White, shape)
} else {
    this.border(width, Color.Transparent, shape)
}
