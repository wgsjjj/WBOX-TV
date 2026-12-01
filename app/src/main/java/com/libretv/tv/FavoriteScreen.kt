package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.libretv.tv.data.Favorite

/**
 * 我的收藏：海报墙。
 *
 * 交互刻意做得简单：点海报进详情，取消收藏在详情页点「已收藏」。
 * 电视遥控器上没有可靠的长按（Compose 的 combinedClickable 依赖触摸事件，
 * 遥控器的 OK 长按收不到），所以不做长按删除，避免"看着能用实际没反应"。
 */
@Composable
fun FavoriteScreen(
    favorites: List<Favorite>,
    opening: Boolean = false,
    onOpen: (Favorite) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit
) {
    // 进来焦点直接落在第一张海报上，别停在顶部的按钮
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(favorites.size) {
        if (favorites.isNotEmpty()) {
            kotlinx.coroutines.delay(150)
            runCatching { firstFocus.requestFocus() }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("我的收藏", color = IosText, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.width(12.dp))
            Text("${favorites.size} 部", color = TextGray, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            if (favorites.isNotEmpty()) {
                TvChip("清空收藏") { onClear() }
                Spacer(Modifier.width(10.dp))
            }
            TvChip("返回") { onBack() }
        }
        Spacer(Modifier.height(16.dp))

        if (favorites.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "还没有收藏",
                        color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "进影片详情页，点海报下方的「收 藏 本 片」按钮就能存进来",
                        color = TextGray, fontSize = 14.sp
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                // 用成员 item()，不用 items(List) 扩展 —— 这个 compose 版本的 grid items 行为容易踩坑
                favorites.forEachIndexed { idx, f ->
                    item(key = f.name) {
                        FavoriteCard(
                            f = f,
                            modifier = if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier
                        ) { onOpen(f) }
                    }
                }
            }
        }
    }

        // 解析播放地址期间盖一层，避免用户以为点了没反应而连按
        if (opening) {
            Box(
                Modifier.fillMaxSize().background(Color(0xAA000000)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "正在打开...",
                    color = Color.White,
                    fontSize = 18.sp,
                    modifier = Modifier
                        .background(Color(0xE6141A26), IosShapePill)
                        .padding(horizontal = 26.dp, vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun FavoriteCard(f: Favorite, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            AsyncImage(
                model = f.pic,
                contentDescription = f.name,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .iosFocus(focused, IosShapeCard, 3.dp)
                    .clip(IosShapeCard)
                    .background(IosCardHi),
                contentScale = ContentScale.Crop
            )
            if (focused) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clip(IosShapeCard)
                        .background(Color(0x14FFFFFF))
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(
            f.name,
            color = IosText,
            fontSize = 14.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        if (f.sourceName.isNotBlank()) {
            Text(
                f.sourceName,
                color = IosTextFaint,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
