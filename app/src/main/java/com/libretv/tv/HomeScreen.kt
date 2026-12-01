package com.libretv.tv.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.TrafficStats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
// 广告检测（AdSettings / AdVerdict / FrameGrabber）已整体移除，用户 2026-11-27 要求删除。
// 只用到 DeviceMode（设置页的「界面形态」）。
// 投屏入口不在这里：电视自己就是接收端，投屏是手机 → 电视的单向操作，
// 所以入口只做在手机端的 PhonePlayer 里，电视界面不出现任何投屏控件。
import com.libretv.tv.cast.DeviceMode
import com.libretv.tv.data.*
// VIP 订阅（设置页顶层那一行）：和手机端「我的」同一套数据层
import com.libretv.tv.data.spider.SpiderSites
import com.libretv.tv.data.spider.SpiderSubs
import com.libretv.tv.data.spider.VipSub
import com.libretv.tv.push.PushBridge
import com.libretv.tv.push.PushCommand
import com.libretv.tv.push.PushPanel
import com.libretv.tv.push.PushServer
import com.libretv.tv.push.QrUtil
import com.libretv.tv.shared.PhonePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 第一排固定导航(影视仓风格) */
private val NAV_ITEMS = listOf("推荐", "热门电影", "热门电视", "热门动漫", "热门综艺")

/**
 * 四个主分类对应的豆瓣榜单（type + tag）；返回 null 表示这个导航继续走采集站。
 *
 * 分类页只做「按大类看片」，不需要采集站那套细分类型，用豆瓣的 type + tag 就够。
 * 标签是实测挑的（2026-11-11）：`tv + 动漫` 豆瓣返回 0 条，所以动漫走「日本动画」，
 * 综艺同理单独挂 `tv + 综艺`。
 */
private fun doubanNavSpec(nav: String): Pair<String, String>? =
    // 规格统一从 [DoubanCategory] 取：手机端用的是同一份，两边片单才对得上。
    // 动漫在那边是两路（剧场版 + 番剧），电视端只取最后一路 = 番剧 ——
    // 一屏 18 个的位置，两路混着排反而看不出是哪一类。
    DoubanCategory.defaultSpecs(nav).lastOrNull()?.let { it.type to it.tag }

/**
 * 豆瓣分类下「榜单」筛选行的可选项。
 *
 * 只放实测有数据的标签（2026-11-12）：豆瓣有些组合返回 0 条，
 * 例如 tv + 最新 / 豆瓣高分 / 动漫、movie + 喜剧只有 1 条，
 * 摆上去用户点了就是一片空白，比没有筛选更糟。
 */
private fun doubanNavTags(nav: String): List<String> =
    // 以前这里自己写了一份，还写错了：「热门动漫」下挂「热门」「国产剧」，
    // 用户按一下看到的是国产剧，不是动漫。现在和手机端共用一张表。
    DoubanCategory.tags(nav).ifEmpty { listOf("热门") }

/** 豆瓣分类下「排序」筛选行：显示名 → 接口 sort 值（和手机端同一份） */
private val DOUBAN_SORTS: List<Pair<String, String>> =
    DoubanCategory.ORDERS.map { it to DoubanCategory.sortOf(it) }

// ==================== TV 直播自动换线（与手机端同一套策略） ====================

/** 起播后一直没渲染出首帧：超过这个时间就换下一条线路 */
private const val TV_LIVE_FIRST_FRAME_TIMEOUT_MS = 12_000L
/** 已经出过画面，但缓冲 / 播放位置长时间不动：同样换线 */
private const val TV_LIVE_STALL_TIMEOUT_MS = 15_000L
/** 两次自动换线之间的最短间隔：onError 和看门狗可能同一瞬间都打进来 */
private const val TV_LIVE_SWITCH_COOLDOWN_MS = 2_000L
/** 首帧之后还要稳定播这么久，才把这条线路记成「能播」 */
private const val TV_LIVE_LINE_CONFIRM_MS = 2_500L

/**
 * 自动换线的运行时状态。故意不做成 Compose 的 mutableStateOf：
 * 看门狗每秒都写，做成状态会让整个播放页（连带 PlayerView）每秒重组一次。
 */
private class TvLiveGuard {
    /** 本轮已经自动换过几条线路；用户手动换台 / 选线路时清零 */
    var tries = 0
    var firstFrameSince = 0L
    var lastPos = -1L
    var lastPosAt = 0L
    var bufferSince = 0L
    var lastSwitchAt = 0L
    /** 是否已经渲染出首帧；放在普通对象里，看门狗每秒读它不会触发重组 */
    var firstFrame = false
    /** 首帧到达的时刻，用来判定「稳定播够 2.5 秒」 */
    var firstFrameAt = 0L
    /** 本条线路是否已经写进记忆，避免每秒重复落盘 */
    var saved = false

    fun reset() {
        tries = 0
        firstFrameSince = 0L
        lastPos = -1L
        lastPosAt = 0L
        bufferSince = 0L
        lastSwitchAt = 0L
    }

    /** 换到新线路：计时全部重来，但不清 tries（它是本轮换线总次数的闸门） */
    fun onLineSwitched(nowMs: Long) {
        firstFrame = false
        firstFrameAt = 0L
        saved = false
        firstFrameSince = nowMs
        lastPos = -1L
        lastPosAt = nowMs
        bufferSince = 0L
        lastSwitchAt = nowMs
    }
}

/** 取 url 的主机名：直播源刷新换 token 时，靠它 + 序号兜底找回记住的线路 */
private fun tvHostOf(url: String): String =
    runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")

/**
 * 进一个台时该从哪条线路起播。
 *
 * 电视端以前一律是第 1 条，自动换线好不容易找到线路 4，切走再回来又从头撞死链。
 * 这里和手机端共用 PhonePrefs 里同一份记忆，两端换到的好线路互相认。
 */
private fun rememberedTvLineIdx(
    context: android.content.Context,
    channel: String,
    lines: List<LiveChannel>
): Int {
    if (channel.isBlank() || lines.isEmpty()) return 0
    val bad = PhonePrefs.badLiveLines(context, channel)
    val parts = PhonePrefs.liveLine(context, channel).split("\n", limit = 2)
    val savedIdx = parts.getOrNull(0)?.toIntOrNull() ?: -1
    val savedUrl = parts.getOrNull(1).orEmpty()
    if (savedUrl.isNotBlank() && savedUrl !in bad) {
        val exact = lines.indexOfFirst { it.url == savedUrl }
        if (exact >= 0) return exact
        val savedHost = tvHostOf(savedUrl)
        if (savedIdx in lines.indices && savedHost.isNotBlank() &&
            tvHostOf(lines[savedIdx].url) == savedHost
        ) return savedIdx
    }
    val fresh = lines.indexOfFirst { it.url.isNotBlank() && it.url !in bad }
    return if (fresh >= 0) fresh else 0
}

/**
 * 本次进程启动的一次性动作。
 *
 * 放进程级而不是 remember：点播页进播放、去直播再回来都会被拆掉重组合，
 * 用 remember 记「刷过了」会一遍遍重刷 —— 每退一次播放页就冲四个分类、
 * 再弹一次 toast，那就不是更新提示而是骚扰了。
 */
private object LaunchRefresh {
    /** 四个大分类是否已经用网络刷过一遍（冷启动时磁盘缓存里那份是上次的旧数据） */
    @Volatile
    var navsRefreshed = false

    /** 后台刷新是否正在跑：防止 effect 重启时两轮一起开 */
    @Volatile
    var navsRefreshing = false

    /** 本次进程已经拉过的分类（成功失败都算），重启 effect 时不重复拉 */
    val doneNavs: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    /** 本次启动有没有播报过点播源的更新结果 */
    @Volatile
    var vodNoticeShown = false
}

/**
 * 本次会话里已经判定「连不上」的点播源。
 *
 * 分类加载和换源兜底都是「顺着源列表一个个试」：每个源先 6 秒拿分类表、
 * 再 5 秒拉片单，源列表稍微长一点（十几条 txt 清单很常见）就变成
 * 「第一次导源之后点个分类要转十几秒」。
 *
 * 启动选源时本来就并发探过一轮（3 秒封顶），把死掉的源记下来，
 * 后面所有走候补流程的地方直接跳过它们，别每次都把已经挂了的源再踩一遍。
 * 5 分钟过期：源站可能只是抖一下，过一会儿还要给它机会。
 */
private object VodSourceHealth {
    private const val TTL_MS = 5 * 60_000L
    private val dead = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun markDead(api: String) {
        if (api.isNotBlank()) dead[api] = System.currentTimeMillis()
    }

    fun markAlive(api: String) {
        if (api.isNotBlank()) dead.remove(api)
    }

    fun isDead(api: String): Boolean {
        val t = dead[api] ?: return false
        if (System.currentTimeMillis() - t > TTL_MS) {
            dead.remove(api)
            return false
        }
        return true
    }
}

/** 分类列表单页请求的等待上限。
 *
 * HttpClient 的读超时是 15 秒，猫眼这类源个别子分类（冷门剧种、空分类）
 * 会拖到十几秒才回，甚至一直挂着。分类页是并发拉 5~8 个子类再合并的，
 * 一个慢请求就把整页摁在那儿 —— 用户看到的就是「转圈半天」。
 * 超过这个时间就当那个子类没内容，其余的分类照常显示。
 */
private const val NAV_REQ_TIMEOUT_MS = 4_500L

/**
 * 一次分类加载（含源站候补）的总封顶。
 *
 * 单源内部已经限了分类表 6 秒、片单 5 秒，但候补是串行的：
 * 三个源都挂就要 30 秒以上。到点直接给空，让界面别一直转圈。
 */
private const val FILTER_TOTAL_TIMEOUT_MS = 9_000L

/**
 * 首屏（分类 + 推荐片单）各自的封顶时间。
 *
 * 网络层的兜底是 read timeout 15 秒，而刚导入的点播源经常有接口一直挂着不回。
 * 之前这两个请求没有任何上限，首屏就跟着一起等满 —— 尤其是「第一次添加点播源」
 * 这种既没有磁盘缓存、也没有预热片单的情况，用户看到十几秒的转圈。
 */
private const val HOME_CAT_TIMEOUT_MS = 6_000L
private const val HOME_REC_TIMEOUT_MS = 8_000L

/**
 * 冷启动刷四个大分类时，单个分类整体的封顶时间。
 *
 * 分类内部每个候选源先 6 秒拿分类表、再 8 秒拉片单：连不上时
 * loadFilterItems 会顺着源列表一个个试，源多了能把一个分类拖到三十秒开外。
 * 原来给 6.5 秒，比豆瓣那一段自己的上限（8 秒 ×2 路）还短：
 * 豆瓣一慢，整段预算就在豆瓣里耗光，采集站回落一次都没跑到，
 * 四个分类全判失败，冷启动就弹「点播源暂时拉不到」（2026-11-15 反馈，
 * 用户手上有 22 个源、搜索全部正常）。
 *
 * 现在豆瓣段压到 3.5 秒先让路，这个预算覆盖「豆瓣 3.5 秒 + 采集站一次完整回落」。
 */
private const val PREFETCH_NAV_TIMEOUT_MS = 14_000L

/**
 * 分类页里豆瓣那一段的封顶。
 *
 * 实测 m.douban.com 的片单接口 0.2~0.4 秒；老接口 j/search_subjects 在部分网络上
 * 静默丢包，能挂满整个 readTimeout。等它没有意义 —— 3.5 秒没数据就直接回落采集站，
 * 用户在分类页看到的是片而不是空白（「热门动漫 → 动画」这一路豆瓣根本没有片单）。
 */
private const val DOUBAN_NAV_TIMEOUT_MS = 3_500L

/**
 * 分类页首屏目标条数。
 *
 * 豆瓣片单接口（subject_collection）一页最多 30 条，`total` 也就是 30 ——
 * 光靠它，分类页滑两下就到底，用户只会觉得「这个分类就这么点片」。
 * 所以豆瓣那份只当打头，后面用采集站补到 120：TV 一屏 18 个，够翻六七屏。
 *
 * 不设更高：采集站一次补 5 页 × 6 个子类已经是 30 个并发请求，
 * 再往上加只会把慢源拖进来，而 120 条（6 排多）已经足够「按 ↓ 一直有片」。
 */
private const val NAV_TARGET_COUNT = 120

/** 切导航时留存的页面快照：列表内容 + 进入时的分类 id（筛选条高亮要用，不能只存列表） */
/**
 * 单个导航分类的缓存。
 *
 * fromDouban 标记这份列表来自豆瓣榜单：切回来时要恢复「豆瓣分类」状态，
 * 不然筛选漏斗会重新出现、筛选逻辑也会把它覆盖成采集站数据。
 */
data class NavSnapshot(
    val items: List<VodItem>,
    val typeId: String,
    val fromDouban: Boolean = false
)

/**
 * 点播页整页快照。
 *
 * 播放是全屏替换：`if (playingUrl.isNotEmpty())` 一成立，VodTab 直接从组合里消失，
 * 里面所有 remember 归零 —— 表现就是「从热门电视点进影片，返回后跳回推荐」。
 * 离开前把状态交给宿主存一份，回来时按它还原。
 */
data class VodSnapshot(
    val nav: String = "推荐",
    val items: List<VodItem> = emptyList(),
    val categories: List<VodCategory> = emptyList(),
    val recommend: List<VodItem> = emptyList(),
    val typeId: String = "",
    val area: String = "全部",
    val year: String = "全部",
    val order: String = "近期热度",
    val filtersOpen: Boolean = false,
    val sourceIndex: Int = 0,
    val cache: Map<String, NavSnapshot> = emptyMap(),
    // 刚点开的那部片。进播放时 VodTab 会被拆掉，remember 全丢，
    // 不放快照里的话，从播放退回详情再退列表就找不到该聚焦谁了。
    val lastOpenedVodId: String = ""
)

/*
 * 分类白名单、别名、归一、子分类匹配都搬到了 data/VodNav.kt。
 *
 * 手机端原来自己也有一份（入口名还是「电影/剧集」而不是「热门电影/热门电视」），
 * 两份规则不一致，同一个分类在电视和手机上出来的片就对不上。
 * 现在两边共用同一个 VodNav，不再各维护一套。
 */

// navAliases / normCatName / findNavCategory / subCategoriesOf 也都在 data/VodNav.kt，
// 手机端共用同一份。这里改用共享版本的名字（navSubCategories）。

/** 地区筛选项 */
private val AREA_OPTIONS = listOf("全部", "日本", "中国大陆", "美国", "韩国", "英国", "法国", "中国香港", "中国台湾")

/** 排序筛选项 */
private val ORDER_OPTIONS = listOf("近期热度", "首播时间", "高分优先")

/** 年代筛选项 */
private val YEAR_OPTIONS = listOf(
    "全部", "2026", "2025", "2024", "2023", "2022", "2021", "2020",
    "2010年代", "2000年代", "90年代", "更早"
)

// ===== 配色(iOS 深色风格，完整令牌在 ui/IosStyle.kt) =====
// 这五个名字被十几个文件引用，改这里等于全局换肤，别改成具体色值
private val BgColor = IosBgMid
internal val CardBg = IosCard
internal val FocusBlue = IosBlue
internal val FocusGlow = IosBlueDeep
internal val TextGray = IosTextDim

/**
 * TV 版卡片：遥控器聚焦时有明显的高亮(蓝色粗边框 + 蓝底)
 */
@Composable
fun TvCard(
    modifier: Modifier = Modifier,
    focusedBg: Color = FocusGlow,
    shape: androidx.compose.ui.graphics.Shape = IosShapeChip,
    onClick: () -> Unit = {},
    content: @Composable (Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .then(
                if (focused) {
                    Modifier
                        .background(Color(0x1FFFFFFF), shape)
                        .border(2.5.dp, Color.White, shape)
                } else {
                    Modifier.background(Color.Transparent, shape)
                }
            )
    ) {
        content(focused)
    }
}

/**
 * 选集格子。
 *
 * 电视是两米开外看屏幕，所以这里刻意做得比普通按钮大：
 * 未选中也有底色（不然一排空框分不清哪是按钮），
 * 选中时整块变蓝 + 3dp 白边 + 字号加粗，遥控器走到哪一眼就能看出来。
 */
@Composable
private fun EpisodeChip(ep: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(150.dp)
            .height(54.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) IosBlue else IosGlass)
            .then(
                if (focused) Modifier.border(2.5.dp, Color.White, RoundedCornerShape(14.dp))
                else Modifier.border(1.dp, IosHairline, RoundedCornerShape(14.dp))
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            ep,
            color = if (focused) Color.White else IosTextDim,
            fontSize = if (focused) 18.sp else 16.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 相关剧集按钮（第一季/第二季…）。
 *
 * 比选集格子窄一些：一季一个词，做太宽一排放不下几部。
 * 未选中也有底色和描边，别让它看着像普通文字。
 */
@Composable
private fun RelatedChip(label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .height(46.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(IosShapePill)
            .background(if (focused) IosBlue else IosGlass)
            .then(
                if (focused) Modifier.border(2.5.dp, Color.White, IosShapePill)
                else Modifier.border(1.dp, IosHairline, IosShapePill)
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (focused) Color.White else Color(0xFFCBD5E1),
            fontSize = if (focused) 17.sp else 15.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 遥控器上的输入框。
 *
 * 系统输入框拿到焦点就弹键盘，电视上用方向键划过也会弹，挡掉后面的按钮。
 * 这里平时只是一个能聚焦的格子，按 OK 才真正弹出键盘；按返回收起。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TvInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE
) {
    var editing by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // 两个焦点分开：外层负责「选中但不弹键盘」，里层才是真正的输入框
    val boxFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    Box(
        modifier
            .bringIntoViewRequester(bring)
            .onFocusChanged {
                focused = it.isFocused || it.hasFocus
                if (it.isFocused || it.hasFocus) scope.launch { runCatching { bring.bringIntoView() } }
            }
            .focusRequester(boxFocus)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionCenter, Key.Enter -> {
                        if (!editing) {
                            editing = true
                            true
                        } else false
                    }
                    Key.Back, Key.Escape -> {
                        if (editing) {
                            editing = false
                            keyboard?.hide()
                            true
                        } else false
                    }
                    else -> false
                }
            }
            .focusable()
            .clickable { editing = true }
            .clip(IosShapePill)
            .background(if (focused || editing) Color(0x1FFFFFFF) else IosGlass)
            .border(
                width = if (focused || editing) 2.5.dp else 1.dp,
                color = if (focused || editing) Color.White else IosHairline,
                shape = IosShapePill
            )
            .padding(horizontal = 18.dp, vertical = 11.dp)
    ) {
        if (editing) {
            androidx.compose.foundation.text.BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(FocusBlue),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onDone = {
                        editing = false
                        keyboard?.hide()
                        runCatching { boxFocus.requestFocus() }
                    }
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        Text(placeholder, color = IosTextFaint, fontSize = 15.sp)
                    }
                    inner()
                }
            )
            LaunchedEffect(editing) {
                kotlinx.coroutines.delay(80)
                runCatching { fieldFocus.requestFocus() }
                keyboard?.show()
            }
        } else {
            Text(
                text = value.ifBlank { placeholder },
                color = if (value.isBlank()) IosTextFaint else IosText,
                fontSize = 15.sp,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis
            )
            if (focused) {
                Text(
                    "按 OK 输入",
                    color = IosTextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.CenterEnd)
                )
            }
        }
    }
}

/**
 * 可聚焦的文本按钮(分类/片源/标签)
 *
 * [danger] = true：红字红底，专给「停止 / 删除」这类破坏性操作。
 * 和手机端 [com.libretv.tv.phone.PhoneChip] 的 danger 语义完全一致，
 * 避免「停止」和「启用」长得一样被遥控器误点。
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun TvChip(
    text: String,
    selected: Boolean = false,
    // 暂时不能用：照样占位（版面不跳），但不拿焦点也点不动
    enabled: Boolean = true,
    danger: Boolean = false,
    /**
     * 可选：把这一颗绑到指定的 FocusRequester。
     *
     * 给「VIP 订阅」右侧第一颗按钮用 —— 正文区按 ↓/→ 时显式请求它，
     * 绕开 Compose 默认的几何导航（右窄按钮比正文矮，默认算法会跳过）。
     * 其它地方不传就沿用原来的行为。
     */
    focusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bring = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    /*
     * 聚焦时的**放大倍数**（用户 2026-11-29 反馈「体育页聚焦不够明显」）。
     *
     * 以前只有「底色提亮 + 2dp 白边」，在体育页那种深色 + 海报虚化背景上
     * 几乎看不出光标在哪 —— 用户得凑近看边框才知道停哪了。
     *
     * TV 端 10-foot UI 的通用做法是**物理放大**：光标所在的元素变大 8%，
     * 靠动效（而不是颜色差）吸引视线，隔着两三米也能一眼看出。
     *
     * `enabled=false`（灰掉的按钮）不放大，避免看着像能点。
     */
    val focusScale = if (enabled && focused) 1.08f else 1f
    val scaleAnim by androidx.compose.animation.core.animateFloatAsState(
        targetValue = focusScale,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 110),
        label = "chipScale"
    )
    // iOS 分段控件的做法：选中的是白底深字，其余是低对比玻璃底
    val bg = when {
        !enabled -> Color(0x0DFFFFFF)
        danger && focused -> Color(0x66FF453A)
        danger -> Color(0x33FF453A)
        selected -> Color.White
        // 聚焦比原来更亮一档，配合放大才够醒目
        focused -> Color(0x4DFFFFFF)
        else -> IosGlass
    }
    val fg = when {
        !enabled -> IosTextFaint
        danger -> Color(0xFFFF6B6B)
        selected -> Color(0xFF0B0F16)
        focused -> Color.White
        else -> IosTextDim
    }

    Text(
        text,
        color = fg,
        fontSize = 15.sp,
        fontWeight = if (enabled && (focused || selected || danger)) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .bringIntoViewRequester(bring)
            /*
             * 放大 + 投影：TV 上「光标在哪」靠这两样最直观（用户 2026-11-29 反馈）。
             * graphicsLayer 放在 clickable 之前，整块（含边框底色）一起缩放。
             */
            .graphicsLayer {
                scaleX = scaleAnim
                scaleY = scaleAnim
                // 聚焦时给一点抬升感，深色背景上更容易分辨
                shadowElevation = if (focused && enabled) 8.dp.toPx() else 0f
                shape = IosShapePill
                clip = false
            }
            .onFocusChanged {
                focused = it.isFocused
                // 设置页比一屏高。焦点走到屏幕外时，滚动容器不会自己跟着走，
                // 底部说明就一直停在看不见的地方，遥控器也像按不下去。
                if (it.isFocused) scope.launch { runCatching { bring.bringIntoView() } }
            }
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .background(bg, IosShapePill)
            .then(
                when {
                    !enabled -> Modifier.border(1.dp, IosHairline, IosShapePill)
                    danger && focused -> Modifier.border(2.5.dp, Color(0xFFFF6B6B), IosShapePill)
                    danger -> Modifier.border(1.dp, Color(0x55FF453A), IosShapePill)
                    // 聚焦边框加粗到 2.5dp 并改成高亮蓝白，比纯白更抓眼
                    focused -> Modifier.border(2.5.dp, Color(0xFF7BC8FF), IosShapePill)
                    else -> Modifier.border(1.dp, IosHairline, IosShapePill)
                }
            )
            .padding(horizontal = 18.dp, vertical = 9.dp)
    )
}

/**
 * 顶部品牌名。
 *
 * 配色沿用官方 LibreTV 网页的 `.brand-gradient`：#00ccff → #ff3c78（霓虹蓝到霓虹粉）。
 * 当前 Compose 版本的 TextStyle 还没有 brush 参数，所以逐字母按位置取色，
 * 7 个字母颜色连续过渡，观感跟官方的整词渐变基本一致。
 */
@Composable
fun BrandTitle() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 官方图标是正圆底盘，用正方形；36dp 和右边 26sp 的文字高度基本齐平
        LibreWMark(Modifier.size(36.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = "WBOX",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

/**
 * 品牌图标：直接用官方 logo 图（512px WebP：圆形米白底盘 + 丝带彩虹 W）。
 *
 * 之前是拿 Canvas 描一条折线画的 —— 笔画等宽、颜色是整条对角渐变，
 * 跟官方图差得远：官方那版四根丝带各走自己的渐变（左：紫→粉→黄，
 * 中：黄→绿→蓝，右：黄→橙→淡紫），丝带本身还是渐收的，中间夹着两条细丝。
 * 手画对不上，直接用原图最省事，也不会再出现「跟 logo 不一样」的问题。
 *
 * 512px 对 36dp 的显示尺寸有十几倍余量，任何分辨率都不会糊；
 * 圆形裁切已经在资源里烘进 alpha 了，这里不用再 clip。
 */
@Composable
fun LibreWMark(modifier: Modifier = Modifier) {
    Image(
        painter = androidx.compose.ui.res.painterResource(id = com.libretv.tv.R.drawable.ic_brand_w),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier
    )
}

/**
 * 海报卡片(影视仓风格)
 *
 * [adaptive] = true 时不吃固定 140dp，改成「撑满所在格子 + 按原比例算高度」。
 * 固定宽度的卡片放进列宽更窄的网格里会横向溢出、跟邻列叠在一起，
 * 遥控器在网格里上下移动时几何焦点搜索算错位置，光标会跳到别的列上。
 */
@Composable
fun PosterCard(
    movie: VodItem,
    modifier: Modifier = Modifier,
    adaptive: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier
            .then(if (adaptive) Modifier.fillMaxWidth() else Modifier.width(140.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            AsyncImage(
                model = movie.pic,
                contentDescription = movie.name,
                // 描边放在 clip 之前：clip 会把后画的 border 裁掉外侧一半，
                // 3dp 看着只剩 1.5dp，白边就不够醒目了
                modifier = if (adaptive)
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(134f / 182f)
                        .iosFocus(focused, IosShapeCard, 3.dp)
                        .clip(IosShapeCard)
                        .background(IosCardHi)
                else
                    Modifier
                        .width(134.dp)
                        .height(182.dp)
                        .iosFocus(focused, IosShapeCard, 3.dp)
                        .clip(IosShapeCard)
                        .background(IosCardHi),
                contentScale = ContentScale.Crop
            )
            // 聚焦时叠加蓝色高亮层
            if (focused) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clip(IosShapeCard)
                        .background(Color(0x14FFFFFF))
                )
            }
            // 评分角标挪到右上角、做成半透明小药丸，跟 iOS 的角标一致；
            // 原来左下角黄色"评分 9.4"太抢画面，又把海报左下角的片名压住了
            val sc = movie.score.toDoubleOrNull() ?: 0.0
            if (sc > 0) {
                Text(
                    movie.score,
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .background(Color(0x940B0F16), RoundedCornerShape(9.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(
            movie.name,
            color = IosText,
            fontSize = 14.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp)
        )
        if (movie.remark.isNotEmpty()) {
            Text(
                movie.remark,
                color = IosTextFaint,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * 胶囊条容器：把一行按钮装进一条半透明的深色药丸里，整体水平居中。
 *
 * 顶部这两排以前是「一排带边框的小卡片」，边框挨着边框，屏幕上很吵。
 * 改成流媒体 TV 客户端常见的顶栏胶囊：外面一条深色药丸，选中项是白色药丸，
 * 没选中的就是纯文字，一眼能看出当前停在哪一页。
 *
 * 宽度用**比例**而不是固定 dp，两排的长度差才能在各种屏幕上保持住：
 * 固定 dp 的写法在窄屏(640dp 一类)会被父约束压到满宽，两条就一样长了；
 * 比例式算出来的宽度按屏幕一起缩放，7 个功能键那条始终比 5 个分类那条长。
 *
 * @param widthFraction 占可用宽度的比例(上限)
 * @param minWidth      宽屏下的最小宽度，避免大屏上比例算出来反而太窄
 */
@Composable
fun CapsuleBar(
    widthFraction: Float = 1f,
    minWidth: Dp = 0.dp,
    content: @Composable RowScope.() -> Unit
) {
    val pill = RoundedCornerShape(50)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        // 条宽 = 可用宽 × 比例，但不小于 minWidth(宽屏撑开)、也不超过可用宽(窄屏不溢出)。
        // minWidth 先 coerceAtMost，否则窄屏上 coerceIn 的最小值比最大值还大，会直接抛异常。
        val barWidth = (maxWidth * widthFraction)
            .coerceIn(minWidth.coerceAtMost(maxWidth), maxWidth)
        Row(
            Modifier
                .width(barWidth)
                .clip(pill)
                .background(Color(0x14FFFFFF), pill)
                .border(1.dp, Color(0x1FFFFFFF), pill)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            // 撑开之后项与项、项与两端都均匀分开：居中会挤成中间一坨、两头空一大片
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

/** 霓虹色板：点亮时青→蓝紫→品红循环。首尾同色，扫完一轮接下一轮才不跳 */
private val NEON_LIT = listOf(
    Color(0xFF35F2FF), Color(0xFF7C6BFF), Color(0xFFFF5FD6), Color(0xFF35F2FF)
)

/** 没点亮时的压暗版：饱和度低一档，整排不会一起发亮抢戏 */
private val NEON_DIM = listOf(
    Color(0xFF8FA9C4), Color(0xFF9C9ACB), Color(0xFFB394B2), Color(0xFF8FA9C4)
)

/**
 * 分类导航按钮(胶囊条里的一项)。
 *
 * 走 iOS 分段控件的三段式：选中是实心白药丸 + 深色字，焦点是浅玻璃底 + 白字，
 * 未选中只留灰字。不用发光/霓虹——电视上那套看久了刺眼，而且会和海报抢注意力。
 *
 * @param neonPhase 已废弃，保留只为兼容老调用点，不再参与绘制
 * @param showFilter 当前选中、并且这个分类能展开筛选时，文字右边跟一个漏斗
 */
@Composable
fun NavTextButton(
    text: String,
    selected: Boolean,
    showFilter: Boolean = false,
    neonPhase: Float = 0f,
    modifier: Modifier = Modifier,
    // 焦点一进来就回调：遥控器「移过去」即换页，不用再按一次确认
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = IosShapePill
    /*
     * 焦点必须和「选中」分得开。
     *
     * 以前选中是实心蓝胶囊、焦点只是浅玻璃底：焦点落在**已经选中的那一颗**上时，
     * 两者叠在一起什么都看不出来 —— 遥控器按到「推荐」就像没反应。
     * 电视端用户尤其需要「光标在哪」这种即时反馈，所以焦点加两样：
     *   1. 一圈白描边（选中态蓝底上够醒目，未选中的灰字上也看得见）；
     *   2. 轻微放大 1.06 倍（带 120ms 动画，不跳）。
     */
    val focusScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(120),
        label = "navFocusScale"
    )
    // 参考图里选中的分类是一颗蓝色胶囊（不是白药丸），未选中只留文字
    val bg = when {
        selected -> IosBlue
        focused -> Color(0x30FFFFFF)
        else -> Color.Transparent
    }
    val fg = when {
        selected -> Color.White
        focused -> Color.White
        else -> IosTextDim
    }
    val ringColor = when {
        !focused -> Color.Transparent
        selected -> Color.White            // 蓝底上用纯白圈
        else -> Color(0x80FFFFFF)          // 透明底上用半透明白圈
    }

    Row(
        modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .graphicsLayer {
                scaleX = focusScale
                scaleY = focusScale
            }
            .clickable { onClick() }
            .clip(shape)
            .background(bg, shape)
            .border(2.dp, ringColor, shape)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            color = fg,
            fontSize = 15.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
        if (showFilter) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Default.FilterAlt,
                contentDescription = "可展开筛选",
                tint = fg,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

/**
 * 功能按钮（顶栏第一排的一项）。
 *
 * 参考图里这排是各自独立的胶囊，不是装在一条大玻璃条里：
 * 未聚焦是浅玻璃底 + 白字，聚焦是纯白底 + 深色字 —— iOS 的控制中心做法。
 *
 * 不带图标：电视逻辑宽度只有 960dp，七个键带图标横向放不下，
 * 参考图本身也是纯文字，去掉图标后每个键窄了近一半。
 */
@Composable
fun FuncButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val bg = if (focused) Color.White else Color(0x14FFFFFF)
    val fg = if (focused) Color(0xFF0B0F16) else IosText
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, if (focused) Color.Transparent else IosHairline, shape)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = fg,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * 豆瓣条目 → 推荐页卡片。
 *
 * vodId 带 `douban:` 前缀，点进去由 loadDetail 的 douban 分支
 * 拿片名去当前采集源搜一次，再取详情。搜不到会明确提示，
 * 不会出现「点开一片空白」。
 */
private fun doubanToVod(d: DoubanItem): VodItem = VodItem(
    vodId = "douban:${d.id}",
    name = d.title,
    // s_ratio 是 200px 小图，电视上糊；换成 l_ratio 的大图（实测 200KB 左右，能正常加载）
    pic = d.cover.replace("/s_ratio_poster/", "/l_ratio_poster/"),
    remark = if (d.rate.isNotBlank()) "豆瓣 ${d.rate}" else "",
    score = d.rate
)

/**
 * 是不是「榜单卡片」。
 *
 * 豆瓣条目只有片名、海报、评分，没有播放地址，点进去得按片名去采集站搜一次源；
 * 采集站自己的条目直接带 vod_id，走的是另一条路。前缀判定收在这里，
 * 以后再加数据源只改这一处，不会漏分支。
 */
private fun VodItem.isRankCard(): Boolean = vodId.startsWith("douban:")

/**
 * 推荐页数据：豆瓣四个热榜。
 *
 * 拿不到就先用上次成功的榜单顶上（缓存可能旧一天，但总比变回采集站强），
 * 只有从来没成功过才退到采集站的「最新更新」兜底，界面不留白。
 */
private suspend fun buildRecommend(apiUrl: String): List<VodItem> {
    val started = android.os.SystemClock.elapsedRealtime()
    val hot = kotlinx.coroutines.withContext(Dispatchers.IO) { DoubanApi.hotAll() }
    DebugLog.log(
        "首页推荐：豆瓣 ${hot.size} 部，耗时 " +
                "${android.os.SystemClock.elapsedRealtime() - started}ms"
    )
    if (hot.isNotEmpty()) return hot.map { doubanToVod(it) }

    /*
     * 整批没拿到（网络还没热身 / 临时限流）：先用上次成功的榜单顶上。
     *
     * 没有这一层时，四个榜单一起超时就直接掉到下面的采集站兜底 ——
     * 推荐页从「豆瓣 8.7」变成「更新至第 26 集」，用户看到的就是
     * "推荐页怎么不是豆瓣了"。
     */
    val cached = DoubanApi.cachedHot()
    if (cached.isNotEmpty()) {
        DebugLog.log("豆瓣榜拉取失败，用上次成功的榜单 ${cached.size} 部顶上")
        return cached.map { doubanToVod(it) }
    }

    /*
     * 连落盘缓存都没有 —— 说明这台设备从来没成功连上过豆瓣。
     * 这时用打包在 APK 里的榜单快照：内容就是豆瓣四个榜单本身（评分、海报都是真的），
     * 片单可能旧几天，但推荐页至少还是「豆瓣热榜」的样子，而不是采集站的更新时间。
     */
    val seed = DoubanApi.seedHot()
    if (seed.isNotEmpty()) {
        DebugLog.log("豆瓣从未拉通，用内置榜单快照 ${seed.size} 部顶上")
        return seed.map { doubanToVod(it) }
    }

    val latest = fetchLatest(apiUrl, 3)
    DebugLog.log("首页推荐含源站兜底耗时 ${android.os.SystemClock.elapsedRealtime() - started}ms，${latest.size} 部")
    return latest
}

/** 并发拉取最新列表(多页同时请求，大幅缩短等待) */
private suspend fun fetchLatest(apiUrl: String, pages: Int): List<VodItem> = coroutineScope {
    // 注意：苹果 CMS 的 ac=list 是精简接口，返回字段里没有 vod_pic，
    // 用它渲染推荐页会导致海报全部空白(1.3.4 修复)。
    // ac=detail 字段齐全(海报/地区/年份/评分/热度)，推荐页正好都要用。
    //
    // 每个请求都必须自己封顶：网络层的 read timeout 是 15 秒，刚添加的源只要有一条
    // 请求挂在冷门上，首屏就得干等十几秒 —— 这是「第一次加点播源要转好久」的主因。
    val detailJobs = (1..pages).map { p ->
        async {
            VodApi.listDetail(apiUrl, "", p, timeoutSec = 4)
        }
    }
    val detailList = detailJobs
        .flatMap { job -> runCatching { job.await() }.getOrDefault(emptyList()) }
        .distinctBy { it.vodId }

    if (detailList.isNotEmpty()) return@coroutineScope detailList

    // 少数站不支持不带分类的 ac=detail，退回精简接口：
    // 至少能出片单，海报可能缺失，总比整页空白强。
    val listJobs = (1..pages).map { p ->
        async {
            VodApi.list(apiUrl, "", p, timeoutSec = 4)
        }
    }
    listJobs.flatMap { job -> runCatching { job.await() }.getOrDefault(emptyList()) }
        .distinctBy { it.vodId }
}

// ===== 豆瓣评分匹配（只借分数，不用它的列表和图片） =====

/** 豆瓣片名归一：去掉括号里的年份/别名、"第X季"、所有空格 */
private fun normalizeDoubanTitle(s: String): String = s
    .replace(Regex("[（(【\\[][^)）】\\]]*[)）】\\]]"), "")
    .replace(Regex("第[一二三四五六七八九十百0-9]+[季部]"), "")
    .replace(Regex("\\s+"), "")
    .trim()

/**
 * 在搜索结果里挑出和豆瓣条目对应的那一条。
 *
 * 以前最后一级是「兜底第一条」，只要源站回了结果就算命中 —— 搜「小城良方」
 * 能开出「老处女的私密诱惑」这种完全无关的片。现在交给 [TitleMatch.pick]：
 * 完全相同 → 归一相同 → 互相包含 → 公共子序列占比 ≥ 0.6，都不满足就当没找到。
 */
private fun pickDoubanMatch(list: List<VodDetail>, name: String): VodDetail? =
    TitleMatch.pick(list, name) { it.name }

/** 豆瓣热榜 → 片名到评分的映射（原名和归一化名都塞进去，方便两种写法都能命中） */
private fun buildDoubanRateMap(list: List<DoubanItem>): Map<String, String> {
    val map = HashMap<String, String>()
    list.forEach { d ->
        if (d.rate.isNotBlank()) {
            map[d.title] = d.rate
            val n = normalizeDoubanTitle(d.title)
            if (n.isNotEmpty()) map.putIfAbsent(n, d.rate)
        }
    }
    return map
}

/**
 * 按片名找豆瓣评分。
 *
 * 采集站的片名经常带「第一季」「(2024)」「全40集」这类尾巴，所以：原名 → 归一化名 →
 * 前缀互相包含，三级兜底。匹配不上就返回 null，调用方保留采集站自己的分数。
 */
private fun lookupDoubanRate(name: String, map: Map<String, String>): String? {
    if (map.isEmpty()) return null
    map[name]?.let { return it }
    val n = normalizeDoubanTitle(name)
    if (n.isEmpty()) return null
    map[n]?.let { return it }
    return map.entries
        .firstOrNull { (k, _) -> k.isNotEmpty() && (n.startsWith(k) || k.startsWith(n)) }
        ?.value
}

/**
 * 决定推荐页默认用哪个源。
 *
 * 规则：优先「暴风资源」，它探测不通才退而求其次，选剩下能连上的里面最快的那个。
 * 探测是并发做的（一次把结果都收回来），但选择只看暴风 —— 不会因为别的源快就换掉它。
 * 全都不通时返回暴风的下标，让界面自己报错，好过悄悄换成一个也不通的源。
 */
private suspend fun resolveStartSourceIndex(sources: List<VodSource>): Int {
    if (sources.isEmpty()) return 0
    if (sources.size == 1) return 0
    val preferred = sources.indexOfFirst {
        it.name.contains("暴风") || it.apiUrl.contains("bfzyapi")
    }.let { if (it >= 0) it else 0 }
    val results = coroutineScope {
        sources.mapIndexed { i, s ->
            async(Dispatchers.IO) { i to SourceProbe.probeVodSource(s.apiUrl) }
        }.map { it.await() }
    }
    // 探到结果就记下来：后面分类/筛选走候补时不必再把挂掉的源重试一遍
    results.forEach { (i, ms) ->
        val api = sources.getOrNull(i)?.apiUrl ?: return@forEach
        if (ms > 0) VodSourceHealth.markAlive(api) else VodSourceHealth.markDead(api)
    }
    val preferredMs = results.firstOrNull { it.first == preferred }?.second ?: 0
    if (preferredMs > 0) return preferred
    return results.filter { it.second > 0 }.minByOrNull { it.second }?.first ?: preferred
}

/**
 * 豆瓣没有内容时的采集站兜底（给界面层直接调用）。
 *
 * 筛选点空了不能只写一行日志：屏幕上什么都不变，用户只会觉得「分类坏了」。
 * 取数规则和 [fetchNavItems] 完全一致，只是不带地区/年代 —— 豆瓣的 tag
 * 在采集站没有对应参数，硬映射只会串到别的片。
 */
private suspend fun loadNavFromSources(
    nav: String,
    sources: List<VodSource>,
    activeApi: String,
    targetCount: Int = 0
): List<VodItem> {
    if (sources.isEmpty()) return emptyList()
    val all = buildList {
        sources.firstOrNull { it.name.contains("暴风") || it.apiUrl.contains("bfzyapi") }
            ?.let { add(it.apiUrl) }
        if (activeApi.isNotBlank()) add(activeApi)
        sources.forEach { add(it.apiUrl) }
    }.distinct()
    val alive = all.filter { !VodSourceHealth.isDead(it) }
    return kotlinx.coroutines.withTimeoutOrNull(FILTER_TOTAL_TIMEOUT_MS) {
        for (api in (alive.ifEmpty { all }).take(3)) {
            val cats = runCatching { VodApi.categories(api, timeoutSec = 4) }
                .getOrDefault(emptyList())
            if (cats.isEmpty()) continue
            val items = fetchNavItems(api, cats, nav, "", "", "", "", targetCount).second
            if (items.isNotEmpty()) {
                VodSourceHealth.markAlive(api)
                return@withTimeoutOrNull items
            }
        }
        emptyList()
    } ?: emptyList()
}

/**
 * 一个大分类（热门电影/电视/动漫/综艺）的片单。
 *
 * 和手动点进这个分类时拉的是同一份：白名单里每个子类各取一页，合并去重；
 * 一个都没匹配上就退回主分类的详细列表。预加载和点进去共用，避免两套结果。
 *
 * [onlyTypeId] 是用户在「类型」里手动挑的子分类：给了就只查它，别再把整个大类的
 * 子类全捞回来，否则选了「国产剧」再筛地区，结果里还是混着别的类型。
 */
private suspend fun fetchNavItems(
    apiUrl: String,
    cats: List<VodCategory>,
    nav: String,
    area: String = "",
    year: String = "",
    order: String = "",
    onlyTypeId: String = "",
    /**
     * 首屏目标条数。大于 0 且不筛选时，第一轮凑不够就继续翻页补；
     * 0 表示按老规矩「每个子类只取第一页」。
     */
    targetCount: Int = 0
): Triple<String, List<VodItem>, Boolean> {
    val cat = findNavCategory(cats, nav) ?: return Triple("", emptyList(), true)
    val filtered = area.isNotBlank() || year.isNotBlank()
    if (onlyTypeId.isNotBlank()) {
        val list = fetchCategoryDetail(apiUrl, onlyTypeId, 6, area, year, order)
        val ok = !filtered || list.isEmpty() ||
                list.count { matchesFilter(it, area, year) } * 2 >= list.size
        return Triple(onlyTypeId, list, ok)
    }
    /*
     * 子分类集合改用共享的 orderedSubCategories：白名单顺序在前（动作片/喜剧片这种片量大的
     * 先拉，第一批回来就能铺满一屏），源分类表里多出来的接在后面。
     *
     * 以前这里是「只认白名单里精确/别名/归一名能对上的」，源要是多挂几个
     * （4K电影、解说片…）就整片漏掉，而手机端那份规则又不一样 —— 同一分类两边片单对不上。
     */
    val catIds = orderedSubCategories(cats, nav).map { it.typeId }.distinct()
    // 下了筛选条件就不能退回「不带条件」的列表，否则会把不符合条件的片全捞回来。
    // 源站到底认不认 area / year。实测快车、天涯、光速、最大这些源把参数当空气，
    // total 一条不变，只能靠本地再筛一遍，数量自然偏少。这里标记出来交给界面说明。
    var serverFilterOk = true
    val items = if (catIds.isEmpty()) {
        fetchCategoryDetail(apiUrl, cat.typeId, 6, area, year, order)
    } else {
        coroutineScope {
            // 第一轮：用 detail 接口（筛选参数只它认，字段也全），每个子类各取一页
            val firstRound: List<Pair<String, List<VodItem>>> = catIds.map { id ->
                async {
                    id to VodApi.listDetail(apiUrl, id, 1, area, year, order, timeoutSec = 5)
                }
            }.map { job ->
                runCatching { job.await() }.getOrDefault("" to emptyList<VodItem>())
            }

            /*
             * 筛选时「每个子类只取第一页」就是内容只有 5 排的根因：
             * 暴风「热门电视 + 大陆 + 2025」在国产剧下有 678 部（34 页），
             * 但欧美剧/韩剧之类被地区筛掉后全是 0，一页 20 条再加零星几条，
             * 合并去重就只剩 22 条 ≈ 5 排。对第一轮确实有片的子类再并发补 5 页，
             * 结果能到上百条。最多补 3 个子类，免得对不认筛选参数的源狂发请求。
             */
            val extra: List<VodItem> = if (filtered) {
                val hitCats = firstRound.asSequence()
                    .filter { it.second.isNotEmpty() }
                    .map { it.first }
                    .take(3)
                    .toList()
                hitCats.flatMap { id ->
                    (2..6).map { p ->
                        async {
                            VodApi.listDetail(apiUrl, id, p, area, year, order, timeoutSec = 5)
                        }
                    }
                }.flatMap { job -> runCatching { job.await() }.getOrDefault(emptyList()) }
            } else if (targetCount > 0 && firstRound.sumOf { it.second.size } < targetCount) {
                /*
                 * 不筛选时同样要补页。
                 *
                 * 以前只有 filtered 才补，不筛选就是「每个子类第 1 页，合并去重完算数」。
                 * 可很多站「电影」只挂 3~4 个子分类（动作片/喜剧片/爱情片/科幻片），
                 * 3 × 20 再扣掉重复，落到界面上就二十来部 —— 按几下 ↓ 就到底。
                 * 现在命中子类各补 5 页，6 个子类就是 120 部的底子，
                 * 去重后通常还有一百多。
                 */
                val hitCats = firstRound.asSequence()
                    .filter { it.second.isNotEmpty() }
                    .map { it.first }
                    .take(6)
                    .toList()
                hitCats.flatMap { id ->
                    (2..6).map { p ->
                        async {
                            VodApi.listDetail(apiUrl, id, p, area, year, order, timeoutSec = 5)
                        }
                    }
                }.flatMap { job -> runCatching { job.await() }.getOrDefault(emptyList()) }
            } else emptyList()

            val merged = (firstRound.flatMap { it.second } + extra).distinctBy { it.vodId }
            when {
                merged.isNotEmpty() -> {
                    if (filtered) {
                        val hit = merged.count { matchesFilter(it, area, year) }
                        serverFilterOk = hit * 2 >= merged.size
                    }
                    merged
                }
                filtered -> emptyList()
                else -> fetchCategoryDetail(apiUrl, cat.typeId, 3)
            }
        }
    }
    return Triple(cat.typeId, items, serverFilterOk)
}

/**
 * 这一条是否符合下发的条件（用来判断源站有没有真的筛）。
 * 字段为空时按「符合」算：有些源不返回 area/year，不能因此误判成不支持筛选。
 */
private fun matchesFilter(item: VodItem, area: String, year: String): Boolean {
    if (area.isNotBlank() && item.area.isNotBlank() && !item.area.contains(area)) return false
    if (year.isNotBlank() && item.year.isNotBlank() && item.year != year) return false
    return true
}

/**
 * 同一部片在豆瓣和采集站的名字可能差个空格、全半角、大小写。
 * 合并两份列表时用它当去重键，免得「豆瓣那张海报 + 采集站那张海报」并排出现两次。
 */
private fun titleKey(s: String): String =
    s.trim().lowercase().replace(" ", "").replace("　", "")

/**
 * 按页区间补拉某个分类（分类页滚到底时用）。
 *
 * 和 [fetchCategoryDetail] 的区别：那个固定从头拉，这个从指定页往后接，
 * 续页才不会把第一页重复拉一遍。
 */
private suspend fun fetchNavPages(
    apiUrl: String,
    cats: List<VodCategory>,
    nav: String,
    fromPage: Int,
    toPage: Int
): List<VodItem> {
    if (apiUrl.isBlank()) return emptyList()
    val catIds = orderedSubCategories(cats, nav).map { it.typeId }.distinct().take(8)
    if (catIds.isEmpty()) return emptyList()
    return coroutineScope {
        catIds.flatMap { id ->
            (fromPage..toPage).map { p ->
                async { VodApi.listDetail(apiUrl, id, p, "", "", "", timeoutSec = 5) }
            }
        }.flatMap { job -> runCatching { job.await() }.getOrDefault(emptyList()) }
            .distinctBy { it.vodId }
    }
}

/** 并发拉取某分类的详细列表；area/year/order 传空表示不限 */
private suspend fun fetchCategoryDetail(
    apiUrl: String,
    typeId: String,
    pages: Int,
    area: String = "",
    year: String = "",
    order: String = ""
): List<VodItem> = coroutineScope {
    val jobs = (1..pages).map { p ->
        async {
            VodApi.listDetail(apiUrl, typeId, p, area, year, order, timeoutSec = 5)
        }
    }
    jobs.flatMap { job -> runCatching { job.await() }.getOrDefault(emptyList()) }
        .distinctBy { it.vodId }
}

/** 毫秒转时间文本 */
private fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    val locale = java.util.Locale.US
    return if (h > 0) String.format(locale, "%d:%02d:%02d", h, m, s)
    else String.format(locale, "%02d:%02d", m, s)
}

/**
 * 音轨编码转成便于阅读的名字(用于提示"本机解码不了 xx 音轨")
 */
private fun prettyMime(mime: String?): String = when {
    mime.isNullOrBlank() -> "未知"
    mime.contains("mpeg-L1") || mime.contains("mpeg-L2") || mime == "audio/mpeg" -> "MP2"
    mime.contains("eac3") -> "E-AC-3"
    mime.contains("ac3") -> "AC-3"
    mime.contains("dts") -> "DTS"
    mime.contains("aac") -> "AAC"
    mime.contains("opus") -> "OPUS"
    else -> mime.substringAfter('/')
}

/** 自动测速：同一条结果 10 分钟内不重复测（来回滚动不反复敲服务器） */
private const val AUTO_FRESH_MS = 10 * 60 * 1000L

/** 自动测速：两个探测之间留点空隙，别把面板的上游会话占满 */
private const val AUTO_GAP_MS = 60L

/** 手动测速：一次要过几百个台，节奏比自动更保守一点 */
private const val MANUAL_GAP_MS = 120L

/**
 * 测速圆点。灰=还没测，绿=快，蓝=没量到延迟（组播 / 实际播过），琥珀=测不出，红=连不上。
 *
 * 「测不出」和「不可用」必须分开：用户实测过一整列红点、点进去却能播，那些红点全是
 * 协议层抽风（`Unexpected status line`）判出来的假警。测速只是在旁边敲一下门，
 * 敲不开不等于门后没人 —— 所以这种结果给琥珀色，文案直说「可试播」，别把人吓走。
 */
private fun speedDotColor(s: LiveSpeed?): Color = when {
    s == null -> Color(0xFF4B5563)
    s.uncertain -> Color(0xFFF59E0B)
    !s.ok -> Color(0xFFEF4444)
    // 组播源、以及「实际播过但没量到延迟」的情况给蓝点：未知，但绝不是死源
    s.latencyMs <= 0 -> Color(0xFF60A5FA)
    s.latencyMs < 600 -> Color(0xFF22C55E)
    s.latencyMs < 2000 -> Color(0xFFF59E0B)
    else -> Color(0xFFEF4444)
}

private fun speedLabel(s: LiveSpeed?): String = when {
    // 没测过的频道就是「未测速」，别再写「测速中…」骗人
    s == null -> "未测速"
    s.uncertain -> "测不出，可试播"
    !s.ok -> s.message.ifBlank { "不可用" }
    s.latencyMs <= 0 -> s.message.ifBlank { "可用" }
    s.kbps > 0 -> "${s.latencyMs}ms · ${s.kbps}KB/s"
    else -> "${s.latencyMs}ms"
}

// ===== 播放页右上角：网速 + 时间 =====

/**
 * 角标上的速率文案。入参是 **字节/秒**。
 *
 * 换算只有这一处：先除 1024 得 KB/s，再除 1024 得 MB/s。
 * 单位写成 MB/s、KB/s（原来写 M/s、K/s，和设置页、直播信息条不是一套写法，
 * 同一屏上出现「1.5M/s」和「1200KB/s」看着像两个不同的量）。
 */
private fun formatRate(bytesPerSec: Float): String {
    val kb = bytesPerSec / 1024f
    return when {
        kb >= 1024f -> String.format(Locale.US, "%.1f MB/s", kb / 1024f)
        kb >= 10f -> "${kb.toInt()} KB/s"
        else -> String.format(Locale.US, "%.1f KB/s", kb)
    }
}

/**
 * 本应用的收发字节数。
 *
 * 优先按 UID 取：同一台盒子上别的 App 的流量不该算进来（电视后台自动更新很常见，
 * 用整机总量会把「视频 1.5MB/s」显示成「8MB/s」）。部分系统上 UID 计数返回
 * UNSUPPORTED(-1)，这时退回整机计数 —— 粗一点也好过一直显示 0。
 */
private fun uidBytes(uid: Int, rx: Boolean): Long {
    val byUid = if (rx) TrafficStats.getUidRxBytes(uid) else TrafficStats.getUidTxBytes(uid)
    if (byUid >= 0) return byUid
    val total = if (rx) TrafficStats.getTotalRxBytes() else TrafficStats.getTotalTxBytes()
    return if (total >= 0) total else -1L
}

/** 滑动窗口均值：单次采样常在 0.8M / 2.1M 之间抖，直接显示看着像坏了 */
private fun pushAvg(win: MutableList<Float>, v: Float) {
    win.add(v.coerceAtLeast(0f))
    if (win.size > 3) win.removeAt(0)
}

/**
 * 画面右上角的角标：`↓1.5MB/s ↑19KB/s  11:33`。
 *
 * 两部分各自可以在「设置 → 播放」里关掉，都关了这里直接不占位。
 * 数据用 TrafficStats 的前后差值算，不需要任何权限；每 3 次采样取均值，
 * 免得数字一直在两位数里乱跳。
 */
@Composable
private fun NetTimeBadge(
    showNet: Boolean,
    showTime: Boolean,
    modifier: Modifier = Modifier
) {
    if (!showNet && !showTime) return
    var rate by remember { mutableStateOf("") }
    var clock by remember { mutableStateOf("") }

    LaunchedEffect(showNet) {
        if (!showNet) {
            rate = ""
            return@LaunchedEffect
        }
        val uid = android.os.Process.myUid()
        var lastRx = -1L
        var lastTx = -1L
        var lastAt = 0L
        val downWin = mutableListOf<Float>()
        val upWin = mutableListOf<Float>()
        while (true) {
            val rx = uidBytes(uid, true)
            val tx = uidBytes(uid, false)
            val now = android.os.SystemClock.elapsedRealtime()
            if (rx >= 0 && tx >= 0) {
                // 计数变小只可能是换了网卡 / 系统重置，这时重新起算，别算出负数
                if (lastAt > 0 && rx >= lastRx && tx >= lastTx) {
                    val dt = (now - lastAt).coerceAtLeast(1)
                    pushAvg(downWin, (rx - lastRx) * 1000f / dt)
                    pushAvg(upWin, (tx - lastTx) * 1000f / dt)
                    rate = "↓" + formatRate(downWin.average().toFloat()) +
                            "  ↑" + formatRate(upWin.average().toFloat())
                }
                lastRx = rx
                lastTx = tx
                lastAt = now
            } else {
                lastAt = 0
            }
            kotlinx.coroutines.delay(1000)
        }
    }

    LaunchedEffect(showTime) {
        if (!showTime) {
            clock = ""
            return@LaunchedEffect
        }
        val fmt = SimpleDateFormat("HH:mm", Locale.US)
        while (true) {
            val nowMs = System.currentTimeMillis()
            clock = fmt.format(Date(nowMs))
            // 睡到下一整分：分钟数一跳就更新，不用每秒刷一次
            kotlinx.coroutines.delay(60_000L - nowMs % 60_000L)
        }
    }

    val textStyle = TextStyle(
        // 白字压在亮画面上会糊成一片，加一层淡黑影拉出对比（和多数播放器一样的做法）
        shadow = androidx.compose.ui.graphics.Shadow(
            color = Color(0x99000000),
            offset = Offset(0f, 1.5f),
            blurRadius = 5f
        )
    )
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (showNet && rate.isNotEmpty()) {
            Text(rate, color = Color.White, fontSize = 14.sp, style = textStyle)
        }
        if (showTime && clock.isNotEmpty()) {
            if (showNet && rate.isNotEmpty()) Spacer(Modifier.width(12.dp))
            Text(clock, color = Color.White, fontSize = 14.sp, style = textStyle)
        }
    }
}

// ===== 显示模式 =====

/**
 * 画面比例。名字跟电视上的叫法一致，关键在「强制比例」这一档：
 *
 * ExoPlayer 的 resizeMode 只有 适应/裁剪/拉伸 三种，4:3、16:9、2.35:1 没法直接设，
 * 但 PlayerView 内部就是 AspectRatioFrameLayout，直接 setAspectRatio(比例) 让它按指定
 * 长宽比排版，再配合 FIT 就得到「上下留黑边的 4:3」这类效果。ratio=0 表示跟随片源。
 */
private data class ResizeMode(val label: String, val mode: Int, val ratio: Float = 0f)

private val RESIZE_MODES = listOf(
    ResizeMode("原始", androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ResizeMode("填充", androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ResizeMode("裁剪", androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    ResizeMode("4:3", androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT, 4f / 3f),
    ResizeMode("16:9", androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT, 16f / 9f),
    ResizeMode("2.35:1", androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT, 2.35f)
)

/** 把某一档画面比例应用到播放视图上 */
private fun applyResize(pv: PlayerView?, idx: Int) {
    val view = pv ?: return
    val m = RESIZE_MODES.getOrNull(idx) ?: return
    view.resizeMode = m.mode
    runCatching {
        (view.getChildAt(0) as androidx.media3.ui.AspectRatioFrameLayout)
            .setAspectRatio(m.ratio)
    }
}

/**
 * 从 Compose 的 Context 里找出宿主 Activity。
 * 刷新率匹配要改 Activity 的 window 属性，LocalContext 本身不一定就是 Activity
 * （主题包装一层 ContextWrapper 很常见），所以要顺着 baseContext 往上找。
 */
private fun findActivity(context: android.content.Context): android.app.Activity? {
    var c: android.content.Context? = context
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return c as? android.app.Activity
}

/**
 * 主界面
 */
@Composable
fun HomeScreen(fromBoot: Boolean = false) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sourceManager = remember { SourceManager(context) }
    val playerController = remember { com.libretv.tv.player.PlayerController(context) }
    // 片头片尾标记按影片名存，在播放页里手动标
    val skipManager = remember { SkipManager(context) }
    // 播放页要显示台标和当前节目，这里也拿一份配置
    val liveExtras = remember { LiveExtras(context) }
    // 启动页面 / 开机自启 / 上次看的频道
    val startupCfg = remember { StartupConfig(context) }
    // 家长控制：PIN / 每次可用时长 / 开关
    val parentalCfg = remember { ParentalConfig(context) }
    var epgTick by remember { mutableStateOf(0) }
    // 收藏页里解析详情用的协程作用域
    val homeScope = rememberCoroutineScope()

    // 开机自启进来的一律进直播（用户开这个开关就是为了开电视直接看台），
    // 手动打开 App 则按设置里的「启动页面」走
    val startPage = remember {
        if (fromBoot) StartupPage.LIVE else startupCfg.page
    }
    var currentTab by remember {
        mutableStateOf(if (startPage == StartupPage.HOME) "点播" else "直播")
    }
    // 点播页「推荐」那个分类按钮。公告栏按 ↓、内容区往上，都回到它
    val vodHomeFocus = remember { FocusRequester() }

    /*
     * ===== 首次进入主页：焦点默认落在「推荐」上（用户 2026-11-28 要求）=====
     *
     * 以前启动后焦点是「第一个可聚焦的东西」，实际会落到顶栏品牌胶囊 / 公告栏上，
     * 用户得先按一下 ↓ 才能进到内容区。现在冷启动直接把光标放到分类导航的「推荐」。
     *
     * 只做一次（`homeFocusDone`）：这个 effect 的 key 是 `currentTab`，
     * 从直播切回点播时不该再把用户的光标抢到推荐上。
     * 220ms 是等分类导航那一排真的挂上组合 —— 太早 requestFocus 会落空。
     *
     * 启动页是直播时不抢：那时候用户想看的是台，焦点该在频道列表那边。
     */
    var homeFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(currentTab) {
        if (homeFocusDone || currentTab != "点播") return@LaunchedEffect
        kotlinx.coroutines.delay(220)
        runCatching { vodHomeFocus.requestFocus() }
        homeFocusDone = true
    }
    // 从直播页空态点「去添加直播源」时带过去的二级页名（"live"）。用一次就清掉
    var openSettingsSection by remember { mutableStateOf<String?>(null) }
    // 点播页快照：进播放时 VodTab 会被移出组合，靠它记住「停在哪个分类」
    var vodSnapshot by remember { mutableStateOf<VodSnapshot?>(null) }
    var playingTitle by remember { mutableStateOf("") }
    var playingUrl by remember { mutableStateOf("") }

    // 播放上下文(用于保存历史)
    var playingVodId by remember { mutableStateOf("") }
    var playingVodName by remember { mutableStateOf("") }
    var playingPic by remember { mutableStateOf("") }
    var playingEpName by remember { mutableStateOf("") }
    // 详情页状态提升到这里，保证退出播放后能回到详情页
    var currentDetail by remember { mutableStateOf<VodDetail?>(null) }
    /*
     * TVBox 站的条目单独一个状态，**不塞进 currentDetail**。
     *
     * 两条详情链路行为完全不同：采集源要拿片名去二十多个站测速、自动换源；
     * TVBox 只认自己那个站，多路指的是站内线路。混用一个状态，
     * 老详情页就会拿 spider 条目去跑采集源测速（用户反馈过「点 TVBox 的片，
     * 详情里全变成资源站」）。分开存，各走各的页面。
     */
    var currentSpiderItem by remember { mutableStateOf<VodItem?>(null) }
    /*
     * 体育界面（隐藏入口）。
     *
     * 手机上点左上角「WBOX」进；电视没有触摸，这里用同样的隐藏手势：
     * 顶栏品牌胶囊按 OK 就进。VIP 已启用才放行（和手机端同一门禁）。
     *
     * 数据**只从体育订阅取**，App 里没有任何本地分类兜底（用户 2026-11-27 要求）。
     */
    var showSports by remember { mutableStateOf(false) }
    // 这次详情是从搜索页点进来的：退出去该回搜索页，不是回推荐页
    var detailFromSearch by remember { mutableStateOf(false) }
    // 回搜索页时恢复上一次的关键字和结果（搜索页一卸载 remember 全丢，回来会变空白页）
    var resumeSearch by remember { mutableStateOf(false) }
    // 是否显示独立搜索页
    var showSearch by remember { mutableStateOf(false) }
    // 是否显示播放历史页
    var showHistory by remember { mutableStateOf(false) }
    // 是否显示收藏页
    var showFavorite by remember { mutableStateOf(false) }
    // 收藏页点了片子、正在解析播放地址。这段时间必须留在收藏页，
    // 否则会先退回主页(还带一帧"加载中")、详情回来再跳过去，看着像闪了两下
    var favOpening by remember { mutableStateOf(false) }
    // 反馈：公众号二维码弹窗
    var showFeedback by remember { mutableStateOf(false) }
    // 推送页(二维码)：只从「设置 → 直播源 / 点播源」进，不放在播放和列表页
    var showPush by remember { mutableStateOf(false) }
    /*
     * 从「整页盖住首页」的页面（历史/收藏/推送/搜索/设置/直播）退回来时，把光标还给刚点的那个功能键。
     *
     * key 记住是哪个键，tick 是触发信号：同一个键连按两次也要能生效，
     * 所以不能用 key 本身当 effect 的 key。
     */
    var funcBackKey by remember { mutableStateOf("") }
    var funcBackTick by remember { mutableStateOf(0) }
    /*
     * 顶栏功能键的焦点表 —— **必须在这里声明，不能放到 L3930 那边**。
     *
     * 原因：播放页 / 收藏 / 历史 / 推送这些整页分支都会提前 `return`，
     * 而「退出后回焦到功能键」的 effect 如果写在它们下面，那一帧压根不会被组合，
     * effect 也就不会跑 —— 这就是用户 2026-11-28 反馈「有几个键退出来不回到原键」的根因。
     *
     * 现在把 requester 表和回焦 effect 都提到所有 return 之前：
     * 无论当前停在哪个整页，effect 始终挂得住，回焦才有机会执行。
     */
    val topFuncFocus = remember { mutableMapOf<String, FocusRequester>() }
    fun topFuncRequester(key: String): FocusRequester =
        topFuncFocus.getOrPut(key) { FocusRequester() }
    // 收起/展开公告是用户主动操作的，操作完光标要跟着走（收到圆钮 / 展开回长条）
    var noticeFocusTick by remember { mutableStateOf(0) }
    // 调试日志浮层
    var showDebug by remember { mutableStateOf(false) }
    // 退出确认弹窗
    var showExitConfirm by remember { mutableStateOf(false) }
    // 设置页是不是停在某个二级页（直播源/播放设置…）：那层返回键归设置自己管
    var settingsSubPage by remember { mutableStateOf(false) }
    // 家长锁：开着就弹锁屏。解没解锁只存在进程内，所以每次冷启动必然锁着
    var parentalLocked by remember {
        mutableStateOf(parentalCfg.enabled && !ParentalSession.unlocked)
    }
    // 是不是「时长用完」触发的锁：锁屏文案不一样
    var parentalTimeUp by remember { mutableStateOf(false) }

    /** 上锁：先掐掉声音（不然画面被盖住还在播），再弹锁屏。只有输对 PIN 才解得开 */
    fun lockParental(timeUp: Boolean) {
        parentalTimeUp = timeUp
        parentalLocked = true
        ParentalSession.reset()
        runCatching { playerController.player.pause() }
    }
    // 远程公告：公告栏内容 + 是否展开全文
    var notices by remember { mutableStateOf<List<Announcement>>(emptyList()) }
    var showNotice by remember { mutableStateOf(false) }
    // 重要公告：notice.json 里标了 popup 且没确认过的，启动就弹
    var popupNotice by remember { mutableStateOf<List<Announcement>>(emptyList()) }
    // 调试悬浮窗：开关持久化，在设置页改，其余页面一直挂在右上角
    val debugPrefs = remember {
        context.getSharedPreferences("libretv_play", android.content.Context.MODE_PRIVATE)
    }
    var debugFloat by remember { mutableStateOf(debugPrefs.getBoolean("debug_float", false)) }

    /*
     * 首帧上屏之后再建播放器。
     *
     * PlayerController 改成懒建了（见那边的注释）：以前它一构造就 buildPlayer()，
     * 而这里正好在首帧组合里 remember 一个 —— 解码器、FFmpeg 扩展全压在启动那一帧，
     * 电视盒子上要 2~5 秒，而这期间 windowBackground 是纯黑，看着就是「开机黑屏」。
     * 现在先让界面出来，再在空闲时把播放器备好，第一次点播放依旧是现成的。
     */
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { playerController.player }
    }

    // 上次关 App 时悬浮窗是开着的，重启后接着记录，不然面板里一片空白
    LaunchedEffect(Unit) { if (debugFloat) DebugLog.enable() }

    // 启动先拿本地缓存把公告栏显示出来，再强制拉一次最新的（改完公告重开 App 就能看到）；
    // 之后每 30 分钟刷一次
    LaunchedEffect(Unit) {
        notices = withContext(Dispatchers.IO) { AnnouncementStore.loadCached(context) }
        notices = AnnouncementStore.refresh(context, force = true)
        while (true) {
            kotlinx.coroutines.delay(30 * 60 * 1000L)
            notices = AnnouncementStore.refresh(context)
        }
    }

    // 公告列表一变就重算要弹哪几条：启动缓存、启动强刷、30 分钟轮询三处都走这里，
    // 所以运行中发了新公告，最多 30 分钟也会弹出来，不用等重启
    LaunchedEffect(notices) {
        val pending = withContext(Dispatchers.IO) {
            AnnouncementStore.pendingPopups(context, notices)
        }
        // 排查「为什么没弹」就看这一行：公告共几条、其中要弹的几条
        DebugLog.log("公告：共 ${notices.size} 条，待弹 ${pending.size} 条")
        popupNotice = pending
    }

    // 点「我知道了」（或按返回）：这次弹的几条一起记账，下次不再弹
    val onPopupsAcked: () -> Unit = {
        val done = popupNotice
        if (done.isNotEmpty()) {
            AnnouncementStore.markAcked(context, done.map { it.ackKey })
            popupNotice = emptyList()
        }
    }

    // ===== 冷启动自动更新直播源 =====
    // 直播源站的频道经常增删，10 分钟的缓存顶不住「关掉再打开」这种用法。
    // 每次启动都强刷一遍当前生效的那个源，拉完给一句提示：成功说频道数，失败说清楚。
    // 直播页那边的首屏加载会命中刚写进缓存的这份，不会重复发请求（LiveSourceLoader 里做了并发合并）。
    LaunchedEffect(Unit) {
        val sources = sourceManager.getLiveSources()
        if (sources.isEmpty()) return@LaunchedEffect
        val url = sourceManager.getActiveLiveUrl()
            .takeIf { it.isNotBlank() && it in sources } ?: sources.first()
        val loaded = withContext(Dispatchers.IO) { LiveSourceLoader.load(url, force = true) }
        val text = loaded.text
        val msg = when {
            text.isNullOrBlank() -> "直播源暂时拉不到，稍后可在直播页点重试"
            loaded.stale -> "直播源更新失败，先用上次的频道列表"
            else -> {
                val count = withContext(Dispatchers.Default) { M3uParser.parse(text).size }
                if (count > 0) "直播源已更新 · 共 $count 个频道" else "直播源已更新，但没解析到频道"
            }
        }
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // 台标地址记忆要落盘：尽早挂上 applicationContext，
    // 之后每个台第一次试出能用的镜像就记一次，下次开机直接用，不用再挨个试镜像
    LaunchedEffect(Unit) { LogoMemory.attach(context) }

    /*
     * 启动时把点播首页先拉好。
     *
     * 开机自启（或「启动页面」设成直播）时，点播页从头到尾没被组合过。
     * 用户从直播返回主页那一刻，它才第一次去拉分类 + 片单（还要等豆瓣榜单），
     * 那几秒空屏就是「黑屏」。这里后台先拉一份放进 HomePrefetch，
     * VodTab 首次进入直接取用，立刻就有片可看。
     */
    LaunchedEffect(Unit) {
        if (startPage == StartupPage.HOME) return@LaunchedEffect
        val sources = sourceManager.getVodSources()
        if (sources.isEmpty()) return@LaunchedEffect
        // 让直播起播先跑：开机那几秒带宽和连接都紧，首页片单晚一点拉不影响任何人
        kotlinx.coroutines.delay(1_500)
        // 跟 VodTab 一样的选源思路：记住的那个 → 暴风 → 第一个
        val savedApi = sourceManager.getBestVodApi()
        val api = sources.firstOrNull { it.apiUrl == savedApi }?.apiUrl
            ?: sources.firstOrNull {
                it.name.contains("暴风") || it.apiUrl.contains("bfzyapi")
            }?.apiUrl
            ?: sources.first().apiUrl
        val (cats, rec) = withContext(Dispatchers.IO) {
            coroutineScope {
                val catJob = async { VodApi.categories(api, timeoutSec = 6) }
                val recJob = async { buildRecommend(api) }
                catJob.await() to recJob.await()
            }
        }
        if (rec.isNotEmpty()) {
            HomePrefetch.save(api, cats, rec)
            DebugLog.log("点播首页已预热：分类 ${cats.size} 个，推荐 ${rec.size} 部")
        }
    }

    // ===== 家长控制：计时 =====
    // 只累计"真正在看"的时间：上锁时不累计，App 退到后台(HOME)也不累计。
    // 每 10 秒结一次账，够用又不会太耗电；delta 封顶 120 秒，防的是休眠/被冻住后一次补上几分钟。
    val appLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        var last = System.currentTimeMillis()
        while (true) {
            kotlinx.coroutines.delay(10_000)
            val now = System.currentTimeMillis()
            val delta = (now - last).coerceIn(0L, 120_000L)
            last = now
            if (!parentalCfg.enabled) {
                ParentalSession.usedMs = 0
                // 在手机网页上把家长控制关掉了：锁屏也要跟着放开，
                // 不然这边一直被关在锁屏里，等于把自己锁在门外
                if (parentalLocked) {
                    ParentalSession.onUnlocked()
                    parentalTimeUp = false
                    parentalLocked = false
                }
                continue
            }
            if (parentalLocked) continue
            if (!appLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) continue
            ParentalSession.usedMs += delta
            val limit = parentalCfg.limitMinutes
            if (limit > 0 && ParentalSession.usedMs >= limit * 60_000L) {
                lockParental(true)
            }
        }
    }

    // ===== 直播播放态 =====
    // 当前是否在播直播(决定 OK 键弹频道列表、左右键换台)
    var playingIsLive by remember { mutableStateOf(false) }
    // 本次播放的频道列表(已按分组过滤、同台多源已归并)与当前序号
    var liveList by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    // 台名 -> 该台的全部线路；左右键在当前台的线路间切换
    var liveLines by remember { mutableStateOf<Map<String, List<LiveChannel>>>(emptyMap()) }
    var liveIdx by remember { mutableStateOf(0) }
    // 当前播的是这个台的第几条线路
    var liveLineIdx by remember { mutableStateOf(0) }
    // 直播自动换线的运行时状态。放在主体作用域：换台 / 选线路 / 看门狗都要读写它。
    // 故意不做 Compose state —— 看门狗每秒写，做成状态会让整个播放页每秒重组。
    val tvLiveGuard = remember { TvLiveGuard() }
    // 播放页的频道列表浮层与光标
    var showChannelList by remember { mutableStateOf(false) }
    var channelCursor by remember { mutableStateOf(0) }
    // 全天节目单页面；guideChannelIndex 是打开时默认停在哪个台
    var showEpgGuide by remember { mutableStateOf(false) }
    var guideChannelIndex by remember { mutableStateOf(0) }
    // 进入直播页后是否要自动起播(返回后不再自动播，避免死循环)。
    // 只有「以前看过台」才续播上次那个；一次都没看过就停在频道列表自己挑，
    // 首次添加源不该一进来就被推进某个频道。
    var liveAutoStart by remember {
        mutableStateOf(startPage != StartupPage.LIVE_LIST && startupCfg.lastChannelUrl.isNotBlank())
    }
    var liveAutoChannelUrl by remember { mutableStateOf(startupCfg.lastChannelUrl) }
    var liveAutoChannelName by remember { mutableStateOf(startupCfg.lastChannelName) }

    /** 进直播页：看过台就续播上次那个，没看过就只打开频道列表 */
    fun enterLive() {
        val url = startupCfg.lastChannelUrl
        liveAutoChannelUrl = url
        liveAutoChannelName = startupCfg.lastChannelName
        liveAutoStart = url.isNotBlank()
        currentTab = "直播"
    }
    // 直播频道列表缓存：LiveTab 切走再切回时直接读它，不再重新走网络加载，
    // 否则源站慢的话每次进直播都「加载中」卡半天
    var liveChannelsCache by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var liveChannelsCacheUrl by remember { mutableStateOf("") }

    // 直播时每分钟刷新一次当前节目（节目会换，不能一直显示开播那一档）
    LaunchedEffect(playingIsLive, playingTitle) {
        if (!playingIsLive || playingTitle.isBlank()) return@LaunchedEffect
        // 从历史/推送直接进播放页时，EPG 可能还没加载过
        if (!EpgStore.isLoaded && liveExtras.epgEnabled) {
            withContext(Dispatchers.IO) { EpgStore.load(context, liveExtras.epgUrl) }
        }
        epgTick++
        while (true) {
            kotlinx.coroutines.delay(60_000)
            epgTick++
        }
    }

    // 直播一开播就在后台把当前这台附近的台标拉进缓存。
    //
    // 开机自启是直接进播放页的：频道列表根本没被画过，那边负责预热台标的
    // LaunchedEffect 一次都没跑过，所以播放页的台标一直是空的 ——
    // 用户得退出播放、回到列表让它预热一遍，再进来才有图。
    // 这里在起播时自己拉一遍（当前台前后各几台，换台也够用）。
    LaunchedEffect(playingIsLive, playingTitle, liveList.size) {
        if (!playingIsLive || liveList.isEmpty()) return@LaunchedEffect
        val center = liveIdx.coerceIn(0, liveList.lastIndex)
        val from = (center - 6).coerceAtLeast(0)
        val to = (center + 12).coerceAtMost(liveList.size)
        val names = liveList.subList(from, to).map { it.name }.distinct()
        kotlinx.coroutines.delay(600)
        prefetchLogos(context, liveExtras, names)
    }

    // 手机网页推过来的搜索词，配一个自增 id 保证重复推同一个词也能再次触发
    var pushSearchKeyword by remember { mutableStateOf("") }
    var pushSearchReq by remember { mutableStateOf(0) }
    val historyManager = remember { HistoryManager(context) }
    val favoriteManager = remember { FavoriteManager(context) }
    // 收藏状态变化时用它触发重组（SharedPreferences 本身不是 Compose 状态）
    var favVersion by remember { mutableStateOf(0) }

    // ===== 手机网页推过来的指令：打开详情 / 打开搜索 =====
    LaunchedEffect(Unit) {
        PushBridge.commands.collect { cmd ->
            when (cmd) {
                is PushCommand.OpenDetail -> {
                    val d = withContext(Dispatchers.IO) { VodApi.detail(cmd.apiUrl, cmd.vodId) }
                    if (d != null) {
                        currentTab = "点播"
                        showSearch = false
                        showHistory = false
                        showPush = false
                        detailFromSearch = false
                        currentDetail = d
                    }
                }
                is PushCommand.OpenSearch -> {
                    currentTab = "点播"
                    showHistory = false
                    showPush = false
                    pushSearchKeyword = cmd.keyword
                    pushSearchReq++
                    showSearch = true
                }
                // 数据刷新由直播页/点播页各自监听；这里只负责给用户一个「收到了」的反馈。
                // 以前直播源推送成功是静默的，用户在手机点了半天不知道电视机这边收没收到。
                is PushCommand.ReloadSources -> {
                    val msg = when {
                        cmd.liveChanged && cmd.vodChanged -> "直播源、点播源已更新"
                        cmd.liveChanged -> "直播源已更新"
                        cmd.vodChanged -> "点播源已更新"
                        else -> ""
                    }
                    if (msg.isNotEmpty()) {
                        android.widget.Toast.makeText(
                            context, msg, android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                // 台标 / 节目单的实际刷新在各页面自己监听，这里只给个「收到了」的提示
                is PushCommand.ExtrasChanged -> {
                    android.widget.Toast.makeText(
                        context, "台标 / 节目单配置已更新", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    /** 保存当前播放进度到历史 */
    fun saveCurrentHistory() {
        if (playingVodName.isBlank() || playingUrl.isBlank()) return
        val p = playerController.player
        val pos = p.currentPosition.coerceAtLeast(0)
        val dur = p.duration
        historyManager.save(
            PlayHistory(
                vodId = playingVodId,
                name = playingVodName,
                pic = playingPic,
                episodeName = playingEpName,
                episodeUrl = playingUrl,
                positionMs = pos,
                durationMs = if (dur > 0) dur else 0,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /**
     * 记住「光标是从哪个功能键进去的」，返回首页时把光标放回那个键上。
     *
     * 以前只有设置/直播这两条路靠 VodTab 重建时的那次 requestFocus 兜，
     * 历史/收藏/推送这些「提前 return 的整页」回来时并不一定落在原处，
     * 用户从「设置」退出来还得一路按回去找「设置」。现在统一由宿主接管。
     */
    fun markFuncBack(key: String) {
        funcBackKey = key
        funcBackTick++
    }

    /**
     * 回「首页 · 推荐」。
     *
     * 设置页按返回、以及以后任何「回首页」的入口都走这里：
     * 清掉详情 / 搜索这类子页，并把点播页快照改成「推荐」—— VodTab 从组合里消失过，
     * 回来时是按快照还原的，不把 nav 改成推荐，它还停在原来那个分类上。
     * 快照里推荐列表是空的（极少见，比如上次一个都没拉到）就直接丢掉快照重新加载，
     * 不然会出现「回到推荐页却一片空白」。
     *
     * @param focusKey 回到首页后光标要落回哪个功能键（空 = 不指定，还回「推荐」）
     */
    fun backToHomeRecommend(focusKey: String = "") {
        val snap = vodSnapshot
        vodSnapshot = when {
            snap == null || snap.recommend.isEmpty() -> null
            else -> snap.copy(nav = "推荐", typeId = "")
        }
        // 回首页推荐也是离开详情，这部片的测速结果一起清掉
        currentDetail?.let { VodProbeCache.clear(it.name) }
        currentDetail = null
        currentSpiderItem = null
        showSearch = false
        resumeSearch = false
        detailFromSearch = false
        currentTab = "点播"
        if (focusKey.isNotBlank()) markFuncBack(focusKey)
    }

    /**
     * 打开收藏的影片。
     *
     * 以前是把 vodId 丢给 VodTab 去加载，于是必须先关掉收藏页 → 主页接管(还会显示"加载中")
     * → 详情回来再切过去，用户看到的就是「先跳主页、再跳详情」。
     * 现在在收藏页里就把详情取回来，取到了再一次性切过去，中间不经过主页列表。
     */
    fun openFavorite(f: Favorite) {
        if (favOpening) return
        favOpening = true
        homeScope.launch {
            val best = sourceManager.getBestVodApi()
            // 兜 7 秒：收藏源失效时最多等这么久，不能一直转圈
            val d = kotlinx.coroutines.withTimeoutOrNull(7_000) {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        // 优先用收藏时那个源：vodId 是各站自己的编号，换个站按 id 查会串到别的片。
                        // 但它失效时不要再串行等它超时再换源 —— 备用源同时问、谁先给结果用谁。
                        // 以前这里是串行的，收藏源挂掉时进详情要 10 秒以上。
                        val primary = async {
                            f.sourceApi.takeIf { it.isNotBlank() }
                                ?.let { VodApi.detail(it, f.vodId) }
                        }
                        val apis = listOf(f.sourceApi, best).filter { it.isNotBlank() }.distinct()
                        val fallback = async {
                            var found: VodDetail? = null
                            for (api in apis) {
                                found = VodApi.detailByName(api, f.name)
                                if (found != null) break
                            }
                            found
                        }
                        val first = primary.await()
                        if (first != null) {
                            // 主源拿到了，备用搜索立刻停掉，别继续占带宽
                            fallback.cancel()
                            first
                        } else {
                            fallback.await()
                        }
                    }
                }
            }

            favOpening = false
            if (d != null) {
                // 先把详情立起来，再收起收藏页：这一帧切过去直接就是详情页
                currentTab = "点播"
                detailFromSearch = false
                currentDetail = d
                showFavorite = false
            } else {
                android.widget.Toast.makeText(
                    context,
                    "没找到「${f.name}」的播放源，这个源可能已经失效",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            playerController.release()
            // 推送服务是 App 级常驻的，退出时必须显式释放，否则端口会一直占着
            PushServer.stopShared()
        }
    }

    // 播放中的返回键放在播放页内部处理：那边才知道「功能栏是不是展开的」，
    // 展开时按返回只收功能栏，收起后才退出播放（见下方 if (playingUrl.isNotEmpty()) 块）

    // 播放中每15秒自动保存一次进度
    LaunchedEffect(playingUrl) {
        if (playingUrl.isNotEmpty()) {
            while (true) {
                kotlinx.coroutines.delay(15_000)
                saveCurrentHistory()
            }
        }
    }

    /*
     * ===== 从整页退出后，光标还给刚点的那个功能键 =====
     *
     * ## 为什么放在这个位置（用户 2026-11-28 反馈「有几个键退出来不回到原键」）
     *
     * 下面紧跟的 `playingUrl` 分支以及收藏 / 历史 / 推送 / 搜赛等分支都会提前 `return`。
     * 这条 effect 以前写在它们**之后**（L3900+），于是那些页面存在期间这一帧根本不组合，
     * effect 挂不上，`markFuncBack` 改了变量也没人消费 —— 表现就是「按返回后焦点乱跑」。
     *
     * 现在提到所有 return 之前：无论停在哪个整页，effect 始终在组合里，回焦才有机会跑。
     *
     * ## 为什么重试 6 次
     *
     * 220ms 只是「大致够」，而顶栏要重新挂 `BrandTitle` + 公告栏 + 7 个 `FuncButton`，
     * 低端盒子上首帧可能更慢。一次失败就放弃的话，用户看到的就是「有时生效有时不生效」。
     * 这里最多试 6 次（约 1.3 秒），拿到焦点就退出，拿不到也无害。
     *
     * 注意：**不能把 `funcBackKey` 塞进 effect 的 key** —— 连按两次同一个键时 key 不变，
     * effect 不会重启。用 tick 当信号才能保证每次都触发。
     */
    LaunchedEffect(funcBackTick) {
        if (funcBackTick == 0) return@LaunchedEffect
        val key = funcBackKey
        if (key.isBlank()) return@LaunchedEffect
        repeat(6) { attempt ->
            kotlinx.coroutines.delay(if (attempt == 0) 220 else 180)
            val ok = runCatching { topFuncRequester(key).requestFocus() }.isSuccess
            if (ok) {
                DebugLog.log("回焦", "功能键「$key」已聚焦（第 ${attempt + 1} 次尝试）")
                return@LaunchedEffect
            }
        }
        DebugLog.log("回焦", "功能键「$key」6 次都没拿到焦点")
    }

    // ===== 全屏播放(进度条 + 快进快退，OK键显示控制条，返回键退出) =====
    if (playingUrl.isNotEmpty()) {
        val player = playerController.player
        val playerFocus = remember { FocusRequester() }
        // 点播开播就亮功能栏；直播开播亮的是底部信息条，功能栏用菜单键调出来
        var showControls by remember { mutableStateOf(!playingIsLive) }
        var position by remember { mutableStateOf(0L) }
        var duration by remember { mutableStateOf(0L) }
        var isPlaying by remember { mutableStateOf(true) }
        var buffering by remember { mutableStateOf(false) }
        // 每次按键自增，用于重置控制条自动隐藏计时
        var interactTick by remember { mutableStateOf(0) }
        // 焦点是否停在控制条的按钮上。是的话左右键要交给焦点系统挪位置，
        // 不能再被根节点的 onKeyEvent 吃掉拿去快进快退（以前就是这个原因，
        // 只能停在「标记片头」，右边几个按钮永远按不到）
        //
        // key 必须是 playingUrl：这个标记是「焦点在哪」的快照，换集后控制条是全新的，
        // 旧值留着会让返回键以为焦点还在栏上 —— 于是第一次按返回只是「收一个看不见的栏」，
        // 画面上什么都没发生，用户感受就是「按返回没反应」。
        var controlsFocused by remember(playingUrl) { mutableStateOf(false) }
        var engineHint by remember { mutableStateOf("") }
        // 视频视图代次：解码把 Surface 搞坏时，靠改这个值让 PlayerView 整个重建
        var surfaceGen by remember(playingUrl) { mutableStateOf(0) }
        // 当前影片的片段跳过设置（按片名记）：片头跳多少秒 / 片尾剩多少秒接下一集
        var skipMark by remember(playingVodName) { mutableStateOf(skipManager.get(playingVodName)) }
        // 点播功能栏从左到右的焦点：上一集、下一集、重播、倍速、显示、解码、片头、片尾。
        // 和直播那排一样自己排邻居：这一排是自适应宽度，焦点系统按位置找右边那个经常失败，
        // 焦点一掉回画面，左键就被根节点当成快退。
        val vodBarFocus = remember { List(8) { FocusRequester() } }
        // 直播功能栏从左到右的焦点：频道列表、节目单、线路、直播源、显示、解码。
        // 必须自己排好左右邻居。这一排是自适应宽度，焦点系统按位置找下一个时
        // 经常找不到右边那个，焦点就掉回画面，右键被当成切线路。
        val liveBarFocus = remember { List(6) { FocusRequester() } }
        // 直播按键绑定：在「设置 → 播放 → 控制」里改，开播时读一次
        val keyConfig = remember { KeyConfig(context) }
        val keyUpAct = remember { keyConfig.get(KeyConfig.KEY_UP) }
        val keyDownAct = remember { keyConfig.get(KeyConfig.KEY_DOWN) }
        val keyLeftAct = remember { keyConfig.get(KeyConfig.KEY_LEFT) }
        val keyRightAct = remember { keyConfig.get(KeyConfig.KEY_RIGHT) }
        val keyOkAct = remember { keyConfig.get(KeyConfig.KEY_CENTER) }
        val keyMenuAct = remember { keyConfig.get(KeyConfig.KEY_MENU) }
        val playScope = rememberCoroutineScope()

        // 「功能栏是不是按 ↓ 调出来的」：只有这个状态下按返回才先收栏、不退出播放。
        // 换集时复位，避免新一集继承上一集的展开状态。
        var controlBarExpanded by remember(playingUrl) { mutableStateOf(false) }
        // 焦点停在哪个「可调时间的按钮」上：0=没停、1=片头、2=片尾。
        // 停在片头/片尾时 ↑/↓ 用来增减秒数，不能拿去回画面或挪焦点。
        var skipBtnFocused by remember(playingUrl) { mutableStateOf(0) }
        // 当前打开的是哪个选项面板：speed / resize / decode / line / source。
        // 放在 BackHandler 之前声明，返回键要先判断「面板开着」。
        var optionPanel by remember(playingUrl) { mutableStateOf<String?>(null) }
        // 进台 / 换台时底部弹出的频道信息条，6 秒后自动收。
        // 这里不按 playingUrl 重置：换台时刚设成 true，一重置就被抹掉了。
        var showChannelInfo by remember { mutableStateOf(false) }
        var infoTick by remember { mutableStateOf(0) }
        // 当前码率（KB/s），从视频轨声明的 bitrate 算，直播信息条上显示
        var liveBitrate by remember { mutableStateOf(0) }

        // ===== 长按左右键自由拖动进度条 =====
        // 按下先给出「±10 秒」的目标点，松手落地 —— 所以单击仍然等于原来的快进 10 秒；
        // 一直按住就进入连续推进，越按越久越快，拖动期间进度条显示 scrubTarget 而不是真实位置。
        // 为什么拖动期间不真的 seek：点播源基本是 m3u8 网络流，每次 seek 都要重新对齐关键帧、
        // 重新拉分片，按住 3 秒触发几十次 seek 会一路黑屏缓冲。松手才 seek 一次最稳。
        var scrubActive by remember { mutableStateOf(false) }
        var scrubTarget by remember { mutableStateOf(0L) }
        // 拖动方向：1=往后，-1=往前。UI 上靠它显示 ▶▶ / ◀◀
        var scrubDir by remember { mutableStateOf(1) }
        // 最后一次推进的时刻：万一松手事件被系统吞了（长按被别的键打断、焦点跳走），
        // 轮询里靠它兜底落地，否则进度条会永远停在目标点不动
        var scrubLastAt by remember { mutableStateOf(0L) }
        // 用数组装 Job 而不是 State：协程句柄变化不该触发重组
        val scrubJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
        // 拖到片尾区间落地时不自动接下一集：用户是想看结尾，不是想跳集。
        // 只影响这一次，正常播放到片尾照样跳。
        var outroSuppressed by remember(playingUrl) { mutableStateOf(false) }
        // 上一次拖动落地的时刻/目标点。ExoPlayer 的 seekTo 是异步的，
        // 紧接着再按一下时 currentPosition 往往还没跟上，用它当基准才不会「连按两下只跳一次」
        var lastLandAt by remember { mutableStateOf(0L) }
        var lastLandTarget by remember { mutableStateOf(-1L) }

        /**
         * 拖动速度：按住越久越快，单位「每秒推进多少秒」。
         *
         * 原来 20/70/220/550/1100 那套是给「快速找位置」用的，触发预览 seek 之后
         * 550x 以上每 0.55 秒就要跳好几分钟，画面直接乱闪、每次都重新缓冲。
         * 压到 15/40/100/260/600：长按 2 秒约走 1 分钟、5 秒约走 16 分钟、
         * 8 秒左右一集到底 —— 既能看清画面在往前扫，也够快。
         */
        fun scrubSpeedPerSec(heldMs: Long): Long = when {
            heldMs < 700L -> 15L
            heldMs < 1600L -> 40L
            heldMs < 3200L -> 100L
            heldMs < 5000L -> 260L
            else -> 600L
        }

        /** 按下左/右键：先给一跳 10 秒，380ms 后还没松手就开始连续推进 */
        fun beginScrub(dir: Int) {
            val max = if (duration > 0) duration else Long.MAX_VALUE
            val now = System.currentTimeMillis()
            // 800ms 内刚落地过就以那次的目标点为基准：seekTo 还没生效时
            // currentPosition 是旧值，不用它兜底连按会「按两下只跳一次」
            val base = if (now - lastLandAt < 800L && lastLandTarget >= 0L) {
                lastLandTarget
            } else {
                playerController.player.currentPosition.coerceAtLeast(0)
            }
            scrubTarget = (base + dir * 10_000L).coerceIn(0L, max)
            // 又拖回片尾之前：把「播到片尾自动接下一集」恢复回来
            val outroAtNow = if (duration > 0) skipMark.outroTriggerMs(duration) else 0L
            if (outroSuppressed && (outroAtNow <= 0L || scrubTarget < outroAtNow)) {
                outroSuppressed = false
            }
            scrubLastAt = System.currentTimeMillis()
            scrubActive = true
            scrubDir = dir
            scrubJob[0]?.cancel()
            scrubJob[0] = playScope.launch {
                // 单击窗口：这段时间内松手，目标点就停在 ±10 秒处，等价原来的行为
                kotlinx.coroutines.delay(380)
                val pressAt = System.currentTimeMillis() - 380L
                var lastAt = System.currentTimeMillis()
                // 画面跟随用：上一次真的 seek 的时刻与落点。
                // 光让进度条数字往前跳、画面一动不动，看着就像「长按没反应」，
                // 所以按住期间要隔一小段把画面也挪过去。
                var previewAt = System.currentTimeMillis()
                var previewPos = scrubTarget
                while (true) {
                    kotlinx.coroutines.delay(80)
                    val now = System.currentTimeMillis()
                    val limit = if (duration > 0) duration else Long.MAX_VALUE
                    // 时间戳要一直刷。以前顶到片头/片尾就 awaitCancellation()，
                    // 松手事件再被系统吞掉，1.5 秒兜底会直接把「按住不放」当成松手落地。
                    scrubLastAt = now
                    if (scrubTarget <= 0L || (limit != Long.MAX_VALUE && scrubTarget >= limit)) {
                        lastAt = now
                        continue
                    }
                    val speed = scrubSpeedPerSec(now - pressAt)
                    // speed 是「每秒推进多少毫秒」，所以 (now-lastAt) * speed 直接就是毫秒增量
                    val delta = (now - lastAt) * speed
                    lastAt = now
                    val next = (scrubTarget + dir * delta).coerceIn(0L, limit)
                    scrubTarget = next
                    // 节流：至少隔 550ms、且目标点已经挪开 3 秒以上才挪画面。
                    // 点播源基本都是 m3u8，每 seek 一次都要重新对齐关键帧、重拉分片，
                    // 按 80ms 的节奏 seek 会一路黑屏缓冲，比不动还难看。
                    val moved = if (next > previewPos) next - previewPos else previewPos - next
                    if (now - previewAt >= 550L && moved >= 3_000L) {
                        val p = playerController.player
                        // 上一跳还没缓冲完就别再插一次 seek，否则会一直卡在缓冲中
                        if (p.playbackState != androidx.media3.common.Player.STATE_BUFFERING) {
                            previewAt = now
                            previewPos = next
                            runCatching { p.seekTo(next) }
                        }
                    }
                }
            }
        }

        /** 松手：把拖动目标点真正 seek 过去，返回是否消费了这个事件 */
        fun endScrub(): Boolean {
            if (!scrubActive) return false
            scrubJob[0]?.cancel()
            scrubJob[0] = null
            val max = if (duration > 0) duration else Long.MAX_VALUE
            val to = scrubTarget.coerceIn(0L, max)
            scrubActive = false
            // 拖到了片尾区间：这一集别再自动接下一集，否则一松手就被弹走
            val outroAt = if (duration > 0) skipMark.outroTriggerMs(duration) else 0L
            if (outroAt > 0 && to >= outroAt) outroSuppressed = true
            val p = playerController.player
            val cur = runCatching { p.currentPosition }.getOrDefault(0L)
            val gap = if (cur > to) cur - to else to - cur
            // 长按期间画面已经跟到目标点附近了，就别再 seek 一次 ——
            // 每多一次 seek 就是一次重新缓冲，松手后反而要黑屏等
            if (gap > 1_200L) p.seekTo(to)
            // 同步缓存的播放位置，进度条不会先弹回去再回来
            position = to
            lastLandAt = System.currentTimeMillis()
            lastLandTarget = to
            showControls = true
            return true
        }

        /** 收起功能栏并把焦点送回画面（返回键、OK 保存后用） */
        fun closeControlBar() {
            controlBarExpanded = false
            controlsFocused = false
            skipBtnFocused = 0
            showControls = false
            runCatching { playerFocus.requestFocus() }
        }

        /** 关掉选项面板并把焦点送回功能栏，方便接着挑下一项 */
        fun closeOptionPanel() {
            optionPanel = null
            playScope.launch {
                kotlinx.coroutines.delay(60)
                runCatching {
                    if (playingIsLive) liveBarFocus[0].requestFocus() else vodBarFocus[0].requestFocus()
                }.onSuccess { controlsFocused = true }
            }
        }

        /**
         * 真正退出播放、回到上一层。
         *
         * 每一步都单独兜住异常：这里以前是「先 saveCurrentHistory() 再清 playingUrl」，
         * 而 saveCurrentHistory 会去读 player 的 currentPosition/duration —— 万一这个
         * 播放器实例已经被释放（解码异常重建、系统回收），那一句会抛
         * IllegalStateException，后面的 playingUrl = "" 就跟着一起被跳过。
         * 表现出来就是「按返回毫无反应、退不出去」，而且日志里干干净净什么都不报。
         */
        fun exitPlayback(reason: String, saveHistory: Boolean = true) {
            DebugLog.log("退出播放（$reason）")
            if (saveHistory) {
                runCatching { saveCurrentHistory() }
                    .onFailure { DebugLog.log("退出播放时存进度失败：${it.message}") }
            }
            runCatching { playerController.stop() }
                .onFailure { DebugLog.log("退出播放时停播放器失败：${it.message}") }
            // 下面这几行是「真正让它退出去」的部分，必须无条件执行
            optionPanel = null
            showChannelList = false
            showEpgGuide = false
            controlBarExpanded = false
            controlsFocused = false
            showControls = false
            playingUrl = ""
            playingTitle = ""
            playingIsLive = false
        }

        /**
         * 播放页返回键的唯一入口。
         *
         * 顺序：选项面板 > 节目单 > 频道列表 > **看得见的功能栏** > 退出播放。
         *
         * 收功能栏这一层必须带上 showControls：只有栏真的画在屏幕上，收栏才算一次可见的
         * 反馈。以前这里是 `controlBarExpanded || controlsFocused`，焦点标记一旦残留成 true，
         * 栏又早就自动隐藏了，按返回就只是把两个看不见的变量改回 false —— 画面毫无变化，
         * 用户只能再按一次才退出，就是「按返回没反应」的来源。
         */
        fun handlePlayBack() {
            DebugLog.log(
                "播放页返回：panel=$optionPanel epg=$showEpgGuide list=$showChannelList " +
                        "bar=$controlBarExpanded focused=$controlsFocused show=$showControls"
            )
            // 正在拖进度条：先把这次拖动落地（松手的那一下本来就该落在 seek 上），
            // 这一下返回只当「结束拖动」，不退出播放
            if (scrubActive) {
                endScrub()
                return
            }
            when {
                optionPanel != null -> closeOptionPanel()
                showEpgGuide -> {
                    showEpgGuide = false
                    runCatching { playerFocus.requestFocus() }
                }
                playingIsLive && showChannelList -> {
                    showChannelList = false
                    // 浮层是焦点持有者，收起来后要把焦点还给画面，否则方向键全哑
                    runCatching { playerFocus.requestFocus() }
                }
                showControls && (controlBarExpanded || controlsFocused) -> closeControlBar()
                else -> exitPlayback("返回键")
            }
        }

        // 返回键兜底通道：走 Activity 的 OnBackPressedDispatcher。
        // 主通道是画面 Box 上的 onPreviewKeyEvent（见下面播放视图那块），焦点在 Compose 里
        // 就一定能收到；这里接的是「焦点跑到 AndroidView 里、preview 收不到」的情况。
        // 两条路都调同一个 handlePlayBack()，谁先处理谁吃掉事件，不会退两层。
        BackHandler { handlePlayBack() }

        /** 把焦点送进功能栏：点播和直播都进最左边那颗，不进「片头」 */
        fun focusControlBar() {
            showControls = true
            controlBarExpanded = true
            playScope.launch {
                kotlinx.coroutines.delay(60)
                // 焦点真的落到按钮上才切标记，否则会卡在「方向键既不换台也不挪焦点」
                runCatching {
                    if (playingIsLive) liveBarFocus[0].requestFocus() else vodBarFocus[0].requestFocus()
                }.onSuccess { controlsFocused = true }
            }
        }

        /** 功能栏第 index 个按钮：左右只在这一排里走，走不动就停住，不把焦点交回画面 */
        fun barModifier(requesters: List<FocusRequester>, index: Int): Modifier {
            val prev = requesters.getOrNull(index - 1)
            val next = requesters.getOrNull(index + 1)
            return Modifier
                .focusRequester(requesters[index])
                .focusProperties {
                    if (prev != null) left = prev
                    if (next != null) right = next
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.DirectionLeft -> {
                            // 功能栏里的按键是自己 preview 吃掉的，走不到画面那层的
                            // onKeyEvent，所以这里必须手动重置「无操作计时」——
                            // 否则用户在栏里左右选，5 秒一到栏还是会被收走。
                            interactTick++
                            if (prev != null) runCatching { prev.requestFocus() }
                            true
                        }
                        Key.DirectionRight -> {
                            interactTick++
                            if (next != null) runCatching { next.requestFocus() }
                            true
                        }
                        else -> false
                    }
                }
        }

        /** 功能栏里的「上一集 / 下一集」：切集前先存当前集进度，切完收起功能栏 */
        fun playAdjacentEpisode(delta: Int) {
            val detail = currentDetail ?: return
            val eps = detail.playUrls.keys.toList()
            val idx = eps.indexOf(playingEpName)
            val target = idx + delta
            if (idx < 0 || target !in eps.indices) {
                android.widget.Toast.makeText(
                    context,
                    if (delta < 0) "已经是第一集" else "已经是最后一集",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return
            }
            val ep = eps[target]
            val url = detail.playUrls[ep].orEmpty()
            if (url.isBlank()) return
            saveCurrentHistory()
            playingEpName = ep
            playingTitle = "${detail.name} $ep"
            playingUrl = url
            playerController.play(url, startMs = skipMark.introStartMs)
            closeControlBar()
            android.widget.Toast.makeText(context, "正在播 $ep", android.widget.Toast.LENGTH_SHORT).show()
        }

        /**
         * 直播自动换线：一条线路挂了就自动试下一条。
         *
         * 电视端以前只有「左右键手动换源」——播放器放弃这一路时只把错误显示在屏幕上，
         * 用户得自己发现没画面、再按左右键。手机端 2.7.3 已经做成自动换，
         * 这里接上同一套策略（超时 / 无首帧 / 卡住都算，见下面的看门狗）。
         */
        fun autoNextLiveLine(reason: String) {
            val cur = liveList.getOrNull(liveIdx) ?: return
            val lines = liveLines[cur.name].orEmpty()
            val curUrl = lines.getOrNull(liveLineIdx)?.url.orEmpty()
            when {
                lines.size < 2 -> engineHint = "$reason，这个台只有一条线路"
                // 每条线路最多试两轮：再转下去就是在几条死链之间无限打转
                tvLiveGuard.tries >= lines.size * 2 ->
                    engineHint = "所有线路都试过了仍无画面，换个直播源或稍后再试"
                else -> {
                    // 这条线路确认不行：写进失败名单，旧的「能播」记忆也作废，
                    // 下次进这个台不会再从它开始等 12 秒
                    if (cur.name.isNotBlank() && curUrl.isNotBlank()) {
                        PhonePrefs.addBadLiveLine(context, cur.name, curUrl)
                        PhonePrefs.clearLiveLine(context, cur.name)
                    }
                    val nowMs = System.currentTimeMillis()
                    // onError 和看门狗可能同一瞬间都打进来，冷却内只换一次
                    if (nowMs - tvLiveGuard.lastSwitchAt < TV_LIVE_SWITCH_COOLDOWN_MS) return
                    val bad = PhonePrefs.badLiveLines(context, cur.name)
                    var picked = -1
                    // 先挑没被标过失败的，省得在几条死链之间空转
                    for (step in 1..lines.size) {
                        val i = (liveLineIdx + step) % lines.size
                        val u = lines[i].url
                        if (u.isNotBlank() && u != curUrl && u !in bad) {
                            picked = i
                            break
                        }
                    }
                    // 全被标过失败（换源后暂时都不通）：别死守名单，照原样轮一遍
                    if (picked < 0) {
                        for (step in 1..lines.size) {
                            val i = (liveLineIdx + step) % lines.size
                            val u = lines[i].url
                            if (u.isNotBlank() && u != curUrl) {
                                picked = i
                                break
                            }
                        }
                    }
                    if (picked < 0) {
                        engineHint = "没有其它可用线路"
                    } else {
                        val from = liveLineIdx + 1
                        tvLiveGuard.tries++
                        tvLiveGuard.onLineSwitched(nowMs)
                        liveLineIdx = picked
                        val next = lines[picked]
                        playingUrl = next.url
                        startupCfg.rememberChannel(cur.name, next.url)
                        playerController.play(next.url, 0, isLive = true, headers = next.headers)
                        liveBitrate = 0
                        showChannelInfo = true
                        infoTick++
                        engineHint = "线路 $from $reason，已自动切到线路 ${picked + 1}/${lines.size}"
                        DebugLog.log(
                            "电视·直播",
                            "自动换线（$reason）：线路 $from → ${picked + 1}/${lines.size} " +
                                    next.url.substringBefore("?").take(80)
                        )
                    }
                }
            }
        }

        // 自动换线看门狗：1 秒一跳，补上「播放器不报错、但就是没画面」的情况。
        // 光靠 onError 不够：源站连上不吐数据时 ExoPlayer 可能一直挂在 BUFFERING，
        // 而 PlayerController 内部的无画面看门狗在首帧渲染过之后就不再管了。
        LaunchedEffect(playingIsLive) {
            if (!playingIsLive) return@LaunchedEffect
            while (true) {
                kotlinx.coroutines.delay(1_000)
                val cur = liveList.getOrNull(liveIdx) ?: continue
                val lines = liveLines[cur.name].orEmpty()
                val curUrl = lines.getOrNull(liveLineIdx)?.url.orEmpty()
                if (curUrl.isBlank()) {
                    tvLiveGuard.reset()
                    continue
                }
                val nowMs = System.currentTimeMillis()
                val p = runCatching { playerController.player }.getOrNull() ?: continue

                if (!tvLiveGuard.firstFrame) {
                    if (tvLiveGuard.firstFrameSince <= 0L) tvLiveGuard.firstFrameSince = nowMs
                    if (nowMs - tvLiveGuard.firstFrameSince >= TV_LIVE_FIRST_FRAME_TIMEOUT_MS) {
                        tvLiveGuard.firstFrameSince = nowMs
                        autoNextLiveLine("一直没有画面")
                    }
                    continue
                }
                tvLiveGuard.firstFrameSince = 0L

                val state = runCatching { p.playbackState }
                    .getOrDefault(androidx.media3.common.Player.STATE_IDLE)
                val ready = runCatching { p.playWhenReady }.getOrDefault(false)
                if (state == androidx.media3.common.Player.STATE_BUFFERING) {
                    if (tvLiveGuard.bufferSince <= 0L) tvLiveGuard.bufferSince = nowMs
                    else if (nowMs - tvLiveGuard.bufferSince >= TV_LIVE_STALL_TIMEOUT_MS) {
                        tvLiveGuard.bufferSince = nowMs
                        autoNextLiveLine("一直缓冲不出画面")
                    }
                    continue
                }
                tvLiveGuard.bufferSince = 0L
                if (state != androidx.media3.common.Player.STATE_READY || !ready) {
                    tvLiveGuard.lastPosAt = nowMs
                    continue
                }
                val pos = runCatching { p.currentPosition }.getOrDefault(0L)
                if (pos != tvLiveGuard.lastPos) {
                    tvLiveGuard.lastPos = pos
                    tvLiveGuard.lastPosAt = nowMs
                } else if (tvLiveGuard.lastPosAt > 0L &&
                    nowMs - tvLiveGuard.lastPosAt >= TV_LIVE_STALL_TIMEOUT_MS
                ) {
                    tvLiveGuard.lastPosAt = nowMs
                    autoNextLiveLine("画面卡住不动")
                }
            }
        }

        val playerViewRef = remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }
        // 播放失败的原因直接显示在画面上：以前失败就是纯黑屏，用户只能反馈"黑屏"，
        // 分不清是源的问题、解码的问题还是容器识别错了
        DisposableEffect(Unit) {
            playerController.onError = { msg ->
                // 直播：交给自动换线（换完会在画面上给一行提示）
                // 点播：照旧把原因显示在画面上
                if (playingIsLive) {
                    DebugLog.log("电视·直播", "播放器最终报错：$msg → 自动换线路")
                    autoNextLiveLine("播放失败")
                } else {
                    engineHint = msg
                }
            }
            // 直播真的出画面了：把列表上测速给的坏结论改掉（红点 → 蓝点「可播放」）。
            // 测速只在旁边敲一下门，敲不开不等于门后没人，播放器出画面才是唯一可信的证据。
            playerController.onFirstFrame = { url ->
                LiveSpeedStore.markPlayable(context, url)
                if (playingIsLive) {
                    val nowMs = System.currentTimeMillis()
                    tvLiveGuard.firstFrame = true
                    tvLiveGuard.firstFrameAt = nowMs
                    tvLiveGuard.lastPosAt = nowMs
                    // 出首帧不算「能播」：稳定播够 2.5 秒、期间没被换线 / 换台打断才落盘，
                    // 免得只闪一帧的死链被记住，下次进来又从头等
                    val name = playingTitle
                    val idx = liveLineIdx
                    val lineUrl = liveLines[name].orEmpty().getOrNull(idx)?.url.orEmpty()
                    if (name.isNotBlank() && lineUrl.isNotBlank()) {
                        playScope.launch {
                            kotlinx.coroutines.delay(TV_LIVE_LINE_CONFIRM_MS)
                            if (liveLineIdx != idx || playingTitle != name || !tvLiveGuard.firstFrame) {
                                return@launch
                            }
                            val lp = runCatching { playerController.player }.getOrNull()
                                ?: return@launch
                            val st = runCatching { lp.playbackState }
                                .getOrDefault(androidx.media3.common.Player.STATE_IDLE)
                            if (st == androidx.media3.common.Player.STATE_IDLE ||
                                st == androidx.media3.common.Player.STATE_ENDED ||
                                !runCatching { lp.playWhenReady }.getOrDefault(false)
                            ) return@launch
                            PhonePrefs.setLiveLine(context, name, idx, lineUrl)
                            PhonePrefs.clearBadLiveLines(context, name)
                            tvLiveGuard.saved = true
                            DebugLog.log("电视·直播", "记住可用线路「$name」线路 ${idx + 1}")
                        }
                    }
                }
            }
            // 解码连续失败、重建会话也起不来时：多半是 Surface 被 OMX 弄坏了。
            // 这里把 PlayerView 整个重建（换一个新的 Surface）再放一次同一路。
            playerController.onNeedSurfaceReset = {
                engineHint = "画面卡住了，正在重建解码器…"
                surfaceGen++
                playScope.launch {
                    // 给底层 1.5 秒把旧的 SurfaceTexture / 解码器彻底放掉再重来
                    kotlinx.coroutines.delay(1500)
                    playerController.replayLast()
                    engineHint = ""
                }
            }
            onDispose {
                playerController.onError = null
                playerController.onNeedSurfaceReset = null
                playerController.onFirstFrame = null
            }
        }

        // ===== 广告检测已整体移除（用户 2026-11-27 要求） =====
        // 识别逻辑早在 2026-11-25 就删了（只剩空转的抓帧循环），
        // 现在把残留的设置项、提示条、诊断浮层、OK 键跳过分支一起清掉。
        // 倍速 / 画面比例：只对点播开放。直播有自己的缓冲微调，掺进来会互相打架。
        // 两个设置都存到 libretv_player，选一次所有影片/频道通用（相当于截图里的「应用到全局」）。
        val playPrefs = remember {
            context.getSharedPreferences("libretv_player", android.content.Context.MODE_PRIVATE)
        }
        // 右上角角标：网速 / 时间。两个开关在「设置 → 播放」，默认都开。
        // 播放页是每次进入重新组合的，设置改完回到这里就会重新读一次。
        val showNetBadge = playPrefs.getBoolean("show_net", true)
        val showClockBadge = playPrefs.getBoolean("show_clock", true)
        val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        var speedIdx by remember(playingVodName) {
            mutableStateOf(playPrefs.getInt("speed", 1).coerceIn(0, 4))
        }
        // 显示模式：原始 / 填充 / 裁剪 / 4:3 / 16:9 / 2.35:1（全局记一份，选一次所有影片通用）
        val resizeModes = RESIZE_MODES
        var resizeIdx by remember {
            mutableStateOf(playPrefs.getInt("resize_mode", 0).coerceIn(0, RESIZE_MODES.lastIndex))
        }
        // 当前打开的是哪个选项面板：speed / resize / decode / line / source
        // （声明在上方 BackHandler 之前，这里只留说明）
        // 解码方式：PlayerController 是建播放器时读一次，这里改完要重启 App 才生效
        var softDecodeNow by remember {
            mutableStateOf(
                context.getSharedPreferences("libretv_play", android.content.Context.MODE_PRIVATE)
                    .getBoolean("soft_decode", false)
            )
        }
        // 换集时 ExoPlayer 会重建 MediaSource，倍速得重新按一次，所以把 playingUrl 也放进 key
        LaunchedEffect(speedIdx, playingUrl) {
            runCatching { player.setPlaybackSpeed(speeds[speedIdx]) }
        }
        LaunchedEffect(resizeIdx, playingUrl) {
            applyResize(playerViewRef.value, resizeIdx)
        }

        // ===== 直播专用：频道信息条 =====
        // 频道列表浮层的滚动和光标在浮层内部自己管，这里只负责信息条什么时候消失
        LaunchedEffect(showChannelInfo, infoTick) {
            if (showChannelInfo) {
                kotlinx.coroutines.delay(6000)
                showChannelInfo = false
            }
        }
        // 一进直播就把信息条亮出来（截图里进台就是这个样子）
        LaunchedEffect(playingIsLive) {
            if (playingIsLive) {
                showChannelInfo = true
                infoTick++
            }
        }

        /** 在当前频道列表内循环切台（新台从它记住的那条线路开始） */
        fun switchChannel(target: Int) {
            if (liveList.isEmpty()) return
            val n = liveList.size
            val i = ((target % n) + n) % n
            liveIdx = i
            channelCursor = i
            val ch = liveList[i]
            // 这个台上次能播的线路优先：自动换线好不容易找到线路 4，
            // 换走再回来别又从第 1 条死链开始等 12 秒
            val lines = liveLines[ch.name].orEmpty()
            val start = rememberedTvLineIdx(context, ch.name, lines)
            liveLineIdx = start
            val play = lines.getOrNull(start) ?: ch
            playingTitle = ch.name
            playingUrl = play.url
            // 换台也记下来：下次开机 / 启动直接回到最后看的这个台
            startupCfg.rememberChannel(ch.name, play.url)
            playerController.play(play.url, 0, isLive = true, headers = play.headers)
            // 用户自己换的台：自动换线的计数从头算
            tvLiveGuard.reset()
            // 换台后重新亮一下底部信息条，省得用户不知道换没换成功
            liveBitrate = 0
            showChannelInfo = true
            infoTick++
        }

        /**
         * 在当前台的多个源之间切换。
         *
         * 同一频道往往有好几路源（不同 m3u、同一份里的多条线路），
         * 某一路卡住或黑屏时不用换台，左右键换个源就行。
         */
        /** 直接跳到第 index 条线路（线路面板里点选用） */
        fun selectSource(index: Int) {
            val cur = liveList.getOrNull(liveIdx) ?: return
            val lines = liveLines[cur.name].orEmpty()
            if (index !in lines.indices || index == liveLineIdx) return
            liveLineIdx = index
            val ch = lines[index]
            playingUrl = ch.url
            startupCfg.rememberChannel(cur.name, ch.url)
            playerController.play(ch.url, 0, isLive = true, headers = ch.headers)
            // 用户自己选的线路：自动换线计数从头来，并立刻记下来（尊重用户的选择），
            // 之前标过的失败也一并作废 —— 用户既然选它，说明他想再试一次
            tvLiveGuard.reset()
            PhonePrefs.setLiveLine(context, cur.name, index, ch.url)
            PhonePrefs.clearBadLiveLines(context, cur.name)
            liveBitrate = 0
            // 信息条会带上「线路 x/y」，不用另外弹提示
            showChannelInfo = true
            infoTick++
        }

        /**
         * 在当前台的多个源之间切换（左右键）。
         *
         * 同一频道往往有好几路源（不同 m3u、同一份里的多条线路），
         * 某一路卡住或黑屏时不用换台，左右键换个源就行。
         */
        fun switchSource(delta: Int) {
            val cur = liveList.getOrNull(liveIdx) ?: return
            val lines = liveLines[cur.name].orEmpty()
            if (lines.size <= 1) {
                android.widget.Toast.makeText(
                    context,
                    "${cur.name} 只有 1 个源",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return
            }
            val next = ((liveLineIdx + delta) % lines.size + lines.size) % lines.size
            selectSource(next)
        }

        /** 列表光标移动，边界不越界 */
        fun moveCursor(cur: Int, delta: Int): Int {
            if (liveList.isEmpty()) return 0
            return (cur + delta).coerceIn(0, liveList.size - 1)
        }

        /** 执行直播按键绑定的动作（频道列表打开时不用它，那会儿方向键是挪光标） */
        fun runLiveAction(action: LiveKeyAction) {
            when (action) {
                LiveKeyAction.PREV_CH -> switchChannel(liveIdx - 1)
                LiveKeyAction.NEXT_CH -> switchChannel(liveIdx + 1)
                LiveKeyAction.PREV_SOURCE -> switchSource(-1)
                LiveKeyAction.NEXT_SOURCE -> switchSource(1)
                LiveKeyAction.CH_LIST -> {
                    channelCursor = liveIdx
                    showChannelList = true
                }
                LiveKeyAction.FUNC_BAR -> focusControlBar()
                LiveKeyAction.NONE -> Unit
            }
        }

        // 提示条 6 秒后自动消失
        LaunchedEffect(engineHint) {
            if (engineHint.isNotEmpty()) {
                kotlinx.coroutines.delay(6000)
                engineHint = ""
            }
        }

        LaunchedEffect(playingUrl) {
            kotlinx.coroutines.delay(250)
            try { playerFocus.requestFocus() } catch (_: Exception) {}
        }

        // 音轨体检：MP2 / AC-3 / EAC3 / DTS 已经由内置 FFmpeg 解码器兜住，
        // 万一还有连它都解不了的音轨，提示一下，免得用户以为是设备坏了
        LaunchedEffect(playingUrl) {
            var waited = 0
            while (waited < 10) {
                kotlinx.coroutines.delay(600)
                waited++
                val p = playerController.player
                if (p.playbackState != androidx.media3.common.Player.STATE_READY) continue
                val info = playerController.audioTrackInfo() ?: continue
                if (!info.supported) {
                    engineHint = "该音轨(${prettyMime(info.mime)})本机无法解码，可能没有声音"
                }
                break
            }
        }

        // 轮询播放进度
        LaunchedEffect(playingUrl) {
            // 片尾一次播放只跳一次；切下一集时 playingUrl 变了，effect 重启，标记自然复位
            var outroDone = false
            while (true) {
                val p = playerController.player
                position = p.currentPosition.coerceAtLeast(0)
                val d = p.duration
                duration = if (d > 0) d else 0
                isPlaying = p.isPlaying
                // 「缓冲中」不直接看 playbackState：分片接缝上那一两百毫秒的抖动
                // 会被画成整屏提示，看着像一直在卡。PlayerController 里做了 600ms 去抖。
                buffering = playerController.uiBuffering

                // 拖动进度的兜底：正常靠松手 KeyUp 落地，万一那个事件被系统吞了
                // （长按中途焦点被抢、遥控器丢事件），1.5 秒没有推进就按当前目标点落地
                if (scrubActive && System.currentTimeMillis() - scrubLastAt > 1500) {
                    endScrub()
                }

                // 直播信息条上的码率：取当前视频轨声明的 bitrate（bit/s），换成 KB/s
                if (playingIsLive) {
                    val bps = runCatching { p.videoFormat?.bitrate ?: 0 }.getOrDefault(0)
                    if (bps > 0) {
                        val kb = bps / 8 / 1024
                        if (kb != liveBitrate) liveBitrate = kb
                    }
                }

                // 播到手动标记的片尾位置就接下一集
                // 标记点必须落在片子长度之内，否则还没标好就会被误判
                // 播到片尾就接下一集：站内的「片尾 N 秒」和旧的绝对标记都算，取更早的那个
                val outroAt = skipMark.outroTriggerMs(duration)
                if (!outroDone && !playingIsLive && !outroSuppressed && outroAt > 0 &&
                    duration > outroAt && position >= outroAt
                ) {
                    outroDone = true
                    val detail = currentDetail
                    val eps = detail?.playUrls?.keys?.toList().orEmpty()
                    val idx = eps.indexOf(playingEpName)
                    val nextEp = if (idx >= 0 && idx + 1 < eps.size) eps[idx + 1] else null
                    val nextUrl = nextEp?.let { detail?.playUrls?.get(it) }.orEmpty()

                    if (nextEp != null && nextUrl.isNotBlank()) {
                        playingEpName = nextEp
                        playingTitle = "${detail?.name ?: playingVodName} $nextEp"
                        playingUrl = nextUrl
                        playerController.play(nextUrl, startMs = skipMark.introStartMs)
                        android.widget.Toast.makeText(
                            context, "已跳过片尾，接着播 $nextEp",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        // 最后一集：历史记到开头，否则下次续播一进去又立刻触发片尾，看着像"秒退"
                        if (playingVodName.isNotBlank()) {
                            historyManager.save(
                                PlayHistory(
                                    vodId = playingVodId,
                                    name = playingVodName,
                                    pic = playingPic,
                                    episodeName = playingEpName,
                                    episodeUrl = playingUrl,
                                    positionMs = 0,
                                    durationMs = duration,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        }
                        // 历史已经按「第 0 秒」记过了，这里不能再存一次当前位置，
                        // 否则下次续播又落在片尾，一进片就秒退
                        exitPlayback("跳过片尾·最后一集", saveHistory = false)
                        android.widget.Toast.makeText(
                            context, "已跳过片尾", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                kotlinx.coroutines.delay(400)
            }
        }

        // 广告检测的抓帧循环已移除（用户 2026-11-27 要求）。
        // 识别逻辑 2026-11-25 就删了，这段只剩每 1.5 秒抓一帧再 recycle 的空转，
        // 在低端盒子上白烧 CPU，一并清掉。

        /*
         * ===== 功能菜单自动收起：5 秒无操作（用户 2026-11-28 要求）=====
         *
         * ## 以前的逻辑为什么不对
         *
         * 原来只有下面那一条 `LaunchedEffect`，而且它把 `controlBarExpanded`
         * （菜单键展开的功能栏）**排除在计时之外** ——
         * `choosing = controlBarExpanded || optionPanel != null || scrubActive` 时直接不计时。
         * 本意是「用户停在按钮上慢慢选，别把栏收走」，
         * 但结果是：**用菜单键调出功能栏后，它永远不会自己消失**，只能按返回。
         *
         * ## 现在的规则
         *
         * - 功能栏展开 + 面板没开 + 不在拖进度 → **5 秒**没有任何按键就收起
         * - 任何按键（`interactTick++`）都会**重置计时**，所以「有操作就不消失」
         * - 选项面板（倍速/比例/换线那种）和拖动进度**不参与**自动收 ——
         *   那两个是真在操作，收掉会打断
         *
         * `interactTick` 本来就每次按键都 ++（播放页所有 key 分支都调 `bumpInteract()`），
         * 所以把它放进 key 就能实现「有操作重置计时」。
         */
        LaunchedEffect(showControls, interactTick, controlBarExpanded, optionPanel, scrubActive) {
            // 面板开着 / 正在拖进度：这两件事本身就是「正在操作」，不收
            if (optionPanel != null || scrubActive) return@LaunchedEffect
            if (!showControls) return@LaunchedEffect
            // 功能栏展开时只给 5 秒；只是进度条露着时沿用原来的 8 秒（不打扰看片）
            val idle = if (controlBarExpanded) 5_000L else 8_000L
            kotlinx.coroutines.delay(idle)
            if (controlBarExpanded) {
                // 走统一收栏：它会把焦点还给画面，否则方向键会全哑
                closeControlBar()
            } else {
                showControls = false
                skipBtnFocused = 0
            }
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(playerFocus)
                .focusable()
                // 焦点一回到画面就等于离开了控制条（下行把焦点甩出去时兜底）
                .onFocusChanged { if (it.isFocused) controlsFocused = false }
                // 返回键主通道：preview 阶段，抢在所有子节点之前（控制条按钮、频道列表、
                // 全天节目单都是这个 Box 的后代）统一交给 handlePlayBack()。
                // 这样退不退出只取决于「界面上开着什么」，与焦点停在谁身上、Activity 的
                // 返回分发有没有被系统吃掉都无关 —— 以前这两件事出过多次问题。
                // 长按产生的重复 KeyDown 直接放行，否则一次长按会一路退到桌面。
                .onPreviewKeyEvent { ev ->
                    if (ev.key != Key.Back && ev.key != Key.Escape) return@onPreviewKeyEvent false
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (ev.nativeKeyEvent.repeatCount > 0) return@onPreviewKeyEvent false
                    handlePlayBack()
                    true
                }
                .onKeyEvent { ev ->
                    // 松手：拖动进度就在这一下落地。单击也在这一步落地，所以
                    // 「按一下 = ±10 秒」的老手感不变，只是从 KeyDown 挪到了 KeyUp
                    if (ev.type == KeyEventType.KeyUp) return@onKeyEvent endScrub()
                    if (ev.type == KeyEventType.KeyDown) {
                        interactTick++
                        // 拖动中按了别的键（OK / 返回 / 上键）：先把目标点落地，别把进度丢掉
                        if (scrubActive && ev.key != Key.DirectionLeft &&
                            ev.key != Key.DirectionRight
                        ) {
                            endScrub()
                        }
                        // 频道列表浮层 / 全天节目单自己持有焦点、自己处理方向键。
                        // 走到这里说明焦点没抢过去，兜底吃掉方向键和 OK，别让它在下面被当成换台。
                        // 返回键必须放行 —— 以前这里对所有键一律 return true，
                        // 结果节目单开着时按返回被吞掉，只能点一个频道退出去。
                        if (showChannelList || showEpgGuide) {
                            val nav = ev.key == Key.DirectionUp || ev.key == Key.DirectionDown ||
                                    ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight ||
                                    ev.key == Key.DirectionCenter || ev.key == Key.Enter
                            if (!nav) return@onKeyEvent false
                            if ((ev.key == Key.DirectionCenter || ev.key == Key.Enter) && showChannelList) {
                                showChannelList = false
                            }
                            return@onKeyEvent true
                        }
                        // 焦点在控制条按钮上：方向键交给焦点系统挪位置，
                        // 不能再在这里吃掉 —— 否则左右键只会快退快进，
                        // 焦点永远停在第一个按钮上（标记片头），右边的都按不到
                        val navKey = ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight ||
                                ev.key == Key.DirectionUp || ev.key == Key.DirectionDown ||
                                ev.key == Key.DirectionCenter || ev.key == Key.Enter
                        if (controlsFocused && navKey) return@onKeyEvent false
                        when (ev.key) {
                            Key.DirectionCenter, Key.Enter -> {
                                // 广告提示条的「按 OK 跳过 10 秒」分支已移除（功能整体删除）。
                                // OK 键回到本来的语义：直播执行按键绑定，点播切播放/暂停。
                                if (playingIsLive) {
                                    runLiveAction(keyOkAct)
                                } else {
                                    showControls = true
                                    player.playWhenReady = !player.playWhenReady
                                }
                                true
                            }
                            Key.DirectionLeft -> {
                                if (playingIsLive) {
                                    runLiveAction(keyLeftAct)
                                } else {
                                    showControls = true
                                    // 只有 repeatCount==0 才是真正按下。长按的系统重复事件
                                    // 若也走这里，会把目标点反复拉回「当前位置-10 秒」，
                                    // 表现就是按住不放却一步都退不动。
                                    if (ev.nativeKeyEvent.repeatCount == 0) beginScrub(-1)
                                }
                                true
                            }
                            Key.DirectionRight -> {
                                if (playingIsLive) {
                                    runLiveAction(keyRightAct)
                                } else {
                                    showControls = true
                                    if (ev.nativeKeyEvent.repeatCount == 0) beginScrub(1)
                                }
                                true
                            }
                            Key.DirectionUp -> {
                                if (playingIsLive) {
                                    runLiveAction(keyUpAct)
                                } else {
                                    showControls = true
                                }
                                true
                            }
                            Key.DirectionDown -> {
                                if (playingIsLive) {
                                    runLiveAction(keyDownAct)
                                } else {
                                    focusControlBar()
                                }
                                true
                            }
                            // 菜单键：直播时按配置执行（默认调出功能栏），
                            // 点播时也统一用来呼出功能栏，方便遥控器没有下键可用的场景
                            Key.Menu -> {
                                if (playingIsLive) {
                                    runLiveAction(keyMenuAct)
                                } else {
                                    focusControlBar()
                                }
                                true
                            }
                            else -> false
                        }
                    } else false
                }
        ) {
            androidx.compose.runtime.key(surfaceGen) {
                AndroidView(
                    factory = { ctx ->
                        val pv = android.view.LayoutInflater.from(ctx)
                            .inflate(com.libretv.tv.R.layout.view_player_texture, null) as PlayerView
                        pv.apply {
                            this.player = playerController.player
                            useController = false
                            // 播放期间保持常亮。盒子一般插电不休眠，但部分机型/投屏场景
                            // 也会跟着系统超时熄屏，加一行没坏处
                            keepScreenOn = true
                            // 留着引用：切换画面比例要用它
                            playerViewRef.value = this
                            applyResize(this, resizeIdx)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                /*
                 * 退出播放时先把画面从视频层上摘掉。
                 *
                 * Amlogic 这类盒子的 SurfaceView 是独立的硬件 overlay 层，
                 * 界面已经换成频道列表/首页了，那一层还会压在上面几秒才被系统销毁 ——
                 * 用户看到的就是「返回以后黑几秒」。先隐藏 View、再把 player 摘掉，
                 * 让 surface 立刻走销毁流程，下层界面马上就能画出来。
                 */
                DisposableEffect(Unit) {
                    onDispose {
                        runCatching {
                            playerViewRef.value?.let { pv ->
                                pv.visibility = android.view.View.INVISIBLE
                                pv.player = null
                            }
                            playerViewRef.value = null
                        }
                    }
                }
            }

            // 音轨提示
            if (engineHint.isNotEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Text(
                        engineHint,
                        color = Color.White,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .padding(top = 28.dp)
                            .background(Color(0xCC1D4ED8), RoundedCornerShape(8.dp))
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    )
                }
            }

            // 缓冲中提示。长按快进/快退时画面在跟着 seek，buffering 会反复闪，
            // 这时候中央让位给下面的「快进中」提示，别两个叠在一起打架。
            if (buffering && !scrubActive) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "缓冲中...",
                        color = Color.White,
                        fontSize = 18.sp,
                        modifier = Modifier
                            .background(Color(0x99000000), RoundedCornerShape(10.dp))
                            .padding(horizontal = 28.dp, vertical = 16.dp)
                    )
                }
            }

            // ===== 长按快进/快退的中央提示 =====
            // 控制条底下那行「▶▶ 拖动中」坐在沙发上看不清，长按时给个居中的大目标点，
            // 用户才能确认「按住真的在走」以及「已经走到哪儿了」。
            if (scrubActive && !playingIsLive && duration > 0) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .background(Color(0xB3000000), RoundedCornerShape(14.dp))
                            .padding(horizontal = 32.dp, vertical = 18.dp)
                    ) {
                        Text(
                            if (scrubDir > 0) "▶▶  快进中" else "◀◀  快退中",
                            color = Color.White,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "${formatTime(scrubTarget)}  /  ${formatTime(duration)}",
                            color = FocusBlue,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // ===== 右上角角标：网速 + 时间 =====
            // 直播、点播都显示，控制条收起来时也留在画面上（就是截图里那种角标）。
            // 不做背景板，白字 + 淡阴影，压在画面上也不挡内容。
            if (showNetBadge || showClockBadge) {
                NetTimeBadge(
                    showNet = showNetBadge,
                    showTime = showClockBadge,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 16.dp, end = 28.dp)
                )
            }

            // 广告提示条与诊断浮层已移除（功能整体删除，用户 2026-11-27 要求）

            // ===== 进台信息条：台标 + 频道号台名 + 线路/清晰度/声轨/码率 + 当前节目 =====
            if (playingIsLive && showChannelInfo && !showChannelList && !showControls) {
                val curCh = liveList.getOrNull(liveIdx)
                val lineTotal = liveLines[playingTitle]?.size ?: 1
                val at = playerController.audioTrackInfo()
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 26.dp, vertical = 18.dp)
                ) {
                    LiveInfoBar(
                        channel = playingTitle.ifBlank { curCh?.name.orEmpty() },
                        channelNo = liveIdx + 1,
                        logoUrls = liveExtras.logoUrls(playingTitle),
                        lineIndex = liveLineIdx.coerceIn(0, (lineTotal - 1).coerceAtLeast(0)),
                        lineTotal = lineTotal,
                        quality = qualityTag(playingTitle),
                        audioTag = if (at?.supported == false) "无声音" else "立体声",
                        bitrateKbps = liveBitrate,
                        progText = when {
                            EpgStore.isLoaded -> epgLine(playingTitle)
                            else -> "节目信息加载中…"
                        }
                    )
                }
            }

            // ===== 直播频道列表浮层：左边导航、中间频道竖排、右上时钟 =====
            if (playingIsLive && showChannelList) {
                ChannelListOverlay(
                    channels = liveList,
                    currentIndex = liveIdx,
                    logoUrls = { liveExtras.logoUrls(it) },
                    onPick = { i ->
                        switchChannel(i)
                        showChannelList = false
                        // 选完台回到干净的画面，底部换回信息条
                        closeControlBar()
                    },
                    onOpenGuide = { i ->
                        guideChannelIndex = i
                        showChannelList = false
                        showEpgGuide = true
                    },
                    onClose = {
                        showChannelList = false
                        runCatching { playerFocus.requestFocus() }
                    }
                )
            }

            // 频道列表打开时先不画控制条，免得叠在一起
            if (showControls && !showChannelList) {
                Column(
                    // 浮在画面上的磨砂条：四周留边、圆角、半透明，不再是一条死黑的横带
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 16.dp)
                        .frostedGlass(RoundedCornerShape(18.dp), alpha = 0.58f)
                        // 有子按钮拿到焦点就算「焦点在控制条里」(部分版本这个回调等不到，
                        // 所以 ↑/↓ 的进出还会显式改这个标记，两条路都走才稳)
                        .onFocusChanged { if (it.hasFocus) controlsFocused = true }
                        // 控制条里统一处理 ↑/↓：焦点在片头/片尾上时用来增减跳过秒数，
                        // 其余按钮按 ↑ 回画面。放在父级一处处理，避免父子按键分发顺序的坑。
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            // 人还在功能栏上按键，就不能让进度条的自动隐藏把它收掉
                            interactTick++
                            if (skipBtnFocused != 0 &&
                                (ev.key == Key.DirectionUp || ev.key == Key.DirectionDown)
                            ) {
                                // 长按会连续收到 KeyDown，正好连着调；5 秒一档，上限 5 分钟
                                val step = if (ev.key == Key.DirectionUp) 5_000L else -5_000L
                                val next = if (skipBtnFocused == 1) {
                                    skipMark.copy(
                                        introSkipMs = (skipMark.introSkipMs + step).coerceIn(0L, 300_000L)
                                    )
                                } else {
                                    skipMark.copy(
                                        outroSkipMs = (skipMark.outroSkipMs + step).coerceIn(0L, 300_000L)
                                    )
                                }
                                skipMark = next
                                skipManager.save(playingVodName, next)
                                true
                            } else if (ev.key == Key.DirectionUp) {
                                controlBarExpanded = false
                                skipBtnFocused = 0
                                controlsFocused = false
                                runCatching { playerFocus.requestFocus() }
                                true
                            } else false
                        }
                        .padding(horizontal = 26.dp, vertical = 14.dp)
                ) {
                    // 台标 + 频道名 + 当前节目；节目名太长就滚动
                    if (playingIsLive && playingTitle.isNotBlank()) {
                        val prog = remember(playingTitle, epgTick) {
                            EpgStore.currentProgram(playingTitle)
                        }
                        // 分清「还没加载」和「加载了但没这个台」，别一直显示加载中
                        val progText = when {
                            prog != null -> {
                                val hhmm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                                "${hhmm.format(java.util.Date(prog.startAt))} — " +
                                        "${hhmm.format(java.util.Date(prog.stopAt))}  ${prog.title}"
                            }
                            !EpgStore.isLoaded -> "节目信息加载中…"
                            else -> "暂无节目信息（这个台不在 EPG 里）"
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChannelLogo(
                                liveExtras.logoUrls(playingTitle),
                                width = 46.dp,
                                height = 32.dp,
                                fallback = playingTitle
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "${(liveIdx + 1).coerceAtLeast(1)}/${liveList.size.coerceAtLeast(1)}",
                                        color = Color(0xFF93C5FD),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        playingTitle,
                                        color = Color.White,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                MarqueeText(
                                    text = progText,
                                    color = Color(0xFF9AA8BD),
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    // 拖动中进度条走的是目标点（真实播放位置没动），松手才落地
                    val shownPos = if (scrubActive) scrubTarget else position
                    /*
                     * 进度条：直播间也画。
                     *
                     * 直播的 duration 是 HLS 窗口长度（几个分片加起来），所以这条表示
                     * 「在窗口里走到哪了」：实心顶到最右边说明已经贴着直播边缘，
                     * 右边挤不出余量 —— 那时最容易弹缓冲，比翻日志直观。
                     *
                     * 注意：这里刻意不再引入新的 remember 状态（比如已缓冲位置）。
                     * HomeScreen() 这一个 Composable 已经编成三万条指令、近三百个寄存器的
                     * 巨型方法，Android 9 的 ART 校验器会直接 VerifyError 拒绝整个类
                     * （2026-11-14 闪退就是这么来的）。要加东西先拆方法。
                     */
                    if (duration > 0) {
                        val frac = (shownPos.toFloat() / duration).coerceIn(0f, 1f)
                        // 拖动时整条加粗发亮，一眼能看出「现在在拖，不是在播」
                        val barH = if (scrubActive) 10.dp else 7.dp
                        /*
                         * 进度条抽成独立 Composable（`PlaybackProgressBar`）来画。
                         *
                         * 为什么要抽：它现在多了一层「已缓冲区间」，那需要一个
                         * `buffered` 状态。而 HomeScreen 这个 Composable 已经编到
                         * 三万条指令 / 近三百个寄存器，再往里加 remember 状态会让
                         * Android 9 的 ART 校验器直接 VerifyError 拒绝整个类
                         * （2026-11-14 就是这么闪退的）。
                         *
                         * 状态放进子 Composable 后，寄存器压力落在它自己身上，
                         * HomeScreen 的分配不变。
                         */
                        PlaybackProgressBar(
                            player = playerController.player,
                            playFrac = frac,
                            barHeight = barH,
                            scrubActive = scrubActive,
                            // 直播的 duration 是 HLS 窗口长度，缓冲段没有意义（窗口本来就那几片）
                            showBuffered = !playingIsLive
                        )
                        Spacer(Modifier.height(10.dp))
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (duration > 0 && !playingIsLive) formatTime(shownPos) else "直播",
                            color = if (scrubActive) FocusBlue else Color.White,
                            fontSize = if (scrubActive) 17.sp else 15.sp,
                            fontWeight = if (scrubActive) FontWeight.Bold else FontWeight.Normal
                        )
                        Spacer(Modifier.width(20.dp))
                        Text(
                            if (playingIsLive) "◀◀  上一台" else "◀◀  快退10秒",
                            color = Color(0xFFB8C4D9), fontSize = 15.sp
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            when {
                                playingIsLive -> "频道列表"
                                scrubActive ->
                                    if (scrubDir > 0) "▶▶  拖动中" else "◀◀  拖动中"
                                isPlaying -> "❚❚  暂停"
                                else -> "▶  播放"
                            },
                            color = if (scrubActive) FocusBlue else Color.White,
                            fontSize = 17.sp, fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            if (playingIsLive) "下一台  ▶▶" else "快进10秒  ▶▶",
                            color = Color(0xFFB8C4D9), fontSize = 15.sp
                        )
                        Spacer(Modifier.width(20.dp))
                        // 右边：显示窗口/节目总长。直播的 duration 是 HLS 窗口长度，
                        // 这个数字就是「进度条走满需要多久」，贴着走满时最容易卡
                        Text(
                            if (duration > 0) formatTime(duration) else "",
                            color = Color.White, fontSize = 15.sp
                        )
                    }
                    // 功能栏：紧凑一排按钮。凡是「点一下轮换一档」的都改成打开右侧选项面板
                    // （↑↓ 选、OK 确认），片头/片尾仍用 ↑↓ 直接调秒数。
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!playingIsLive) {
                            GlassChip("上一集", modifier = barModifier(vodBarFocus, 0)) { playAdjacentEpisode(-1) }
                            GlassChip("下一集", modifier = barModifier(vodBarFocus, 1)) { playAdjacentEpisode(1) }
                            GlassChip("重播", modifier = barModifier(vodBarFocus, 2)) {
                                player.seekTo(0)
                                closeControlBar()
                            }
                            GlassChip("倍速 ${speeds[speedIdx]}x", modifier = barModifier(vodBarFocus, 3)) { optionPanel = "speed" }
                        } else {
                            GlassChip("频道列表", modifier = barModifier(liveBarFocus, 0)) {
                                channelCursor = liveIdx
                                showChannelList = true
                            }
                            GlassChip("节目单", modifier = barModifier(liveBarFocus, 1)) {
                                guideChannelIndex = liveIdx
                                closeControlBar()
                                showEpgGuide = true
                            }
                            // 同一个台的多路源已经归并，这里显示当前是第几路
                            val lineTotal = liveLines[playingTitle]?.size ?: 1
                            GlassChip(
                                "线路 ${liveLineIdx + 1}/${lineTotal.coerceAtLeast(1)}",
                                modifier = barModifier(liveBarFocus, 2)
                            ) {
                                optionPanel = "line"
                            }
                            GlassChip("直播源", modifier = barModifier(liveBarFocus, 3)) { optionPanel = "source" }
                        }
                        GlassChip(
                            "显示 ${resizeModes[resizeIdx].label}",
                            modifier = barModifier(if (playingIsLive) liveBarFocus else vodBarFocus, 4)
                        ) { optionPanel = "resize" }
                        GlassChip(
                            if (softDecodeNow) "解码 软解" else "解码 自动",
                            modifier = barModifier(if (playingIsLive) liveBarFocus else vodBarFocus, 5)
                        ) {
                            optionPanel = "decode"
                        }
                        if (!playingIsLive) {
                            GlassChip(
                                text = "片头 ${skipMark.introSkipMs / 1000}s",
                                selected = skipMark.introSkipMs > 0,
                                modifier = barModifier(vodBarFocus, 6)
                                    .onFocusChanged {
                                        if (it.isFocused) skipBtnFocused = 1
                                        else if (skipBtnFocused == 1) skipBtnFocused = 0
                                    }
                            ) {
                                android.widget.Toast.makeText(
                                    context,
                                    if (skipMark.introSkipMs > 0)
                                        "每集自动跳过片头 ${skipMark.introSkipMs / 1000} 秒"
                                    else "已关闭片头跳过",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                closeControlBar()
                            }
                            GlassChip(
                                text = "片尾 ${skipMark.outroSkipMs / 1000}s",
                                selected = skipMark.outroSkipMs > 0,
                                modifier = barModifier(vodBarFocus, 7).onFocusChanged {
                                    if (it.isFocused) skipBtnFocused = 2
                                    else if (skipBtnFocused == 2) skipBtnFocused = 0
                                }
                            ) {
                                android.widget.Toast.makeText(
                                    context,
                                    if (skipMark.outroSkipMs > 0)
                                        "片尾剩 ${skipMark.outroSkipMs / 1000} 秒时自动下一集"
                                    else "已关闭片尾跳过",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                closeControlBar()
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    val keyHint = when {
                        playingIsLive ->
                            "OK ${keyOkAct.label}  ·  ↑ ${keyUpAct.label}  ·  ↓ ${keyDownAct.label}  ·  " +
                                    "← ${keyLeftAct.label}  ·  → ${keyRightAct.label}  ·  ↓ 功能栏（OK 开选项面板）  ·  返回键 收起 / 退出"
                        skipBtnFocused != 0 ->
                            "↑ / ↓ 每次 ±5 秒（0 秒=关闭，最多 300 秒）  ·  OK 保存并回到画面  ·  返回键 收起功能栏"
                        else ->
                            "OK 播放/暂停  ·  左右键 快退/快进（长按自由拖动进度）  ·  ↓ 功能栏（←→ 选功能，OK 开选项面板；片头/片尾用 ↑↓ 调秒数）  ·  ↑ 或 返回键 收起  ·  再按返回退出播放"
                    }
                    Text(keyHint, color = Color(0xFF6B7280), fontSize = 13.sp)
                }
            }

            // ===== 选项面板（写在控制条之后，盖在上层）=====
            val panel = optionPanel
            if (panel != null) {
                when (panel) {
                    "speed" -> OptionPanel(
                        title = "播放倍速",
                        options = speeds.map { "${it}x" },
                        selectedIndex = speedIdx,
                        onPick = {
                            speedIdx = it
                            playPrefs.edit().putInt("speed", it).apply()
                        },
                        onClose = { closeOptionPanel() }
                    )
                    "resize" -> OptionPanel(
                        title = "显示模式",
                        options = resizeModes.map { it.label },
                        selectedIndex = resizeIdx,
                        hint = "16:9 / 4:3 这类是强制画面比例，画面会按比例缩放并留黑边",
                        footer = "应用到全局",
                        onPick = {
                            resizeIdx = it
                            playPrefs.edit().putInt("resize_mode", it).apply()
                            applyResize(playerViewRef.value, it)
                        },
                        onClose = { closeOptionPanel() }
                    )
                    "decode" -> OptionPanel(
                        title = "解码方式",
                        options = listOf("自动（硬解优先）", "强制软解"),
                        selectedIndex = if (softDecodeNow) 1 else 0,
                        hint = "全局生效，重启 App 后才会用新的解码器",
                        onPick = {
                            val soft = it == 1
                            softDecodeNow = soft
                            context.getSharedPreferences("libretv_play", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("soft_decode", soft).apply()
                            android.widget.Toast.makeText(
                                context,
                                if (soft) "已切到强制软解，重启 App 后生效" else "已切回自动（硬解优先），重启 App 后生效",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        },
                        onClose = { closeOptionPanel() }
                    )
                    "line" -> {
                        // 归并后：当前台的每一路源就是一条线路
                        val lines = liveLines[playingTitle].orEmpty()
                        OptionPanel(
                            title = "线路",
                            options = if (lines.isEmpty()) listOf("当前线路") else lines.map {
                                it.url.substringAfter("://").substringBefore("/").take(30)
                            },
                            selectedIndex = liveLineIdx.coerceIn(0, (lines.size - 1).coerceAtLeast(0)),
                            hint = "同一频道的多路源，选中即切换（也可在画面上直接左右键切）",
                            onPick = { i -> selectSource(i) },
                            onClose = { closeOptionPanel() }
                        )
                    }
                    "source" -> {
                        val sources = sourceManager.getLiveSources()
                        val active = sourceManager.getActiveLiveUrl()
                        OptionPanel(
                            title = "直播源",
                            options = if (sources.isEmpty()) listOf("还没有直播源") else sources.map {
                                // 本地导入的 m3u 没有域名可截，直接显示「本地 · 文件名」
                                SourceManager.liveDisplayName(it)
                                    .substringAfter("://").substringBefore("/").take(28)
                            },
                            selectedIndex = sources.indexOf(active).coerceAtLeast(0),
                            hint = "切换后下次进入直播页生效（当前频道继续播）",
                            onPick = { i ->
                                sources.getOrNull(i)?.let {
                                    sourceManager.saveActiveLiveUrl(it)
                                    android.widget.Toast.makeText(
                                        context, "直播源已切换，返回直播页后生效", android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onClose = { closeOptionPanel() }
                        )
                    }
                }
            }

            // ===== 全天节目单：整页盖在播放页上，返回键一层层退 =====
            if (showEpgGuide) {
                EpgGuideScreen(
                    channels = liveList,
                    initialIndex = guideChannelIndex,
                    liveExtras = liveExtras,
                    onPlay = { i ->
                        switchChannel(i)
                        showEpgGuide = false
                    },
                    onBack = { showEpgGuide = false }
                )
            }
        }

        // 播放卡住时最需要日志，这里也挂一份，位置避开顶部台标/节目名
        if (debugFloat) {
            Box(Modifier.fillMaxSize()) {
                DebugFloatPanel(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 88.dp, end = 16.dp)
                )
            }
        }

        // 这一支会提前 return，重要公告也要挂：启动页面设成「直播 · 上次频道」时，
        // 冷启动直接进播放页，挂在函数末尾的弹窗根本执行不到
        ImportantNoticeHost(popupNotice, onPopupsAcked)

        // 这一支会提前 return，锁屏必须挂在这里，否则播放中/收藏页到点锁不住
        ParentalLockHost(
            locked = parentalLocked,
            cfg = parentalCfg,
            timeUp = parentalTimeUp,
            onUnlocked = {
                ParentalSession.onUnlocked()
                parentalTimeUp = false
                parentalLocked = false
            }
        )
        return
    }

    // ===== 我的收藏 =====
    if (showFavorite) {
        BackHandler { showFavorite = false; markFuncBack("favorite") }
        // 每次打开都重新读一遍：在详情页刚收藏的片，回到首页必须立刻能看见
        val favList = remember(showFavorite, favVersion) { favoriteManager.list() }
        FavoriteScreen(
            favorites = favList,
            opening = favOpening,
            onOpen = { f -> openFavorite(f) },
            onClear = {
                favoriteManager.clear()
                favVersion++
            },
            onBack = { showFavorite = false; markFuncBack("favorite") }
        )

        // 这一支会提前 return，重要公告也要挂：启动页面设成「直播 · 上次频道」时，
        // 冷启动直接进播放页，挂在函数末尾的弹窗根本执行不到
        ImportantNoticeHost(popupNotice, onPopupsAcked)

        // 这一支会提前 return，锁屏必须挂在这里，否则播放中/收藏页到点锁不住
        ParentalLockHost(
            locked = parentalLocked,
            cfg = parentalCfg,
            timeUp = parentalTimeUp,
            onUnlocked = {
                ParentalSession.onUnlocked()
                parentalTimeUp = false
                parentalLocked = false
            }
        )
        return
    }

    // ===== 播放历史页 =====
    if (showHistory) {
        BackHandler { showHistory = false; markFuncBack("history") }
        HistoryScreen(
            historyManager = historyManager,
            onPlayHistory = { h ->
                playingVodId = h.vodId
                playingVodName = h.name
                playingPic = h.pic
                playingEpName = h.episodeName
                playingTitle = "${h.name} ${h.episodeName}"
                playingUrl = h.episodeUrl
                playerController.play(h.episodeUrl, h.positionMs)
                showHistory = false
            },
            onBack = { showHistory = false; markFuncBack("history") }
        )

        // 这一支会提前 return，重要公告也要挂：启动页面设成「直播 · 上次频道」时，
        // 冷启动直接进播放页，挂在函数末尾的弹窗根本执行不到
        ImportantNoticeHost(popupNotice, onPopupsAcked)

        // 这一支会提前 return，锁屏必须挂在这里，否则播放中/收藏页到点锁不住
        ParentalLockHost(
            locked = parentalLocked,
            cfg = parentalCfg,
            timeUp = parentalTimeUp,
            onUnlocked = {
                ParentalSession.onUnlocked()
                parentalTimeUp = false
                parentalLocked = false
            }
        )
        return
    }

    // 直播页按返回：直接回首页。顶部已经不显示「直播」标签了，
    // 这是从直播页回首页的唯一出口（播放中按返回仍然只退出播放）
    BackHandler(enabled = playingUrl.isEmpty() && currentTab == "直播") {
        currentTab = "点播"
        markFuncBack("live")
    }

    // 设置页按返回：回「首页 · 推荐」，不弹退出确认。
    // 从设置退出来八成是想接着看片，弹一个「退出 WBOX？」太打断。
    // 设置里的二级页（直播源/播放设置…）有自己的返回处理，先回分组菜单；
    // 这里接的是停在设置主菜单时那一层。
    BackHandler(enabled = playingUrl.isEmpty() && currentTab == "设置" && !settingsSubPage) {
        backToHomeRecommend("settings")
    }

    // 首页/列表页按返回：弹确认框，不再直接退出应用
    BackHandler(
        enabled = playingUrl.isEmpty() && currentDetail == null && !showSearch &&
                !showHistory && !showFavorite && currentTab != "直播" && currentTab != "设置"
    ) {
        showExitConfirm = true
    }

    // 推送页(二维码)：设置里的直播源 / 点播源栏目打开，全屏盖住主界面，返回即关闭
    if (showPush) {
        BackHandler { showPush = false; markFuncBack("push") }
        PushPanel(sourceManager) { showPush = false; markFuncBack("push") }
        return
    }

    /*
     * 体育界面（隐藏入口，点顶栏「WBOX」进入）。
     *
     * 和影视播放共用一个播放器，但 **playingIsLive = true** ——
     * 体育是直播/准直播，不能挂点播那套「片头跳过 / 测速换源」。
     */
    if (showSports) {
        /*
         * ===== 进体育页就掐掉所有后台任务（用户 2026-11-28 要求）=====
         *
         * 「进入隐藏入口其他线程都应该停掉，专注解析探测线路」
         *
         * 体育页要逐条嗅探线路（每个 WebView 渲染 6 秒左右），这时候豆瓣预取、
         * 分类列表刷新、海报/台标预热、详情预取这些后台任务只要还在跑，
         * 就会抢带宽和 CPU，让线路加载明显变慢。
         *
         * `BgGate.pause` 设一个全局标志，那些任务的**入口**看到就跳过。
         * 用 DisposableEffect 保证退出体育页一定恢复，哪怕用户是按返回键走的。
         */
        androidx.compose.runtime.DisposableEffect(Unit) {
            com.libretv.tv.data.BgGate.pause("sports")
            onDispose { com.libretv.tv.data.BgGate.resume("sports") }
        }
        BackHandler { showSports = false }
        TvSportsScreen(
            onPlay = { title, url, headers ->
                playingVodId = ""
                playingVodName = title
                playingPic = ""
                playingEpName = ""
                playingTitle = title
                playingIsLive = true
                showChannelList = false
                playingUrl = url
                playerController.play(url, startMs = 0L, headers = headers)
            },
            onBack = { showSports = false }
        )
        return
    }

    // 公告栏焦点：文本区和右侧 ✕ 各一颗。收缩后的圆钮也有自己的一颗。
    val noticeFocus = remember { FocusRequester() }
    val noticeCloseFocus = remember { FocusRequester() }
    val noticeDotFocus = remember { FocusRequester() }
    /**
     * 品牌 logo 胶囊的焦点。
     *
     * 它是隐藏入口（按 OK 进体育）。用户 2026-11-28 要求「公告往左按要能聚焦到 logo」，
     * 所以公告条需要一个明确的 ← 落点，就是这个 requester。
     */
    val logoFocus = remember { FocusRequester() }
    // 公告是否被用户收起来了（收起来 → 左边只留一个小圆钮）。
    // 落盘：关掉公告是明确意图，不该每次重启又弹回来。
    val uiPrefs = remember {
        context.getSharedPreferences("libretv_ui", android.content.Context.MODE_PRIVATE)
    }
    var noticeCollapsed by remember { mutableStateOf(uiPrefs.getBoolean("notice_collapsed", false)) }
    fun setNoticeCollapsed(v: Boolean) {
        noticeCollapsed = v
        uiPrefs.edit().putBoolean("notice_collapsed", v).apply()
    }
    // 点播页当前导航：只有「推荐」允许按 ↑ 进公告栏
    var vodNav by remember { mutableStateOf(vodSnapshot?.nav ?: "推荐") }
    // 分类页按返回 →「回推荐」的请求信号（0 = 没有请求，VodTab 处理完清回 0）
    var navResetReq by remember { mutableStateOf(0) }
    // 从第一排哪个功能键进去的（history/live/search/favorite/push/feedback/settings）。
    // 这些页面一打开 VodTab 就整个离开组合，里面的「光标停在哪」留不下来，
    // 所以只能存在宿主这边，回到点播页时再让 VodTab 把光标放回去。
    var returnFuncKey by remember { mutableStateOf("") }

    /*
     * 分类页(热门电影/电视/动漫/综艺…)按返回：回「首页 · 推荐」，不弹退出确认。
     * 以前这里和推荐页共用下面那条总返回处理，一道「退出 WBOX？」，
     * 但用户八成只是想退回到首页，还没想退出应用。
     *
     * 注意位置：BackHandler 后注册的先生效，这条必须声明在
     * 「首页/列表页按返回 → 弹退出确认」那条之后，两条件同时成立时才轮到它。
     * 推荐页(vodNav == "推荐")时它是关的，退出确认照旧。
     */
    BackHandler(
        enabled = playingUrl.isEmpty() && currentTab == "点播" && currentDetail == null &&
                !showSearch && !showHistory && !showFavorite && vodNav != "推荐"
    ) {
        // VodTab 还活着，改快照不会让它换页 —— 递一个请求，由它自己走 loadNav("推荐")
        navResetReq++
        // 光标也一起回「推荐」。不挪的话高亮已经回到推荐、光标还停在上个分类的按钮上，
        // 再按一下 OK 又把人带回那个分类，看着像没退出去。
        runCatching { vodHomeFocus.requestFocus() }
    }

    /*
     * 顶栏结构（这一版按遥控器习惯重排）：
     *   第一排  品牌胶囊 · 公告胶囊 ············ 七个独立功能胶囊
     *   ---- 细分隔线 ----
     *   第二排  分类导航（在 VodTab 内部渲染）
     *
     * 公告以前摆在第二排最左边，只能从「推荐」那颗往左按才够得到，
     * 从海报区一路按 ↑ 根本落不到它身上。挪到第一排紧挨 logo 之后，
     * 它就落在整屏的左上角，上下左右都有明确去处（见下面的方向键接线）。
     *
     * 功能键的焦点表已经在函数开头声明（见 L1781 附近），这里不再重复声明 ——
     * 重复声明会变成两个不同的 map，回焦 effect 拿到的是空表，requestFocus 永远落空。
     */

    /*
     * 分类导航的焦点表也归宿主：公告条按 ↓ 要落到「当前分类」那颗，
     * 而那颗按钮画在 VodTab 里。两边共用同一批 requester 才不会落空。
     */
    val navFocusMap = remember { mutableMapOf<String, FocusRequester>() }
    fun navRequester(nav: String): FocusRequester = navFocusMap.getOrPut(nav) { FocusRequester() }

    // 有第二排（= 点播页）才有分类导航可落
    val hasSecondRow = currentTab == "点播"

    // 回焦 effect 已提到函数前部（紧邻播放页分支之前），这里不再重复定义。
    // 重复定义会变成两条 effect 抢同一个 FocusRequester，反而让焦点抖动。

    // 收起/展开公告后光标跟着走：收到左边的小圆钮，或展开回长条。
    // 不挪的话光领会掉在「没有焦点的空白」上，遥控器一下都按不动。
    // 用计数当 key，不能在 effect 里改自己的 key（那会把这次协程直接取消掉）。
    LaunchedEffect(noticeFocusTick) {
        if (noticeFocusTick == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(120)
        val target = if (noticeCollapsed) noticeDotFocus else noticeFocus
        runCatching { target.requestFocus() }
    }

    Column(Modifier.fillMaxSize().iosScreenBg()) {
        // ===== 第一排：品牌 + 公告 + 功能键 =====
        /*
         * 顶栏的「品牌 logo」和「公告条」**只在主页（点播页）可聚焦**（用户 2026-11-28 要求）。
         *
         * 原因：这一排在所有 tab 都渲染（点播 / 直播 / 设置），
         * 于是从设置页、TVBox 订阅页按 ↑ 会跑到 logo / 公告上 ——
         * 用户的原话是「公告和 log 只能在主页才能选择到，其他界面不可选」。
         *
         * `focusProperties { canFocus = ... }` 必须放在 `clickable` **之前**：
         * clickable 内部会装 focusable，修饰符链上 focusProperties 要在它前面才能生效。
         */
        val topBarFocusable = currentTab == "点播"
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 品牌做成 iOS 那种带圆角图标的胶囊，比裸文字更像一个"App 标识"
            Row(
                Modifier
                    .clip(IosShapePill)
                    .background(Color(0x14FFFFFF))
                    .border(1.dp, IosHairline, IosShapePill)
                    // 非主页时不给焦点：否则设置页按 ↑ 会落到这里
                    .focusProperties { canFocus = topBarFocusable }
                    .focusRequester(logoFocus)
                    /*
                     * → 明确指向公告条（用户 2026-11-28 要求）。
                     *
                     * logo 是隐藏入口（OK 进体育），用户要能「从公告往左走到 logo，
                     * 再往右走回公告」。不接线的话默认几何搜索会挑到第二排的分类导航上，
                     * 感觉像「按右跳出了这一行」。
                     */
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionRight -> {
                                val t = if (notices.isNotEmpty()) {
                                    if (noticeCollapsed) noticeDotFocus else noticeFocus
                                } else null
                                if (t == null) false else {
                                    runCatching { t.requestFocus() }
                                    true
                                }
                            }
                            // 最左最上，没有邻居
                            Key.DirectionLeft, Key.DirectionUp -> true
                            else -> false
                        }
                    }
                    .clickable {
                        if (com.libretv.tv.data.spider.VipSub.remainingDays(context) > 0) {
                            showSports = true
                        } else {
                            android.widget.Toast.makeText(
                                context,
                                "请先在「设置 → VIP 订阅」启用后再使用",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    .padding(start = 12.dp, end = 18.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BrandTitle()
            }

            Spacer(Modifier.width(14.dp))
            if (notices.isNotEmpty()) {
                if (noticeCollapsed) {
                    // 收起状态只留一颗小圆钮，位置不变，随时点得回来
                    NoticeDot(
                        modifier = Modifier.focusProperties { canFocus = topBarFocusable },
                        focusRequester = noticeDotFocus,
                        downFocus = if (hasSecondRow) navRequester(vodNav) else null,
                        rightFocus = if (hasSecondRow) topFuncRequester("history") else null,
                        // 收起态的小圆钮左边也是 logo：← 能走到隐藏入口
                        leftFocus = if (topBarFocusable) logoFocus else null,
                        onExpand = { setNoticeCollapsed(false); noticeFocusTick++ }
                    )
                    Spacer(Modifier.weight(1f))
                } else {
                    AnnouncementBar(
                        items = notices,
                        modifier = Modifier
                            .weight(1f)
                            .focusProperties { canFocus = topBarFocusable },
                        focusRequester = noticeFocus,
                        closeRequester = noticeCloseFocus,
                        // 条内的 ✕ 在右边：→ 给它，再往右才是第一颗功能键「历史」
                        rightFocus = if (hasSecondRow) topFuncRequester("history") else null,
                        // ↓ 落回分类导航的当前那颗；非点播页没有第二排，交给默认搜索
                        downFocus = if (hasSecondRow) navRequester(vodNav) else null,
                        /*
                         * ← 落到品牌 logo 胶囊（隐藏入口）。
                         * 只有主页传 —— 非主页 logo 不可聚焦，传了反而会卡住。
                         */
                        leftFocus = if (topBarFocusable) logoFocus else null,
                        onOpen = { showNotice = true },
                        onClose = { setNoticeCollapsed(true); noticeFocusTick++ }
                    )
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            if (hasSecondRow) {
                Spacer(Modifier.width(14.dp))
                // 七个键各自一颗独立胶囊，不再塞进一条大玻璃条 —— 参考图就是这么排的。
                // 每个键还挂自己的焦点，从设置/收藏/直播…退回来光标落回原处。
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val atFunc: (String) -> Modifier = { key ->
                        Modifier.focusRequester(topFuncRequester(key))
                    }
                    /*
                     * 「历史」是第一排最左边那颗功能键，按 ← 应该回到公告条 ——
                     * 公告就在它左手边同一行，光靠几何搜索会挑到下面第二排的分类导航上去。
                     */
                    val firstFuncMod = if (notices.isNotEmpty()) {
                        Modifier.onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            if (ev.key == Key.DirectionLeft) {
                                val target = if (noticeCollapsed) noticeDotFocus else noticeFocus
                                runCatching { target.requestFocus() }
                                true
                            } else false
                        }
                    } else Modifier
                    FuncButton("历史", firstFuncMod.then(atFunc("history"))) {
                        returnFuncKey = "history"; showHistory = true
                    }
                    FuncButton("直播", atFunc("live")) {
                        returnFuncKey = "live"; enterLive()
                    }
                    FuncButton("搜索", atFunc("search")) {
                        returnFuncKey = "search"; showSearch = true
                    }
                    FuncButton("收藏", atFunc("favorite")) {
                        returnFuncKey = "favorite"; showFavorite = true
                    }
                    FuncButton("推送", atFunc("push")) {
                        returnFuncKey = "push"; showPush = true
                    }
                    FuncButton("反馈", atFunc("feedback")) {
                        returnFuncKey = "feedback"; showFeedback = true
                    }
                    FuncButton("设置", atFunc("settings")) {
                        returnFuncKey = "settings"; currentTab = "设置"
                    }
                }
            }
        }

        // 参考图里顶栏与内容之间有一条极淡的分隔线，把「导航」和「内容」切开
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .height(1.dp)
                .background(Color(0x14FFFFFF))
        )

        // 内容区固定占满剩余高度(顶部标题栏之下的全部空间)
        androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()) {
        when (currentTab) {
            "点播" -> if (showSearch) {
                BackHandler {
                    showSearch = false
                    resumeSearch = false
                    detailFromSearch = false
                    markFuncBack("search")
                }
                SearchScreen(
                    sourceManager = sourceManager,
                    initialKeyword = pushSearchKeyword,
                    requestId = pushSearchReq,
                    restoreState = resumeSearch,
                    onOpenDetail = { d ->
                        // 记住来路：详情退出去要回搜索页（结果和关键字都还在），
                        // 而不是掉回推荐页
                        detailFromSearch = true
                        resumeSearch = true
                        currentDetail = d
                        showSearch = false
                    },
                    // TVBox 站的条目：进专属详情页，走另一条链路
                    onOpenSpider = { item ->
                        detailFromSearch = true
                        resumeSearch = true
                        currentSpiderItem = item
                        showSearch = false
                    },
                    onBack = {
                        showSearch = false
                        resumeSearch = false
                        detailFromSearch = false
                        markFuncBack("search")
                    }
                )
            } else {
                VodTab(
                    sourceManager = sourceManager,
                    homeNavFocus = vodHomeFocus,
                    // 功能键焦点表 / 公告数据：第二排要在 VodTab 内部画
                    funcFocusMap = topFuncFocus,
                    // 分类导航的焦点表：公告条按 ↓ 要落到「当前分类」那颗，海报区按 ↑ 也回这里
                    navFocusMap = navFocusMap,
                    onNavChanged = { vodNav = it },
                    navResetReq = navResetReq,
                    onNavResetDone = { navResetReq = 0 },
                    returnFuncKey = returnFuncKey,
                    onFuncFocusConsumed = { returnFuncKey = "" },
                    currentDetail = currentDetail,
                    onDetailChange = { d ->
                        currentDetail = d
                        // 从搜索页码进来的详情，退出（含"播放页 → 详情 → 退回"这条链）
                        // 一律回搜索页，并且恢复上次的关键字和结果
                        if (d == null && detailFromSearch && currentTab == "点播") {
                            detailFromSearch = false
                            resumeSearch = true
                            showSearch = true
                        }
                    },
                    currentSpiderItem = currentSpiderItem,
                    onSpiderItemChange = { item ->
                        currentSpiderItem = item
                        // 和采集源详情同一套来路逻辑：从搜索进来的，退出去回搜索页
                        if (item == null && detailFromSearch && currentTab == "点播") {
                            detailFromSearch = false
                            resumeSearch = true
                            showSearch = true
                        }
                    },
                    onSpiderPlay = { spiderItem, title, epName, url, headers ->
                        /*
                         * TVBox 站播放：和采集源共用一个播放器，差别有三点 ——
                         * 1. 地址已由站里 playerContent 换好，这里不再解析
                         * 2. 必须带 header（网盘/防盗链站没 header 直接 403）
                         */
                        playingVodId = spiderItem.vodId
                        playingVodName = spiderItem.name
                        playingPic = spiderItem.pic
                        playingEpName = epName
                        playingTitle = title
                        playingIsLive = false
                        showChannelList = false
                        playingUrl = url
                        val mark = skipManager.get(spiderItem.name)
                        playerController.play(url, startMs = mark.introStartMs, headers = headers)
                        if (mark.introStartMs > 0) {
                            android.widget.Toast.makeText(
                                context,
                                "已跳过片头 ${formatTime(mark.introStartMs)}",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    // 从播放页退回来时把焦点送回这一集（宿主里的 playingEpName 递进去）
                    playingSpiderEp = playingEpName,
                    playingSpiderId = playingVodId.ifBlank { playingVodName },
                    onSwitchTab = { t ->
                        returnFuncKey = if (t == "直播") "live" else "settings"
                        if (t == "直播") enterLive() else currentTab = t
                    },
                    onOpenSearch = { returnFuncKey = "search"; showSearch = true },
                    onOpenHistory = { returnFuncKey = "history"; showHistory = true },
                    onOpenFavorite = { returnFuncKey = "favorite"; showFavorite = true },
                    onOpenPush = { returnFuncKey = "push"; showPush = true },
                    onOpenFeedback = { returnFuncKey = "feedback"; showFeedback = true },
                    /*
                     * 空态里的引导：**跳到 TVBox 订阅，不再跳到「点播源」**（用户 2026-12-01）。
                     *
                     * 上一版只删了设置里的「点播源」入口，但这条跳转还在 ——
                     * 用户点首页影片时会被带到一个「已经被删掉入口」的页面，
                     * 看着就像界面坏了。
                     *
                     * 现在采集源不再让用户管理，缺源时的正确去向是 TVBox 订阅页。
                     */
                    onGoVodSources = {
                        openSettingsSection = "tvbox"
                        currentTab = "设置"
                    },
                    snapshot = vodSnapshot,
                    onSnapshot = { vodSnapshot = it }
                ) { detail, ep, url ->
                    playingVodId = detail.vodId
                    playingVodName = detail.name
                    playingPic = detail.pic
                    playingEpName = ep
                    playingTitle = "${detail.name} $ep"
                    // 点播播放：退出直播模式
                    playingIsLive = false
                    showChannelList = false
                    playingUrl = url
                    // 这部片设过片头跳过就直接从那儿开始（旧标记与新秒数都算）
                    val mark = skipManager.get(detail.name)
                    playerController.play(url, startMs = mark.introStartMs)
                    if (mark.introStartMs > 0) {
                        android.widget.Toast.makeText(
                            context, "已跳过片头 ${formatTime(mark.introStartMs)}", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            "直播" -> LiveTab(
                sourceManager = sourceManager,
                autoStart = liveAutoStart,
                autoStartUrl = liveAutoChannelUrl,
                autoStartName = liveAutoChannelName,
                cachedChannels = liveChannelsCache,
                cachedChannelsUrl = liveChannelsCacheUrl,
                onChannelsLoaded = { url, list ->
                    liveChannelsCache = list
                    liveChannelsCacheUrl = url
                },
                onAutoStarted = { liveAutoStart = false },
                onAddSource = {
                    // 一个源都没有时的正路：直接切到设置 → 直播源，用户不用自己找
                    openSettingsSection = "live"
                    currentTab = "设置"
                },
                playing = playingUrl.isNotEmpty(),
                onPlayChannel = { list, lines, idx ->
                    liveList = list
                    liveLines = lines
                    liveIdx = idx
                    playingIsLive = true
                    // 直播不进播放历史
                    playingVodId = ""
                    playingVodName = ""
                    playingPic = ""
                    playingEpName = ""
                    val base = list.getOrNull(idx)
                    val name = base?.name.orEmpty()
                    // 这个台上次能播的线路优先，别每次都从第 1 条开始撞死链
                    val chLines = lines[name].orEmpty()
                    val start = rememberedTvLineIdx(context, name, chLines)
                    liveLineIdx = start
                    val ch = chLines.getOrNull(start) ?: base
                    playingTitle = name
                    playingUrl = ch?.url.orEmpty()
                    if (ch != null && ch.url.isNotBlank()) {
                        // 记一份「上次看的频道」，开机自启 / 启动页面要靠它回到这个台
                        startupCfg.rememberChannel(name, ch.url)
                        playerController.play(ch.url, 0, isLive = true, headers = ch.headers)
                        // 用户主动进台：自动换线计数从头算
                        tvLiveGuard.reset()
                        // 进台信息条由播放页自己弹（LaunchedEffect(playingIsLive)）
                    }
                }
            )
            "设置" -> SettingsTab(
                sourceManager,
                debugFloat,
                { on ->
                    debugFloat = on
                    debugPrefs.edit().putBoolean("debug_float", on).apply()
                    // 开悬浮窗就是来排查问题的，顺手把记录打开；关掉就停，别在后台空跑
                    if (on) DebugLog.enable() else DebugLog.disable()
                },
                { showDebug = true },
                onSectionChanged = { settingsSubPage = it },
                onRequestLock = { lockParental(false) },
                startSection = openSettingsSection,
                onStartSectionConsumed = { openSettingsSection = null },
                onOpenLive = { enterLive() },
                onOpenPush = { showPush = true },
                // 顶部不再有「设置」按钮，设置页按 ↑ 停在菜单顶部
                settingsUpFocus = null
            )
        }
        }
    }

    // 调试悬浮窗：设置页不显示（那页本来就有开关和导出按钮），其余页面全程可见。
    // 摆在所有弹窗之前，保证退出确认/公告这些能盖在它上面。
    if (debugFloat && currentTab != "设置" && !showDebug) {
        Box(Modifier.fillMaxSize()) {
            DebugFloatPanel(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 62.dp, end = 16.dp)
            )
        }
    }

    // 弹窗/浮层必须写在主内容之后：Compose 里后声明的兄弟节点绘制在上层，
    // 放在主 Column 前面会被整块主内容盖住，看上去就像点了没反应。
    if (showExitConfirm) {
        ExitConfirmDialog(
            onCancel = { showExitConfirm = false },
            onConfirm = {
                showExitConfirm = false
                (context as? android.app.Activity)?.finish()
            }
        )
    }

    if (showFeedback) {
        // 反馈是弹窗，VodTab 没被拆掉，弹窗关掉时把「回来的光标位置」清掉：
        // 留着的话，下次因为别的原因重建点播页会莫名其妙跳到「反馈」上
        FeedbackDialog { showFeedback = false; returnFuncKey = ""; markFuncBack("feedback") }
    }

    // 公告全文弹窗
    if (showNotice && notices.isNotEmpty()) {
        // 关掉全文后光标要回公告条：弹窗里那颗「关闭」按钮跟着弹窗一起消失，
        // 不还回去的话遥控器就落到一片没焦点的空处，怎么按都不动
        NoticeDialog(notices) { showNotice = false; noticeFocusTick++ }
    }

    // 重要公告：启动就弹，点「我知道了」后同一个 id 不再弹；
    // 放在公告全文之后是为了盖住它，放在锁屏之前是为了让家长锁仍然优先
    ImportantNoticeHost(popupNotice, onPopupsAcked)

    // 调试浮层盖在最上层，方便边操作边看日志
    if (showDebug) {
        DebugOverlay(
            onClose = { showDebug = false },
            extraInfo = buildString {
                append("解码方式：")
                append(if (playerController.softDecode) "强制软解" else "自动（硬解优先）")
                append("\n视频解码：")
                append(playerController.videoDecoder.ifBlank { "—（还没开始播）" })
                append("\n音频解码：")
                append(playerController.audioDecoder.ifBlank { "—（还没开始播）" })
            }
        )
    }

    // 家长锁：放在最后才会盖在包括弹窗在内的所有内容之上。
    // 返回键也由它吞掉 —— 锁屏期间不能靠返回退出，否则等于没锁。
    ParentalLockHost(
        locked = parentalLocked,
        cfg = parentalCfg,
        timeUp = parentalTimeUp,
        onUnlocked = {
            ParentalSession.onUnlocked()
            parentalTimeUp = false
            parentalLocked = false
        }
    )

}

/**
 * 直播页。
 *
 * @param autoStart     进入本页后是否立刻起播第一个频道(只在刚从其他页切过来时为 true)
 * @param onAutoStarted 已经起播，回调上层把标记清掉；否则从播放页返回会再次自动播，陷入死循环
 * @param onPlayChannel 起播指定频道，同时把整份频道列表交给播放器，供左右键换台使用
 * @param onAddSource   首次安装一个源都没有时，空态里的「去添加直播源」按钮，跳到设置 → 直播源
 */
@Composable
fun LiveTab(
    sourceManager: SourceManager,
    autoStart: Boolean = false,
    // 自动起播时优先停在哪个台（开机自启 / 启动页面选「上次频道」时用）
    autoStartUrl: String = "",
    autoStartName: String = "",
    // 切走再切回时直接用的频道缓存（避免每次都重新联网加载）
    cachedChannels: List<LiveChannel> = emptyList(),
    cachedChannelsUrl: String = "",
    onChannelsLoaded: (String, List<LiveChannel>) -> Unit = { _, _ -> },
    onAutoStarted: () -> Unit = {},
    onAddSource: () -> Unit = {},
    // 列表用归并后的频道；lines 是「台名 -> 该台所有线路」，播放时左右键切源用
    onPlayChannel: (List<LiveChannel>, Map<String, List<LiveChannel>>, Int) -> Unit,
    // 正在播放时直播页并没有被移出组合，测速得知道这件事：播放期间绝不去抢上游通道
    playing: Boolean = false
) {
    // 有缓存就直接用，切回直播页不再转圈；没有才从空开始
    var channels by remember { mutableStateOf(cachedChannels) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var selectedGroup by remember { mutableStateOf<String?>(null) }
    // 按屏幕宽度决定频道格子的列数（电视 4 列 / 手机 3 列）
    val screenWidthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val context = androidx.compose.ui.platform.LocalContext.current
    // 手机网页加了直播源后自增，触发重新加载
    var reloadTick by remember { mutableStateOf(0) }
    // 下一次加载是否跳过缓存(手动重试、手机端改过源时为 true；从播放页返回则为 false，直接命中缓存)
    var forceReload by remember { mutableStateOf(false) }
    // 顶部非阻断提示：源站超时、显示的是上次列表之类
    var notice by remember { mutableStateOf("") }
    // 频道测速结果：url -> 结果。
    // 放在 LiveSpeedStore 里（不是这里的 remember）：退出播放再回来、切分组再切回来，
    // 结果都还在，用户不会再遇到「刚测完就变回未测速」。
    val speeds = LiveSpeedStore.results
    // 手动点「测速」时自增，重新跑一轮
    var probeTick by remember { mutableStateOf(0) }
    // 测速进度/限流提示（单独放，别去覆盖源站加载的提示 notice）
    var probeHint by remember { mutableStateOf("") }
    // 全天节目单
    var showGuide by remember { mutableStateOf(false) }
    var guideIdx by remember { mutableStateOf(0) }

    // ===== 台标 / EPG =====
    val liveExtras = remember { LiveExtras(context) }
    // EPG 是普通对象里的数据，加载完自增一下让列表重组
    var epgRev by remember { mutableStateOf(0) }
    LaunchedEffect(channels.size, liveExtras.epgEnabled) {
        if (channels.isEmpty() || !liveExtras.epgEnabled) return@LaunchedEffect
        withContext(Dispatchers.IO) { EpgStore.load(context, liveExtras.epgUrl) }
        epgRev++
    }

    // ===== 直播源选择 =====
    // 以前把所有源的频道混在一起，同一个台重复好几遍；现在只加载选中的那一份列表
    val initialSources = remember { sourceManager.getLiveSources() }
    var liveSources by remember { mutableStateOf(initialSources) }
    var activeUrl by remember {
        mutableStateOf(
            sourceManager.getActiveLiveUrl().takeIf { it.isNotBlank() && it in initialSources }
                ?: initialSources.firstOrNull().orEmpty()
        )
    }
    var showSourcePicker by remember { mutableStateOf(false) }

    if (showSourcePicker) {
        LiveSourcePickerDialog(
            sources = liveSources,
            activeUrl = activeUrl,
            onDismiss = { showSourcePicker = false },
            onPick = { picked ->
                showSourcePicker = false
                if (picked != activeUrl) {
                    activeUrl = picked
                    sourceManager.saveActiveLiveUrl(picked)
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        PushBridge.commands.collect { cmd ->
            if (cmd is PushCommand.ReloadSources && cmd.liveChanged) {
                // 手机端可能刚加了源，列表要跟着刷新；选中的源若被删掉则回退到第一个
                val latest = sourceManager.getLiveSources()
                liveSources = latest
                // 推送端在原列表为空时会顺手把新源设为「当前源」，这里跟着切过去。
                // 不然页面上还停在旧源（或者空态），用户会以为推送没生效。
                val pushedActive = sourceManager.getActiveLiveUrl()
                activeUrl = when {
                    pushedActive.isNotBlank() && pushedActive in latest -> pushedActive
                    activeUrl in latest -> activeUrl
                    else -> latest.firstOrNull().orEmpty()
                }
                // 设置页收到推送后已经用 prefetch 拉过一遍，缓存是热的。
                // 这时候再 force 一次等于白等一轮源站响应，推完源点直播就变成「加载中」了。
                forceReload = !LiveSourceLoader.isFresh(activeUrl)
                reloadTick++
            }
        }
    }

    LaunchedEffect(reloadTick, activeUrl) {
        if (activeUrl.isBlank()) {
            loading = false
            // 这里不写「请到设置里添加」的长句了：空态自己有标题、说明和按钮
            error = "还没有直播源"
            channels = emptyList()
            return@LaunchedEffect
        }
        // 切走再切回（缓存的是同一个源）且不要求强刷：直接用缓存，别重新联网
        if (!forceReload && channels.isNotEmpty() && cachedChannelsUrl == activeUrl) {
            loading = false
            return@LaunchedEffect
        }
        // 手动重试 / 手机端改过源 → 跳过缓存重新拉；从播放页返回 → 命中缓存，秒开
        val force = forceReload
        forceReload = false
        loading = true
        error = ""
        var staleMsg = ""
        val loaded = LiveSourceLoader.load(activeUrl, force)
        val parsed = loaded.text?.let { M3uParser.parse(it) } ?: emptyList()
        if (loaded.stale) staleMsg = "源站没响应，显示的是上次加载的频道"
        loading = false
        if (parsed.isEmpty()) {
            // 已经有列表时不要清空：源站偶发超时不该让用户面对一块空白
            if (channels.isEmpty()) {
                error = loaded.error.ifBlank { "这个源没加载到频道" }
            } else {
                staleMsg = (loaded.error.ifBlank { "刷新失败" }) + "，显示的是上次的频道"
            }
        } else {
            val groupBefore = selectedGroup
            channels = parsed
            onChannelsLoaded(activeUrl, parsed)
            // 分组还在就保留当前分组，不然每次刷新都会跳回「全部」
            if (groupBefore != null && parsed.none { it.group == groupBefore }) selectedGroup = null
            if (autoStart) {
                // 刚切到直播页：直接起播，不用先点列表。
                // 优先上次看的那个台（地址可以在任意一条线路上），换过源再按台名兜底
                onAutoStarted()
                val autoMerged = LiveMerge.merge(parsed)
                val byUrlKey = if (autoStartUrl.isNotBlank()) {
                    autoMerged.lines.entries.firstOrNull { e -> e.value.any { it.url == autoStartUrl } }?.key
                } else null
                val byName = if (autoStartName.isNotBlank()) {
                    autoMerged.channels.indexOfFirst {
                        LiveMerge.keyOf(it.name) == LiveMerge.keyOf(autoStartName)
                    }
                } else -1
                val startIdx = when {
                    byUrlKey != null -> autoMerged.channels.indexOfFirst { it.name == byUrlKey }
                    byName >= 0 -> byName
                    else -> -1
                }
                // 上次那个台在这份源里找不到：不要替用户播第一个，留在频道列表自己挑
                if (startIdx >= 0) {
                    onPlayChannel(autoMerged.channels, autoMerged.lines, startIdx)
                }
            }
        }
        notice = staleMsg
    }

    if (loading && channels.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("加载中...", color = TextGray, fontSize = 16.sp)
        }
        return
    }
    if (channels.isEmpty()) {
        // 首次安装一个源都没有：不是「加载失败」，是「还没配置」，文案和按钮都不该按故障处理
        val noSource = liveSources.isEmpty()
        // 这一屏只有文字和两个按钮，Compose 初次分配焦点时通常落在顶栏上，
        // 于是「去添加直播源」看着是亮蓝的，按确认却没反应，得先按一下方向键把焦点找回来。
        // 空态一出现就显式把焦点放到主按钮上（没源→去添加；有源拉不到→切换源）。
        val emptyPrimaryFocus = remember { FocusRequester() }
        LaunchedEffect(noSource) {
            // 等这一帧的按钮真正注册进焦点树，立刻 requestFocus 会落空
            kotlinx.coroutines.delay(100)
            runCatching { emptyPrimaryFocus.requestFocus() }
        }
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                if (noSource) "还没有直播源" else error.ifBlank { "未加载到频道" },
                color = Color.White,
                fontSize = if (noSource) 20.sp else 15.sp,
                fontWeight = if (noSource) FontWeight.Bold else FontWeight.Normal
            )
            if (noSource) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "在设置里粘贴一条 m3u / txt 直播源地址，或用手机推送页扫码添加，添加完回到这里就会自动加载",
                    color = Color(0xFF6B7280),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 620.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (noSource) {
                    // 主按钮：直接进「设置 → 直播源」，不用用户自己找
                    TvChip(
                        "去添加直播源",
                        selected = true,
                        modifier = Modifier.focusRequester(emptyPrimaryFocus)
                    ) { onAddSource() }
                } else {
                    // 源是有的，只是这次没拉到：给切换源 + 重试
                    TvChip(
                        "切换直播源",
                        modifier = Modifier.focusRequester(emptyPrimaryFocus)
                    ) { showSourcePicker = true }
                }
                TvChip("重试") { forceReload = true; reloadTick++ }
            }
        }
        return
    }

    // 同一个台的多路源合并成一条：列表不再一屏好几个 CNN，
    // 其余线路收在 lines 里，播放时左右键切换
    val mergedLive = remember(channels) { LiveMerge.merge(channels) }
    val displayList = mergedLive.channels

    // 频道列表一出来就在后台把台标拉进缓存，滚到哪一屏都是现成的图。
    //
    // 并发必须卡死：以前是一次性把 240 个请求全塞给 ImageLoader，而 OkHttp 对同一个域名
    // 只放 5 个并发，可视区域那十几个格子的请求就排在两百多个预热请求后面 ——
    // 越预热越慢，台标要等一分钟才出来。现在一次只发 4 个，等这一批跑完再发下一批，
    // 用户滚动触发的请求永远排在前面；另外先等 1.2 秒让首屏自己抢带宽。
    val logoContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(displayList.size) {
        if (displayList.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(1_200)
        // 以前只预热前 64 个，后面的台一滚到就现场下单，看着就是「一个个往外蹦」。
        // 现在整份列表都过一遍：每批 4 个、批间歇 20ms，前台可见区域的请求照样插队。
        prefetchLogos(logoContext, liveExtras, displayList.map { it.name }.distinct().take(400))
    }

    val groups = displayList.flatMap { if (it.groups.isEmpty()) listOf(it.group) else it.groups }.distinct()

    // 全天节目单：在直播页也能直接看，不必先进播放页
    if (showGuide) {
        BackHandler { showGuide = false }
        EpgGuideScreen(
            channels = displayList,
            initialIndex = guideIdx,
            liveExtras = liveExtras,
            onPlay = { i ->
                showGuide = false
                onPlayChannel(displayList, mergedLive.lines, i)
            },
            onBack = { showGuide = false }
        )
        return
    }

    Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.width(220.dp).fillMaxHeight().background(Color(0xFF111827))) {
            items(groups) { group ->
                Box(Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) {
                    TvChip(group, selected = selectedGroup == group) { selectedGroup = group }
                }
            }
        }
        val g = selectedGroup
        val displayChannels = if (g == null) displayList else displayList.filter { it.inGroup(g) }

        /*
         * ===== 测速 =====
         *
         * 分两种，互不打扰：
         *
         *  1. **自动**（默认）：只测「此刻真正显示在屏幕上的那些频道」，往下翻就翻到哪测到哪。
         *     以前是固定的「前 40 个」：用户翻到第 300 个时屏幕上还是一片灰，
         *     而 1~40 早就测过了 —— 白打 40 个请求，还测不到用户正在看的东西。
         *  2. **手动**：点「测速」才把**当前分组的全部频道**逐个测一遍，右上角显示进度，
         *     按钮同时变成「停止测速」，随时可以停。
         *
         * 两种都必须守 v2.2.35 的教训：这类面板（响应头里带 R2H-Upstream-* 的「组播转单播」
         * 网关）按**并发会话**分配上游通道，6 路并发就能把整站打成 503、连正常播放一起掐掉。
         * 所以永远只有一个探测在飞（LiveSpeedProbe 里全局单飞）、串行、单台 48KB/1.2 秒，
         * 连续 3 个被限流就整轮停手。
         */
        val gridState = rememberLazyGridState()
        val playingNow by rememberUpdatedState(playing)
        // 手动测速是否正在跑：按钮文案、自动测速让路都要看它
        var manualProbing by remember { mutableStateOf(false) }

        // 「屏幕上能看到的频道」（含预加载的相邻行），自动测速只认这一份。
        // key 用 displayList + 分组而不是 displayChannels：后者是每次重组现算的新 List，
        // 拿它当 key 等于每帧都重建一次派生状态。
        val visibleTargets by remember(displayList, selectedGroup) {
            derivedStateOf {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { vi ->
                    displayChannels.getOrNull(vi.index)?.let { it.url to it.headers }
                }
            }
        }

        // ===== 自动：跟着可见区域走，滚到哪测到哪 =====
        LaunchedEffect(activeUrl, playing, manualProbing, channels.size) {
            if (playing || manualProbing || channels.isEmpty()) return@LaunchedEffect
            LiveSpeedStore.loadOnce(context)
            snapshotFlow { visibleTargets }
                .collectLatest { targets ->
                    for ((url, headers) in targets) {
                        // 先等一小会儿再动手：用户正在快速滚动时 collectLatest 会取消这一轮，
                        // 别在滚动途中一个接一个地敲服务器（滚动停稳后才会真的测）
                        kotlinx.coroutines.delay(AUTO_GAP_MS)
                        // 刚测过（10 分钟内）的不重复打服务器：来回滚动不会反复发请求
                        if (LiveSpeedStore.isFresh(url, AUTO_FRESH_MS)) continue
                        if (playingNow || LiveSpeedProbe.isCoolingDown()) break
                        val r = LiveSpeedProbe.probe(url, headers)
                        // 「跳过」= 另一路探测正在跑，不是这个台的问题，别拿它覆盖已有结果
                        if (r.message != LiveSpeedProbe.MSG_SKIPPED) LiveSpeedStore.put(context, r)
                    }
                }
        }

        // ===== 手动：整个分组逐个测 =====
        // key 里**不放 playing**：开播走循环里的 playingNow 判断就停，否则「开播→退出」会让
        // 整轮几百个台又从第一个重来（用户会觉得按钮自己乱动）。
        LaunchedEffect(probeTick, activeUrl) {
            if (probeTick <= 0 || playing || displayChannels.isEmpty()) return@LaunchedEffect
            LiveSpeedStore.loadOnce(context)
            manualProbing = true
            val total = displayChannels.size
            var throttleHits = 0
            var hint = ""
            try {
                for ((i, ch) in displayChannels.withIndex()) {
                    probeHint = "测速中 ${i + 1}/$total · 再点一次可停"
                    // 中途开播：立刻收手，别跟正在看的画面抢上游通道
                    if (playingNow) { hint = ""; break }
                    if (LiveSpeedProbe.isCoolingDown()) {
                        hint = "源站刚回过 503，先歇 20 秒再测（这段时间别去点频道）"
                        break
                    }
                    val r = LiveSpeedProbe.probe(ch.url, ch.headers)
                    // 手动测速是用户主动要的结论：哪怕是「可播放」的台，也按这次实测结果覆盖
                    if (r.message != LiveSpeedProbe.MSG_SKIPPED) {
                        LiveSpeedStore.put(context, r, keepPlayable = false)
                    }
                    if (r.message == LiveSpeedProbe.MSG_THROTTLED || r.message.startsWith("HTTP 50")) {
                        throttleHits++
                        if (throttleHits >= 3) {
                            hint = "源站开始回 503（测速请求太密被限流），本轮已停手，等半分钟再试"
                            break
                        }
                    } else {
                        throttleHits = 0
                    }
                    kotlinx.coroutines.delay(MANUAL_GAP_MS)
                }
            } finally {
                // 中途被取消（开播 / 离开页面 / 点停止）也要走到这里：落盘 + 复位状态，
                // 不然下次进来会看到一个永远转着的「测速中」
                manualProbing = false
                // 这一轮结束了：把触发计数清回 0，别让后续重组（换分组、退播放页）又悄悄跑一遍
                probeTick = 0
                LiveSpeedStore.persist(context, force = true)
                // 正常跑完就收掉提示；被限流就留一句原因在顶部
                probeHint = hint
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TvChip("源：" + liveSourceName(activeUrl)) { showSourcePicker = true }
                Spacer(Modifier.width(12.dp))
                Text(
                    "${selectedGroup ?: "全部频道"} · 共 ${displayChannels.size} 个 · 返回键回首页",
                    color = TextGray, fontSize = 13.sp
                )
                Spacer(Modifier.width(12.dp))
                // 手动 = 测当前分组全部；跑起来之后这个按钮变成「停止测速」
                TvChip(if (manualProbing) "停止测速" else "测速") {
                    probeTick = if (manualProbing) 0 else probeTick + 1
                }
                Spacer(Modifier.width(8.dp))
                TvChip("节目单") {
                    guideIdx = channels.indexOfFirst { it.url == displayChannels.first().url }
                        .coerceAtLeast(0)
                    showGuide = true
                }
                if (probeHint.isNotEmpty()) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        probeHint,
                        color = Color(0xFF60A5FA), fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (notice.isNotEmpty()) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        notice,
                        color = Color(0xFFF59E0B), fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            LazyVerticalGrid(
                // 电视(宽屏)4 列，手机 3 列 —— 手机 4 列的话台标和台名挤在一起看不清
                columns = GridCells.Fixed(if (screenWidthDp >= 600) 4 else 3),
                state = gridState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                gridItems(displayChannels.mapIndexed { i, c -> i to c }) { pair ->
                    val i = pair.first
                    val ch = pair.second
                    val srcCount = mergedLive.lines[ch.name]?.size ?: 1
                    TvCard(
                        Modifier.fillMaxWidth(),
                        onClick = { onPlayChannel(displayChannels, mergedLive.lines, i) }
                    ) { focused ->
                        val sp = speeds[ch.url]
                        // remember(epgRev) 让 EPG 加载完成后这一项跟着重组
                        val prog = remember(epgRev) { EpgStore.currentProgram(ch.name) }
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ChannelLogo(liveExtras.logoUrls(ch.name), fallback = ch.name)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            ch.name,
                                            color = if (focused) Color.White else Color(0xFFE5E7EB),
                                            fontSize = 15.sp,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (srcCount > 1) {
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "${srcCount}源",
                                                color = Color(0xFF93C5FD),
                                                fontSize = 10.sp,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                    if (prog != null) {
                                        Text(
                                            prog.title,
                                            color = if (focused) Color(0xFFBFDBFE) else Color(0xFF7C8AA3),
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(7.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(speedDotColor(sp))
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    speedLabel(sp),
                                    color = Color(0xFF6B7280),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 点播页 */
@Composable
fun VodTab(
    sourceManager: SourceManager,
    currentDetail: VodDetail? = null,
    onDetailChange: (VodDetail?) -> Unit = {},
    // TVBox 站的条目：和 currentDetail 平行的另一条详情链路（页面也不同）
    currentSpiderItem: VodItem? = null,
    onSpiderItemChange: (VodItem?) -> Unit = {},
    // TVBox 条目播放：地址已经在 SpiderDetailScreen 里换好了，这里只负责起播
    onSpiderPlay: (item: VodItem, title: String, epName: String, url: String, headers: Map<String, String>) -> Unit =
        { _, _, _, _, _ -> },
    /**
     * 当前正在播的那一集（TVBox 站）。
     *
     * 从播放页退回详情时要靠它把焦点放回原处 —— `VodTab` 拿不到宿主里的
     * `playingEpName`，只能由调用方递进来（用户 2026-11-28 要求）。
     */
    playingSpiderEp: String = "",
    /** 正在播的是哪一部（用来判断「是不是同一部片」，防止拿上一部片的集名去匹配） */
    playingSpiderId: String = "",
    onSwitchTab: (String) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenFavorite: () -> Unit = {},
    onOpenPush: () -> Unit = {},
    // 推荐页功能键里的「反馈」：顶栏改版后从顶部挪到这里
    onOpenFeedback: () -> Unit = {},
    snapshot: VodSnapshot? = null,
    onSnapshot: (VodSnapshot?) -> Unit = {},
    // 没有点播源时的引导：直接切到「设置 → 点播源」，不用先进设置菜单自己找
    onGoVodSources: () -> Unit = {},
    // 宿主持有的「推荐」焦点。顶栏往下、海报往上，都落到这颗按钮上
    homeNavFocus: FocusRequester? = null,
    /*
     * 分类导航的焦点表：宿主也要用 —— 公告条在第一排，按 ↓ 要落到「当前分类」那颗。
     * 两边共用同一批 FocusRequester，否则 requestFocus 会落到没挂到界面上的实例。
     */
    navFocusMap: MutableMap<String, FocusRequester>? = null,
    // 把当前导航报给宿主
    onNavChanged: (String) -> Unit = {},
    // 宿主在分类页按返回时递进来的「回推荐」请求（0 = 没有请求）。
    // VodTab 一直挂在组合里，单改快照并不能让它换页，只能这样递信号进去。
    navResetReq: Int = 0,
    // 回执：处理完让宿主把请求清回 0，否则下次重组(切 tab 再回来)
    // 会拿这条旧请求把用户刚选的分类又顶掉。
    onNavResetDone: () -> Unit = {},
    // 功能键的焦点表由宿主持有（按钮画在宿主的第一排），这里只借用同一个 map
    funcFocusMap: MutableMap<String, FocusRequester>? = null,
    // 从第一排哪个功能键离开的（history/live/search/…）：回来时光标要落回那个键
    returnFuncKey: String = "",
    // 取走就清掉，免得下次普通进入也往那个键上跳
    onFuncFocusConsumed: () -> Unit = {},
    onPlay: (VodDetail, String, String) -> Unit
) {
    var keyword by remember { mutableStateOf("") }
    // 有快照就用快照初始化：从播放页或别的 tab 回来，页面原样还原
    var items by remember { mutableStateOf(snapshot?.items ?: emptyList()) }
    // 当前分类列表是不是豆瓣榜单。豆瓣条目没有地区/年份，这类分类不能再走采集站筛选。
    var navFromDouban by remember {
        val snap = snapshot
        val restored = if (snap != null) snap.cache[snap.nav]?.fromDouban == true else false
        mutableStateOf(restored)
    }
    // 上次成功加载的推荐页（落盘）。冷启动直接拿它铺满屏幕，一个请求都不发，
    // 后台再悄悄刷新 —— 不用每次打开 App 都先看一遍「加载中」。
    // 校验 api 还在当前源列表里：源被删掉/换了就别拿旧站的片单，点开也查不到。
    val bootCache = remember {
        HomeCache.peek()?.takeIf { c ->
            c.items.isNotEmpty() && sourceManager.getVodSources().any { it.apiUrl == c.api }
        }
    }
    var categories by remember {
        mutableStateOf(
            snapshot?.categories?.takeIf { it.isNotEmpty() }
                ?: bootCache?.categories ?: emptyList()
        )
    }
    // 有快照/缓存时首帧就是海报，这时候亮「加载中」等于自己盖住内容；
    // 真的什么都没有（首次安装）才从转圈开始，也避免先闪一下「暂无内容」。
    var loading by remember {
        val hasData = (snapshot != null && (snapshot.items.isNotEmpty() || snapshot.recommend.isNotEmpty())) ||
            bootCache != null
        mutableStateOf(!hasData)
    }
    var recommend by remember {
        mutableStateOf(
            snapshot?.recommend?.takeIf { it.isNotEmpty() }
                ?: bootCache?.items ?: emptyList()
        )
    }
    // 各导航项首次加载后的列表缓存：切回来直接把上次的内容放回去，不再重复请求。
    // 换成别的点播源(apiUrl 变)时整份作废，别把上一个源的数据显示出来。
    var navCache by remember {
        var base = snapshot?.cache ?: emptyMap()
        // 冷启动：把上次落盘的四个大分类首屏直接填进来。
        // 猫眼这类源一个分类要串 5~8 个子类，不预填的话切过去就是十几秒转圈。
        // 换源时下面的 LaunchedEffect(apiUrl) 会整份清掉，不会串源。
        if (snapshot == null && bootCache != null) {
            bootCache.navs.forEach { (nav, list) ->
                if (nav != "推荐" && list.isNotEmpty()) base = base + (nav to NavSnapshot(list, ""))
            }
        }
        // 推荐页已经有内容（缓存/快照）就顺手把它的快照补上，
        // 否则从分类返回推荐会被当成「没加载过」，又转一次圈
        mutableStateOf<Map<String, NavSnapshot>>(
            if (base["推荐"] == null && recommend.isNotEmpty()) {
                base + ("推荐" to NavSnapshot(recommend, ""))
            } else base
        )
    }
    /*
     * 冷启动要重刷四个大分类。
     *
     * 原来那个「navCache[it] == null 才去拉」的条件永远不成立：磁盘缓存已经把
     * navCache 填满了，于是关掉再打开 App，四个分类一直显示上次那份旧数据。
     * 现在改成「本进程第一次进点播页，四个分类无条件重刷一遍」——
     * 不依赖磁盘里到底有没有 navs（没存过缓存的那台机器同样要刷）。
     * 判断放在下面那个 LaunchedEffect 里做（见 LaunchRefresh）。
     */
    // 当前使用的源索引(线路切换)
    var sourceIndex by remember {
        // 冷启动用缓存里记的那个源：片单是它拉的，详情也得回它查，不然会串片
        val cachedIdx = if (snapshot == null && bootCache != null) {
            sourceManager.getVodSources().indexOfFirst { it.apiUrl == bootCache.api }
        } else -1
        mutableStateOf(snapshot?.sourceIndex ?: if (cachedIdx >= 0) cachedIdx else 0)
    }
    // ===== 导航与筛选状态 =====
    var selectedNav by remember { mutableStateOf(snapshot?.nav ?: "推荐") }
    // 详细筛选条(类型/地区/排序/年代)是否展开：首次进分类默认收起，
    // 再点一次当前分类才展开，第三次点击收起
    var filtersOpen by remember { mutableStateOf(snapshot?.filtersOpen ?: false) }
    var activeTypeId by remember { mutableStateOf(snapshot?.typeId ?: "") }
    var filterArea by remember { mutableStateOf(snapshot?.area ?: "全部") }
    var filterYear by remember { mutableStateOf(snapshot?.year ?: "全部") }
    var filterOrder by remember { mutableStateOf(snapshot?.order ?: "近期热度") }
    // 豆瓣分类的筛选维度：榜单标签 + 排序。豆瓣接口原生支持（tag / sort），
    // 选了之后仍然走豆瓣图床，图片不会因为筛选而变慢。
    // 按导航分开记：在「热门电影」选了「日本」，切到「热门电视」不该带着这个标签。
    var doubanFilter by remember { mutableStateOf<Map<String, Pair<String, String>>>(emptyMap()) }
    // 当前导航（豆瓣分类）选中的榜单标签 / 排序
    val doubanTag = doubanFilter[selectedNav]?.first.orEmpty()
    val doubanSort = doubanFilter[selectedNav]?.second ?: "recommend"
    // 当前源不认 area/year：筛选只能本地做，结果会比预期少，界面上要说清楚
    var serverFilterUnsupported by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 从详情页退回来时，把焦点放回刚点开的那部片，不用从头再翻一遍。
    // 从快照恢复：进播放会把 VodTab 拆掉，不留一份就丢了。
    var lastOpenedVodId by remember { mutableStateOf(snapshot?.lastOpenedVodId ?: "") }
    val cardFocus = remember { mutableMapOf<String, FocusRequester>() }
    val gridState = rememberLazyGridState()
    // 分类页续加载：首屏已经翻到第 6 页（fetchNavItems 里 1..6），往下从这里接
    var navPage by remember { mutableStateOf(7) }
    var navMoreBusy by remember { mutableStateOf(false) }
    var navNoMore by remember { mutableStateOf(false) }

    // 离开组合（进播放、切到直播/设置）之前，把页面状态交给宿主存一份
    DisposableEffect(Unit) {
        onDispose {
            onSnapshot(
                VodSnapshot(
                    nav = selectedNav,
                    items = items,
                    categories = categories,
                    recommend = recommend,
                    typeId = activeTypeId,
                    area = filterArea,
                    year = filterYear,
                    order = filterOrder,
                    filtersOpen = filtersOpen,
                    sourceIndex = sourceIndex,
                    cache = navCache,
                    lastOpenedVodId = lastOpenedVodId
                )
            )
        }
    }
    // 源配置可能被手机网页改动，所以用可变状态而不是一次性 remember
    var vodSources by remember { mutableStateOf(sourceManager.getVodSources()) }
    val apiUrl = vodSources.getOrNull(sourceIndex)?.apiUrl ?: ""
    // 子分类/筛选用的采集源：优先暴风，没有暴风或暴风拉不到才换别的可用源。
    // 豆瓣只负责大类榜单，筛选必须回到采集站（豆瓣没有地区/年份/细分类型）。
    var filterApi by remember { mutableStateOf(apiUrl) }
    var filterCategories by remember { mutableStateOf(categories) }
    val filterCatCache = remember { mutableMapOf<String, List<VodCategory>>() }
    // 换源之后旧缓存全部作废。首次组合不清 —— 那时 apiUrl 是从快照还原出来的，
    // 清掉等于把刚恢复的缓存又扔了。
    var apiReady by remember { mutableStateOf(false) }
    LaunchedEffect(apiUrl) {
        if (!apiReady) {
            apiReady = true
            return@LaunchedEffect
        }
        navCache = emptyMap()
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 收藏：详情页要判断这部片收藏过没有。这里自己建一份（和首页那份共用同一个 prefs），
    // favVersion 用来在收藏/取消之后触发重组。
    val favoriteManager = remember { FavoriteManager(ctx) }
    var favVersion by remember { mutableStateOf(0) }

    fun toast(msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun resetFilters() {
        filterArea = "全部"
        filterYear = "全部"
        filterOrder = "近期热度"
    }

    /**
     * 豆瓣分类的「榜单 / 排序」筛选。
     *
     * 不走采集站那套（地区 / 年代 / 子分类），直接换豆瓣接口的 tag / sort 重新拉；
     * 图片依然走豆瓣 CDN —— 所以筛选不会把「分类页加载快」这个好处丢掉。
     */
    /*
     * 筛选条展开时预热同组的其他标签。
     *
     * 「第一次点某个标签」本来必然要等一趟豆瓣（20~40 条 + 解析，1~2 秒）。
     * 但用户展开筛选条的那一刻，接下来要点哪个标签是有限几种可能 ——
     * 趁他在读选项的这几秒先把第一页拉回来，点下去就是 0 请求。
     *
     * 克制的地方：每个分类每个进程只预取一轮；只拉第一页（20 条）；
     * 两个一组串行，不跟当前列表的图片抢带宽；已缓存的标签直接跳过。
     */
    val doubanPrefetched = remember { mutableSetOf<String>() }
    fun prefetchDoubanTags(nav: String) {
        // 体育页在抢带宽嗅探线路时，豆瓣标签预取先让路（用户 2026-11-28 要求）
        if (com.libretv.tv.data.BgGate.skip()) return
        val spec = doubanNavSpec(nav) ?: return
        if (!doubanPrefetched.add(nav)) return
        val tags = doubanNavTags(nav)
        if (tags.size <= 1) return
        val sort = doubanFilter[nav]?.second ?: "recommend"
        scope.launch {
            withContext(Dispatchers.IO) {
                tags.chunked(2).forEach { part ->
                    part.map { tag ->
                        async {
                            if (DoubanBrowseCache.get(spec.first, tag, sort) != null) return@async
                            val list = runCatching {
                                DoubanApi.hotItems(spec.first, tag, 20, 6, 0, sort)
                            }.getOrDefault(emptyList())
                            if (list.isNotEmpty()) {
                                DoubanBrowseCache.put(
                                    spec.first, tag, sort, list.map { doubanToVod(it) }
                                )
                            }
                        }
                    }.forEach { it.await() }
                }
            }
        }
    }

    fun applyDoubanFilter(tag: String, sort: String) {
        val nav = selectedNav
        val spec = doubanNavSpec(nav) ?: return
        doubanFilter = doubanFilter + (nav to (tag to sort))

        /*
         * 这个组合点过：直接铺，一个请求都不发。
         *
         * 筛选条的标签就那么几个、排序三种，用户来回点的往往是刚才看过的那几个 ——
         * 以前每点一次都重新拉两页（两个请求 + 两次解析），退回来再点还是重新拉，
         * 电视上就表现成「筛选一点就转两秒」。缓存 10 分钟，够覆盖一轮来回比较。
         */
        DoubanBrowseCache.get(spec.first, tag, sort)?.let { hit ->
            items = hit
            navFromDouban = true
            navCache = navCache + (nav to NavSnapshot(hit, "", true))
            loading = false
            // 预取塞进去的只有第一页：后台把第二页补上，用户往下翻时不用再等
            if (hit.size <= 24) scope.launch {
                val more = withContext(Dispatchers.IO) {
                    runCatching { DoubanApi.hotItems(spec.first, tag, 20, 3, 20, sort) }
                        .getOrDefault(emptyList())
                }.map { doubanToVod(it) }
                val all = (hit + more).distinctBy { it.vodId }
                DoubanBrowseCache.put(spec.first, tag, sort, all)
                if (selectedNav == nav) items = all
            }
            return
        }

        scope.launch {
            loading = true
            /*
             * 两页拆成「先出第一页、再补第二页」。
             *
             * 以前是 p1/p2 并发、等两页都回来才一次性显示 —— 首屏要等最慢的那个请求。
             * 电视上第一页（20 条）就够铺满屏幕了，第二页只是往下翻的补充；
             * 先把自己有的铺上去，用户点完标签立刻看到变化，第二页在后台补上即可。
             */
            val first = withContext(Dispatchers.IO) {
                runCatching { DoubanApi.hotItems(spec.first, tag, 20, 3, 0, sort) }
                    .getOrDefault(emptyList())
            }.map { doubanToVod(it) }

            if (selectedNav == nav && first.isNotEmpty()) {
                items = first
                navFromDouban = true
                loading = false
            }

            val second = withContext(Dispatchers.IO) {
                runCatching { DoubanApi.hotItems(spec.first, tag, 20, 3, 20, sort) }
                    .getOrDefault(emptyList())
            }.map { doubanToVod(it) }

            val list = (first + second).distinctBy { it.vodId }
            // 期间用户可能已经切了分类：只认还在这个分类上的结果
            if (selectedNav == nav) {
                if (list.isNotEmpty()) {
                    items = list
                    navFromDouban = true
                    navCache = navCache + (nav to NavSnapshot(list, "", true))
                    DoubanBrowseCache.put(spec.first, tag, sort, list)
                } else {
                    /*
                     * 豆瓣这一路没数据，回落采集站。
                     *
                     * 2026-11-15 反馈：「热门动漫 → 动画」点开整片空白。
                     * 这一路豆瓣根本没有对应片单（movie_animation 返回 404），
                     * 只能走老接口 j/search_subjects，而它在不少网络上静默丢包 —— 两页都空。
                     * 以前这里只写一行日志，屏幕停在上一次的内容上，看着就像分类坏了。
                     *
                     * 现在不带筛选去采集站拉这个分类，至少让用户有片可点；
                     * 豆瓣那边只是「这个标签没内容」，不是「片源挂了」。
                     */
                    DebugLog.log("豆瓣筛选 $nav tag=$tag sort=$sort 拉空，回落采集站")
                    val fb = withContext(Dispatchers.IO) {
                        runCatching {
                            loadNavFromSources(nav, vodSources, filterApi.ifBlank { apiUrl })
                        }.getOrDefault(emptyList())
                    }
                    if (selectedNav == nav && fb.isNotEmpty()) {
                        items = fb
                        navFromDouban = false
                        navCache = navCache + (nav to NavSnapshot(fb, ""))
                        toast("豆瓣「$tag」暂无内容，已显示片源列表")
                    }
                }
            }
            loading = false
        }
    }

    /** 子分类/筛选优先用暴风；列表里没有暴风才用当前源 */
    fun pickFilterApi(): String =
        vodSources.firstOrNull { it.name.contains("暴风") || it.apiUrl.contains("bfzyapi") }?.apiUrl
            ?: apiUrl

    /** 取某个源的分类并缓存：typeId 是各站自己的编号，不能跨源混用 */
    suspend fun categoriesOf(api: String): List<VodCategory> {
        if (api == apiUrl && categories.isNotEmpty()) return categories
        filterCatCache[api]?.let { return it }
        // 4 秒：分类表只是筛选条要用的东西，挂掉的源不该占着候补链路的预算
        val cats = kotlinx.coroutines.withTimeoutOrNull(4_000) {
            withContext(Dispatchers.IO) { VodApi.categories(api, timeoutSec = 4) }
        } ?: return emptyList()
        if (cats.isNotEmpty()) filterCatCache[api] = cats
        return cats
    }

    /**
     * 分类筛选：暴风优先，暴风没结果才按源列表顺序试别的。
     *
     * 每个候选源都要取「它自己的分类」再查 —— typeId 是各站的内部编号，
     * 拿暴风的 typeId 去别的源查会串到不相干的分类，结果就是「只有几部」。
     */
    suspend fun loadFilterItems(
        nav: String,
        area: String,
        year: String,
        order: String,
        onlyTypeId: String,
        // 已经确认豆瓣拉空（比如筛选被点空）后调用：别再花 3.5 秒重试一次豆瓣
        skipDouban: Boolean = false
    ): Triple<String, List<VodItem>, Boolean> {
        /*
         * 四个主分类直接走豆瓣。
         *
         * 以前整页都是采集站：海报放在站主自己那台机器上，实测猫眼 3.4s/张、
         * 暴风 2.4s/张，TV 一屏 18 个要等十几秒才铺满。豆瓣图床有 CDN，
         * 同样的图 0.1~0.3s；分类页只需要「按大类看片」，豆瓣的 type + tag 就够用。
         *
         * 筛选也留在豆瓣：榜单标签（tag）+ 排序（sort）都是接口原生支持的，
         * 选了之后图片照样走豆瓣 CDN。只有用户主动选了「地区 / 年代」这种
         * 豆瓣没有的维度，才回落下面的采集站逻辑。
         */
        val spec = doubanNavSpec(nav)
        if (!skipDouban && spec != null && area.isBlank() && year.isBlank() &&
            order.isBlank() && onlyTypeId.isBlank()
        ) {
            // 榜单 / 排序按导航分别记：没选过就用这个分类的默认值
            val tag = doubanFilter[nav]?.first.orEmpty().ifBlank { spec.second }
            val sort = doubanFilter[nav]?.second ?: "recommend"
            // 切回看过的分类/筛选组合：直接拿缓存，不再等豆瓣一趟
            DoubanBrowseCache.get(spec.first, tag, sort)?.let {
                return Triple("", it, true)
            }
            /*
             * 豆瓣这一段必须**短**。
             *
             * 片单接口（m.douban.com/rexxar）0.2~0.4 秒就回；走了老接口
             * （j/search_subjects）的标签在部分网络上静默丢包，能挂满 readTimeout。
             * 以前给它 8 秒 × 2 路，而外层预取只给 6.5 秒 —— 豆瓣一慢，整段预算
             * 全耗在豆瓣里，采集站一次都没试到，四个分类一起判失败。
             * 现在 3.5 秒拿不到就走采集站，用户看到的是片，不是空白。
             */
            val list = kotlinx.coroutines.withTimeoutOrNull(DOUBAN_NAV_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        // 豆瓣一页 20 条，TV 一屏就要 18 个；并发两页凑 40 条，滚一屏不用再等
                        val p1 = async {
                            runCatching {
                                DoubanApi.hotItems(
                                    spec.first, tag, limit = 20, timeoutSec = 3,
                                    pageStart = 0, sort = sort
                                )
                            }.getOrDefault(emptyList())
                        }
                        val p2 = async {
                            runCatching {
                                DoubanApi.hotItems(
                                    spec.first, tag, limit = 20, timeoutSec = 3,
                                    pageStart = 20, sort = sort
                                )
                            }.getOrDefault(emptyList())
                        }
                        (p1.await() + p2.await()).distinctBy { it.id }.map { doubanToVod(it) }
                    }
                }
            } ?: emptyList()
            if (list.isNotEmpty()) {
                DoubanBrowseCache.put(spec.first, tag, sort, list)
                return Triple("", list, true)
            }
            DebugLog.log("分类「$nav」豆瓣 3.5s 内没数据（tag=$tag sort=$sort），回落采集站")
        }
        val all = buildList {
            vodSources.firstOrNull { it.name.contains("暴风") || it.apiUrl.contains("bfzyapi") }
                ?.let { add(it.apiUrl) }
            if (apiUrl.isNotBlank()) add(apiUrl)
            vodSources.forEach { add(it.apiUrl) }
        }.distinct()
        /*
         * 候补要克制。
         *
         * 这里原来是「把源列表从头到尾试一遍」，每个源 6 秒分类表 + 5 秒片单：
         * 手机推一份十几条的 txt 进来，第一次点分类就要转十几秒 —— 用户说的
         * 「首次倒源后加载 16 秒」就是这条路径。现在：
         *  · 启动选源时探过一轮，已经挂掉的源直接跳过（5 分钟过期）；
         *  · 最多试 3 个；
         *  · 整个函数 9 秒硬封顶，超了就当这次没拿到，磁盘缓存还在。
         */
        val alive = all.filter { !VodSourceHealth.isDead(it) }
        val candidates = (alive.ifEmpty { all }).take(3)
        return kotlinx.coroutines.withTimeoutOrNull(FILTER_TOTAL_TIMEOUT_MS) {
            for (api in candidates) {
                val cats = categoriesOf(api)
                if (cats.isEmpty()) continue
                val res = fetchNavItems(api, cats, nav, area, year, order, onlyTypeId)
                if (res.second.isNotEmpty()) {
                    VodSourceHealth.markAlive(api)
                    filterApi = api
                    filterCategories = cats
                    return@withTimeoutOrNull res
                }
                VodSourceHealth.markDead(api)
            }
            Triple("", emptyList(), true)
        } ?: Triple("", emptyList(), true)
    }

    /** 加载某个「类型」子分类：并发拉 6 页，别只出 60 条就停 */
    fun loadType(typeId: String) {
        activeTypeId = typeId
        // 手动点「类型」里的子分类：这份是采集站数据，不再算豆瓣分类
        navFromDouban = false
        val api = filterApi.ifBlank { apiUrl }
        scope.launch {
            loading = true
            items = withContext(Dispatchers.IO) {
                fetchCategoryDetail(api, typeId, 6)
            }
            loading = false
            if (items.isEmpty()) toast("该分类暂无内容")
        }
    }

    /**
     * 主页推荐：豆瓣热榜在前，采集站最新兜底。
     *
     * 数据由 [buildRecommend] 决定：豆瓣四个榜单（电影热门 / 剧集热门 / 综艺 / 动漫）
     * 并发拉，拿到就用豆瓣条目 —— vodId 带 `douban:` 前缀，点开时 loadDetail 按片名
     * 去当前采集源找播放地址。
     *
     * 豆瓣整批不可用时依次退到：上次成功的榜单缓存 → 采集站「最新更新」。
     * 豆瓣图床的防盗链（不带 Referer 直接 418）在 Application 的 ImageLoader 里处理，
     * 这里不管。
     */
    fun loadHomeRecommend() {
        scope.launch {
            loading = true
            withContext(Dispatchers.IO) {
                coroutineScope {
                    // 分类和片单并发：豆瓣热榜 + 采集站最新在 buildRecommend 里一起等。
                    // 先等片单（首屏真正要显示的东西），分类表随后补上。
                    // 没导入源时 apiUrl 是空串，取分类会抛异常 —— 包一层，别让整个推荐页崩掉
                    val catJob = async {
                        runCatching { VodApi.categories(apiUrl, timeoutSec = 6) }.getOrDefault(emptyList())
                    }
                    val recJob = async { buildRecommend(apiUrl) }
                    recommend = recJob.await()
                    loading = false
                    categories = catJob.await()
                    DebugLog.log("推荐页 ${recommend.size} 部（豆瓣热榜，点开按片名找源）")
                }
            }
            loading = false
            if (recommend.isNotEmpty()) navCache = navCache + ("推荐" to NavSnapshot(recommend, ""))
        }
    }

    /**
     * 用采集站把当前分类补到 [NAV_TARGET_COUNT] 部。
     *
     * 豆瓣片单 total 就 30 条，冷启动预取和缓存里存的也都是这 30 条 ——
     * 切过来不补，用户就永远停在「二十来部」。补到的接在已有列表后面，
     * 前 30 个位置不动，已经看到的排不会跳。
     */
    suspend fun topUpNav(nav: String, base: List<VodItem>, fromDouban: Boolean) {
        if (base.size >= NAV_TARGET_COUNT || vodSources.isEmpty()) return
        val more = withContext(Dispatchers.IO) {
            runCatching {
                loadNavFromSources(
                    nav, vodSources, filterApi.ifBlank { apiUrl }, NAV_TARGET_COUNT
                )
            }.getOrDefault(emptyList())
        }
        // 补量期间用户可能已经切走：别把别的分类的内容塞进当前页
        if (more.isEmpty() || selectedNav != nav) return
        val merged = (items + more).distinctBy { titleKey(it.name) }
        if (merged.size <= items.size) return
        items = merged
        navCache = navCache + (nav to NavSnapshot(merged, "", fromDouban))
        HomeCache.updateNavs(apiUrl, mapOf(nav to merged))
        DebugLog.log("分类「$nav」豆瓣 ${base.size} 条 → 补到 ${merged.size} 部")
    }

    fun loadNav(nav: String) {
        // 四个主分类现在走豆瓣，不依赖采集站，所以没导入源也能正常浏览 ——
        // 以前这里无源就直接 toast 并跳转设置页，用户连分类长什么样都看不到。
        // 点开影片时才需要源，那条路径由 loadDetail 负责提示。
        // 这个导航项已经加载过：直接把上次的内容放回去，不再发请求。
        // 只缓存非空结果，上次没拉到的话这次仍然重试。
        val cached = navCache[nav]
        if (cached != null) {
            selectedNav = nav
            resetFilters()
            keyword = ""
            loading = false
            // 类型一律回到「全部」。
            // 以前这里是 cached.typeId（父分类编号），而筛选条的「全部」要靠
            // 「activeTypeId == 当前源父分类 typeId」来判定：各站 typeId 并不通用，
            // 一旦缓存里的编号和当前源分类表对不上，四个筛选行里就只有「类型」
            // 一个都不高亮 —— 看着就像默认没选中「全部」。
            // 何况按设计「全部类型」本来就该走白名单合并，没必要记住父分类编号。
            activeTypeId = ""
            navFromDouban = cached.fromDouban
            if (nav == "推荐") {
                items = emptyList()
                recommend = cached.items
            } else {
                items = cached.items
                // 预取/缓存那份只有豆瓣的 30 条时，切过来接着补到 120
                if (cached.items.size < NAV_TARGET_COUNT) {
                    scope.launch { topUpNav(nav, cached.items, cached.fromDouban) }
                }
            }
            return
        }
        // 推荐页的特殊兜底：首次进入是 loadHome() 直接拉的，以前不写 navCache，
        // 导致「进热门电影再返回推荐」时缓存落空，又去请求一遍，界面上就是一直"加载中"。
        // 这里只要内存里已有推荐内容就直接复用，并顺手补上缓存。
        if (nav == "推荐" && recommend.isNotEmpty()) {
            selectedNav = nav
            resetFilters()
            keyword = ""
            loading = false
            activeTypeId = ""
            navFromDouban = false
            items = emptyList()
            navCache = navCache + ("推荐" to NavSnapshot(recommend, ""))
            return
        }

        selectedNav = nav
        resetFilters()
        keyword = ""
        if (nav == "推荐") {
            activeTypeId = ""
            navFromDouban = false
            items = emptyList()
            loadHomeRecommend()
            return
        }
        // 按导航项找对应分类(确保分类已加载)
        val kw = catWhitelist(nav).firstOrNull() ?: nav
        scope.launch {
            loading = true
            // 四个主分类走豆瓣（loadFilterItems 内部判定），豆瓣拉空才回落采集站
            val (_, list, _) = withContext(Dispatchers.IO) {
                loadFilterItems(nav, "", "", "", "")
            }
            // 豆瓣条目的 vodId 带 douban: 前缀：这份列表没有地区/年份，筛选条要收起来
            val douban = list.firstOrNull()?.vodId?.startsWith("douban:") == true
            navFromDouban = douban
            loading = false
            if (list.isEmpty()) {
                toast("「$kw」暂时拉不到内容，已尝试其他源")
                return@launch
            }
            // 与缓存分支一致：类型默认就是「全部」（activeTypeId 只记用户手选的子分类）
            activeTypeId = ""
            items = list
            navCache = navCache + (nav to NavSnapshot(list, "", douban))
            // 用户自己点开的分类也顺手存一份，下次冷启动切过来直接铺
            HomeCache.updateNavs(apiUrl, mapOf(nav to list))

            /*
             * 豆瓣只有 30 条，接着用采集站补到 NAV_TARGET_COUNT。
             *
             * 豆瓣片单 `total` 就是 30，滑两下到底 —— 用户看到的就是「这个分类只有二十来部」。
             * 采集站一个分类动辄几百上千部，只是它海报慢（猫眼 3.4 秒/张），不能当首屏。
             *
             * 所以两段拼：豆瓣那份先上屏（0.3 秒有图），采集站的在后面追加。
             * 追加不会打乱已经看到的排 —— 前 30 个位置不变，新片接在末尾。
             */
            topUpNav(nav, list, douban)
        }
    }

    /*
     * 分类页往下翻到底，自动接两页。
     *
     * 首屏补到 120 条后（约 6 屏），再往下按 ↓ 就停在最后一排了。
     * 采集站一个分类常有几十上百页，这里接着往后拉 —— 一页 20 条，两页 40 条。
     *
     * 只在「没筛选」时接：筛选态的列表是本地过滤过的，追加不带条件的页会把
     * 不符合地区/年代的片混进来。
     */
    LaunchedEffect(selectedNav, navFromDouban) {
        navPage = 7
        navNoMore = false
        snapshotFlow {
            val info = gridState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: -1) to info.totalItemsCount
        }.collect { (last, total) ->
            val ready = last >= 0 && total > 0 && last >= total - 8 &&
                !navMoreBusy && !navNoMore && !loading &&
                selectedNav != "推荐" && activeTypeId.isBlank() &&
                filterArea == "全部" && filterYear == "全部"
            if (!ready) return@collect
            navMoreBusy = true
            try {
                val api = filterApi.ifBlank { apiUrl }
                val cats = runCatching { categoriesOf(api) }.getOrDefault(emptyList())
                val more = if (cats.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
                    runCatching { fetchNavPages(api, cats, selectedNav, navPage, navPage + 1) }
                        .getOrDefault(emptyList())
                }
                if (more.isEmpty()) {
                    // 这个源翻到头了（或分类表拿不到）：别再一遍遍问
                    navNoMore = true
                } else {
                    navPage += 2
                    val merged = (items + more).distinctBy { titleKey(it.name) }
                    if (merged.size > items.size) {
                        items = merged
                        navCache = navCache +
                            (selectedNav to NavSnapshot(merged, "", navFromDouban))
                    }
                }
            } finally {
                navMoreBusy = false
            }
        }
    }

    /*
     * 宿主在分类页按返回：把页面拉回「推荐」。
     * 走 loadNav 而不是只改 selectedNav —— 列表、筛选条、关键字、导航缓存都在它里面
     * 一起复位，少一样就会出现「回到推荐页还挂着上个分类的筛选」。
     * 处理完立刻清回 0，别让它留在那儿等下一次重组。
     */
    LaunchedEffect(navResetReq) {
        if (navResetReq == 0) return@LaunchedEffect
        if (selectedNav != "推荐") loadNav("推荐")
        onNavResetDone()
    }

    /*
     * 筛选条件变化时，向源站要一份新的，而不是只在已经拉回来的几十条里挑。
     *
     * 以前「热门电视 → 美国 → 2026」本地筛完只剩几部，看着像 bug ——
     * 其实那个分类只加载了几十部，条件一叠加自然见底。
     * 源站认 area / year / by 三个参数，下发之后同样条件能出两百多部。
     * 条件退回「全部」时把导航缓存里的原始列表放回来。
     */
    LaunchedEffect(
        selectedNav, activeTypeId, filterArea, filterYear, filterOrder, apiUrl,
        // 分类还没拉回来时这一次筛选不生效（以前 key 里没有 categories，
        // 首屏刚好在加载分类，选了条件也不会有反应，要再按一次才行）
        categories
    ) {
        if (selectedNav == "推荐" || apiUrl.isBlank()) return@LaunchedEffect
        // 豆瓣分类：筛选走豆瓣自己的 tag / sort（applyDoubanFilter 直接拉），
        // 这里不再跑采集站那套，否则会把豆瓣列表覆盖成采集站数据、图片也跟着变慢。
        if (navFromDouban && doubanNavSpec(selectedNav) != null) return@LaunchedEffect
        // 豆瓣分类也允许筛选：豆瓣只有大类 tag，细分类型/地区/年份一律走采集站
        val cats = filterCategories.ifEmpty { categories }
        if (cats.isEmpty()) return@LaunchedEffect
        // 「类型」里手动挑的子分类（不是父分类本身）要一并参与筛选：
        // 选了国产剧再筛大陆/2025，结果里就不该再混进别的类型。
        // 校验一遍这个编号在当前源的子分类里确实存在（各站 typeId 不通用），
        // 不存在就按「全部类型」处理，和筛选条的高亮保持一致。
        val pickedTypeId = activeTypeId
            .takeIf { id -> id.isNotBlank() && navSubCategories(cats, selectedNav).any { it.typeId == id } }
            .orEmpty()
        val isDefault = filterArea == "全部" && filterYear == "全部" && filterOrder == "近期热度"
        if (isDefault) {
            // 手动挑了类型子类时那份列表是 loadType 拉的，不能用导航缓存把它盖掉。
            if (pickedTypeId.isEmpty()) {
                val cached = navCache[selectedNav]
                if (cached != null) {
                    items = cached.items
                    navFromDouban = cached.fromDouban
                } else {
                    // 没有缓存（极少见）：按默认白名单重新合并一份，
                    // 不能停在父分类那份只有几部老片的列表上
                    loading = true
                    val (_, list, _) = withContext(Dispatchers.IO) {
                        loadFilterItems(selectedNav, "", "", "", "")
                    }
                    navFromDouban = list.firstOrNull()?.vodId?.startsWith("douban:") == true
                    items = list
                    loading = false
                }
            }
            serverFilterUnsupported = false
            return@LaunchedEffect
        }
        // 方向键连按会一路改条件，等它停下来再发
        loading = true
        kotlinx.coroutines.delay(350)
        // 源站用「美国 / 大陆 / 香港」，我们显示的是「中国香港」，去掉前缀
        val areaArg = if (filterArea == "全部") "" else filterArea.replace("中国", "")
        // 年代段（2010年代 / 90年代）源站不认，交给本地过滤
        val yearArg = if (filterYear.matches(Regex("\\d{4}"))) filterYear else ""
        val orderArg = when (filterOrder) {
            "首播时间" -> "time"
            "高分优先" -> "score"
            else -> "hits"
        }
        val (_, list, serverOk) = withContext(Dispatchers.IO) {
            // 子分类/筛选走采集站：暴风优先，暴风拉不到才换别的源。
            // typeId 用对应源自己的分类，避免跨源串类导致只剩几部。
            loadFilterItems(selectedNav, areaArg, yearArg, orderArg, pickedTypeId)
        }
        // 一选筛选条件就不再是豆瓣榜单（豆瓣没有地区/年份字段），
        // 但 navCache 里那份豆瓣榜单保留着，条件退回「全部」时能恢复。
        navFromDouban = false
        // 空结果也要落到界面上。以前只在非空时才更新，
        // 条件筛到没片时页面会停在上一次的列表，看着像「筛选没反应」。
        items = list
        serverFilterUnsupported = !serverOk
        loading = false
    }

    /** 打开影片：豆瓣条目按片名去采集站找源，采集站条目直接查详情 */
    fun loadDetail(item: VodItem, fromApi: String = "") {
        /*
         * 没有采集源时：**先试 TVBox 站**，别再直接弹「去添加源」。
         *
         * 用户 2026-11-25 反馈：电视端点首页/分类的影片，一直提示「需要添加订阅」，
         * 但订阅其实已经加了（加的是 TVBox 站，不是采集源）。
         * 采集源和 TVBox 站是两套东西，这里应该兜住后者。
         */
        if (vodSources.isEmpty()) {
            val spiderApis = runCatching {
                com.libretv.tv.data.spider.SpiderBridge.searchableApis()
            }.getOrDefault(emptyList())
            if (spiderApis.isNotEmpty()) {
                /*
                 * ===== 秒开：不进 toast，直接打开 TVBox 详情页（用户 2026-11-28 要求）=====
                 *
                 * 原来的流程是「toast 正在找 → 后台 searchAll 最多 6 秒 → 找到才进详情」，
                 * 用户对着一个 toast 干等，体感很慢。
                 *
                 * 现在造一个**只有片名**的占位条目直接推给详情页：
                 * - `sourceApi` / `vodId` 都留空 → 详情页识别出「这是按片名进来的」，
                 *   自己用 `searchAll(onBatch=...)` 边搜边填，第一个站返回就出线路
                 * - 标题、海报、简介用的是列表卡片上现成的那份，进来立刻有内容
                 *
                 * 搜索逻辑整个挪到了 [SpiderDetailScreen] 里，这里只管开门。
                 */
                onSpiderItemChange(
                    item.copy(
                        sourceApi = "",
                        vodId = "",
                        // 列表卡片的 pic 已经能显示，留着当背景
                        pic = item.pic
                    )
                )
                return
            }
            toast("还没有可用的 TVBox 订阅，先加一个再点影片")
            onGoVodSources()
            return
        }
        /*
         * 先看落盘缓存（和手机版共用同一份 DetailStore）。
         *
         * 豆瓣榜单上的卡片只有片名和豆瓣 id，采集站的 vodId 是另一套编码，
         * 所以第一次点必须拿着片名去搜。搜过一次之后结果就落盘了，
         * 之后再点（包括退出 App 重进）这里 0 请求直接铺详情 ——
         * 这才是「电视端也默认就有内容」，而不是每次都在转圈。
         */
        DetailStore.get(item.name, vodSources)
            ?.takeIf { it.playUrls.isNotEmpty() }
            ?.let { cached ->
                onDetailChange(
                    if (item.pic.isNotBlank() && item.pic != cached.pic) cached.copy(pic = item.pic)
                    else cached
                )
                DebugLog.log("详情缓存命中「${item.name}」${cached.playUrls.size} 条线路，不再请求")
                return
            }
        scope.launch {
            loading = true
            // 兜一个 6 秒上限：HttpClient 的 readTimeout 是 15 秒，源站抽风时
            // 遥控器点一下要干等十几秒。超时就当没找到，用户还能马上换一部/换源。
            var finished = false
            val d = kotlinx.coroutines.withTimeoutOrNull(6_000) {
                withContext(Dispatchers.IO) {
                    if (item.isRankCard()) {
                        // 搜片源优先走暴风（和子分类/筛选用的是同一个源），
                        // 没有暴风或暴风搜不到再回当前源
                        val searchApi = pickFilterApi().ifBlank { apiUrl }
                        // ① 焦点在卡片上停留时已经预取过：直接命中，一次请求都不发。
                        //    这是「遥控器挑片、按下确认就进详情」的关键一环。
                        val prefetchHit = listOf(searchApi, apiUrl).distinct()
                            .firstNotNullOfOrNull { a -> VodApi.cachedByName(a, item.name) }
                        if (prefetchHit != null) return@withContext prefetchHit
                        /*
                         * 并发搜，不再一路一路串。
                         *
                         * 以前是「主力源整名 → 主力源主标题 → 当前源整名」三趟串行，
                         * 每趟一个完整往返，慢源光这一串就吃掉 4~5 秒，撞上 6 秒上限
                         * 直接报「未找到」—— 片子其实好好地在库里。现在三趟同时发，
                         * 谁先匹配上就用谁（和手机版 resolveDetail 一个思路）。
                         */
                        val short = item.name
                            .split(" - ", "：", ":", "（", "(")
                            .firstOrNull()?.trim().orEmpty()
                        val jobs = ArrayList<Pair<String, String>>(3)
                        jobs.add(searchApi to item.name)
                        if (short.isNotEmpty() && short != item.name) jobs.add(searchApi to short)
                        if (searchApi != apiUrl) jobs.add(apiUrl to item.name)
                        kotlinx.coroutines.flow.channelFlow {
                            kotlinx.coroutines.supervisorScope {
                                for ((a, kw) in jobs) {
                                    launch {
                                        val found = runCatching { VodApi.searchDetails(a, kw) }
                                            .getOrNull().orEmpty()
                                        val t = pickDoubanMatch(found, item.name) ?: return@launch
                                        // 少数源搜索只回列表字段：只给选中的这一条补一次详情
                                        val full = if (t.playUrls.isEmpty() && t.vodId.isNotBlank()) {
                                            runCatching { VodApi.detail(a, t.vodId) }.getOrNull() ?: t
                                        } else t
                                        if (full.playUrls.isNotEmpty()) {
                                            VodApi.rememberName(a, item.name, full)
                                            send(full)
                                        }
                                    }
                                }
                            }
                        }.firstOrNull()
                    } else {
                        // 每条数据都带自己的来源：分类页固定暴风，当前源可能是别的站，
                        // 用当前源去查暴风的 vodId 会串片。老数据没有 sourceApi 时退回当前源。
                        val itemApi = item.sourceApi.ifBlank { apiUrl }
                        val apis = ArrayList<String>(3)
                        apis.add(itemApi)
                        if (fromApi.isNotBlank() && fromApi != itemApi) apis.add(fromApi)
                        if (apiUrl != itemApi && apiUrl != fromApi) apis.add(apiUrl)
                        // 换过源的老收藏，来源站可能已经挂了：几条同时问，谁先给线路用谁。
                        // 都没线路时也留一份详情（标题/简介能显示），别整个页面空着。
                        val partial = java.util.concurrent.atomic.AtomicReference<VodDetail?>(null)
                        kotlinx.coroutines.flow.channelFlow {
                            kotlinx.coroutines.supervisorScope {
                                for (a in apis) {
                                    launch {
                                        val d = runCatching { VodApi.detail(a, item.vodId) }
                                            .getOrNull() ?: return@launch
                                        if (d.playUrls.isNotEmpty()) send(d)
                                        else partial.compareAndSet(null, d)
                                    }
                                }
                            }
                        }.firstOrNull() ?: partial.get()
                    }
                }.also { finished = true }
            }
            loading = false
            // 解析成功就落盘：下次点这部片（包括重启 App 后）不用再去采集站搜
            d?.takeIf { it.playUrls.isNotEmpty() }?.let { runCatching { DetailStore.put(it, item.name) } }
            when {
                /*
                 * 详情页海报沿用列表里那张。
                 *
                 * 列表（推荐/分类/搜索）上的封面是豆瓣图或 PosterBoost 换过的图，
                 * 而 d.pic 是采集站自己的 vod_pic —— 直接铺上去就是「点进详情图变了」，
                 * 而且采集站那版经常是压过的小图、带水印。豆瓣那张加载不出来时，
                 * 详情页自身的 AsyncImage 会留空，用户还能从收藏/播放页看到采集站图，
                 * 取舍上宁可先给一张好图。
                 */
                d != null -> onDetailChange(
                    if (item.pic.isNotBlank() && item.pic != d.pic) d.copy(pic = item.pic) else d
                )
                finished -> toast("未找到「${item.name}」的播放源")
                else -> toast("「${item.name}」的源响应太慢，稍后再试")
            }
        }
    }

    /**
     * 详情预取：焦点在卡片上停 500ms 才发请求。
     *
     * 遥控器挑片时通常会在某张卡上停一下，这时候把详情（豆瓣条目就是先搜一次源站）
     * 提前取回来，按下确认就不用现等，进详情几乎是瞬开。
     * 快速连按划过时 job 立刻被取消，不会把整屏卡片的请求全打出去。
     * 只预取详情，不预取 26 源测速 —— 那个代价太大，留给详情页自己跑。
     */
    val prefetchJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    fun prefetchDetail(item: VodItem) {
        // 体育页在抢带宽嗅探线路时，详情预取先让路（用户 2026-11-28 要求）
        if (com.libretv.tv.data.BgGate.skip()) return
        prefetchJob[0]?.cancel()
        prefetchJob[0] = scope.launch {
            kotlinx.coroutines.delay(500)
            withContext(Dispatchers.IO) {
                try {
                    if (item.isRankCard()) {
                        val api = pickFilterApi().ifBlank { apiUrl }
                        if (api.isNotBlank() && VodApi.cachedByName(api, item.name) == null) {
                            pickDoubanMatch(VodApi.searchDetails(api, item.name), item.name)?.let { t ->
                                val full = if (t.playUrls.isEmpty() && t.vodId.isNotBlank()) {
                                    VodApi.detail(api, t.vodId) ?: t
                                } else t
                                // 没拿到播放地址就先不缓存：否则正式打开时会命中一份空选集
                                if (full.playUrls.isNotEmpty()) {
                                    VodApi.rememberName(api, item.name, full)
                                    // 预取到的也落盘：用户这一次没点进去，重启后照样能秒开
                                    runCatching { DetailStore.put(full, item.name) }
                                }
                            }
                        }
                    } else {
                        val api = item.sourceApi.ifBlank { apiUrl }
                        if (api.isNotBlank() && item.vodId.isNotBlank()) {
                            runCatching { VodApi.detail(api, item.vodId) }.getOrNull()
                                ?.takeIf { it.playUrls.isNotEmpty() }
                                ?.let { runCatching { DetailStore.put(it, item.name) } }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    // 收藏页点了某部片：详情由 HomeScreen 的 openFavorite 直接取回来并写进 currentDetail，
    // 这里不再自己加载（以前在这里加载会把主页闪一帧出来）

    // 首次进入：确定推荐页用哪个源，再加载分类和推荐。
    //
    // 选源只在「第一次进 App（或点播源列表变了）」时做一次，结果存 prefs：
    // 优先暴风资源，它不通才去试别的。以前是每次进推荐页都把 20 多个源并发探一遍，
    // 每次切回推荐页都要等几秒，而且明明有能用的源还要重新测。
    LaunchedEffect(Unit) {
        /*
         * 没导入点播源：推荐页照样要出豆瓣热榜，不能把整页让给引导卡片。
         *
         * 以前这里直接 return，屏幕上就只剩 NoVodSourceHint —— 用户装好 App
         * 打开看到「还没有点播源」，还以为豆瓣推荐也一起没了。而推荐页走的是
         * 豆瓣榜单（buildRecommend 内部：豆瓣热榜 → 上次成功的榜单 → 内置快照），
         * 一次采集站请求都不需要；只有点开某部片找播放地址时才依赖源。
         */
        if (vodSources.isEmpty()) {
            loadHomeRecommend()
            return@LaunchedEffect
        }
        // 带着快照回来（从播放页返回、或切走再切回）：页面已经还原好了，不用再拉一遍。
        // 快照里列表是空的（上次就没拉到），还是正常走一遍加载。
        if (snapshot != null && (snapshot.items.isNotEmpty() || snapshot.recommend.isNotEmpty())) {
            loading = false
            return@LaunchedEffect
        }
        /*
         * 本地缓存：上次打开留下的推荐页。
         *
         * 海报此刻已经在屏幕上了（组合阶段就从 HomeCache 填进了 recommend），
         * 这里只做两件事：把筛选用的源对齐、后台拉一次新的。
         *
         * 刷新是「静默」的：不置 loading，不转圈，也不整个替换列表 ——
         * 先比 vodId 序列，一模一样就什么都不做，用户完全感觉不到；
         * 真有新片上架才替换，那种情况下画面变一下是应该的。
         */
        if (bootCache != null && recommend.isNotEmpty()) {
            loading = false
            filterApi = bootCache.api
            // 先攥住当前列表：这是刷新后比较的基准，也避免在 IO 线程上读 Compose 状态
            val shown = recommend
            DebugLog.log("推荐页用本地缓存秒开（${shown.size} 部），后台刷新中")
            val fresh = withContext(Dispatchers.IO) {
                runCatching {
                    coroutineScope {
                        val catJob = async { VodApi.categories(bootCache.api, timeoutSec = 6) }
                        val recJob = async { buildRecommend(bootCache.api) }
                        catJob.await() to recJob.await()
                    }
                }.getOrNull()
            }
            if (fresh != null && fresh.second.isNotEmpty()) {
                val freshCats = fresh.first
                val freshRec = fresh.second
                val changed = freshRec.size != shown.size ||
                    freshRec.indices.any { freshRec[it].vodId != shown[it].vodId }
                if (changed) {
                    recommend = freshRec
                    navCache = navCache + ("推荐" to NavSnapshot(freshRec, ""))
                    DebugLog.log("推荐页后台刷新：换成新的 ${freshRec.size} 部")
                } else {
                    DebugLog.log("推荐页后台刷新：内容没变，不重建列表")
                }
                if (freshCats.isNotEmpty() && freshCats.map { it.typeId } != categories.map { it.typeId }) {
                    categories = freshCats
                    filterCategories = freshCats
                }
                HomeCache.save(bootCache.api, freshCats.ifEmpty { categories }, freshRec)
                return@LaunchedEffect
            }
            // 缓存那个源这次拉不到东西（站点挂了/换了域名）：退回下面的常规流程，
            // 它会重新选源，旧海报还留在屏幕上，不会白屏
            DebugLog.log("推荐页后台刷新没拿到内容，改走常规加载")
        }
        // 宿主在后台预热过首页（开机自启 / 启动页是直播那种，点播页一次都没组合过）：
        // 直接拿现成的，一个请求都不发，返回首页立刻出片，不会先黑几秒。
        val pre = HomePrefetch.use()
        if (pre != null) {
            val idx = vodSources.indexOfFirst { it.apiUrl == pre.first }
            if (idx >= 0) {
                sourceIndex = idx
                categories = pre.second
                recommend = pre.third
                filterApi = pre.first
                filterCategories = pre.second
                navCache = navCache + ("推荐" to NavSnapshot(pre.third, ""))
                loading = false
                DebugLog.log("首页用预热的片单打开了（${pre.third.size} 部）")
                return@LaunchedEffect
            }
        }
        loading = true
        val savedApi = sourceManager.getBestVodApi()
        val savedIdx = vodSources.indexOfFirst { it.apiUrl == savedApi }
        // 列表里有「暴风资源」就永远优先它，除非这次真的连不上。
        // 以前只要记住过一次别的源，就会一直用那个 —— 用户会觉得"说好的暴风优先呢"。
        val stormIdx = vodSources.indexOfFirst {
            it.name.contains("暴风") || it.apiUrl.contains("bfzyapi")
        }
        when {
            savedIdx >= 0 && (stormIdx < 0 || savedIdx == stormIdx) -> {
                // 记的就是暴风（或者列表里根本没有暴风），直接用，不发探测
                sourceIndex = savedIdx
            }
            savedIdx >= 0 && stormIdx >= 0 -> {
                // 记的是别的源，但列表里有暴风：单独探一次暴风（就一个请求），通了就切回去
                val stormOk = withContext(Dispatchers.IO) {
                    SourceProbe.probeVodSource(vodSources[stormIdx].apiUrl) > 0
                }
                if (stormOk) {
                    sourceIndex = stormIdx
                    sourceManager.saveBestVodApi(vodSources[stormIdx].apiUrl)
                    DebugLog.log("推荐页切回暴风资源（之前记的是别的源）")
                } else {
                    sourceIndex = savedIdx
                    DebugLog.log("暴风资源不通，继续用「${vodSources[savedIdx].name}」")
                }
            }
            else -> {
                // 没记过、或者记的那个源已经不在列表里：按"暴风优先"整个探一遍
                val idx = resolveStartSourceIndex(vodSources)
                if (idx in vodSources.indices) {
                    sourceIndex = idx
                    sourceManager.saveBestVodApi(vodSources[idx].apiUrl)
                    if (vodSources.size > 1) toast("推荐页使用：${vodSources[idx].name}")
                }
            }
        }
        // 按指定源加载首页内容（分类 + 片单）
        suspend fun loadHome(index: Int) {
            val api = vodSources.getOrNull(index)?.apiUrl ?: ""
            withContext(Dispatchers.IO) {
                coroutineScope {
                    // 首次进首页也走「豆瓣热榜优先」：和 loadHomeRecommend 同一套，
                    // 不然第一次进来是最新、换一次源才变热榜，看着像两个页面。
                    //
                    // 两个请求各自封顶。刚添加的源常有接口挂到 read timeout（15 秒），
                    // 以前这里一点上限都没有，首屏就跟着一起干等 —— 用户看到的就是
                    // 「第一次加点播源，转好久才出画面」。
                    val catJob = async {
                        kotlinx.coroutines.withTimeoutOrNull(HOME_CAT_TIMEOUT_MS) {
                            runCatching { VodApi.categories(api, timeoutSec = 6) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                    val recJob = async {
                        kotlinx.coroutines.withTimeoutOrNull(HOME_REC_TIMEOUT_MS) {
                            runCatching { buildRecommend(api) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                    // 先出内容：分类表只是给筛选条用的，不该压着首屏一起等。
                    // 以前是 await 分类表再 await 推荐，等于强制等最慢的那个，
                    // 分类接口挂住的时候整页就一起干等。
                    recommend = recJob.await()
                    loading = false
                    val cats = catJob.await()
                    categories = cats
                    // 采集站分类同步给筛选源：首次进首页时还没有选过分类，
                    // 子分类/筛选默认就按当前源来（点进豆瓣分类后会自动换成暴风）
                    filterApi = api
                    filterCategories = cats
                }
            }
            // 一定要写进导航缓存：否则从别的分类返回推荐时会认为"没加载过"，
            // 又发一次请求，用户看到的就是一直在转圈加载
            if (recommend.isNotEmpty()) {
                navCache = navCache + ("推荐" to NavSnapshot(recommend, ""))
                // 同时落盘：下次冷启动直接拿它铺屏，一个请求都不用发
                HomeCache.save(api, categories, recommend)
            }
        }

        val firstIndex = sourceIndex
        loadHome(firstIndex)

        // 兜底：记住的这个源已经拉不到任何东西了（大概率失效），自动换一个能用的并记下来。
        // 平时不会走到这里，所以「只探测一次」的体验不变。
        if (categories.isEmpty() && recommend.isEmpty() && vodSources.size > 1) {
            val alt = resolveStartSourceIndex(vodSources)
            if (alt != firstIndex && alt in vodSources.indices) {
                sourceIndex = alt
                sourceManager.saveBestVodApi(vodSources[alt].apiUrl)
                toast("「${vodSources[firstIndex].name}」拉不到内容，已切换到「${vodSources[alt].name}」")
                loadHome(alt)
            }
        }
        loading = false
    }

    // 手机网页改了点播源配置：重新读一遍并刷新首页
    LaunchedEffect(Unit) {
        PushBridge.commands.collect { cmd ->
            if (cmd is PushCommand.ReloadSources && cmd.vodChanged) {
                val fresh = sourceManager.getVodSources()
                val newApi = fresh.firstOrNull()?.apiUrl ?: ""
                vodSources = fresh
                sourceIndex = 0
                items = emptyList()
                activeTypeId = ""
                resetFilters()
                selectedNav = "推荐"
                filtersOpen = false
                // 源换了，旧快照（含旧源的列表）不能再用来还原
                onSnapshot(null)
                // 磁盘上的推荐页也是旧源的，一起作废，否则下次启动会拿旧站的海报去新站查详情
                HomeCache.clear()
                loading = true
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        // 同样各自封顶：手机网页上刚改完源，盒子这边立刻就要重拉一遍，
                        // 没有上限的话新源的慢接口会把首屏按住十几秒
                        val catJob = async {
                            kotlinx.coroutines.withTimeoutOrNull(HOME_CAT_TIMEOUT_MS) {
                                runCatching { VodApi.categories(newApi, timeoutSec = 6) }.getOrDefault(emptyList())
                            } ?: emptyList()
                        }
                        val recJob = async {
                            kotlinx.coroutines.withTimeoutOrNull(HOME_REC_TIMEOUT_MS) {
                                runCatching { buildRecommend(newApi) }.getOrDefault(emptyList())
                            } ?: emptyList()
                        }
                        // 先出片单：分类表只是筛选条用，别压着首屏一起等
                        recommend = recJob.await()
                        loading = false
                        val cats = catJob.await()
                        categories = cats
                        filterApi = newApi
                        filterCategories = cats
                    }
                }
                if (recommend.isNotEmpty()) HomeCache.save(newApi, categories, recommend)
                loading = false
                // 提示统一由 HomeScreen 那层弹（在别的 tab 也能看到），这里不再重复
            }
        }
    }

    /*
     * 推荐页出来之后，把其余四个分类拉进缓存。
     *
     * 这个块最容易变成「一开 App 就卡十几秒」：它和首屏推荐打的是同一个采集站，
     * 每个域名就那么几条连接，四个分类一起并发出去，首屏的请求全排在后面。
     * 所以现在：先等首屏铺出来 → 再等 0.6 秒让海报先解码 → 两个一批慢慢刷。
     * 后台刷新本来就不该让用户看见转圈。
     *
     * 刷完弹一句「点播源已更新」，跟启动时那句「直播源已更新」对齐 ——
     * 以前只有直播有提示，用户会以为点播这块根本没刷。
     *
     * 每个分类刷过就记进 doneNavs：effect 因 loading / categories 变化重启时
     * 不会把已经拉回来的分类再拉一遍（电视频道少、连接慢，重复刷一次就多等十几秒）。
     */
    LaunchedEffect(apiUrl, categories.size) {
        if (apiUrl.isBlank() || categories.isEmpty()) return@LaunchedEffect
        // loading 不进 key：这个 effect 自己就会把 loading 置 false，
        // 放进 key 等于自己取消自己，后台刷一半被打断、重新再来一轮，
        // 首屏就被反复拖慢。这里改成等它，不重启。
        kotlinx.coroutines.withTimeoutOrNull(10_000) {
            while (loading) kotlinx.coroutines.delay(100)
        }
        if (loading) return@LaunchedEffect
        // effect 因 loading / categories 变化重启时，上一轮的 finally 可能还没跑完，
        // 等它收尾再接手，别两轮同时在后台刷
        if (LaunchRefresh.navsRefreshing) {
            kotlinx.coroutines.withTimeoutOrNull(1_000) {
                while (LaunchRefresh.navsRefreshing) kotlinx.coroutines.delay(50)
            }
            if (LaunchRefresh.navsRefreshing) return@LaunchedEffect
        }
        // 本进程第一次进点播页 = 冷启动。进出播放页会重组，靠这个标记防重复刷
        val coldStart = !LaunchRefresh.navsRefreshed
        LaunchRefresh.navsRefreshing = true
        try {
        // 首屏优先：先让推荐那几路请求真正发出去（两个 effect 的启动顺序不保证），
        // 再等内容落屏，最后留一点时间给海报解码
        if (coldStart) {
            kotlinx.coroutines.delay(1_200)
            kotlinx.coroutines.withTimeoutOrNull(2_500) {
                while (recommend.isEmpty()) kotlinx.coroutines.delay(120)
            }
            kotlinx.coroutines.delay(400)
        }
        var okCount = 0
        var failCount = 0
        var totalItems = 0
        batchLoop@ for (batch in NAV_ITEMS.filter { it != "推荐" }.chunked(2)) {
            // 冷启动要换掉磁盘那份旧数据；平时只补内存里还没有的。
            // 都一样：本次进程拉过的（不管成没成）不再重来。
            val todo = batch.filter {
                it !in LaunchRefresh.doneNavs && (coldStart || navCache[it] == null)
            }
            if (todo.isEmpty()) continue@batchLoop
            // 分类页统一走采集站（暴风优先，不通会自动换下一个源），预加载和点进去看到的是同一份
            val got: List<Pair<String, Triple<String, List<VodItem>, Boolean>>> =
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        todo.map { nav ->
                            async {
                                // 单个分类整体封顶：源全挂时不至于把启动提示拖到半分钟
                                val res = kotlinx.coroutines.withTimeoutOrNull(PREFETCH_NAV_TIMEOUT_MS) {
                                    loadFilterItems(nav, "", "", "", "")
                                } ?: Triple("", emptyList(), true)
                                nav to res
                            }
                        }.map { it.await() }
                    }
                }
            got.forEach { (nav, res) ->
                val (typeId, list, _) = res
                LaunchRefresh.doneNavs.add(nav)
                if (typeId.isEmpty() || list.isEmpty()) {
                    failCount += 1
                    return@forEach
                }
                okCount += 1
                totalItems += list.size
                navCache = navCache + (nav to NavSnapshot(list, ""))
                // 人已经切到这个分类、页面还在转圈：直接把预加载的结果填上
                if (selectedNav == nav && items.isEmpty()) {
                    activeTypeId = ""
                    navFromDouban = false
                    items = list
                    loading = false
                }
            }
        }
        // 四个分类跑完了，把首屏存一份进磁盘缓存：下次冷启动切分类直接铺，
        // 不用再等一遍网络。只存不带筛选的那一份。
        val toSave = navCache.filterKeys { it != "推荐" }.mapValues { it.value.items }
        if (toSave.isNotEmpty()) HomeCache.updateNavs(apiUrl, toSave)

        // 只在冷启动那一轮播报，平时切分类不打扰
        if (coldStart && !LaunchRefresh.vodNoticeShown) {
            LaunchRefresh.vodNoticeShown = true
            val stormName = vodSources.firstOrNull {
                it.name.contains("暴风") || it.apiUrl.contains("bfzyapi")
            }?.name
            val usedName = vodSources.firstOrNull { it.apiUrl == filterApi }?.name
            // 用了半天最后落到别的源上（暴风连不上时 loadFilterItems 会自己换），要说清楚
            val switched = stormName != null && usedName != null && usedName != stormName
            val navTotal = NAV_ITEMS.count { it != "推荐" }
            toast(
                when {
                    // 别再说「点播源拉不到」：多数时候是豆瓣那一段慢，片源本身好好的
                    // （用户手上有 22 个源、搜索全通，看到这句只会以为源全挂了）
                    okCount == 0 -> "分类暂时没拉到内容，稍后可在分类页重试"
                    switched -> "$stormName 连不上，点播已切到「$usedName」· 共 $totalItems 部"
                    failCount > 0 -> "点播源已更新 · $okCount/$navTotal 个分类 · 共 $totalItems 部"
                    else -> "点播源已更新 · ${stormName ?: "采集源"} $okCount 个分类 · 共 $totalItems 部"
                }
            )
        }
        } finally {
            LaunchRefresh.navsRefreshing = false
            LaunchRefresh.navsRefreshed = true
        }
    }

    // 把当前导航报给宿主：顶栏据此决定只有推荐页允许按 ↑ 进公告栏
    LaunchedEffect(selectedNav) { onNavChanged(selectedNav) }

    // 第一排七个功能键各自一颗焦点：从设置/历史/收藏/直播…退回来时，
    // 光标落回刚点的那个键，而不是每次都甩回「推荐」。
    // 按钮画在宿主的第一排，焦点表也归宿主；没有传进来（预览/单测）才自己造一份。
    // 单独 remember 一份兜底，而不是写成 `arg ?: remember{}` —— 短路求值会让
    // 这个 remember 时有时无，破坏重组的一致性。
    val localFuncFocus = remember { mutableMapOf<String, FocusRequester>() }
    val funcFocus = funcFocusMap ?: localFuncFocus

    // 进入页面把焦点给"推荐"导航，保证遥控器能开始操作。
    // 优先用宿主传进来的那颗，顶栏才能按 ↓ 回到同一个按钮。
    val homeFocus = homeNavFocus ?: remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(400)
        /*
         * 从功能键那几页(设置/历史/搜索/收藏/推送/反馈/直播)退回来：光标回原位。
         * 以前这里只会 requestFocus(homeFocus)，也就是每次都跳回「推荐」，
         * 用户从设置退出来还得再按回来找「设置」。
         *
         * 回来时如果停在分类页，第一排根本不显示，请求会抛 IllegalStateException，
         * 这时才回落到「推荐」。
         */
        val key = returnFuncKey
        val target = if (key.isBlank()) null else funcFocus[key]
        val moved = target?.let { runCatching { it.requestFocus() }.isSuccess } == true
        /*
         * ===== 兜底不能无条件抢焦点（2026-11-28 修「退出来跑到推荐」）=====
         *
         * 原来这里是 `if (!moved) homeFocus.requestFocus()`。
         *
         * 收藏 / 历史 / 推送 这三个页面在 HomeScreen 里是**整页 return** 的分支，
         * 退出时整个 VodTab 会**重新组合**，于是这条 `LaunchedEffect(Unit)` 又跑一次。
         * 它延迟 400ms，比宿主的回焦 effect（220ms 首试）晚 ——
         * 宿主刚把光标放到「收藏」上，400ms 后这里一脚踹回「推荐」。
         *
         * 用户看到的就是「搜索/设置能回到原键，收藏/历史/推送都跑到推荐」——
         * 因为搜索和设置在点播页**内部**渲染，VodTab 不重建，这条 effect 不会重跑。
         *
         * 修法：只要宿主这次带了回焦请求（key 非空），就完全不动手，把光标交给它。
         * 注意判断要放在 `onFuncFocusConsumed()` **之前** —— 那个调用会把 key 清空。
         */
        val hostWillRestore = key.isNotBlank()
        if (key.isNotBlank()) onFuncFocusConsumed()
        if (moved) return@LaunchedEffect
        if (hostWillRestore) {
            DebugLog.log("回焦", "VodTab 重建，宿主负责回焦「$key」，这里不抢")
            return@LaunchedEffect
        }
        runCatching { homeFocus.requestFocus() }
    }

    // TVBox 站的详情：单独一页，不走下面那套「多源测速 + 自动换源」
    val spiderNow = currentSpiderItem
    if (spiderNow != null) {
        BackHandler { onSpiderItemChange(null) }
        SpiderDetailScreen(
            item = spiderNow,
            /*
             * 把「正在播的那一集」传下去，从播放页退回来时焦点落回它身上
             * （用户 2026-11-28 要求）。
             *
             * 以前这里不传，详情页重建后焦点默认给「第一个可聚焦的东西」，
             * 结果落到了顶栏的功能按键上，用户还得自己一格一格摸回选集。
             *
             * 只在「同一部片」时才传：换了片就不能拿上一部片的集名去匹配。
             */
            playingEp = playingSpiderEp.takeIf {
                playingSpiderId == spiderNow.vodId || playingSpiderId == spiderNow.name
            }.orEmpty(),
            onPlay = { it, title, epName, url, headers ->
                onSpiderPlay(it, title, epName, url, headers)
            },
            /*
             * 「其他资源站」：点一下就把详情换成那一条。
             *
             * 直接改 `currentSpiderItem` —— 详情页会按新的 sourceApi/vodId
             * 重新加载，和从列表点进来完全同一条路径，不用另写一套。
             */
            onSwitchSite = { next -> onSpiderItemChange(next) },
            onBack = { onSpiderItemChange(null) }
        )
        return
    }

    val detailNow = currentDetail
    if (detailNow != null) {
        // 只有从这里回列表才算离开详情，顺手清掉这部片的测速。
        // 进播放不走这里：播放页盖在上面，详情状态还在，退出播放回到详情仍然用刚才那次。
        BackHandler {
            VodProbeCache.clear(detailNow.name)
            onDetailChange(null)
        }
        val isFav = remember(favVersion, detailNow.name) { favoriteManager.isFavorite(detailNow.name) }
        DetailScreen(
            detail = detailNow,
            vodSources = vodSources,
            isFavorite = isFav,
            onToggleFavorite = { srcName ->
                val src = vodSources.firstOrNull { it.name == srcName }
                val now = favoriteManager.toggle(
                    Favorite(
                        vodId = detailNow.vodId,
                        name = detailNow.name,
                        pic = detailNow.pic,
                        sourceApi = src?.apiUrl ?: apiUrl,
                        sourceName = srcName.ifBlank {
                            vodSources.getOrNull(sourceIndex)?.name.orEmpty()
                        }
                    )
                )
                favVersion++
                toast(if (now) "已收藏" else "已取消收藏")
            },
            onPlay = onPlay,
            // 相关剧集：就地换片。走 loadDetail 同一套（按 item.sourceApi 查详情、
            // 带回播放地址），和从列表点进来完全一致，省得再退回列表重搜。
            onOpenRelated = { item -> loadDetail(item) },
            onBack = {
                VodProbeCache.clear(detailNow.name)
                onDetailChange(null)
            }
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        /*
         * 焦点停在哪个导航就切到哪个分类。
         *
         * 遥控器上「移过去 + 再按确认」两步很别扭，所以焦点一到就换页。
         * 但按住方向键连穿几个分类时不能每一项都发一轮请求，所以这里做一次
         * 短防抖：焦点稳定 110ms 后才真正切。命中 navCache 时是同步的，
         * 不命中才会转圈，和点确认走的是同一条 loadNav。
         */
        var pendingNav by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(pendingNav) {
            val target = pendingNav ?: return@LaunchedEffect
            // 没点播源时 loadNav 会弹提示并跳设置页，焦点路过不能触发
            if (vodSources.isEmpty()) return@LaunchedEffect
            kotlinx.coroutines.delay(110)
            // 防抖期间焦点又移走了：这次不算，等最后一站
            if (pendingNav != target) return@LaunchedEffect
            if (target != selectedNav) {
                filtersOpen = false
                loadNav(target)
            }
            // 消费掉，下次焦点再进来还能重新触发（放在最后，避免改状态把本协程提前取消）
            pendingNav = null
        }

        /*
         * ===== 第二排：分类导航 =====
         * 公告已经搬到宿主的第一排（紧挨 logo），这一排只剩分类，靠右排。
         * 所以「推荐」按 ← 不再进公告，改成整排按 ↑ 回第一排的公告条 ——
         * 从海报区一路往上：海报 → 分类 → 公告，方向是一条直线。
         */
        // 分类导航每颗的焦点：宿主公告条 ↓ 要落到「当前分类」，筛选浮层 ↑ 也回同一颗
        val localNavFocus = remember { mutableMapOf<String, FocusRequester>() }
        val navFocus = navFocusMap ?: localNavFocus
        /*
         * 筛选浮层四行（类型/地区/排序/年代）各自的焦点。
         *
         * 以前完全靠 Compose 的几何搜索：从「类型」往下一按，最近的可聚焦节点
         * 落到了海报墙上，浮层的 onFocusChanged 立刻判定「焦点走了」→ 自动收起，
         * 用户看到的就是「只能停在第一排，再按下就关了」。现在四个方向自己接管。
         */
        val filterRowReq = remember { List(4) { FocusRequester() } }
        var filterRow by remember { mutableStateOf(0) }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 分类是一组"文字标签"，不套容器：选中一颗蓝胶囊，其余只留文字。
            // 焦点一进来就换页（防抖在 pendingNav 那个 LaunchedEffect 里）。
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NAV_ITEMS.forEachIndexed { idx, nav ->
                    val isCurrent = selectedNav == nav
                    /*
                     * 每一颗都挂自己的焦点：宿主的公告条按 ↓ 要落到「当前分类」那颗，
                     * 筛选浮层按 ↑ 也要回到同一颗。只给「推荐」挂一颗的话，
                     * 从公告往下按会落到一个点不到的地方。
                     */
                    val navMod = Modifier
                        .focusRequester(navFocus.getOrPut(nav) { FocusRequester() })
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                /*
                                 * 最左边那颗（推荐）按 ←：吃掉，什么都不做。
                                 *
                                 * 以前这里直接跳到公告条。用户 2026-11-11 定的规矩是
                                 * 「公告只能从第一排的『历史』往左按进去」，所以这条后门关掉。
                                 * 必须把按键吃掉（返回 true）而不是交给框架：分类导航右置，
                                 * 几何搜索会按坐标把光标甩到左上角的公告条上，等于后门还开着。
                                 *
                                 * 去公告的完整路径：海报 ↑ → 分类导航 ↑ → 功能键 ← → 公告。
                                 */
                                Key.DirectionLeft -> idx == 0
                                // 筛选浮层开着时，↓ 进浮层第一行，而不是跳进海报墙
                                Key.DirectionDown -> {
                                    if (filtersOpen && isCurrent) {
                                        filterRow = 0
                                        runCatching { filterRowReq[0].requestFocus() }
                                        true
                                    } else false
                                }
                                else -> false
                            }
                        }
                    NavTextButton(
                        nav,
                        selected = isCurrent,
                        // 只有当前选中、并且不是「推荐」时才跟漏斗，提示再按一次可以展开筛选。
                        // 豆瓣分类也有筛选（榜单 + 排序），所以这里不按数据源区分。
                        showFilter = isCurrent && nav != "推荐",
                        onFocused = { pendingNav = nav },
                        // 「推荐」还兼着宿主的那颗 homeFocus：进页面、退出详情都落回这里
                        modifier = if (idx == 0) navMod.then(Modifier.focusRequester(homeFocus)) else navMod
                    ) {
                        // 点当前分类：仅切换详细筛选条的展开/收起(不重新拉数据)
                        // 点其他分类：切过去，并让筛选条保持收起状态
                        if (isCurrent && nav != "推荐") {
                            filtersOpen = !filtersOpen
                        } else {
                            filtersOpen = false
                            if (!isCurrent) loadNav(nav)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // 筛选 + 排序。
        // 按当前导航取数据源：推荐页永远用 recommend，分类页用 items。
        // 以前是 `if (items.isNotEmpty()) items else recommend`，结果从分类页返回推荐时
        // 分类的列表还留在 items 里，推荐页会闪着别的分类的海报。
        val baseList = if (selectedNav == "推荐") recommend else items
        val displayList = remember(baseList, filterArea, filterYear, filterOrder, navFromDouban) {
            // 豆瓣条目没有地区 / 年份 / 热度这些字段，本地再筛只会把自己筛成空；
            // 豆瓣的筛选已经在接口层（tag / sort）做掉了
            if (navFromDouban) return@remember baseList
            var list = baseList
            if (filterArea != "全部") {
                list = list.filter { it.area.contains(filterArea) || it.area.contains(filterArea.replace("中国", "")) }
            }
            if (filterYear != "全部") {
                list = list.filter { item ->
                    val y = item.year.toIntOrNull()
                    y != null && when (filterYear) {
                        "2010年代" -> y in 2010..2019
                        "2000年代" -> y in 2000..2009
                        "90年代" -> y in 1990..1999
                        "更早" -> y < 1990
                        else -> item.year == filterYear
                    }
                }
            }
            when (filterOrder) {
                "首播时间" -> list.sortedByDescending { it.time }
                "高分优先" -> list.sortedByDescending { it.score.toDoubleOrNull() ?: 0.0 }
                else -> list.sortedByDescending { it.hits.toLongOrNull() ?: 0L }
            }
        }

        // 从详情页回来那一刻执行：滚回那部片，再把焦点给它。
        // 用 Unit 做 key —— 列表是在详情页关掉后才重新进入组合的，
        // 这里改 lastOpenedVodId 也会重组，用状态做 key 会把自己取消掉。
        LaunchedEffect(Unit) {
            val id = lastOpenedVodId
            if (id.isEmpty()) return@LaunchedEffect
            lastOpenedVodId = ""
            kotlinx.coroutines.delay(150)
            val idx = displayList.indexOfFirst { it.vodId == id }
            if (idx >= 0) {
                runCatching { gridState.scrollToItem(idx) }
                kotlinx.coroutines.delay(80)
            }
            runCatching { cardFocus[id]?.requestFocus() }
        }

        /*
         * 翻页动画句柄。连按方向键时先掐掉上一次，否则两个动画抢同一个
         * 滚动状态，画面会来回抽。
         */
        val pageJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }

        /**
         * 平滑翻到第 [target] 项，并让它在屏幕上落回原焦点所在的纵向位置。
         *
         * 以前是 `scrollToItem(target)` 直接瞬移到底部再 `delay(60)` 才给焦点，
         * 视觉上就是一跳、卡一下、焦点才出现。现在改成：
         *  - `animateScrollToItem(target, -anchorY)`：只滚一行的距离，目标行停在
         *    原来那一行的 y 上 —— 看起来就是整片海报平滑滑动一格；
         *  - 逐帧等目标项进入组合再 requestFocus，不再死等 60ms，
         *    焦点框随着滑动一起到位。
         */
        fun pageRowTo(target: Int, targetId: String, anchorY: Int) {
            pageJob[0]?.cancel()
            pageJob[0] = scope.launch {
                launch {
                    runCatching { gridState.animateScrollToItem(target, -anchorY) }
                }
                // 逐帧等目标行进入组合，比固定 delay 快，也不会白等
                var tries = 0
                while (tries < 12 && gridState.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                    withFrameNanos { }
                    tries++
                }
                runCatching { cardFocus[targetId]?.requestFocus() }
            }
        }

        /*
         * 内容区：占满剩余空间。
         *
         * 筛选条不参与这一列的排版 —— 它改成浮在海报上的一层（见这个 Box 末尾）。
         * 原来它是有高度的一行，一展开整页海报往下弹一下、收起再弹回来，
         * TV 上这种整屏跳动特别扎眼，而且能看到的行数会突然少一行。
         */
        Box(Modifier.weight(1f).fillMaxWidth()) {
        when {
            /*
             * 没有点播源、而且这一页确实空着：才给引导卡片。
             *
             * 原来这条是 `vodSources.isEmpty()` 单独成立就整页盖引导 —— 豆瓣推荐
             * 明明已经把海报拉回来了也照样被挡住，用户看到的就是「一打开就让我导入源」。
             * 现在内容优先：有海报就正常铺，只有真的空了才提示去导入。
             */
            displayList.isEmpty() && !loading && vodSources.isEmpty() -> NoVodSourceHint(
                modifier = Modifier.fillMaxSize(),
                onGoSettings = { onGoVodSources() }
            )
            // 只有「本来就没内容」才整页转圈。
            // 已经有一批海报时切分类不再把整片清空刷成「加载中...」——
            // 焦点一移就换页，那一下白屏特别跳。现在旧内容留着，右上角挂个小字提示。
            loading && displayList.isEmpty() -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text("加载中...", color = TextGray, fontSize = 16.sp)
            }
            displayList.isEmpty() -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    // 源站不认 area/year 时，本地只剩已加载的那几十条，很容易筛空。
                    // 直接把原因说出来，别让人以为筛选坏了。
                    if (serverFilterUnsupported) "当前源不支持按地区/年份筛选，换个源再试"
                    else "暂无内容",
                    color = TextGray
                )
            }
            else -> Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                // 滚动位置自己也记着：退出详情回来还停在原来那一片
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // 不用 vodId 当 grid key：不同分类合并时偶尔会有重复 id，
                // 重复 key 会直接崩。焦点按 id 记就够了。
                //
                // 5 列网格的上下翻必须「同列进出」：Compose 默认的方向搜索在
                // 下一行还没组合 / 已滚出屏幕时会按几何位置挑最近的，表现就是从
                // 第一列按一下 ↓ 焦点往右跑了。这里直接按 index ± 列数算目标。
                gridItemsIndexed(displayList) { index, item ->
                    PosterCard(
                        item,
                        modifier = Modifier
                            .focusRequester(cardFocus.getOrPut(item.vodId) { FocusRequester() })
                            // 焦点停在这张卡上就预取详情（停满 500ms 才发）。
                            // 按下确认时详情多半已经在缓存里，「进详情要等好几秒」就没了。
                            .onFocusChanged { if (it.isFocused) prefetchDetail(item) }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val delta = when (ev.key) {
                                    Key.DirectionUp -> -5
                                    Key.DirectionDown -> 5
                                    else -> 0
                                }
                                if (delta == 0) return@onPreviewKeyEvent false
                                /*
                                 * 第一行再往上：
                                 *  - 左边三列的正上方就是第一排的公告条（第二排靠右排，
                                 *    左侧那一段是空的），直接落上去。以前只能「一路往左按」
                                 *    才发现公告能聚焦，遥控器按 ↑ 永远落不到它身上；
                                 *  - 右边两列正上方是分类导航，交回默认几何搜索。
                                 * 这样公告和分类各自都在自己「头顶」，谁也不抢谁。
                                 */
                                if (delta < 0 && index < 5) {
                                    /*
                                     * 第一行再往上：**一律**回到第二排的分类导航。
                                     *
                                     * 以前左边三列是直接落到公告条上的，用户 2026-11-11 报「从
                                     * 影片往 1/2/3 列往上按还能按到公告栏」，太容易误入 ——
                                     * 想从海报区回顶栏调功能键，一按 ↑ 却被公告抢走。
                                     *
                                     * 现在的方向链是一条直线：
                                     *   海报 → 分类导航（当前那颗）→ 第一排功能键 → ← 才是公告条。
                                     * 公告只能从「历史」往左进（接线在宿主那一层）。
                                     */
                                    val back = navFocus[selectedNav]
                                    if (back != null && runCatching { back.requestFocus() }.isSuccess) {
                                        return@onPreviewKeyEvent true
                                    }
                                    return@onPreviewKeyEvent false
                                }
                                val target = index + delta
                                // 最后一排再往下：吃掉按键，别让它按几何位置跑到右边
                                if (target !in displayList.indices) return@onPreviewKeyEvent true
                                val targetId = displayList[target].vodId
                                val visible = gridState.layoutInfo.visibleItemsInfo.any { it.index == target }
                                if (visible) {
                                    runCatching { cardFocus[targetId]?.requestFocus() }
                                } else {
                                    // 目标行在屏外：按「当前焦点行在屏幕上的 y」平滑滚过去，
                                    // 目标行落回同一个位置，视觉上就是内容滑一格。
                                    // 找不到当前项（刚翻过页还在重建）就退回顶部对齐。
                                    val anchorY = gridState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { it.index == index }?.offset?.y ?: 0
                                    pageRowTo(target, targetId, anchorY)
                                }
                                true
                            }
                    ) {
                        lastOpenedVodId = item.vodId
                        loadDetail(item)
                    }
                }
            }
            // 有旧内容时切分类只挂一行小字，不整页白屏
            if (loading) {
                Text(
                    "加载中...",
                    color = TextGray,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 10.dp, end = 26.dp)
                        .background(Color(0xB3000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            }
        }

        /*
         * ===== 筛选浮层 =====
         *
         * 浮在海报上面，不占排版高度 —— 展开/收起海报位置不动。
         * 半透明深底 + 一道发丝边：能瞥见底下海报，又不至于让文字糊掉。
         *
         * 焦点离开面板就自动收起：筛选本来就是"选完就去看片"，
         * 按 ↓ 下去的时候面板还杵在那儿挡着第一行海报，反而碍事。
         * 但「往上/往下挪一行」不能算离开 —— 四行的上下键由面板自己接管（见下面的
         * onPreviewKeyEvent），否则按一下 ↓ 就被判成焦点出走、整块面板直接关掉。
         */
        if (selectedNav != "推荐" && filtersOpen) {
            /*
             * 豆瓣分类下筛选维度换成「榜单 + 排序」（豆瓣接口的 tag / sort），
             * 图片依然走豆瓣 CDN。这是「改」不是「删」：
             * 漏斗角标、面板、上下键换行全部保留，只是选项跟着数据源走。
             */
            val doubanMode = navFromDouban && doubanNavSpec(selectedNav) != null
            val rowCount = if (doubanMode) 2 else 4
            // 子分类必须来自筛选源（暴风优先）自己的分类表：
            // 用它自己的 typeId 去查才不会串类，结果才不会只剩几部
            val filterCats = filterCategories.ifEmpty { categories }
            val subCats = navSubCategories(filterCats, selectedNav)
            // activeTypeId 只可能来自两处：用户手点的子分类，或旧快照里遗留的编号。
            // 各采集站的 typeId 互不通用，在当前源的子分类里找不到就当作「没选」，
            // 一律回落到「全部」——绝不允许出现「类型」一行全都不高亮。
            val pickedSubCat = subCats.firstOrNull { it.typeId == activeTypeId }
            // 焦点真正进过面板之后，再离开才算「用完收起」。
            // 没这个标记的话，面板刚展开时焦点还在「热门电影」上，hasFocus=false，
            // 一挂上去就把自己关掉了。
            var panelEngaged by remember { mutableStateOf(false) }
            val panelShape = RoundedCornerShape(18.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .align(Alignment.TopStart)
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            // 下一行（豆瓣：榜单 → 排序；采集站：类型 → 地区 → 排序 → 年代）
                            Key.DirectionDown -> {
                                if (filterRow < rowCount - 1) {
                                    filterRow++
                                    runCatching { filterRowReq[filterRow].requestFocus() }
                                    true
                                } else false   // 最后一行再往下：交回默认（落进海报墙，面板自动收起）
                            }
                            // 上一行；从第一行往上回到分类导航的当前那颗
                            Key.DirectionUp -> {
                                if (filterRow > 0) {
                                    filterRow--
                                    runCatching { filterRowReq[filterRow].requestFocus() }
                                } else {
                                    runCatching { navFocus[selectedNav]?.requestFocus() }
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .onFocusChanged { st ->
                        if (st.hasFocus) panelEngaged = true
                        else if (panelEngaged) filtersOpen = false
                    }
                    .clip(panelShape)
                    .background(Color(0xE6141A26))
                    .border(1.dp, IosHairline, panelShape)
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                // 每行的第一颗挂本行的焦点 + 记录「当前在第几行」：上下键据此换行。
                // 记行号不能只看第一颗 —— 光标可能停在第四颗上，那时行号也得对。
                val rowChip: (Int) -> Modifier = { r -> Modifier.focusRequester(filterRowReq[r]) }
                val enterRow: (Int) -> () -> Unit = { r -> { filterRow = r } }

                if (doubanMode) {
                    // 面板一展开就预热同组其他标签：等用户读完选项再点下去，通常已经拉完了
                    LaunchedEffect(selectedNav) { prefetchDoubanTags(selectedNav) }
                    // 第一行「榜单」：该大类下实测有数据的豆瓣标签
                    val tags = doubanNavTags(selectedNav)
                    val curTag = doubanTag.ifBlank {
                        doubanNavSpec(selectedNav)?.second.orEmpty()
                    }
                    FilterRow("榜单") {
                        tags.forEachIndexed { i, tag ->
                            FilterChip(
                                tag,
                                curTag == tag,
                                modifier = if (i == 0) rowChip(0) else Modifier,
                                onFocused = enterRow(0)
                            ) { applyDoubanFilter(tag, doubanSort) }
                        }
                    }
                    // 第二行「排序」：豆瓣接口的 sort 参数
                    FilterRow("排序") {
                        DOUBAN_SORTS.forEachIndexed { i, item ->
                            FilterChip(
                                item.first,
                                doubanSort == item.second,
                                modifier = if (i == 0) rowChip(1) else Modifier,
                                onFocused = enterRow(1)
                            ) { applyDoubanFilter(curTag, item.second) }
                        }
                    }
                } else {
                // 类型
                FilterRow("类型") {
                    FilterChip(
                        "全部",
                        pickedSubCat == null,
                        modifier = rowChip(0),
                        onFocused = enterRow(0)
                    ) {
                        // 「全部类型」不能去查父分类：暴风的父分类（电视剧/电影）下
                        // 几乎没有直属片子，查它只会剩几部老片。
                        // 清空细分类型，让筛选逻辑按「国产剧/欧美剧/港剧…」白名单
                        // 合并，和第一次点进这个分类拿到的列表一致。
                        activeTypeId = ""
                    }
                    subCats.forEach { cat ->
                        FilterChip(
                            cat.typeName,
                            pickedSubCat?.typeId == cat.typeId,
                            onFocused = enterRow(0)
                        ) {
                            loadType(cat.typeId)
                        }
                    }
                }
                // 地区
                FilterRow("地区") {
                    AREA_OPTIONS.forEachIndexed { i, area ->
                        FilterChip(
                            area,
                            filterArea == area,
                            modifier = if (i == 0) rowChip(1) else Modifier,
                            onFocused = enterRow(1)
                        ) { filterArea = area }
                    }
                }
                // 排序
                FilterRow("排序") {
                    ORDER_OPTIONS.forEachIndexed { i, order ->
                        FilterChip(
                            order,
                            filterOrder == order,
                            modifier = if (i == 0) rowChip(2) else Modifier,
                            onFocused = enterRow(2)
                        ) { filterOrder = order }
                    }
                }
                // 年代
                FilterRow("年代") {
                    YEAR_OPTIONS.forEachIndexed { i, year ->
                        FilterChip(
                            year,
                            filterYear == year,
                            modifier = if (i == 0) rowChip(3) else Modifier,
                            onFocused = enterRow(3)
                        ) { filterYear = year }
                    }
                }
                }
                // 源站把 area/year 当空气时，只能拿已加载的片本地筛，数量一定偏少。
                // 明说一句，省得当成 bug 反复试。
                if (!doubanMode && serverFilterUnsupported) {
                    Text(
                        "当前源不认地区/年份参数，已改成本地筛选，结果可能不全",
                        color = Color(0xFFFCD34D),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp)
                    )
                }
            }
        }
        }
    }
}

/** 没有点播源时的引导卡片：说清楚为什么是空的、去哪儿导入 */
@Composable
fun NoVodSourceHint(modifier: Modifier = Modifier, onGoSettings: () -> Unit) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("还没有 TVBox 订阅", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(
                "这一版只使用 TVBox 站（jar）作为片源，不再需要采集接口。\n" +
                        "点下面的按钮直接进「TVBox 订阅」，粘一份配置地址就能用。",
                color = TextGray, fontSize = 14.sp, lineHeight = 22.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))
            TvChip("去添加 TVBox 订阅") { onGoSettings() }
        }
    }
}

/** 筛选行(标签 + 一排可滚动的选项) */
@Composable
fun FilterRow(label: String, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = TextGray, fontSize = 15.sp, modifier = Modifier.width(52.dp))
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            content()
        }
    }
}

/**
 * 筛选选项按钮(选中蓝色，未选中灰色无背景，聚焦白框)
 *
 * @param modifier   外部挂焦点用：每行第一颗挂本行的 FocusRequester，上下键才能准确换行
 * @param onFocused  焦点落到本颗时回调，用来记「现在在第几行」
 */
@Composable
fun FilterChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onFocused: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Text(
        text,
        color = when {
            selected -> Color.White
            focused -> Color.White
            else -> Color(0xFFB8C4D9)
        },
        fontSize = 14.sp,
        fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1,
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused?.invoke()
            }
            .clickable { onClick() }
            .clip(RoundedCornerShape(5.dp))
            .then(
                when {
                    selected -> Modifier.background(FocusBlue, RoundedCornerShape(5.dp))
                    focused -> Modifier
                        .background(FocusGlow, RoundedCornerShape(5.dp))
                        .border(2.dp, Color.White, RoundedCornerShape(5.dp))
                    else -> Modifier
                }
            )
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

/**
 * 播放进度条：**背景 + 已缓冲 + 播放进度** 三层。
 *
 * ## 为什么要单独一个 Composable（用户 2026-11-28 反馈「点播播放器没缓冲条」）
 *
 * 原来进度条只有两层（背景 + 播放进度），看不出缓冲到哪了 ——
 * 用户没法判断「再往前拖会不会立刻卡」。
 *
 * 加「已缓冲」需要一个 `buffered` 状态。但这个状态**不能**放在 HomeScreen 里：
 * 那个 Composable 已经编到三万条指令 / 近三百个寄存器，再塞 remember 状态会让
 * Android 9 的 ART 校验器直接 `VerifyError` 拒绝整个类（2026-11-14 就是这么闪退的）。
 *
 * 抽出来之后，状态和轮询都落在本方法自己的栈帧里，HomeScreen 的寄存器分配不变。
 *
 * ## 三层颜色
 *
 * | 层 | 颜色 | 含义 |
 * |---|---|---|
 * | 背景 | `0x44FFFFFF` | 还没缓冲 |
 * | 已缓冲 | `0x88FFFFFF` | 已经拿到、可以立刻拖过去的区间 |
 * | 播放进度 | `FocusBlue` | 当前播到哪 |
 *
 * 拖动时整条加粗发亮、播放进度变纯白，和原来一致。
 *
 * @param showBuffered 直播传 false —— 直播的 duration 是 HLS 窗口长度，
 *        「缓冲到窗口末尾」是正常状态，画出来反而误导。
 */
@Composable
private fun PlaybackProgressBar(
    player: ExoPlayer,
    playFrac: Float,
    barHeight: Dp,
    scrubActive: Boolean,
    showBuffered: Boolean
) {
    var bufferedMs by remember { mutableStateOf(0L) }
    var totalMs by remember { mutableStateOf(0L) }

    if (showBuffered) {
        /*
         * 400ms 一次就够：缓冲位置变化本来就慢，画得太勤只会白烧 CPU。
         * 不跟主进度循环（那个更密）共用，避免互相拖累。
         */
        LaunchedEffect(player) {
            while (true) {
                // 播放器在切集/释放的瞬间读会抛 IllegalStateException，包一层兜底
                bufferedMs = runCatching { player.bufferedPosition }.getOrDefault(0L)
                totalMs = runCatching { player.duration }.getOrDefault(0L)
                kotlinx.coroutines.delay(400)
            }
        }
    }

    // 缓冲段不会短于播放进度（正常情况下 buffered >= position），取 max 防止倒退闪烁
    val bufFrac = if (showBuffered && totalMs > 0) {
        (bufferedMs.toFloat() / totalMs).coerceIn(0f, 1f).coerceAtLeast(playFrac)
    } else {
        0f
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(barHeight)
            .background(
                if (scrubActive) Color(0x66FFFFFF) else Color(0x44FFFFFF),
                RoundedCornerShape(5.dp)
            )
    ) {
        // 中间层：已缓冲区间
        if (bufFrac > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(bufFrac)
                    .height(barHeight)
                    .background(
                        if (scrubActive) Color(0xCCFFFFFF) else Color(0x88FFFFFF),
                        RoundedCornerShape(5.dp)
                    )
            )
        }
        // 顶层：播放进度
        Box(
            Modifier
                .fillMaxWidth(playFrac)
                .height(barHeight)
                .background(
                    if (scrubActive) Color.White else FocusBlue,
                    RoundedCornerShape(5.dp)
                )
        )
    }
}

/**
 * 片源按测速结果排序。
 *
 * 分组优先级：能播且延迟低(≤1200ms) → 能播但慢 → 超时/无资源 → 压根没测出结果。
 * 同组内按延迟升序，延迟一样再按名字，保证结果稳定 —— 不会每次进来顺序都不一样。
 * 只在探测结束那一刻排一次：边测边排的话，TV 上一按方向键列表就重排，焦点乱跳。
 */
private fun sortByProbe(
    sources: List<VodSource>,
    probes: Map<String, ProbeResult>
): List<VodSource> = sources.sortedWith(
    compareBy<VodSource>(
        { s ->
            val p = probes[s.name]
            when {
                p == null -> 4                       // 还没测出来
                p.ok && p.hasMovie && p.latencyMs <= 1200L -> 0
                p.ok && p.hasMovie -> 1
                p.ok -> 2                            // 源活着，只是没有这部片
                else -> 3                            // 连不上
            }
        },
        { s -> probes[s.name]?.latencyMs?.takeIf { it >= 0 } ?: Long.MAX_VALUE },
        { s -> s.name }
    )
)

/** 片源按钮：绿点=延迟低 / 黄点=偏慢 / 灰点=源可用但没这部片 / 红点=连不上 / 深灰=探测中 */
@Composable
fun SourceChip(
    name: String,
    probe: ProbeResult?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    // 选中的源用白药丸 + 深字，跟顶栏/分类的选择态保持同一套语言
    val bg = when {
        selected -> Color.White
        focused -> Color(0x30FFFFFF)
        else -> IosGlass
    }
    val fg = when {
        selected -> Color(0xFF0B0F16)
        focused -> Color.White
        else -> IosTextDim
    }
    // 三种状态要分开：连不上（红）、连上了但没这部片（灰）、有片（绿/黄）。
    // 以前「源是活的但搜不到」也算红点"无资源"，把好源冤枉成挂掉的。
    val dotColor = when {
        probe == null -> Color(0xFF6B7280)
        !probe.ok -> Color(0xFFEF4444)
        !probe.hasMovie -> Color(0xFF6B7280)
        probe.latencyMs <= 1200 -> Color(0xFF22C55E)
        else -> Color(0xFFF59E0B)
    }
    val tail = when {
        probe == null -> "…"
        !probe.ok -> "超时"
        !probe.hasMovie ->
            if (probe.message.contains("搜索")) "不支持搜索" else "无此片"
        else -> "${probe.latencyMs}ms"
    }
    val tailColor = when {
        probe == null -> Color(0xFF9CA3AF)
        !probe.ok -> Color(0xFFFCA5A5)
        !probe.hasMovie -> Color(0xFF9CA3AF)
        probe.latencyMs <= 1200 -> Color(0xFF86EFAC)
        else -> Color(0xFFFCD34D)
    }

    Row(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .background(bg, IosShapePill)
            .then(
                if (focused) Modifier.border(2.5.dp, Color.White, IosShapePill)
                else Modifier.border(1.dp, IosHairline, IosShapePill)
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(9.dp)
                .background(dotColor, androidx.compose.foundation.shape.CircleShape)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            name,
            color = fg,
            fontSize = 15.sp,
            fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
        Spacer(Modifier.width(6.dp))
        // 白药丸上原来的浅绿/浅红看不清，跟着底色换深色
        Text(tail, color = if (selected) Color(0xFF4A5568) else tailColor, fontSize = 12.sp)
    }
}


/** 详情页：海报 + 信息 + 片源切换(带连通性延迟) + 选集网格 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(
    detail: VodDetail,
    vodSources: List<VodSource>,
    isFavorite: Boolean = false,
    onToggleFavorite: (String) -> Unit = {},
    onPlay: (VodDetail, String, String) -> Unit,
    // 点「相关剧集」里的某一季：交给上层重新查详情，详情页就地换片
    onOpenRelated: (VodItem) -> Unit = {},
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    // 这份详情是从哪个源取回来的。以前一律取列表第一个（暴风）：从别的源点进详情时，
    // 选集会被挂到暴风名下，测速一结束又自动切源重新拉一遍，用户看到的就是
    // 「进详情要等十来秒才出选集」。现在按 detail.sourceApi 精确定位。
    val originName = remember(detail.sourceApi, vodSources) {
        vodSources.firstOrNull { detail.sourceApi.isNotBlank() && it.apiUrl == detail.sourceApi }?.name
            ?: vodSources.firstOrNull()?.name.orEmpty()
    }
    // 换片时跟着换源：DetailScreen 会被复用，不重置会停在上部片的选中源上
    var selectedSource by remember(detail.vodId, originName) { mutableStateOf(originName) }
    var sourcePlays by remember { mutableStateOf<Map<String, Map<String, String>>>(emptyMap()) }
    var loadingSource by remember { mutableStateOf("") }
    // 各源连通性探测结果
    var probeMap by remember { mutableStateOf<Map<String, ProbeResult>>(emptyMap()) }
    var probing by remember { mutableStateOf(true) }
    // 测速排好序之后的片源列表。探测中保持原顺序，测完才一次性重排
    var orderedSources by remember { mutableStateOf(vodSources) }
    // 「重新测速」计数器，加一就整轮重测
    var probeRound by remember { mutableStateOf(0) }
    // 每个片源自己的 FocusRequester，排序换了位置焦点才能跟着走
    val sourceFocus = remember { mutableMapOf<String, FocusRequester>() }
    // 用户手动点过片源后，就不再自动切到最快源
    var userPicked by remember { mutableStateOf(false) }
    // 是否已经自动选过一次源
    var autoPicked by remember { mutableStateOf(false) }
    // 正在为「自动切到最快源」预取播放地址。这期间先别抢焦点，
    // 否则排序触发一次聚焦、切源又触发一次，光标会在两个源之间跳一下。
    var autoSwitching by remember { mutableStateOf(false) }
    // 相关剧集（第一季/第二季…）。采集站把每一季都当成独立条目，只能按片名找回来
    var related by remember(detail.vodId) { mutableStateOf<List<VodItem>>(emptyList()) }

    /*
     * 找到「同一部剧的其他季」。
     *
     * 采集站里每一季是独立条目、独立 vodId，片名只差一个「第X季」。
     * 拿剥掉季号的主名去搜一遍，再把「系列指纹」相同的挑出来，就得到第一季/第二季…
     *
     * **必须跨源搜**：以前只在 detail.sourceApi 这一个源里找。可「余罪」这种剧
     * 有的站只有第一季、有的站两季都有 —— 详情要是恰好从「只有第一季」的站点进来，
     * 就永远看不到第二季。现在所有源并发搜索，同一季只留一条，
     * 优先保留和当前详情同源的条目（切过去不用换源，最稳）。
     */
    LaunchedEffect(detail.vodId, detail.sourceApi) {
        related = emptyList()
        // 逻辑全在 data/SeriesSeasons.kt：手机端详情页用的是同一个函数，
        // 两边认出来的季号必须完全一致，不能各写一份
        related = findRelatedSeasons(detail.name, detail.sourceApi, vodSources) { partial ->
            // 边搜边给：最快的源回来就把季按钮铺上，别等最慢的那个
            if (partial.size > related.size) related = partial
        }
    }

    fun switchSource(name: String, knownVodId: String? = null) {
        selectedSource = name
        if (sourcePlays.containsKey(name)) return
        // 测速结果里已经带着这个源的播放地址，直接用，不再发详情请求
        probeMap[name]?.playUrls?.takeIf { it.isNotEmpty() }?.let { plays ->
            sourcePlays = sourcePlays + (name to plays)
            return
        }
        loadingSource = name
        scope.launch {
            val src = vodSources.firstOrNull { it.name == name }
            if (src != null) {
                val d = withContext(Dispatchers.IO) {
                    if (!knownVodId.isNullOrBlank()) VodApi.detail(src.apiUrl, knownVodId)
                    else VodApi.detailByName(src.apiUrl, detail.name)
                }
                if (d != null && d.playUrls.isNotEmpty()) {
                    sourcePlays = sourcePlays + (name to d.playUrls)
                }
            }
            loadingSource = ""
        }
    }

    // 进入详情页就测一轮。缓存只活到「离开这部片的详情」之前：
    // 进播放再退回来，详情被移出组合、这里是新的一份，但缓存还在，直接用，不重测。
    // 按返回回列表会把缓存清掉，下次再进这部片重新测。手动「重新测速」也清掉重测。
    LaunchedEffect(detail.vodId, probeRound) {
        if (probeRound == 0) {
            VodProbeCache.of(detail.name)?.let { cached ->
                sourcePlays = if (detail.playUrls.isNotEmpty()) {
                    mapOf(originName to detail.playUrls)
                } else emptyMap()
                probeMap = cached.probes
                orderedSources = cached.order
                val pick = if (cached.userPicked) {
                    cached.selected.ifBlank { originName }
                } else {
                    // 没手动挑过：从播放页退回来也保持在「测速排第一」的源上，
                    // 别因为旧缓存里留着点进来的暴风就跑回去
                    cached.order.firstOrNull()?.name?.takeIf { it.isNotBlank() }
                        ?: cached.selected.ifBlank { originName }
                }
                selectedSource = pick
                probing = false
                autoPicked = true
                userPicked = cached.userPicked
                // 缓存的选中源通常不是点进来的那个源，它的播放地址还没拉过。
                // 不补这一次，选集就是空的（显示「该源暂无播放地址」）。
                if (pick != originName && !sourcePlays.containsKey(pick)) {
                    switchSource(pick, cached.probes[pick]?.vodId)
                }
                return@LaunchedEffect
            }
        }
        if (probeRound == 0 && detail.playUrls.isNotEmpty()) {
            sourcePlays = mapOf(originName to detail.playUrls)
            selectedSource = originName
        }
        probeMap = emptyMap()
        probing = true
        // 新一轮测速：把「用户挑过源」的标记清掉，测完仍然默认落在最快的源上
        userPicked = false
        autoPicked = false
        autoSwitching = false
        // 重测时先回到原顺序，测完再排，免得旧顺序和新结果混在一起
        orderedSources = vodSources
        // 先让详情页/选集画出来，再开始探测（120ms 足够第一帧落地，不用等 250ms）
        kotlinx.coroutines.delay(120)
        /*
         * 全部源并发，等**所有任务都结束**再收工。
         *
         * 以前靠 `probeMap.size >= vodSources.size` 判完成，另外挂一个 12 秒 delay 兜底：
         *  - probeMap 以「源名」为 key，只要列表里有同名源（自己导入多份清单很常见），
         *    size 永远凑不满，就得干等满 12 秒 —— 这正是「进资源页测速很慢」；
         *  - 某个源探测抛异常会把整轮协程取消，连兜底都跑不到，一直显示「测速中」；
         *  - 就算提前测完，那个 12 秒 delay 也还挂在那里空等。
         * 现在改成结构化并发：子任务全部结束才往下走，单个源异常只算它自己一个红点；
         * 单源 2 秒封顶、整轮 2.4 秒兜底，正常 1 秒出头就能出完整排序。
         * 注意真正掐断请求的是 SourceProbe 里 probeClient 的 callTimeout ——
         * 这里的 withTimeoutOrNull 打不断阻塞的 OkHttp execute()，
         * 以前 callTimeout 是 6 秒，一个不响应的源就能把排序拖到 6 秒。
         */
        // 整轮兜底 2.4 秒：单源预算 2 秒，慢源到点就被判超时，不再拖着排序进度。
        kotlinx.coroutines.withTimeoutOrNull(2_400) {
            coroutineScope {
                vodSources.sortedByDescending { it.name == originName }.forEach { src ->
                    launch {
                        // 整段都兜住：任何一个源的解析/写状态炸了，都不能把整轮测速带崩
                        runCatching {
                            val r = runCatching {
                                SourceProbe.probe(src, detail.name, timeoutMs = 2_000)
                            }.getOrDefault(ProbeResult(src.name, false, -1, message = "探测异常"))
                            probeMap = probeMap + (src.name to r)
                        }
                    }
                }
            }
        }
        probing = false
    }

    // 这一轮测完就记下来。只给「播放退出再回详情」用，离开详情时会被清掉。
    LaunchedEffect(probing, probeMap, orderedSources, selectedSource) {
        if (!probing && probeMap.isNotEmpty()) {
            VodProbeCache.put(detail.name, probeMap, orderedSources, selectedSource, userPicked)
        }
    }

    // 测完一次性排序：绿(能用且快) → 黄(能用但慢) → 红(超时/无资源) → 灰(没测出来)，
    // 同类按延迟升序，延迟一样再按名字，保证每次结果稳定不抖。
    // 之所以不「边测边排」：TV 上列表一边抖一边被遥控器点，焦点会跟着乱跳，根本找不回刚才那个源。
    LaunchedEffect(probing) {
        if (!probing && vodSources.isNotEmpty()) {
            orderedSources = sortByProbe(vodSources, probeMap)
        }
    }

    // 当前选中的源有没有播放地址（选集列表直接用它）
    val currentPlays = sourcePlays[selectedSource]
        ?: if (selectedSource == originName) detail.playUrls else emptyMap()

    // 探测完成后：自动落到延迟最低、且有这部片的源上，光标跟着过去。
    // 只认 probing 这一次变化：结构化并发已经保证 probeMap 此刻是完整的，
    // 不要再跟 probeMap 联动，否则中途每回来一个结果就重启一次，会把切源协程掐掉。
    // 用户手动点过片源就不再抢；从播放页退回来命中缓存时也不重选（沿用上次选的源）。
    LaunchedEffect(probing) {
        if (probing || userPicked || autoPicked) return@LaunchedEffect
        autoPicked = true
        // 直接按同一套排序规则取第一条，不依赖 orderedSources 的刷新时机
        val best = sortByProbe(vodSources, probeMap).firstOrNull() ?: return@LaunchedEffect
        val r = probeMap[best.name]
        // 一个能用的都没有（全红/全灰）：保留点亮进来的那个源，别把用户扔到空列表上
        if (r == null || !r.ok || !r.hasMovie) return@LaunchedEffect
        if (best.name == selectedSource) return@LaunchedEffect

        /*
         * 先把新源的播放地址取回来，再一次性切换选中源。
         *
         * 以前这里直接 switchSource()：selectedSource 立刻变，选集先显示「加载该源…」，
         * 用户一进详情明明能播却要干等几秒 —— 当初为了消灭这个卡顿，加过一段
         * 「当前源有选集就绝不切源」的短路，结果把「测完自动落到最快源」整个改没了。
         * 现在测速本身就带回播放地址，选中源和选集一次性换过去；
         * 万一没带，后台补地址时也照样先把选中/光标落到排第一的源上。
         */
        val src = vodSources.firstOrNull { it.name == best.name } ?: return@LaunchedEffect
        // 测速时按片名搜到的那条结果已经带 vod_play_url，直接用，零额外请求。
        // 以前还要再发一次详情请求才敢切源，那一趟就是「测速完了还要等一下」的来源。
        val measured = r.playUrls.takeIf { it.isNotEmpty() }
        if (measured != null) {
            sourcePlays = sourcePlays + (best.name to measured)
            selectedSource = best.name
            return@LaunchedEffect
        }
        autoSwitching = true
        try {
            val plays = withContext(Dispatchers.IO) {
                val d = VodApi.detail(src.apiUrl, r.vodId)
                    ?: VodApi.detailByName(src.apiUrl, detail.name)
                d?.playUrls?.takeIf { it.isNotEmpty() }
            }
            // 选集和选中源一起换，界面不出现「加载该源…」的空档
            if (!plays.isNullOrEmpty()) {
                sourcePlays = sourcePlays + (best.name to plays)
                selectedSource = best.name
            } else {
                /*
                 * 预取不到播放地址，也**必须**把选中状态和光标落到排第一的源上。
                 * 之前这里直接放弃，结果列表已经按延迟重排、高亮却还停在点进来的暴风，
                 * 看着就像「测速白测了」。交给 switchSource 后台继续补地址，
                 * 期间选集显示「加载该源…」，位置始终和排序一致。
                 */
                switchSource(best.name, r.vodId)
            }
        } finally {
            // 先更新选中源再放开焦点，光标一步落到最快的源上；
            // 万一 effect 被取消也保证复位，否则 autoSwitching 会永远卡在 true
            autoSwitching = false
        }
    }

    /*
     * 返回按钮的 requester + 「进来先聚焦到它」（用户 2026-11-28 要求）。
     *
     * 以前进来焦点落在片源列表的第一颗上 —— 用户想退出得先摸方向键找返回。
     * 现在进详情第一帧就把光标放在「返回列表」上，符合「先能退」的直觉。
     *
     * 注意：只在**进入这一部片**时聚焦一次（key 是 vodId），
     * 不能和下面「焦点跟着片源走」的 effect 打架 —— 那个 effect 的 key 变化更频繁，
     * 它负责的是「测速排序后光标跟着当前源」，两者职责分开。
     */
    val detailBackFocus = remember { FocusRequester() }
    /*
     * 收藏按钮的 requester。
     *
     * 它是左侧栏最顶上那颗可聚焦节点（海报是图片，不可聚焦）。
     * 不钉住的话，从这里按 ↑ 会向外回退搜索，漏到详情页外面的顶栏 logo / 公告栏上 ——
     * 和返回按钮按 ↓ 越界是同一类问题（用户 2026-11-28 反馈）。
     * 所以给它 `up = self` / `left = self`，左上两个方向到底就停住。
     */
    val detailFavFocus = remember { FocusRequester() }
    LaunchedEffect(detail.vodId) {
        kotlinx.coroutines.delay(160)
        runCatching { detailBackFocus.requestFocus() }
    }

    // 焦点始终跟着「当前选中的片源」：排序完这颗按钮换了位置，焦点就跟着过去，
    // 不会出现「排完还停在原来那个格子、但那已经是另一个源」的错乱。
    // autoSwitching 期间先不聚焦，等切源完成再一次性落到最快的源上。
    LaunchedEffect(detail.vodId, selectedSource, orderedSources, autoSwitching, userPicked, autoPicked) {
        if (autoSwitching) return@LaunchedEffect
        /*
         * **首次进入不抢返回按钮的焦点**。
         *
         * 上面那条 effect 已经把光标放到「返回列表」了；这里如果无条件再聚焦片源，
         * 两者会在几十毫秒内互相覆盖，光标乱跳。
         * 用 `userPicked || autoPicked` 判断：只有用户/自动选过源之后才接管焦点。
         */
        if (!userPicked && !autoPicked) return@LaunchedEffect
        kotlinx.coroutines.delay(180)
        try { sourceFocus[selectedSource]?.requestFocus() } catch (_: Exception) {}
    }

    val greenCount = probeMap.values.count { it.ok && it.hasMovie && it.latencyMs <= 1200 }
    val redCount = probeMap.values.count { !it.hasMovie }

    /*
     * 背景：拿这部片自己的海报铺满 + 虚化 + 深色蒙版。
     *
     * 原来详情页直接落在 App 的深色底上，右侧信息区是一大片纯色，看着很空。
     * 现在海报铺满当氛围层：
     *  - blur 需要 Android 12+（API 31）才有 RenderEffect，老盒子上是空操作，
     *    所以同时压了 alpha 和一层 70%~90% 的深色渐变蒙版，两种情况都不影响正文可读性；
     *  - 蒙版用竖直渐变而不是纯色，上半部分更透，画面里能看到海报的色调，
     *    下半部分（片源/选集）压得更实，保证按钮和文字对比度。
     */
    /*
     * 详情页根节点：**把焦点圈在详情页内部**（用户 2026-11-28 要求）。
     *
     * 详情是 `return` 出来的独立页，顶栏（品牌 logo / 公告栏）根本没参与组合，
     * 但 Compose 的焦点搜索在「当前页没有可去的上方节点」时会回退到整棵树的
     * 其它可聚焦节点 —— 结果就是按 ↑ 跳到外面那层的 logo / 公告上，
     * 光标一出去方向键就在顶栏里走，看着像「掉出了详情页」。
     *
     * `focusGroup()` 把详情页的焦点圈成一个整体，越界搜索就不会漏到外层。
     */
    Box(Modifier.fillMaxSize().focusGroup()) {
        if (detail.pic.isNotBlank()) {
            AsyncImage(
                model = detail.pic,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(26.dp)
                    .alpha(0.60f)
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xB3070A12),
                                Color(0xCC0F1626),
                                Color(0xF5080C15)
                            )
                        )
                    )
            )
        }

        Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(300.dp).padding(20.dp)) {
            AsyncImage(
                model = detail.pic,
                contentDescription = detail.name,
                modifier = Modifier
                    .width(260.dp)
                    .height(350.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(IosCardHi),
                contentScale = ContentScale.Crop
            )
            Spacer(Modifier.height(12.dp))
            // 收藏按钮：刻意做成整列宽的大按钮 —— 之前只是个跟「返回列表」一样的小灰字，
            // 混在一起根本看不出是收藏入口。已收藏用金棕色高亮，一眼可辨。
            // 点一下切换，状态跟着 favVersion 走；把当前选中的片源带出去，换源时好兜底
            var favBtnFocused by remember { mutableStateOf(false) }
            val favShape = IosShapePill
            Box(
                Modifier
                    .fillMaxWidth()
                    // 左列最顶端：↑ / ← 到底就停住，别漏到详情页外面的顶栏
                    .focusRequester(detailFavFocus)
                    .focusProperties {
                        up = detailFavFocus
                        left = detailFavFocus
                    }
                    .onFocusChanged { favBtnFocused = it.isFocused }
                    .clickable { onToggleFavorite(selectedSource) }
                    .clip(favShape)
                    .background(
                        when {
                            favBtnFocused -> Color(0x26FFFFFF)
                            isFavorite -> Color(0xFF3A2A0C)
                            else -> IosGlass
                        },
                        favShape
                    )
                    .border(
                        if (favBtnFocused) 2.5.dp else 1.dp,
                        when {
                            favBtnFocused -> Color.White
                            isFavorite -> Color(0xFFE0A82E)
                            else -> IosHairline
                        },
                        favShape
                    )
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (isFavorite) "★" else "☆",
                        color = Color(0xFFE0A82E),
                        fontSize = 20.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isFavorite) "已收藏 · 点击取消" else "收 藏 本 片",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            /*
             * 返回按钮：进详情自动聚焦到它 + 边界方向不越界。
             *
             * 以前进详情焦点落在「第一个可聚焦的东西」—— 因为上面还有片源列表、
             * 收藏按钮，光标位置不固定；而方向键在边界会回退搜索到详情页外面的
             * 品牌 logo / 公告栏（详情是 return 出来的独立页，那些节点不在本页里，
             * 但 Compose 会往外找）。用户看到的就是「光标跑到顶栏上，掉出详情页」。
             *
             * 这个按钮在左侧栏最底部，`fillMaxWidth` 铺满整列：
             * - ↑ 上边是收藏按钮，正常可达，不限制
             * - ↓ 到底了 → 钉住
             * - → 右边是右侧信息区（片源/选集），正常可达，不限制
             * - ← 左边到底了 → 钉住
             *
             * 关键是 `focusGroup()`（根 Box 上）+ 这两个边界，焦点就跑不出本页。
             */
            TvChip(
                "返回列表",
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(detailBackFocus)
                    .focusProperties {
                        down = detailBackFocus
                        left = detailBackFocus
                    },
            ) { onBack() }
        }

        // 右侧信息
        Column(
            Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(20.dp)
        ) {
            Text(detail.name, color = IosText, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(8.dp))
            // 评分单独成行：有分数就用黄色大字，没有就不占位置
            val scoreText = detail.score.trim().let { if (it == "0" || it == "0.0") "" else it }
            if (scoreText.isNotEmpty()) {
                Text("评分  $scoreText", color = Color(0xFFE0A82E), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
            }
            val meta = listOf(detail.typeName, detail.year, detail.area, detail.remarks)
                .map { it.trim() }.filter { it.isNotEmpty() }
            if (meta.isNotEmpty()) {
                Text(meta.joinToString("   ·   "), color = IosTextDim, fontSize = 14.sp)
                Spacer(Modifier.height(6.dp))
            }
            if (detail.director.isNotBlank()) {
                Text("导演   ${detail.director}", color = Color(0xFFD1D5DB), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
            }
            if (detail.actor.isNotBlank()) {
                Text("主演   ${detail.actor}", color = Color(0xFFD1D5DB), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
            }
            if (detail.updateTime.isNotBlank()) {
                Text("更新   ${detail.updateTime.take(16)}", color = Color(0xFF9CA3AF), fontSize = 13.sp)
                Spacer(Modifier.height(4.dp))
            }
            if (detail.content.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    detail.content.replace(Regex("<[^>]+>"), "").trim(),
                    color = TextGray, fontSize = 14.sp, lineHeight = 21.sp,
                    maxLines = 5, overflow = TextOverflow.Ellipsis
                )
            }

            // 相关剧集：同一部剧的第一季/第二季在采集站是独立条目，
            // 点一下就在详情页里换过去，不用退回列表再搜一遍
            if (related.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("相关剧集", color = TextGray, fontSize = 15.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "共 ${related.size} 部 · 点一下直接切过去",
                        color = Color(0xFF6B7280), fontSize = 12.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = 6
                ) {
                    related.forEach { r ->
                        // key 绑「来源源 + vodId」：跨源找季之后不同站的 vodId 可能撞车，
                        // 只用 vodId 会让 Compose 认错复用项、焦点跟错按钮
                        key("${r.sourceApi}|${r.vodId}") {
                            val season = seriesSignature(r.name).second
                            RelatedChip(
                                if (season > 0) seasonLabel(season) else r.name.take(12)
                            ) { onOpenRelated(r) }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            // 提示条：画质糊 / 卡的时候，用户往往不知道还能在同一部片里换源。
            // 原来是一行灰字，坐在沙发上看电视根本注意不到 —— 琥珀色底 + 滚动
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x26FF9F0A))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = Color(0xFFFFB020),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "画面不清晰 / 卡顿？点下面的其他资源站换个片源试试",
                    color = Color(0xFFFFC24B),
                    fontSize = 13.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1f).basicMarquee()
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("片源", color = TextGray, fontSize = 15.sp)
                Spacer(Modifier.width(12.dp))
                Text(
                    if (probing) "正在测试 ${probeMap.size}/${vodSources.size} 个源的延迟…"
                    else "可用 $greenCount · 无资源/超时 $redCount · 已按测速排序",
                    color = Color(0xFF6B7280), fontSize = 12.sp
                )
                Spacer(Modifier.weight(1f))
                TvChip("重新测速") {
                    VodProbeCache.clear(detail.name)
                    probeRound++
                }
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = 6
            ) {
                orderedSources.forEach { src ->
                    // key 必须绑名字：重排后 Compose 靠它认出「还是那颗按钮」，焦点才不会串到别的源上
                    key(src.name) {
                        SourceChip(
                            name = src.name,
                            probe = probeMap[src.name],
                            selected = selectedSource == src.name,
                            modifier = Modifier.focusRequester(
                                sourceFocus.getOrPut(src.name) { FocusRequester() }
                            )
                        ) {
                            userPicked = true
                            switchSource(src.name, probeMap[src.name]?.vodId)
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "绿点=延迟低 黄点=偏慢 灰点=源可用但没这部片 红点=连不上；测完自动把能用的排前面",
                color = Color(0xFF6B7280), fontSize = 12.sp
            )

            Spacer(Modifier.height(18.dp))
            Text(
                "选集" + if (currentPlays.isNotEmpty()) " · 共 ${currentPlays.size} 集" else "",
                color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(10.dp))

            when {
                loadingSource == selectedSource -> Text("加载该源...", color = TextGray, fontSize = 14.sp)
                currentPlays.isEmpty() -> Text("该源暂无播放地址", color = TextGray, fontSize = 14.sp)
                else -> {
                    val eps = currentPlays.keys.toList()
                    // 用 FlowRow 自动换行：720p 与 1080p 盒子能放下的列数不一样，
                    // 写死每行几个会在小屏上挤出去
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        eps.forEach { ep ->
                            EpisodeChip(ep) { onPlay(detail, ep, currentPlays[ep] ?: "") }
                        }
                    }
                }
            }
        }
        }
    }
}

/**
 * 详情页这一次的测速结果。
 *
 * 进播放页时 DetailScreen 会被移出组合，退回来 state 全归零，
 * 所以「播放退出不重测」不能只靠 remember。详情页离开组合时清掉，
 * 下次从列表再进这部片就重新测。
 */
private object VodProbeCache {
    data class Entry(
        val probes: Map<String, ProbeResult>,
        val order: List<VodSource>,
        val selected: String,
        /** 用户手动挑过源：从播放页退回来时别把他的选择改掉 */
        val userPicked: Boolean = false
    )

    private val map = HashMap<String, Entry>()

    fun of(name: String): Entry? = map[name]

    fun put(
        name: String,
        probes: Map<String, ProbeResult>,
        order: List<VodSource>,
        selected: String,
        userPicked: Boolean = false
    ) {
        if (name.isBlank()) return
        map[name] = Entry(probes, order, selected, userPicked)
    }

    fun clear(name: String) {
        map.remove(name)
    }
}

/**
 * 设置一级菜单：分组卡片，点进去才是具体设置。
 * 之前十几个区块全平铺在一页里，遥控器滚半天、找一项要来回翻。
 */
@Composable
private fun SettingsMenu(
    liveCount: Int,
    vodCount: Int,
    onOpen: (String) -> Unit,
    // 菜单最上面那一行按 ↑ 回到顶部「设置」，不去公告栏
    upFocus: FocusRequester? = null,
    // 从二级页按返回回来时，焦点落回刚才进的那一项，不用从头再按一遍
    focusKey: String? = null,
    onFocusDone: () -> Unit = {}
) {
    // 每一项一颗，key 和 onOpen 的参数一致
    val entryFocus = remember { mutableMapOf<String, FocusRequester>() }
    fun reqOf(key: String) = entryFocus.getOrPut(key) { FocusRequester() }

    /*
     * VIP 订阅：**整行一个可点条目**（用户 2026-11-28 最终定案）。
     *
     * 演变过程：
     * - 最初塞在 TVBox 订阅页里做页内展开 → 位置不对
     * - 改成设置页顶部一行带「更新 / 停止」两颗按钮 → 遥控器聚焦不到按钮
     *   （右侧窄按钮比正文矮，Compose 默认几何导航会跳过）
     * - **现在**：整行就是一个按钮，按 OK 直接弹密码框；
     *   「停止」挪到 TVBox 订阅页（那里本来就在管订阅列表）
     *
     * 这样焦点问题和普通设置项完全一样，遥控器不可能走不到。
     */
    val vipCtx = androidx.compose.ui.platform.LocalContext.current
    var vipRev by remember { mutableStateOf(0) }
    var vipShowPwd by remember { mutableStateOf(false) }
    var vipIntent by remember { mutableStateOf(VipIntent.ENABLE) }
    var vipToast by remember { mutableStateOf("") }
    val vipSub = remember(vipRev) {
        SpiderSubs.findVip(vipCtx)
    }
    val vipDays = remember(vipRev) { VipSub.remainingDays(vipCtx) }
    val vipLongTerm = remember(vipRev) { VipSub.isPermanent(vipCtx) }
    val vipStatus = when {
        vipSub == null -> "请前往公众号获取密码后启用"
        vipLongTerm -> "已启用 · 长期有效"
        vipDays > 0 -> "剩余 $vipDays 天"
        else -> "已到期，请重新获取密码启用"
    }
    // 启用/更新成功后回到设置页给个反馈，否则遥控器上完全看不出成没成
    LaunchedEffect(vipToast) {
        if (vipToast.isBlank()) return@LaunchedEffect
        kotlinx.coroutines.delay(4000)
        vipToast = ""
    }

    LaunchedEffect(focusKey) {
        if (focusKey == null) return@LaunchedEffect
        // 等菜单这一帧真的画出来，否则 requestFocus 会落空
        kotlinx.coroutines.delay(80)
        runCatching { reqOf(focusKey).requestFocus() }
        onFocusDone()
    }

    Column(Modifier.fillMaxWidth()) {
        Text("设置", color = IosText, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(18.dp))

        // VIP 密码弹窗：和手机端一样是浮层，不进二级页
        if (vipShowPwd) {
            TvVipPwdDialog(
                intent = vipIntent,
                onDismiss = { vipShowPwd = false },
                onDone = { message ->
                    vipShowPwd = false
                    vipRev++
                    vipToast = message
                }
            )
        }

        SettingsGroup("内容") {
            SettingsEntry(
                Icons.Default.LiveTv, "直播源", "$liveCount 个源 · 台标 / 节目单",
                modifier = Modifier
                    .focusRequester(reqOf("live"))
                    .then(
                        if (upFocus != null) {
                            Modifier
                                .focusProperties { up = upFocus }
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    if (ev.key == Key.DirectionUp) {
                                        runCatching { upFocus.requestFocus() }
                                        true
                                    } else false
                                }
                        } else Modifier
                    )
            ) { onOpen("live") }
            /*
             * 「点播源」入口已移除（用户 2026-12-01：全面改用 TVBox 类源）。
             *
             * 采集源（豆瓣那套 JSON 接口）不再让用户手动添加/导入 txt，
             * 后续首页、搜索、详情统一走 TVBox 站。这里只留 TVBox 订阅。
             */
            SettingsEntry(
                Icons.Default.PlaylistAdd, "TVBox 订阅", "粘配置地址 · 按站搜索",
                modifier = Modifier.focusRequester(reqOf("tvbox"))
            ) { onOpen("tvbox") }
            /*
             * VIP 订阅：**整行一个可点条目，不再有独立按钮**（用户 2026-11-28 要求）。
             *
             * ## 为什么把按钮去掉
             *
             * 遥控器在「右侧窄按钮 + 左侧宽正文」这种布局里，默认几何导航会跳过按钮
             * （按钮比正文矮，↓ 直接跳到下一行）。我试过显式接方向键、focusGroup、
             * 单独 requester，仍然不时聚焦不到 —— 与其和焦点系统缠斗，
             * 不如按用户说的：**整行就是一个按钮**。
             *
             * 现在交互：
             * - 遥控器停在「VIP 订阅」上按 OK → 直接弹密码框
             * - 没启用 → 走「启用」流程；已启用 → 走「更新」流程
             * - 「停止」不在这里，挪到 TVBox 订阅页（那里本来就有订阅列表）
             *
             * 焦点问题彻底消失：整行只有一个焦点节点，和其它设置项完全一样。
             */
            SettingsEntry(
                Icons.Default.Extension, "VIP 订阅", vipStatus,
                modifier = Modifier.focusRequester(reqOf("vip"))
            ) {
                // 已有订阅且启用 → 更新；否则 → 启用。两者都要输密码。
                vipIntent = if (vipSub != null && vipSub.enabled) VipIntent.UPDATE
                else VipIntent.ENABLE
                vipShowPwd = true
            }
            if (vipToast.isNotBlank()) {
                Text(
                    vipToast,
                    color = if (vipToast.startsWith("已停止")) Color(0xFFFF6B6B) else Color(0xFF7DD3A0),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 18.dp, bottom = 10.dp)
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        SettingsGroup("播放") {
            SettingsEntry(
                Icons.Default.Tune, "播放设置", "解码方式 · 片段跳过",
                modifier = Modifier.focusRequester(reqOf("play"))
            ) { onOpen("play") }
            SettingsEntry(
                Icons.Default.Settings, "控制", "直播按键行为",
                modifier = Modifier.focusRequester(reqOf("keys"))
            ) { onOpen("keys") }
        }
        Spacer(Modifier.height(18.dp))

        SettingsGroup("启动") {
            SettingsEntry(
                Icons.Default.PowerSettingsNew, "启动与自启", "启动页面 · 开机自动进直播",
                modifier = Modifier.focusRequester(reqOf("startup"))
            ) { onOpen("startup") }
        }
        Spacer(Modifier.height(18.dp))

        SettingsGroup("家长控制") {
            SettingsEntry(
                Icons.Default.Lock, "家长控制", "PIN 锁 · 可用时长 · 扫码设置",
                modifier = Modifier.focusRequester(reqOf("parental"))
            ) { onOpen("parental") }
        }
        Spacer(Modifier.height(18.dp))

        SettingsGroup("其他") {
            SettingsEntry(
                Icons.Default.Storage, "存储", "清理图片缓存",
                modifier = Modifier.focusRequester(reqOf("storage"))
            ) { onOpen("storage") }
            /*
             * 「界面形态」入口已移除（用户 2026-12-01）。
             *
             * 这个 TV 专用工程恒为电视形态，`MainActivity` 里不再做设备判定，
             * 手机端界面也已整包删除 —— 留着「强制手机」这个选项只会点出一片空白，
             * 属于自找的困惑。
             */
            SettingsEntry(
                Icons.Default.BugReport, "调试", "运行日志 / 导出",
                modifier = Modifier.focusRequester(reqOf("debug"))
            ) { onOpen("debug") }
        }

        // 排查问题第一句总是「你装的是哪个版本」，直接摆在设置底部省得去翻系统设置
        val pkgCtx = androidx.compose.ui.platform.LocalContext.current
        val verName = remember(pkgCtx) {
            runCatching {
                pkgCtx.packageManager.getPackageInfo(pkgCtx.packageName, 0).versionName
            }.getOrNull().orEmpty()
        }
        if (verName.isNotBlank()) {
            Spacer(Modifier.height(20.dp))
            Text(
                "WBOX  v$verName",
                color = IosTextFaint,
                fontSize = 12.sp
            )
        }
    }
}

/** 一组设置：灰色小标题 + 一张圆角卡片 */
@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            title,
            color = IosTextFaint,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.2.sp,
            modifier = Modifier.padding(start = 18.dp)
        )
        Spacer(Modifier.height(8.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(IosGlass)
                .border(1.dp, IosHairline, RoundedCornerShape(20.dp))
        ) {
            content()
        }
    }
}

/** 菜单里的一行：圆形图标 + 标题 + 说明 + 右箭头 */
@Composable
private fun SettingsEntry(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable { onClick() }
            .background(if (focused) Color(0x1FFFFFFF) else Color.Transparent)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (focused) Color.White else Color(0x1FFFFFFF)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (focused) Color(0xFF0B0F16) else IosText,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = IosTextFaint, fontSize = 12.sp)
            }
        }
        Text(
            "›",
            color = if (focused) Color.White else IosTextFaint,
            fontSize = 22.sp, fontWeight = FontWeight.Normal
        )
    }
}

/**
 * 设置里「有好几档」的开关：收起时只显示当前值，按 OK 展开成一列。
 *
 * 展开后 ↑↓ 只在这一列里走，OK 选中并收起。不再做成一排按钮让人一个个点过去。
 */
@Composable
private fun SettingListRow(
    title: String,
    current: String,
    options: List<String>,
    selectedIndex: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    onPick: (Int) -> Unit
) {
    val itemFocus = remember(options.size) { List(options.size) { FocusRequester() } }
    Column(Modifier.fillMaxWidth()) {
        TvChip(if (expanded) "$title：$current   收起 ▴" else "$title：$current   展开 ▾") { onToggle() }
        if (expanded) {
            LaunchedEffect(expanded) {
                kotlinx.coroutines.delay(60)
                val i = selectedIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0))
                runCatching { itemFocus[i].requestFocus() }
            }
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.padding(start = 18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                options.forEachIndexed { i, label ->
                    val prev = itemFocus.getOrNull(i - 1)
                    val next = itemFocus.getOrNull(i + 1)
                    TvChip(
                        if (i == selectedIndex) "●  $label" else "○  $label",
                        selected = i == selectedIndex,
                        modifier = Modifier
                            .width(280.dp)
                            .focusRequester(itemFocus[i])
                            .focusProperties {
                                if (prev != null) up = prev
                                if (next != null) down = next
                            }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (ev.key) {
                                    Key.DirectionUp -> {
                                        if (prev != null) runCatching { prev.requestFocus() }
                                        true
                                    }
                                    Key.DirectionDown -> {
                                        if (next != null) runCatching { next.requestFocus() }
                                        true
                                    }
                                    // 列表是竖的，左右没有别的选项，吃掉以免焦点跑出去
                                    Key.DirectionLeft, Key.DirectionRight -> true
                                    else -> false
                                }
                            }
                    ) { onPick(i) }
                }
            }
        }
    }
}

/**
 * 设置页里的一行「展开式选择」：标题 + 当前值，点开才露出选项。
 *
 * 遥控器上「点一下轮换」很难确认自己点到了哪一档，展开成 chips 一眼就能看清全部选项；
 * 收起状态只占一行，设置页不会被几组选项撑得满屏滚动。
 */
@Composable
private fun SettingsChoiceRow(
    title: String,
    current: String,
    expanded: Boolean,
    options: List<String>,
    selectedIndex: Int,
    onToggle: () -> Unit,
    onSelect: (Int) -> Unit
) {
    // 标题行和每个选项都是独立的可聚焦按钮。
    // 以前是整个 Column 一个 clickable 再套一排 TvChip：焦点系统往右找邻居时
    // 会把焦点交回那一整行，行本身不可见地铺满宽度，遥控器就「移不到右边的按钮」。
    val optionFocus = remember(options.size) { List(options.size) { FocusRequester() } }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (expanded) Color(0x14FFFFFF) else Color.Transparent)
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        TvChip(if (expanded) "$title  ·  $current  ·  收起" else "$title  ·  $current  ·  展开") { onToggle() }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                options.forEachIndexed { i, label ->
                    val prev = optionFocus.getOrNull(i - 1)
                    val next = optionFocus.getOrNull(i + 1)
                    TvChip(
                        label,
                        selected = selectedIndex == i,
                        modifier = Modifier
                            .focusRequester(optionFocus[i])
                            .focusProperties {
                                if (prev != null) left = prev
                                if (next != null) right = next
                            }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (ev.key) {
                                    Key.DirectionLeft -> {
                                        if (prev != null) runCatching { prev.requestFocus() }
                                        true
                                    }
                                    Key.DirectionRight -> {
                                        if (next != null) runCatching { next.requestFocus() }
                                        true
                                    }
                                    else -> false
                                }
                            }
                    ) { onSelect(i) }
                }
            }
        }
    }
}

/**
 * iOS 开关的图形部分：蓝底胶囊 + 白圆点，开时圆点靠右。
 *
 * 没用 Material 的 Switch：它在电视上会带一圈涟漪和轨道描边，
 * 缩到 50dp 宽之后细节全糊，两米外看就是一团模糊的圆角块。
 */
@Composable
private fun IosSwitch(checked: Boolean) {
    val track by animateColorAsState(
        targetValue = if (checked) IosBlue else Color(0xFF3A4152),
        label = "track"
    )
    Box(
        Modifier
            .width(50.dp)
            .height(30.dp)
            .clip(IosShapePill)
            .background(track)
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * 设置页里的「标题 + iOS 开关」胶囊卡片，按 OK 切换。
 *
 * 只有两个状态的东西就不做成展开式选项了 —— 按一下换边，比「展开 → 选 → 收起」快两步，
 * 也正好对上参考图里那两个并排的开关卡片。
 */
@Composable
private fun IosToggleCard(
    title: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .height(54.dp)
            .clip(IosShapePill)
            .background(if (focused) IosCardHi else IosGlass)
            .iosFocus(focused, IosShapePill, 2.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onToggle() }
            .padding(start = 22.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, color = IosText, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        IosSwitch(checked)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    sourceManager: SourceManager,
    debugFloat: Boolean = false,
    onToggleDebugFloat: (Boolean) -> Unit = {},
    onShowDebug: () -> Unit = {},
    // 二级页是否打开：告诉宿主「这一层返回键归我管」，
    // 宿主的「设置按返回回首页」就要让位，否则会从子页一脚踹回首页
    onSectionChanged: (Boolean) -> Unit = {},
    // 家长控制里点「立即锁定」时通知宿主弹锁屏
    onRequestLock: () -> Unit = {},
    // 从别的页面跳过来时直接进某个二级页（直播页空态的「去添加直播源」用）
    startSection: String? = null,
    onStartSectionConsumed: () -> Unit = {},
    // 加完直播源想直接去看台：切到直播页（停在频道列表，不自动起播）
    onOpenLive: () -> Unit = {},
    // 直播源 / 点播源栏目里的「手机推送」：打开二维码页
    onOpenPush: () -> Unit = {},
    // 菜单第一行按 ↑ 回到这颗按钮（顶部的「设置」），不去公告栏
    settingsUpFocus: FocusRequester? = null
) {
    var liveSources by remember { mutableStateOf(sourceManager.getLiveSources()) }
    var vodSources by remember { mutableStateOf(sourceManager.getVodSources()) }
    var newLiveUrl by remember { mutableStateOf("") }
    var newVodName by remember { mutableStateOf("") }
    var newVodUrl by remember { mutableStateOf("") }
    // 正在编辑第几条点播源；-1 = 不在编辑态。
    // 编辑时上面两个输入框会被填成这条的内容，「添加点播源」变成「保存修改」。
    var vodEditIndex by remember { mutableStateOf(-1) }

    // 设置页上下文
    val ctx = androidx.compose.ui.platform.LocalContext.current

    // ── 直播增强：台标 / EPG ──
    val liveExtras = remember { LiveExtras(ctx) }
    var logoOn by remember { mutableStateOf(liveExtras.logoEnabled) }
    var logoTpl by remember { mutableStateOf(liveExtras.logoTemplate) }
    var epgOn by remember { mutableStateOf(liveExtras.epgEnabled) }
    // 直播按键绑定（设置 → 播放 → 控制）
    val keyCfg = remember { KeyConfig(ctx) }
    var keyBind by remember {
        mutableStateOf(KeyConfig.ROWS.associate { (k, _) -> k to keyCfg.get(k) })
    }
    // 当前展开的是哪个按键（列表式选择，不再靠一个个点着轮换）
    var expandedKey by remember { mutableStateOf<String?>(null) }
    var epgUrlText by remember { mutableStateOf(liveExtras.epgUrl) }
    var liveMsg by remember { mutableStateOf("") }
    // 台标测速结果单独放一个状态：它要贴在「恢复默认台标」右边显示，
    // 混在 liveMsg 里只能挂到整页最底部，电视上一屏都看不全。
    var logoProbeText by remember { mutableStateOf("") }
    var logoProbeBusy by remember { mutableStateOf(false) }
    // 扫码配置台标/EPG 的弹窗：电视上敲不动长地址，让手机填
    var showExtrasQr by remember { mutableStateOf(false) }
    // 点「扫码配置」时才起服务（已经起过就直接复用，端口和令牌都不变）
    var extrasQrUrl by remember { mutableStateOf("") }
    // 解码方式（改了要重启 App 才生效，播放器在创建时定死渲染器）
    val playPrefs = remember { ctx.getSharedPreferences("libretv_play", android.content.Context.MODE_PRIVATE) }
    var softDecode by remember { mutableStateOf(playPrefs.getBoolean("soft_decode", false)) }
    // 播放页右上角角标：网速 / 时间。和播放页共用 libretv_player，改完回到播放页立即生效。
    val badgePrefs = remember {
        ctx.getSharedPreferences("libretv_player", android.content.Context.MODE_PRIVATE)
    }
    var showNetBadge by remember { mutableStateOf(badgePrefs.getBoolean("show_net", true)) }
    var showClockBadge by remember { mutableStateOf(badgePrefs.getBoolean("show_clock", true)) }
    var debugMsg by remember { mutableStateOf("") }
    // ── 启动行为：启动页面 / 开机自启 / 上次频道 ──
    val startupCfg = remember { StartupConfig(ctx) }
    var startupPage by remember { mutableStateOf(startupCfg.page) }
    var bootAutoStart by remember { mutableStateOf(startupCfg.bootAutoStart) }
    var lastChannelName by remember { mutableStateOf(startupCfg.lastChannelName) }
    // ── 家长控制 ──
    val parentalCfg = remember { ParentalConfig(ctx) }
    // 当前打开的二级页；null 表示停在分组菜单
    var section by remember { mutableStateOf<String?>(null) }
    // 从哪个二级页退回来的。菜单重新出现时按它把焦点放回那一项。
    var returnKey by remember { mutableStateOf<String?>(null) }
    // 外面指定了要看哪一页（直播页空态点「去添加直播源」）就直接翻开，
    // 翻完把请求清掉，否则下次再进设置又会自动跳进这一页
    LaunchedEffect(startSection) {
        if (startSection != null) {
            section = startSection
            onStartSectionConsumed()
        }
    }
    // 二级页里按返回回菜单，而不是直接退到别的 tab。记下是哪一页，回去好落焦点。
    BackHandler(enabled = section != null) {
        returnKey = section
        section = null
    }
    // 报给宿主：子页开着的时候，宿主那一层的返回键先别动
    LaunchedEffect(section) { onSectionChanged(section != null) }

    // ── 日志导出：SAF 自己选保存位置，不申请存储权限 ──
    // 设备信息要在 Composable 里先取好，回调里不能再用 Compose API
    val exportCfg = androidx.compose.ui.platform.LocalConfiguration.current
    val exportDensity = androidx.compose.ui.platform.LocalDensity.current.density
    val exportName = remember {
        "libretv-debug-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(java.util.Date()) + ".txt"
    }
    val exportLog = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val header = debugDeviceInfo(
                ctx, exportCfg.screenWidthDp, exportCfg.screenHeightDp, exportDensity
            )
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(DebugLog.exportText(header).toByteArray())
                } ?: error("打不开输出流")
            }.isSuccess
            debugMsg = if (ok) "日志已导出：$exportName" else "导出失败，换个位置再试"
        }
    }

    // ── 崩溃日志导出：闪退后重新打开 App，进设置 → 调试就能把堆栈导成 txt ──
    val crashName = remember {
        "libretv-crash-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
            .format(java.util.Date()) + ".txt"
    }
    val exportCrash = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val text = CrashLog.latest() ?: "没有记录到崩溃日志。"
            val ok = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray())
                } ?: error("打不开输出流")
            }.isSuccess
            debugMsg = if (ok) "崩溃日志已导出：$crashName" else "导出失败，换个位置再试"
        }
    }
    var crashVersion by remember { mutableStateOf(0) }
    var showCrash by remember { mutableStateOf(false) }
    var crashQrUrl by remember { mutableStateOf("") }

    // 盒子没有系统文件选择器时，统一走「屏幕全文 + 手机扫码」这条路
    fun openCrashViewer() {
        val u = runCatching {
            PushServer.obtain(ctx, sourceManager)?.crashUrl.orEmpty()
        }.getOrDefault("")
        // 盒子没连局域网时 localIp() 会退回 127.0.0.1，码扫了也打不开，别给用户一张废码
        crashQrUrl = if (u.isEmpty() || u.contains("127.0.0.1")) "" else u
        showCrash = true
    }

    // ── 点播源 txt 导入 ──
    var importMsg by remember { mutableStateOf("") }
    val importScope = rememberCoroutineScope()
    // 用系统文件选择器（SAF）选 txt，不申请存储权限也能读
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importScope.launch {
            importMsg = "正在读取文件…"
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    // 不能按 UTF-8 硬读：GBK 的 txt 会整片变成 U+FFFD，源名只能退化成域名
                    ctx.contentResolver.openInputStream(uri)
                        ?.use { TextCodec.decode(it.readBytes()) }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) {
                importMsg = "读取失败：文件是空的，或者这台设备没开放访问权限"
                return@launch
            }
            val r = withContext(Dispatchers.IO) { sourceManager.importVodSourcesText(text) }
            vodSources = sourceManager.getVodSources()
            importMsg = when {
                r.first > 0 && r.second > 0 -> "已导入 ${r.first} 个源，跳过 ${r.second} 个重复的"
                r.first > 0 -> "已导入 ${r.first} 个源"
                r.second > 0 -> "没有新源，这 ${r.second} 个都已在列表里"
                else -> "文件里没找到可用的点播源（要 http 开头的 CMS 接口地址）"
            }
        }
    }

    // 图片缓存占用
    val cacheScope = rememberCoroutineScope()
    var cacheSize by remember { mutableStateOf(-1L) }
    // 「清除全部缓存」执行中（用户 2026-11-29 要求）：防重复点，同时给按钮换个文案
    var clearingAllCache by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        cacheSize = withContext(Dispatchers.IO) {
            runCatching { ctx.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L)
        }
    }

    // ── 直播源更新 ──
    // "" 空闲；"*" 正在全部更新；其它值是正在更新的那个源地址
    var liveUpdating by remember { mutableStateOf("") }
    var liveUpdateMsg by remember { mutableStateOf("") }
    // 每个源最近一次拉到的频道数。手动更新和手机推送都写这里，
    // 地址下面那行「已更新：共 N 个频道」才不会只在点了「更新」之后才出现。
    var liveCounts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }

    suspend fun reloadLiveSource(url: String): Pair<Int, String> {
        val loaded = withContext(Dispatchers.IO) { LiveSourceLoader.load(url, force = true) }
        val count = loaded.text?.let { M3uParser.parse(it).size } ?: 0
        return count to loaded.error
    }

    fun updateOneLive(url: String) {
        if (liveUpdating.isNotEmpty()) return
        liveUpdating = url
        liveUpdateMsg = ""
        cacheScope.launch {
            val (n, err) = reloadLiveSource(url)
            liveUpdating = ""
            if (n > 0) {
                liveCounts = liveCounts + (url to n)
                liveUpdateMsg = "已更新：共 $n 个频道"
                // 通知直播页丢掉旧列表重新拉。self=true：让设置页自己的监听跳过这条，
                // 不然它会把列表里所有还没数过频道数的源又拉一遍
                PushBridge.send(
                    PushCommand.ReloadSources(liveChanged = true, vodChanged = false, self = true)
                )
            } else {
                liveUpdateMsg = "更新失败：${err.ifBlank { "没拿到数据" }}"
            }
        }
    }

    fun updateAllLive() {
        if (liveUpdating.isNotEmpty() || liveSources.isEmpty()) return
        liveUpdating = "*"
        liveUpdateMsg = "正在更新 ${liveSources.size} 个源…"
        cacheScope.launch {
            var okCount = 0
            var totalChannels = 0
            var firstErr = ""
            val counted = mutableMapOf<String, Int>()
            for (u in liveSources) {
                val (n, err) = reloadLiveSource(u)
                if (n > 0) {
                    okCount++
                    totalChannels += n
                    counted[u] = n
                } else if (firstErr.isBlank()) {
                    firstErr = err
                }
            }
            liveCounts = liveCounts + counted
            liveUpdating = ""
            liveUpdateMsg = if (okCount > 0) {
                "已更新 $okCount/${liveSources.size} 个源，共 $totalChannels 个频道"
            } else {
                "全部更新失败：${firstErr.ifBlank { "没拿到数据" }}"
            }
            if (okCount > 0) {
                PushBridge.send(
                    PushCommand.ReloadSources(liveChanged = true, vodChanged = false, self = true)
                )
            }
        }
    }

    // 手机推送加源时，服务端只存了地址、没下载 m3u，设置页以前也不听这条广播，
    // 所以地址下面一直没有「已更新」，必须再点一次「更新」。
    // 现在只在「手机确实新加了一个源」时去数它的频道数：
    //  - self=true 是设置页自己发的（更新单个/全部/手动添加），本页早已处理完，跳过；
    //  - 删源、改点播源都不会带 addedLive，也就没有要 prefetch 的东西。
    // 之前是拿「所有没记过频道数的源」当 fresh 去刷，导致点一个源的「更新」，
    // 广播绕回来又触发全量更新——用户看到的就是「点一个全都在转」。
    LaunchedEffect(Unit) {
        PushBridge.commands.collect { cmd ->
            if (cmd !is PushCommand.ReloadSources || !cmd.liveChanged) return@collect
            if (cmd.self) return@collect
            val latest = sourceManager.getLiveSources()
            liveSources = latest
            val added = cmd.addedLive
            if (added.isNullOrBlank() || added !in latest) return@collect
            if (added in liveCounts || liveUpdating.isNotEmpty()) return@collect
            liveUpdating = added
            liveUpdateMsg = "正在获取频道数…"
            // 这里只是个「数频道数」的后台动作，必须用 prefetch：
            // 走 load() 会占住这个地址的锁，用户紧接着点「直播」就得排在后面干等，
            // 表现出来就是推完源进直播一直「加载中」，非得回设置点一次更新才进得去。
            val (n, err) = LiveSourceLoader.prefetch(added)
            liveCounts = if (n > 0) liveCounts + (added to n) else liveCounts
            liveUpdating = ""
            liveUpdateMsg = if (n > 0) {
                "已更新：共 $n 个频道"
            } else {
                "更新失败：${err.ifBlank { "没拿到数据" }}"
            }
        }
    }

    // 手机端改了台标模板 / EPG：输入框回填成最新值，台标的「哪个地址好用」记忆作废
    LaunchedEffect(Unit) {
        PushBridge.commands.collect { cmd ->
            if (cmd !is PushCommand.ExtrasChanged) return@collect
            logoTpl = liveExtras.logoTemplate
            epgUrlText = liveExtras.epgUrl
            logoOn = liveExtras.logoEnabled
            epgOn = liveExtras.epgEnabled
            LogoMemory.clear()
            LogoBitmaps.clear()
            HostHealth.reset()
            liveMsg = if (cmd.epgChanged) "手机端已更新配置，正在重新拉节目单…" else "手机端已更新台标配置"
            if (cmd.epgChanged) {
                val ok = withContext(Dispatchers.IO) {
                    EpgStore.load(ctx, liveExtras.epgUrl, force = true)
                }
                liveMsg = if (ok) "手机端已更新配置，节目单已刷新" else
                    "台标已更新；节目单拉取失败：${EpgStore.lastError}"
            }
        }
    }

    val sec = section
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        if (sec == null) {
            SettingsMenu(
                liveCount = liveSources.size,
                vodCount = vodSources.size,
                onOpen = { section = it },
                upFocus = settingsUpFocus,
                focusKey = returnKey,
                onFocusDone = { returnKey = null }
            )
        }

        // 注意：这里不能用 return@Column 提前退出 —— Column 的 content 是一个
        // composable group，提前 return 会跳过 endGroup，导致组合栈不平衡，
        // 下次重组时 Stack.pop 空栈直接崩（Index -1 out of bounds）。
        if (sec != null) {
        // 直播源页的焦点链要在「返回」之前建好：返回在上面，
        // 它的下一站（手机推送 / 添加）在下面的分支里。
        val backFocus = remember { FocusRequester() }
        val pushFocus = remember { FocusRequester() }
        val updateAllFocus = remember { FocusRequester() }
        // 每条源都有自己的「更新」。只给第一条建的话，往下按会跳过后面几条。
        val updateRowFocus = remember { mutableMapOf<Int, FocusRequester>() }
        val addFocus = remember { FocusRequester() }
        val urlFocus = remember { FocusRequester() }
        val logoFocus = remember { FocusRequester() }
        val scanFocus = remember { FocusRequester() }
        val applyFocus = remember { FocusRequester() }
        val saveEpgFocus = remember { FocusRequester() }
        // 台标 / EPG 这两个多行输入框旁边没有按键，全靠竖链串起来，
        // 不显式给 requester 的话遥控器往下会从上一排按钮直接跳到下一排按钮，把框整块跳过。
        val logoTplFocus = remember { FocusRequester() }
        val epgUrlFocus = remember { FocusRequester() }
        // 点播源页：导入 txt → 名称 → API 地址 → 添加点播源
        val vodNameFocus = remember { FocusRequester() }
        val vodUrlFocus = remember { FocusRequester() }
        val vodAddFocus = remember { FocusRequester() }
        // 点播源页：每行的「删除」串成竖链，最下面接「导入 txt」
        val vodRowFocus = remember { mutableMapOf<Int, FocusRequester>() }
        // 每行「编辑」键的 requester，和上面「删除」各串成一列
        val vodEditRowFocus = remember { mutableMapOf<Int, FocusRequester>() }
        val vodImportFocus = remember { FocusRequester() }
        // 直播源 / 点播源两页顶部都有「手机推送」，所以「返回」往下永远先经过它，
        // 不能因为没源就直落「添加」。
        val afterBack = if (sec == "live" || sec == "vod") pushFocus else addFocus
        // 二级页顶栏：返回 + 当前分组名
        Row(
            Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TvChip(
                "← 返回",
                // 直播源 / 点播源两页都要挂：下面那排按钮的 up 指向 backFocus，
                // 这里不挂的话 requestFocus 找不到目标会直接崩。
                modifier = if (sec == "live" || sec == "vod") {
                    Modifier
                        .focusRequester(backFocus)
                        .focusProperties {
                            down = afterBack
                            // 再往上回顶栏的「设置」（宿主传进来的那颗）。不显式给目标的话，
                            // 焦点会自己搜到铺满顶栏的公告，或者干脆卡住不动。
                            if (settingsUpFocus != null) up = settingsUpFocus
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            if (ev.key == Key.DirectionUp && settingsUpFocus != null) {
                                runCatching { settingsUpFocus.requestFocus() }
                                true
                            } else false
                        }
                } else Modifier
            ) {
                returnKey = sec
                section = null
            }
            Spacer(Modifier.width(14.dp))
            Text(
                when (sec) {
                    "live" -> "直播源"
                    "vod" -> "点播源"
                    "tvbox" -> "TVBox 订阅"
                    "play" -> "播放设置"
                    "keys" -> "控制"
                    "startup" -> "启动与自启"
                    "parental" -> "家长控制"
                    "storage" -> "存储"
                    "form" -> "界面形态"
                    else -> "调试"
                },
                color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold
            )
        }

        if (sec == "tvbox") {
            SpiderSubsScreen(onChanged = { vodSources = sourceManager.getVodSources() })
        }

        if (sec == "live") {
        // 这一页按钮和输入框混在一起。输入框铺满整行，焦点系统从「返回」往下找
        // 最近的邻居时会直接落进去，把右边的按钮整排跳过。
        // 所以这一页的上下顺序全部手写：返回 → 手机推送 → 每条源的「更新」→ 添加 → 台标 → 扫码。
        val hasSources = liveSources.isNotEmpty()
        // 先把每一行的 requester 建好，否则后面算「下一行」时还拿不到它
        liveSources.indices.forEach { i -> updateRowFocus.getOrPut(i) { FocusRequester() } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("直播源", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            TvChip(
                "手机推送",
                modifier = Modifier
                    .focusRequester(pushFocus)
                    .focusProperties {
                        left = backFocus
                        // 往下是第一条源的「更新」，不是右上角的「全部更新」。
                        // 一个源都没有时没有「更新」，直接落到「添加」。
                        down = if (hasSources) (updateRowFocus[0] ?: addFocus) else addFocus
                        up = backFocus
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        if (ev.key == Key.DirectionDown) {
                            runCatching {
                                (if (hasSources) updateRowFocus[0] ?: addFocus else addFocus).requestFocus()
                            }
                            true
                        } else false
                    }
            ) { onOpenPush() }
            // 三个按钮一直在，没源的时候后两个是灰的：
            // 之前整排按 hasSources 藏起来，看着像"少了一半按钮"。
            Spacer(Modifier.width(8.dp))
            TvChip("去看直播", enabled = hasSources) { onOpenLive() }
            Spacer(Modifier.width(8.dp))
            TvChip(
                if (liveUpdating == "*") "更新中…" else "全部更新",
                enabled = hasSources,
                modifier = if (hasSources) {
                    Modifier
                        .focusRequester(updateAllFocus)
                        .focusProperties {
                            left = pushFocus
                            up = backFocus
                            down = updateRowFocus[0] ?: addFocus
                        }
                } else Modifier
            ) {
                updateAllLive()
            }
        }
        Spacer(Modifier.height(8.dp))
        if (liveSources.isEmpty()) {
            Text(
                "还没有直播源。在下面粘贴 m3u 地址添加，或用手机推送页扫码添加。",
                color = Color(0xFF6B7280), fontSize = 12.sp
            )
            Spacer(Modifier.height(4.dp))
        }
        liveSources.forEachIndexed { i, src ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        // 本地导入的 m3u 显示成「本地 · 央视」，不要把 local:xxx.m3u 直接甩给用户
                        SourceManager.liveDisplayName(src), color = TextGray, fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    when {
                        // "*" 是真的在全部更新（每个源都在拉），单源更新只有那一条会亮
                        liveUpdating == "*" || liveUpdating == src ->
                            Text("正在更新…", color = Color(0xFF93C5FD), fontSize = 11.sp)
                        liveCounts[src] != null ->
                            Text(
                                "已更新：共 ${liveCounts[src]} 个频道",
                                color = Color(0xFF93C5FD), fontSize = 11.sp
                            )
                    }
                }
                val act = sourceManager.getActiveLiveUrl()
                if (src == act || (act.isBlank() && i == 0)) {
                    Text("使用中", color = Color(0xFF93C5FD), fontSize = 11.sp)
                    Spacer(Modifier.width(10.dp))
                }
                // 单独更新这一路的频道列表（会跳过缓存重新下载）。
                // 每一条的「更新」都接进同一条竖链：上一行 → 这一行 → 下一行 → 添加，
                // 这样加了几个源就都能按到，不会被铺满的输入框抢走。
                val rowFocus = updateRowFocus.getOrPut(i) { FocusRequester() }
                val prevFocus = if (i == 0) pushFocus else (updateRowFocus[i - 1] ?: pushFocus)
                val nextFocus = updateRowFocus[i + 1] ?: addFocus
                TvChip(
                    "更新",
                    modifier = Modifier
                        .focusRequester(rowFocus)
                        .focusProperties {
                            up = prevFocus
                            down = nextFocus
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionUp -> {
                                    runCatching { prevFocus.requestFocus() }
                                    true
                                }
                                Key.DirectionDown -> {
                                    runCatching { nextFocus.requestFocus() }
                                    true
                                }
                                else -> false
                            }
                        }
                ) { updateOneLive(src) }
                Spacer(Modifier.width(8.dp))
                TvChip("删除") {
                    // 走 SourceManager 而不是直接改列表：本地 m3u 要连带删掉落地文件，
                    // 删的正好是「使用中」那个时还要把记录清掉，否则下次进直播会去读一个不存在的源
                    sourceManager.deleteLiveSource(src)
                    liveSources = sourceManager.getLiveSources()
                    liveCounts = liveCounts - src
                }
            }
        }
        if (liveUpdateMsg.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(liveUpdateMsg, color = Color(0xFF93C5FD), fontSize = 12.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TvInput(
                newLiveUrl, { newLiveUrl = it },
                placeholder = "m3u 地址",
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(urlFocus)
                    .focusProperties {
                        // 输入框在「添加」右边，往上回到添加，不让它从返回直接跳进来
                        up = addFocus
                        right = addFocus
                    }
            )
            Spacer(Modifier.width(8.dp))
            TvChip(
                "添加",
                modifier = Modifier
                    .focusRequester(addFocus)
                    .focusProperties {
                        // 往上回到最后一条源的「更新」
                        up = if (hasSources) (updateRowFocus[liveSources.lastIndex] ?: pushFocus) else backFocus
                        left = urlFocus
                        // 往下进台标开关，不回到左边的输入框
                        down = logoFocus
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        if (ev.key == Key.DirectionDown) {
                            runCatching { logoFocus.requestFocus() }
                            true
                        } else false
                    }
            ) {
                if (newLiveUrl.isNotBlank()) {
                    liveSources = liveSources + newLiveUrl
                    sourceManager.saveLiveSources(liveSources)
                    // 第一次添加源：把它设为当前源，并广播出去让直播页立刻加载，
                    // 否则用户点进直播还是空转「加载中」，得手动回来点「更新」才行
                    sourceManager.saveActiveLiveUrl(newLiveUrl)
                    // self=true：本页刚加完，不需要再回头把别的源也拉一遍
                    PushBridge.send(
                        PushCommand.ReloadSources(liveChanged = true, vodChanged = false, self = true)
                    )
                    newLiveUrl = ""
                    liveMsg = "已添加，回到直播页会自动加载"
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Text("直播增强（台标 / 节目单）", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "两项都可选，取不到不影响播放。台标模板里用 {name} 代表频道名，" +
                    "可以填多个（每行一个），前一个取不到自动换下一个；" +
                    "EPG 同样能填多个，先填的源优先，后面的只补空缺。",
            color = Color(0xFF6B7280), fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TvChip(
                "台标：" + if (logoOn) "开" else "关",
                modifier = Modifier
                    .focusRequester(logoFocus)
                    .focusProperties {
                        up = addFocus
                        down = scanFocus
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionDown -> {
                                runCatching { scanFocus.requestFocus() }
                                true
                            }
                            Key.DirectionUp -> {
                                runCatching { addFocus.requestFocus() }
                                true
                            }
                            else -> false
                        }
                    }
            ) {
                logoOn = !logoOn
                liveExtras.logoEnabled = logoOn
            }
            Spacer(Modifier.width(10.dp))
            TvChip("节目单：" + if (epgOn) "开" else "关") {
                epgOn = !epgOn
                liveExtras.epgEnabled = epgOn
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "直播的按键行为（换台 / 频道列表 / 功能栏）在「设置 → 播放 → 控制」里改。",
            color = Color(0xFF6B7280), fontSize = 12.sp
        )
        // 长地址在遥控器上敲不动：扫码让手机填，填完直接落到电视
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TvChip(
                "手机扫码管理源 / 台标 / 节目单",
                modifier = Modifier
                    .focusRequester(scanFocus)
                    .focusProperties {
                        up = logoFocus
                        // 往下先进台标模板框，再往下才到「应用台标模板」
                        down = logoTplFocus
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionDown -> {
                                runCatching { logoTplFocus.requestFocus() }
                                true
                            }
                            Key.DirectionUp -> {
                                runCatching { logoFocus.requestFocus() }
                                true
                            }
                            else -> false
                        }
                    }
            ) {
                val srv = PushServer.obtain(ctx, sourceManager)
                if (srv == null) {
                    liveMsg = "扫码服务启动失败：端口被占了，过一会儿再试"
                } else {
                    extrasQrUrl = srv.sourceUrl
                    showExtrasQr = true
                }
            }
            TvChip("一键用自建台标库") {
                logoTpl = LiveExtras.SELF_LOGO_TEMPLATE
                liveExtras.logoTemplate = logoTpl
                liveExtras.logoEnabled = true
                logoOn = true
                LogoMemory.clear()
            LogoBitmaps.clear()
                HostHealth.reset()
                liveMsg = "已切到自建台标库（WebP，体积约官方的四分之一）"
            }
        }
        // 模板说明紧贴输入框：以前挂在整页最底部，电视上一屏根本看不到，
        // 而且它讲的是台标，却排在节目单按钮后面，位置也不对
        Text(
            "台标备选（可填多条，每行一个，前一条取不到自动换下一条）：" +
                    "自建库 …/LibreTV-Logo/main/img/{name}.webp、" +
                    "官方库 …/myTVlogo/main/img/{name}.png、" +
                    "另一套 live.fanmingming.com/tv/{name}.png",
            color = Color(0xFF94A3B8), fontSize = 12.sp, lineHeight = 17.sp
        )
        Spacer(Modifier.height(4.dp))
        TvInput(
            logoTpl, { logoTpl = it },
            placeholder = "台标地址模板，每行一个",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .focusRequester(logoTplFocus)
                .focusProperties {
                    // 上面是「手机扫码管理源」，下面是「应用台标模板」
                    up = scanFocus
                    down = applyFocus
                },
            singleLine = false,
            minLines = 3,
            maxLines = 5
        )
        // 三个按钮，手机窄屏放不下一行，用 FlowRow 自动折行
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TvChip(
                "应用台标模板",
                modifier = Modifier
                    .focusRequester(applyFocus)
                    .focusProperties {
                        // 上：台标模板框；下：EPG 地址框
                        up = logoTplFocus
                        down = epgUrlFocus
                    }
            ) {
                liveExtras.logoTemplate = logoTpl.trim()
                liveExtras.logoEnabled = true
                logoOn = true
                // 换了源，之前记的「哪个地址好用」「哪个域名挂了」都得作废
                LogoMemory.clear()
            LogoBitmaps.clear()
                HostHealth.reset()
                val n = liveExtras.logoTemplates().size
                liveMsg = when {
                    n == 0 -> "模板里没找到 {name}，台标会关掉"
                    n == 1 -> "已保存 1 条台标地址"
                    else -> "已保存 $n 条台标地址，按顺序轮询"
                }
            }
            TvChip("测试台标地址") {
                val tpls = liveExtras.logoTemplates()
                if (logoProbeBusy) {
                    // 连点没意义，测完再说
                } else if (tpls.isEmpty()) {
                    logoProbeText = "模板为空，先填一条带 {name} 的地址"
                } else {
                    logoProbeBusy = true
                    logoProbeText = "正在测 ${tpls.size} 条…"
                    cacheScope.launch {
                        runCatching {
                            // 拿央视一套当探针：几乎每个台标库都有这张图
                            val probeName = "-CCTV1"
                            val results = withContext(Dispatchers.IO) {
                                tpls.take(6).map { tpl ->
                                    val url = tpl.replace("{name}", probeName)
                                    val t0 = System.currentTimeMillis()
                                    val ok = LogoLoader.probe(url)
                                    val ms = System.currentTimeMillis() - t0
                                    if (ok) HostHealth.markOk(url) else HostHealth.markFail(url)
                                    val host = url.substringAfter("://").substringBefore("/")
                                    host to (if (ok) ms else -1L)
                                }
                            }
                            // 同一个代理地址常有几条模板，按域名合并只留最快的，省地方也好读
                            logoProbeText = results
                                .groupBy { it.first }
                                .map { (host, list) ->
                                    val best = list.map { it.second }.filter { it >= 0 }.minOrNull()
                                    if (best != null) "$host ${best}ms" else "$host 不通"
                                }
                                .joinToString("   ")
                        }.onFailure {
                            logoProbeText = "测速失败：${it.message ?: "网络异常"}"
                        }
                        logoProbeBusy = false
                    }
                }
            }
            TvChip("恢复默认台标") {
                logoTpl = LiveExtras.DEFAULT_LOGO_TEMPLATE
                liveExtras.logoTemplate = logoTpl
                liveExtras.logoEnabled = true
                logoOn = true
                LogoMemory.clear()
            LogoBitmaps.clear()
                HostHealth.reset()
                liveMsg = "已恢复默认的 3 条台标镜像"
            }
            // 测速结果就贴在「恢复默认台标」右边：以前挂在页面最底部，
            // 电视一屏看不到，点完测速跟没反应一样
            if (logoProbeText.isNotEmpty()) {
                Box(
                    Modifier
                        .widthIn(max = 470.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF141A26))
                        .border(1.dp, Color(0xFF1E3A5F), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        logoProbeText,
                        color = if (logoProbeBusy) Color(0xFF93C5FD) else Color(0xFF67E8F9),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        TvInput(
            epgUrlText, { epgUrlText = it },
            placeholder = "EPG 地址，每行一个",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .focusRequester(epgUrlFocus)
                .focusProperties {
                    // 上面是「应用台标模板」，下面是「保存并更新节目单」
                    up = applyFocus
                    down = saveEpgFocus
                },
            singleLine = false,
            minLines = 2,
            maxLines = 4
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TvChip(
                "保存并更新节目单",
                modifier = Modifier.focusRequester(saveEpgFocus).focusProperties { up = epgUrlFocus }
            ) {
                val url = epgUrlText.trim()
                liveExtras.epgUrl = url
                liveExtras.epgEnabled = true
                epgOn = true
                liveMsg = "正在拉取节目单…"
                cacheScope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        EpgStore.load(ctx, url, force = true)
                    }
                    liveMsg = if (ok) "节目单已更新" else "更新失败：${EpgStore.lastError}"
                }
            }
            TvChip("恢复默认 EPG") {
                epgUrlText = LiveExtras.DEFAULT_EPG_URL
                liveExtras.epgUrl = epgUrlText
                liveExtras.epgEnabled = true
                epgOn = true
                liveMsg = "已恢复默认 EPG 地址"
            }
        }
        liveMsg.let { msg ->
            if (msg.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(msg, color = Color(0xFF93C5FD), fontSize = 12.sp)
            }
        }
        // 给滚动到底留一口气，别让最后一行贴着屏幕边缘
        Spacer(Modifier.height(18.dp))
        }

        if (sec == "vod") {
        // 先建好每行的 requester，上面「手机推送」算下一站时才拿得到
        vodSources.indices.forEach { i ->
            vodRowFocus.getOrPut(i) { FocusRequester() }
            vodEditRowFocus.getOrPut(i) { FocusRequester() }
        }
        Spacer(Modifier.height(24.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("点播源(共 ${vodSources.size} 个)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            val firstVodFocus = if (vodSources.isEmpty()) vodImportFocus else (vodRowFocus[0] ?: vodImportFocus)
            TvChip(
                "手机推送",
                modifier = Modifier
                    .focusRequester(pushFocus)
                    .focusProperties {
                        up = backFocus
                        down = firstVodFocus
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        if (ev.key == Key.DirectionDown) {
                            runCatching { firstVodFocus.requestFocus() }
                            true
                        } else false
                    }
            ) { onOpenPush() }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "点播源不再内置。用「导入 txt」选一份清单文件，或者下面手动添加一条。" +
                    "txt 每行一个源，写法：名称,接口地址",
            color = Color(0xFF6B7280), fontSize = 12.sp
        )
        Spacer(Modifier.height(8.dp))
        if (vodSources.isEmpty()) {
            Text(
                "当前没有点播源，推荐页会是空的。先导入 txt 或点「填入示例清单」。",
                color = Color(0xFFF59E0B), fontSize = 12.sp
            )
            Spacer(Modifier.height(6.dp))
        }
        vodSources.forEachIndexed { i, src ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(src.name, color = TextGray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(
                    src.apiUrl.substringAfter("://").substringBefore("/"),
                    color = Color(0xFF4B5563), fontSize = 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                /*
                 * 每行右边两颗：编辑 → 删除。
                 * 竖链按「列」串：编辑对编辑、删除对删除，上下去同一条列，
                 * 光标不会一按往下就斜着跳到隔壁那颗。
                 * 第一行往上回顶部「手机推送」，最后一行往下接「导入 txt」。
                 */
                val editF = vodEditRowFocus.getOrPut(i) { FocusRequester() }
                val delF = vodRowFocus.getOrPut(i) { FocusRequester() }
                val editPrev = if (i == 0) pushFocus else (vodEditRowFocus[i - 1] ?: pushFocus)
                val editNext = vodEditRowFocus[i + 1] ?: vodImportFocus
                val delPrev = if (i == 0) pushFocus else (vodRowFocus[i - 1] ?: pushFocus)
                val delNext = vodRowFocus[i + 1] ?: vodImportFocus
                TvChip(
                    "编辑",
                    modifier = Modifier
                        .focusRequester(editF)
                        .focusProperties {
                            up = editPrev
                            down = editNext
                            right = delF
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionUp -> {
                                    runCatching { editPrev.requestFocus() }
                                    true
                                }
                                Key.DirectionDown -> {
                                    runCatching { editNext.requestFocus() }
                                    true
                                }
                                Key.DirectionRight -> {
                                    runCatching { delF.requestFocus() }
                                    true
                                }
                                // 左边是「接口地址」文字，没有可聚焦的邻居，别让它乱跳
                                Key.DirectionLeft -> true
                                else -> false
                            }
                        }
                ) {
                    // 把这条的内容灌进下面两个输入框，添加键变成「保存修改」
                    vodEditIndex = i
                    newVodName = src.name
                    newVodUrl = src.apiUrl
                    importMsg = "正在编辑「${src.name}」，改完点下面「保存修改」"
                    importScope.launch {
                        kotlinx.coroutines.delay(80)
                        runCatching { vodNameFocus.requestFocus() }
                    }
                }
                Spacer(Modifier.width(8.dp))
                TvChip(
                    "删除",
                    modifier = Modifier
                        .focusRequester(delF)
                        .focusProperties {
                            up = delPrev
                            down = delNext
                            left = editF
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionUp -> {
                                    runCatching { delPrev.requestFocus() }
                                    true
                                }
                                Key.DirectionDown -> {
                                    runCatching { delNext.requestFocus() }
                                    true
                                }
                                Key.DirectionLeft -> {
                                    runCatching { editF.requestFocus() }
                                    true
                                }
                                // 右边贴屏幕边，别让几何搜索去别处找
                                Key.DirectionRight -> true
                                else -> false
                            }
                        }
                ) {
                    // 删的正是正在编辑的那条 → 退出编辑态；删的是它上面的 → 下标跟着挪
                    when {
                        vodEditIndex == i -> {
                            vodEditIndex = -1
                            newVodName = ""
                            newVodUrl = ""
                        }
                        vodEditIndex > i -> vodEditIndex -= 1
                    }
                    vodSources = vodSources.toMutableList().also { it.removeAt(i) }
                    sourceManager.saveVodSources(vodSources)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TvChip(
                "导入 txt 文件",
                modifier = Modifier
                    .focusRequester(vodImportFocus)
                    .focusProperties {
                        // 往上回到最后一条源的「删除」；一条都没有就回「手机推送」
                        up = if (vodSources.isEmpty()) pushFocus
                        else (vodRowFocus[vodSources.lastIndex] ?: pushFocus)
                        // 往下进「名称」框，别让铺满整行的输入框把下面全吃掉
                        down = vodNameFocus
                    }
            ) {
                // 有些电视盒子没装文件选择器，launch 会抛 ActivityNotFoundException
                runCatching {
                    importLauncher.launch(arrayOf("text/plain", "text/*", "application/octet-stream"))
                }.onFailure {
                    importMsg = "这台设备没有文件选择器，请手动添加，或用手机推送页导入"
                }
            }
            TvChip("填入示例清单") {
                val sample = SourceManager.SAMPLE_VOD_SOURCES
                    .joinToString("\n") { "${it.name},${it.apiUrl}" }
                val r = sourceManager.importVodSourcesText(sample)
                vodSources = sourceManager.getVodSources()
                // 示例清单只有几个源，之前填过一大串的设备再点这里会「一个都不新增」，
                // 那种情况直接把怎么瘦身的操作写出来，省得用户以为按钮坏了。
                // 末尾统一挂一句公众号引导：内置的只是能用的少数几个，完整的源不在 APK 里。
                val more = "完整点播源请前往公众号获取"
                importMsg = if (r.first > 0) {
                    "已添加 ${r.first} 个示例源，当前共 ${vodSources.size} 个\n$more"
                } else {
                    "示例源都已在列表里了；想只留这 ${SourceManager.SAMPLE_VOD_SOURCES.size} 个，先点「清空」再点这里\n$more"
                }
            }
            if (vodSources.isNotEmpty()) {
                TvChip("清空") {
                    vodSources = emptyList()
                    vodEditIndex = -1
                    newVodName = ""
                    newVodUrl = ""
                    sourceManager.saveVodSources(emptyList())
                    importMsg = "已清空点播源"
                }
            }
        }
        if (importMsg.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            // 公众号那句单独一行、换暖黄色加粗：电视上隔着两三米看，12sp 的蓝字基本看不清
            importMsg.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                val promo = line.contains("公众号")
                Text(
                    line,
                    color = if (promo) Color(0xFFFFC857) else Color(0xFF93C5FD),
                    fontSize = if (promo) 13.sp else 12.sp,
                    fontWeight = if (promo) FontWeight.SemiBold else FontWeight.Normal,
                    lineHeight = 18.sp
                )
            }
        }
        TvInput(
            newVodName, { newVodName = it },
            placeholder = "名称",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .focusRequester(vodNameFocus)
                .focusProperties {
                    up = vodImportFocus
                    down = vodUrlFocus
                }
        )
        TvInput(
            newVodUrl, { newVodUrl = it },
            placeholder = "API 地址",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .focusRequester(vodUrlFocus)
                .focusProperties {
                    up = vodNameFocus
                    down = vodAddFocus
                }
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            val editing = vodEditIndex in vodSources.indices
            TvChip(
                if (editing) "保存修改" else "添加点播源",
                modifier = Modifier
                    .focusRequester(vodAddFocus)
                    .focusProperties { up = vodUrlFocus }
            ) {
                val name = newVodName.trim()
                val url = newVodUrl.trim()
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    if (editing && vodEditIndex in vodSources.indices) {
                        // 原位替换，不改变顺序：改名字后推荐页/收藏里的引用还是同一条
                        val idx = vodEditIndex
                        vodSources = vodSources.toMutableList().also { it[idx] = VodSource(name, url) }
                        sourceManager.saveVodSources(vodSources)
                        vodEditIndex = -1
                        newVodName = ""
                        newVodUrl = ""
                        importMsg = "已保存「$name」"
                    } else {
                        vodSources = vodSources + VodSource(name, url)
                        sourceManager.saveVodSources(vodSources)
                        newVodName = ""
                        newVodUrl = ""
                        importMsg = "已添加「${vodSources.last().name}」"
                    }
                }
            }
            // 编辑态给一个出口：不然填错了只能改回去，或者手动清空两个框
            if (vodEditIndex in vodSources.indices) {
                Spacer(Modifier.width(10.dp))
                TvChip("取消编辑") {
                    vodEditIndex = -1
                    newVodName = ""
                    newVodUrl = ""
                    importMsg = "已取消编辑"
                }
            }
        }
        } // vod

        // 广告检测面板已整体删除（用户 2026-11-27 要求：功能早没了，别留着空壳）

        // ── 启动页面 / 开机自启 ──
        if (sec == "startup") {
        Spacer(Modifier.height(14.dp))
        Text("启动页面", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "打开 App 时先落到哪一页。选「直播 · 上次频道」，冷启动就直接起播上次看的那个台；" +
                    "那个台找不到（换过源、频道下架）就从第一个频道开始。",
            color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
        )
        Spacer(Modifier.height(10.dp))
        StartupPage.values().forEach { page ->
            var rowFocused by remember(page) { mutableStateOf(false) }
            val picked = startupPage == page
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        when {
                            rowFocused -> FocusGlow
                            picked -> Color(0xFF16202F)
                            else -> Color.Transparent
                        }
                    )
                    .onFocusChanged { rowFocused = it.isFocused }
                    .clickable {
                        startupPage = page
                        startupCfg.page = page
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 勾选位留固定宽度，打不打勾文字都不左右跳
                Box(Modifier.width(24.dp)) {
                    if (picked) {
                        Text(
                            "✓", color = Color(0xFFE8792B), fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        page.label,
                        color = if (picked) Color.White else TextGray,
                        fontSize = 15.sp,
                        fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(page.desc, color = Color(0xFF4B5563), fontSize = 11.sp)
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        Text("开机自启", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "开电视就自动打开本 App 并起播上次看的频道，不用再拿遥控器找图标。" +
                    "开启后开机固定进直播，不受上面的「启动页面」影响。",
            color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvChip("开启", selected = bootAutoStart) {
                bootAutoStart = true
                startupCfg.bootAutoStart = true
            }
            TvChip("关闭", selected = !bootAutoStart) {
                bootAutoStart = false
                startupCfg.bootAutoStart = false
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "部分电视 / 盒子的系统会拦后台自启，开了不生效就去系统设置里给本应用" +
                    "打开「自启动」或「允许后台运行」。（Android 10 以后系统对开机拉起界面有收紧，" +
                    "主流电视固件一般放行。）",
            color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
        )

        Spacer(Modifier.height(22.dp))
        Text("上次看的频道", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                lastChannelName.ifBlank { "还没有记录，去直播看一个台就会记下" },
                color = if (lastChannelName.isBlank()) Color(0xFF4B5563) else TextGray,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (lastChannelName.isNotBlank()) {
                Spacer(Modifier.width(14.dp))
                TvChip("清除") {
                    startupCfg.clearChannel()
                    lastChannelName = ""
                }
            }
        }
        } // startup

        if (sec == "parental") {
        Spacer(Modifier.height(14.dp))
        ParentalSettingsSection(
            cfg = parentalCfg,
            sourceManager = sourceManager,
            onLockNow = onRequestLock
        )
        Spacer(Modifier.height(20.dp))
        } // parental

        /*
         * form（界面形态）分区已整体删除：TV 专用包不需要切换形态。
         * 历史版本写进 SharedPreferences 的 form 值不再被读取。
         */

        if (sec == "storage") {
        Spacer(Modifier.height(26.dp))
        Text("存储", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "图片缓存：" + if (cacheSize < 0) "计算中…" else formatBytes(cacheSize),
                color = TextGray, fontSize = 13.sp
            )
            Spacer(Modifier.width(14.dp))
            TvChip("清理缓存") {
                cacheScope.launch {
                    cacheSize = -1L
                    withContext(Dispatchers.IO) {
                        // 内存缓存 + 磁盘缓存一起清，AsyncImage 下次会重新下载
                        runCatching { ctx.imageLoader.memoryCache?.clear() }
                        runCatching { ctx.imageLoader.diskCache?.clear() }
                    }
                    cacheSize = withContext(Dispatchers.IO) {
                        runCatching { ctx.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "只清理海报、封面这些图片缓存。播放历史、搜索历史、源配置都不会动。",
            color = Color(0xFF4B5563), fontSize = 11.sp
        )

        /*
         * ===== 清除全部缓存（用户 2026-11-29 要求）=====
         *
         * 上面那个只清图片。整批线路放不了、或上游换了 jar 之后新分类不出现时，
         * 需要清的是「详情 / 播放地址 / 首页快照 / 赛事缓存 / 嗅探结果 / 解析引擎实例」。
         *
         * 订阅、源、收藏、播放历史、各项设置一律保留 —— 误点一次不会把用户配过的东西清掉。
         */
        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("全部缓存", color = TextGray, fontSize = 13.sp)
            Spacer(Modifier.width(14.dp))
            TvChip(if (clearingAllCache) "清理中…" else "清除全部缓存") {
                if (clearingAllCache) return@TvChip
                clearingAllCache = true
                cacheScope.launch {
                    val r = withContext(Dispatchers.IO) {
                        com.libretv.tv.data.CacheCleaner.clearAll(
                            ctx,
                            imageCacheClear = {
                                runCatching { ctx.imageLoader.memoryCache?.clear() }
                                runCatching { ctx.imageLoader.diskCache?.clear() }
                            }
                        )
                    }
                    cacheSize = withContext(Dispatchers.IO) {
                        runCatching { ctx.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L)
                    }
                    clearingAllCache = false
                    android.widget.Toast.makeText(
                        ctx,
                        "缓存已清除（${r.ok.size} 项）" +
                                if (r.failed.isEmpty()) "" else "，${r.failed.size} 项没清掉",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "清空详情、播放地址、首页快照、赛事缓存、嗅探结果和搜索历史。" +
                    "订阅、源、收藏、播放记录与各项设置都会保留。",
            color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
        )
        } // storage

        if (sec == "debug") {
        Spacer(Modifier.height(26.dp))
        Text("调试", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "播放失败、加载慢、推送没反应时，点「打开日志」—— 日志悬浮窗会挂在画面右上角，" +
                    "边操作边看，不用来回切页面。要发给我就点「导出日志」，会存成 txt。",
            color = Color(0xFF6B7280), fontSize = 12.sp
        )
        Spacer(Modifier.height(10.dp))
        // 按钮多，720p 盒子一行放不下，交给 FlowRow 自动换行
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 一键开：同时把日志记录和悬浮窗都打开，不用再单独点一次窗口
            TvChip(if (debugFloat) "关闭日志" else "打开日志") {
                onToggleDebugFloat(!debugFloat)
            }
            TvChip("清空日志") {
                DebugLog.clear()
                debugMsg = "日志已清空"
                android.widget.Toast.makeText(ctx, "日志已清空", android.widget.Toast.LENGTH_SHORT).show()
            }
            TvChip("导出日志") {
                val ok = runCatching { exportLog.launch(exportName) }.isSuccess
                if (!ok) debugMsg = "这台盒子不支持导出文件，可用「打开日志」的调试浮层查看"
            }
            // 有些精简盒子系统里没有 DocumentsUI，CreateDocument 会直接抛
            // ActivityNotFoundException。失败就自动改走「屏幕全文 + 手机扫码」，
            // 不让一个按钮把设置页搞崩。
            TvChip("导出崩溃日志") {
                val launched = runCatching { exportCrash.launch(crashName) }.isSuccess
                if (!launched) {
                    openCrashViewer()
                    debugMsg = "这台盒子不支持导出文件，已改用屏幕查看 / 手机扫码"
                }
            }
            TvChip("查看崩溃日志") { openCrashViewer() }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "盒子不支持导出文件时，点「查看崩溃日志」：屏幕上直接看堆栈，或用手机扫二维码打开全文。",
            color = Color(0xFF4B5563), fontSize = 11.sp
        )
        // 有闪退记录就把第一行异常亮出来：不用 adb 也能一眼看出
        // 是 so 加载失败（架构问题）还是 OOM / 普通逻辑异常
        val crashSummary = remember(sec, crashVersion) { CrashLog.summary() }
        if (crashSummary != null) {
            Spacer(Modifier.height(10.dp))
            Text("上次闪退：$crashSummary", color = Color(0xFFF87171), fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            TvChip("清除闪退记录") {
                CrashLog.clear()
                crashVersion++
                debugMsg = "闪退记录已清除"
            }
        }
        } // debug

        if (sec == "keys") {
        Spacer(Modifier.height(14.dp))
        Text("直播播放时的按键行为", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "选中一项按 OK 展开选项，再选具体动作。只影响直播；" +
                    "点播的左右键固定是快退 / 快进（按一下 ±10 秒，按住不放连续拖动，越按越快），下键固定进功能栏。",
            color = Color(0xFF4B5563), fontSize = 11.sp, lineHeight = 16.sp
        )
        Spacer(Modifier.height(12.dp))
        KeyConfig.ROWS.forEach { (key, name) ->
            val current = keyBind[key] ?: LiveKeyAction.NONE
            val opened = expandedKey == key
            var rowFocused by remember(key) { mutableStateOf(false) }

            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        when {
                            opened -> Color(0xFF16202F)
                            rowFocused -> FocusGlow
                            else -> Color.Transparent
                        }
                    )
                    .onFocusChanged { rowFocused = it.isFocused }
                    .clickable { expandedKey = if (opened) null else key }
                    .padding(horizontal = 14.dp, vertical = 11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name,
                        color = if (rowFocused || opened) Color.White else TextGray,
                        fontSize = 15.sp,
                        fontWeight = if (opened) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.width(90.dp)
                    )
                    Text(
                        current.label,
                        color = if (opened) Color(0xFF93C5FD) else Color(0xFFE5E7EB),
                        fontSize = 15.sp,
                        fontWeight = if (opened) FontWeight.Bold else FontWeight.Normal
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (opened) "收起 ▴" else "展开 ▾",
                        color = Color(0xFF6B7280), fontSize = 12.sp
                    )
                }

                if (opened) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LiveKeyAction.values().forEach { act ->
                            TvChip(act.label, selected = act == current) {
                                keyBind = keyBind + (key to act)
                                keyCfg.set(key, act)
                                expandedKey = null
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        TvChip("恢复默认") {
            keyCfg.resetAll()
            keyBind = KeyConfig.ROWS.associate { it.first to keyCfg.get(it.first) }
        }
        }

        if (sec == "play") {
        // 展开的是哪一列（同一时间只展开一列）
        var settingList by remember { mutableStateOf<String?>(null) }
        Spacer(Modifier.height(14.dp))
        Text("画面角标", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IosToggleCard(
                title = "网速",
                checked = showNetBadge,
                modifier = Modifier.weight(1f)
            ) {
                showNetBadge = !showNetBadge
                badgePrefs.edit().putBoolean("show_net", showNetBadge).apply()
            }
            IosToggleCard(
                title = "时间",
                checked = showClockBadge,
                modifier = Modifier.weight(1f)
            ) {
                showClockBadge = !showClockBadge
                badgePrefs.edit().putBoolean("show_clock", showClockBadge).apply()
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "显示在画面右上角，直播和点播都有。网速是本应用实际的收发速度（↓ 下载 / ↑ 上传），" +
                    "每 3 秒取一次均值；时间按系统时钟显示到分钟。",
            color = Color(0xFF4B5563), fontSize = 12.sp, lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(20.dp))
        Text("片段跳过", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "在播放页里设：按 ↓ 呼出功能栏，←→ 选到「片头」或「片尾」，再用 ↑ / ↓ 每次 ±5 秒调整（0 秒为关闭），按 OK 保存。",
            color = Color(0xFF4B5563), fontSize = 12.sp, lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            "按片名记住，之后每集自动跳。",
            color = Color(0xFF4B5563), fontSize = 12.sp, lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(16.dp))
        Text("解码方式", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        SettingListRow(
            title = "解码",
            current = if (softDecode) "强制软解" else "自动（硬解优先）",
            options = listOf("自动（硬解优先）", "强制软解"),
            selectedIndex = if (softDecode) 1 else 0,
            expanded = settingList == "decode",
            onToggle = { settingList = if (settingList == "decode") null else "decode" },
            onPick = { i ->
                val value = i == 1
                softDecode = value
                playPrefs.edit().putBoolean("soft_decode", value).apply()
                settingList = null
                debugMsg = if (value) {
                    "已切到强制软解，重启 App 后生效"
                } else {
                    "已切回自动（硬解优先），重启 App 后生效"
                }
            }
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "自动＝系统硬解优先，解不了自动回退。强制软解＝给硬解花屏、绿屏、音画不同步的盒子兜底，更吃 CPU。",
            color = Color(0xFF4B5563), fontSize = 12.sp, lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            "改完需要重启 App 才生效，当前实际用的解码器可以在日志浮层顶部看到。",
            color = Color(0xFF4B5563), fontSize = 12.sp, lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth()
        )

        } // play

        if (debugMsg.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(debugMsg, color = Color(0xFF93C5FD), fontSize = 12.sp)
        }
        } // if (sec != null)
    }

    if (showExtrasQr) {
        ExtrasQrDialog(
            url = extrasQrUrl,
            onClose = {
                showExtrasQr = false
                // 可能没保存就关了，统一按最新 prefs 回填一遍
                logoTpl = liveExtras.logoTemplate
                epgUrlText = liveExtras.epgUrl
            }
        )
    }

    // 崩溃日志：不依赖系统文件选择器，屏幕全文 + 手机扫码二选一
    if (showCrash) {
        CrashLogDialog(url = crashQrUrl, onClose = { showCrash = false })
    }
}

/**
 * 源管理 / 台标 / 节目单的扫码弹窗。
 *
 * 电视遥控器敲不了 `https://.../{name}.webp` 这种地址，所以让手机扫码打开
 * [PushServer] 的源管理页（同一页面里包含直播源、点播源、台标、节目单四项），
 * 键盘粘贴完点保存，电视端收到对应广播自动刷新。
 */
@Composable
private fun ExtrasQrDialog(url: String, onClose: () -> Unit) {
    val qr = remember(url) { if (url.isEmpty()) null else QrUtil.make(url, 480) }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier.fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141A26))
                .padding(22.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "手机扫码管理",
                    color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "手机连同一个 WiFi，扫码后直接在「源管理」里加直播源、点播源，" +
                            "填台标模板和节目单地址，保存即在电视上生效",
                    color = Color(0xFF9AA8BD), fontSize = 12.sp, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                if (qr == null) {
                    Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
                        Text("二维码生成失败", color = Color(0xFFF09595), fontSize = 14.sp)
                    }
                } else {
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp))
                            .background(Color.White).padding(10.dp)
                    ) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = "扫码管理源、台标与节目单",
                            modifier = Modifier.size(190.dp)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    url,
                    color = Color(0xFF60A5FA), fontSize = 12.sp, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(14.dp))
                TvChip("关 闭") { onClose() }
            }
        }
    }
}

/**
 * 崩溃日志查看器：专治「盒子不支持导出文件」。
 *
 * 精简 Android TV 固件常常没装 DocumentsUI，`CreateDocument` 要么点了没反应、
 * 要么直接抛 ActivityNotFoundException。这里完全绕开系统文件选择器：
 *  ① 全文直接显示在电视上，用遥控器上下翻，拍照就能发出来；
 *  ② 同一个 WiFi 下手机扫二维码，打开 [PushServer] 的 /crash 纯文本页，长按全选复制。
 * 两条都不需要盒子上有文件管理器、不需要 adb、不需要存储权限。
 */
@Composable
private fun CrashLogDialog(url: String, onClose: () -> Unit) {
    val text = remember { CrashLog.latest() ?: "没有记录到崩溃日志。" }
    val qr = remember(url) { if (url.isBlank()) null else QrUtil.make(url, 420) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val textFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(150)
        runCatching { textFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.9f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141A26))
                .padding(20.dp)
        ) {
            Text("崩溃日志", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "上下键滚动全文 · 直接对着屏幕拍照也能定位 · 手机扫码可以复制全文",
                color = Color(0xFF9AA8BD), fontSize = 12.sp
            )
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth()) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(360.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF141A26))
                        .verticalScroll(scroll)
                        .focusRequester(textFocus)
                        .focusable()
                        // TV 上 verticalScroll 不一定自己吃方向键，手动翻页更稳
                        .onKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                            when (ev.key) {
                                Key.DirectionDown -> {
                                    // 滚到底就别再吃按键，否则焦点永远走不到「关闭」
                                    if (scroll.value.toFloat() >= scroll.maxValue.toFloat()) {
                                        return@onKeyEvent false
                                    }
                                    scope.launch {
                                        scroll.scrollTo((scroll.value + 160).coerceAtMost(scroll.maxValue))
                                    }
                                    true
                                }
                                Key.DirectionUp -> {
                                    if (scroll.value.toFloat() <= 0f) return@onKeyEvent false
                                    scope.launch {
                                        scroll.scrollTo((scroll.value - 160).coerceAtLeast(0))
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                        .padding(12.dp)
                ) {
                    Text(
                        text,
                        color = Color(0xFFD1D5DB),
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(
                    Modifier.width(210.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (qr != null) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .padding(8.dp)
                        ) {
                            Image(
                                bitmap = qr.asImageBitmap(),
                                contentDescription = "扫码查看崩溃日志",
                                modifier = Modifier.size(170.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "手机连同一个 WiFi 扫码，直接看到完整堆栈",
                            color = Color(0xFF9AA8BD), fontSize = 11.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(url, color = Color(0xFF60A5FA), fontSize = 10.sp, textAlign = TextAlign.Center)
                    } else {
                        Box(Modifier.height(170.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "扫码服务没起来（端口被占用，或盒子没连局域网）。\n" +
                                        "不影响使用：直接对着左边拍照就行。",
                                color = Color(0xFF9AA8BD), fontSize = 12.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            TvChip("关 闭") { onClose() }
        }
    }
}

/** 字节数转成好读的大小 */
private fun formatBytes(b: Long): String {
    if (b <= 0) return "0 B"
    val locale = java.util.Locale.US
    val mb = 1024.0 * 1024.0
    return when {
        b >= mb * 1024 -> String.format(locale, "%.2f GB", b / mb / 1024)
        b >= mb -> String.format(locale, "%.1f MB", b / mb)
        b >= 1024 -> String.format(locale, "%d KB", b / 1024)
        else -> "$b B"
    }
}

// ==================== 独立搜索页(虚拟键盘 + 历史 + 热搜 + 联想) ====================

/** 热搜一屏铺多少条（4 个一行、大约 6 行，正好不被屏幕下沿切掉） */
private const val HOT_PAGE_SIZE = 24

/**
 * 联想一次最多问几个源。
 *
 * 联想是「每按一下键盘就跑一次」的操作，20 多个源全轰一遍在盒子上太浪费；
 * 8 个源已经能覆盖绝大部分片库，主源固定排第一。
 */
private const val SUGGEST_MAX_SOURCES = 8

/**
 * 搜索页的「上次搜到哪」。
 *
 * 搜索页是 if (showSearch) 挂上去的，一点进详情就整块卸载，里面的 remember 全丢。
 * 从详情退回来要么是一片空白、要么得重搜一遍，跟人想的「退回去」差太远。
 * 这里只留最必要的东西（关键字 / 结果 / 是否搜过 / 搜索结果缓存），
 * 由宿主用 restoreState 决定要不要恢复 —— 正常点「搜索」进来仍然是干净页面。
 */
private object SearchMemo {
    var keyword: String = ""
    var results: List<VodItem> = emptyList()
    var searched: Boolean = false
    val cache: MutableMap<String, List<VodItem>> = mutableMapOf()
}

/** 虚拟键盘按键 */
@Composable
fun KeyButton(text: String, width: androidx.compose.ui.unit.Dp = 58.dp, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(width)
            .height(52.dp)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) FocusGlow else Color(0xFF1B2A44))
            .then(
                if (focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(8.dp))
                else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (focused) Color.White else Color(0xFFB8C4D9),
            fontSize = 18.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    sourceManager: SourceManager,
    initialKeyword: String = "",
    requestId: Int = 0,
    // 从详情页退回来时置 true：把上次的关键字和结果原样铺回去
    restoreState: Boolean = false,
    onOpenDetail: (VodDetail) -> Unit,
    // TVBox 站的条目：进专属详情页（有线路），不走 onOpenDetail
    onOpenSpider: (VodItem) -> Unit = {},
    onBack: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 优先用推荐页测速选出的最快源，保证搜索也打在同一条快线路上
    val apiUrl = remember {
        val best = sourceManager.getBestVodApi()
        val list = sourceManager.getVodSources()
        if (best.isNotBlank() && list.any { it.apiUrl == best }) best
        else list.firstOrNull()?.apiUrl ?: ""
    }

    var keyword by remember { mutableStateOf(if (restoreState) SearchMemo.keyword else "") }
    var results by remember {
        mutableStateOf(if (restoreState) SearchMemo.results else emptyList<VodItem>())
    }
    // 热搜池：豆瓣一份、猫眼一份，分开存，出词时按比例混。
    // 缓存 + 网络，约 80~120 条，热门词只从池子里抽，翻页不重新请求
    var doubanPool by remember { mutableStateOf<List<String>>(emptyList()) }
    var maoyanPool by remember { mutableStateOf<List<String>>(emptyList()) }
    var hotPage by remember { mutableStateOf(0) }
    var hotLoading by remember { mutableStateOf(true) }
    var history by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(restoreState && SearchMemo.searched) }

    /*
     * 结果页的站点筛选（参考图里的「全部 / DT盘·4K / 爱美剧·4K / …」那一排）。
     *
     * 空串 = 全部。点某个站就只看那个站的结果，再点回「全部」取消。
     * 这是纯界面层过滤，不影响搜索本身。
     */
    var siteFilter by remember { mutableStateOf("") }
    /*
     * 当前结果对应的那个词。
     *
     * 有它才能分清「结果页」和「正在改词」：搜完《八仙》，输入框再打一个字，
     * 屏幕上如果还挂着《八仙》的结果，用户会以为新词没反应。
     * 现在只要 keyword 和它对不上，右侧就切回「历史 + 建议」。
     */
    var searchedKeyword by remember { mutableStateOf(if (restoreState) SearchMemo.keyword else "") }

    /*
     * TVBox 站单独一条链：页签切换，不和采集源结果混在一起。
     *
     * 采集源是「合并去重后的一整片」，TVBox 是「按站分块、同名片各算一条」——
     * 混在一个网格里，用户分不清点的是哪家的片，详情页也没法决定走哪套逻辑。
     */
    // 默认停在 TVBox：装了订阅的人基本都从这儿看
    var spiderTab by remember { mutableStateOf(1) }
    var spiderGroups by remember {
        mutableStateOf<List<com.libretv.tv.data.spider.SiteHits>>(emptyList())
    }
    var spiderLoading by remember { mutableStateOf(false) }
    var spiderSiteCount by remember { mutableIntStateOf(0) }
    var spiderSeq by remember { mutableStateOf(0) }
    LaunchedEffect(searchedKeyword) {
        val kw = searchedKeyword.trim()
        if (kw.isBlank()) {
            spiderGroups = emptyList()
            spiderLoading = false
            spiderSiteCount = 0
            return@LaunchedEffect
        }
        val sites = withContext(Dispatchers.IO) {
            runCatching { com.libretv.tv.data.spider.SpiderSites.searchable(ctx) }
                .getOrDefault(emptyList())
        }
        spiderSiteCount = sites.size
        if (sites.isEmpty()) {
            spiderGroups = emptyList()
            spiderLoading = false
            return@LaunchedEffect
        }
        val seq = spiderSeq + 1
        spiderSeq = seq
        spiderLoading = true
        spiderGroups = emptyList()
        com.libretv.tv.data.spider.SpiderSearch.searchGrouped(
            context = ctx,
            keyword = kw,
            perSiteMs = 8_000L,
            totalMs = 15_000L
        ) { snap -> if (seq == spiderSeq) spiderGroups = snap }
        if (seq == spiderSeq) spiderLoading = false
    }
    // 中文输入模式(调起系统输入法)
    var chineseMode by remember { mutableStateOf(false) }
    // 手机搜索二维码浮层：叠在搜索页上，不卸载本页，
    // 扫码推送搜索词回来后关键字/结果都还在
    var showPhoneQr by remember { mutableStateOf(false) }
    val chineseFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // 结果上屏后把光标直接交给第一张海报：遥控器不用再从左边的键区一家家摸过去找结果
    var focusFirstPending by remember {
        // 从详情退回来时结果是还原的，同样把光标摆回第一张，不然一片没有焦点
        mutableStateOf(restoreState && SearchMemo.results.isNotEmpty())
    }

    /*
     * 结果网格：方向键自己算，不交给 Compose 的几何搜索。
     *
     * 电视遥控器在 LazyVerticalGrid 里上下移动时，框架是按「屏幕坐标」找正上方那一格的。
     * 列表往上滚会把前面几行 dispose 掉再重新组合，重排之后坐标和焦点目标的先后顺序
     * 跟原来对不上，表现就是：光标明明在第一列，按一下上却跳到最右边那一列。
     * 这里不赌它 —— 自己按 index 加减列数算出目标，滚过去再 requestFocus。
     */
    val resultGridState = rememberLazyGridState()
    val resultFocus = remember { mutableMapOf<String, FocusRequester>() }
    var focusedVodId by remember { mutableStateOf("") }
    // 列数由下面 BoxWithConstraints 按实际宽度算出来，这里先给个稳妥的默认值
    var resultColumns by remember { mutableStateOf(4) }

    /*
     * 结果的唯一键 = 来源源 + vodId。
     *
     * 多源搜索之后，同一个 vodId 在不同采集站上完全可能撞车（各家都是自增 id）。
     * 只用 vodId 当 LazyGrid 的 key，轻则焦点错位，重则会直接抛
     * 「Key was already used」。这条一旦不唯一，整个搜索页就崩了。
     */
    fun resultKeyOf(item: VodItem): String = "${item.sourceApi}|${item.vodId}"

    /** 把光标移到第 [index] 条结果上；目标不在可视区就先滚过去 */
    fun focusResultIndex(index: Int) {
        val target = results.getOrNull(index) ?: return
        scope.launch {
            if (resultGridState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                runCatching { resultGridState.scrollToItem(index) }
            }
            // scrollToItem 之后那一格要等一帧才组合出来，requester 也是那时才 attach 得上
            repeat(10) { i ->
                if (i > 0) kotlinx.coroutines.delay(40)
                val req = resultFocus[resultKeyOf(target)]
                if (req != null && runCatching { req.requestFocus() }.isSuccess) return@launch
            }
        }
    }

    /** @return true 表示这次按键已处理（焦点已由我们搬走） */
    fun handleResultKey(key: Key): Boolean {
        val info = resultGridState.layoutInfo
        val span = resultColumns.coerceAtLeast(1)
        // focusedVodId 可能还没写进来（刚滚回来、或者这格是复用的），
        // 退一步用第一个可见格当基准，总比让几何搜索乱跳强
        val cur = info.visibleItemsInfo.firstOrNull { (it.key as? String) == focusedVodId }
            ?: info.visibleItemsInfo.firstOrNull()
            ?: return false
        val idx = cur.index
        val target = when (key) {
            Key.DirectionUp -> idx - span
            Key.DirectionDown -> idx + span
            Key.DirectionLeft -> if (idx % span == 0) -1 else idx - 1
            Key.DirectionRight -> if (idx % span == span - 1) -1 else idx + 1
            else -> -1
        }
        if (target < 0 || target > results.lastIndex) return false
        focusResultIndex(target)
        return true
    }

    val prefs = remember { ctx.getSharedPreferences("libretv_search", android.content.Context.MODE_PRIVATE) }

    // 三样关键状态随时记到进程里，详情退回来才有东西恢复
    LaunchedEffect(keyword, results, searched) {
        SearchMemo.keyword = keyword
        SearchMemo.results = results
        SearchMemo.searched = searched
    }

    // 初始化：读历史 + 热搜池（豆瓣 / 猫眼各一份，先上缓存秒铺，再后台抓新的替换）
    LaunchedEffect(Unit) {
        history = prefs.getString("history", "").orEmpty().split("\n").filter { it.isNotBlank() }

        val cachedDb = prefs.getString("hot_pool", "").orEmpty()
            .split("\n").filter { it.isNotBlank() }
        val cachedMy = prefs.getString("maoyan_pool", "").orEmpty()
            .split("\n").filter { it.isNotBlank() }
        if (cachedDb.isNotEmpty() || cachedMy.isNotEmpty()) {
            doubanPool = cachedDb
            maoyanPool = cachedMy
            hotLoading = false
        } else {
            /*
             * 第一次装 / 刚清过数据：池子是空的，而 [DoubanApi.hotPool] 要连打几个
             * 豆瓣分类，弱网下三四秒才回来 —— 这几秒里「热搜」区只有一句
             * 「热搜加载中...」，用户看到的就是「搜索推荐怎么半天不出来」。
             *
             * 先用 APK 里那 60 条豆瓣快照的片名铺一屏：纯本地读，几毫秒，
             * 网络回来之后下面会把它替换/追加成完整池子，观感上只是「换了几个词」。
             */
            val seed = withContext(Dispatchers.IO) {
                runCatching { DoubanApi.seedHot().map { it.title }.filter { it.length >= 2 } }
                    .getOrDefault(emptyList())
            }
            if (seed.isNotEmpty()) {
                doubanPool = seed.distinct()
                hotLoading = false
            }
        }
        // 6 小时内抓过就不再打扰这两个站；没缓存或者过期才去拉
        val ts = prefs.getLong("hot_pool_ts", 0L)
        val stale = System.currentTimeMillis() - ts > 6 * 3600_000L
        if (cachedDb.isEmpty() || stale) {
            // 豆瓣和猫眼同时打，谁先回来谁先上屏，互不等待
            val (db, my) = withContext(Dispatchers.IO) {
                coroutineScope {
                    val j1 = async { runCatching { DoubanApi.hotPool() }.getOrDefault(emptyList()) }
                    val j2 = async { runCatching { MaoyanApi.hotTitles() }.getOrDefault(emptyList()) }
                    j1.await() to j2.await()
                }
            }
            var freshDb = db
            if (freshDb.size < 10) {
                // 豆瓣挂了：降级到采集站最新片名，多拉几页把池子撑起来
                val names = LinkedHashSet<String>()
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        val jobs = (1..4).map { p -> async { runCatching { VodApi.list(apiUrl, "", p) }.getOrNull() } }
                        jobs.forEach { job ->
                            runCatching { job.await() }.getOrNull()?.forEach { names.add(it.name) }
                        }
                    }
                }
                freshDb = (freshDb + names.filter { it.isNotBlank() }).distinct()
            }
            if (freshDb.isNotEmpty()) {
                // 新的排前面，旧池子（含刚铺屏的内置快照）接着兜底，池子越大「换一批」越耐翻
                doubanPool = (freshDb + doubanPool).distinct()
            }
            if (my.isNotEmpty()) {
                maoyanPool = (my + cachedMy).distinct()
            }
            if (freshDb.isNotEmpty() || my.isNotEmpty()) {
                prefs.edit()
                    .putString("hot_pool", doubanPool.take(400).joinToString("\n"))
                    .putString("maoyan_pool", maoyanPool.take(120).joinToString("\n"))
                    .putLong("hot_pool_ts", System.currentTimeMillis())
                    .apply()
            }
            hotLoading = false
        }
    }

    /*
     * 一屏热搜词：猫眼 + 豆瓣混合，随机抽。
     *
     * 猫眼约占 1/4（热映票房片优先，观众一眼就知道是真在放的片子），
     * 剩下交给豆瓣热榜铺满。用 hotPage 当随机种子 —— 同一页重组时顺序不会乱跳，
     * 点「换一批」才换一批新的。两个池子各自轮转，翻到底绕回开头。
     */
    val hotShown: List<String> = remember(doubanPool, maoyanPool, hotPage) {
        if (doubanPool.isEmpty() && maoyanPool.isEmpty()) {
            emptyList()
        } else {
            val rnd = java.util.Random(hotPage * 7919L + 11L)
            val myTake = when {
                maoyanPool.isEmpty() -> 0
                doubanPool.isEmpty() -> minOf(HOT_PAGE_SIZE, maoyanPool.size)
                else -> minOf(maoyanPool.size, HOT_PAGE_SIZE / 4)
            }
            val myPart = if (myTake == 0) emptyList() else
                (0 until myTake).map { maoyanPool[(hotPage * myTake + it) % maoyanPool.size] }
            val dbTake = HOT_PAGE_SIZE - myPart.size
            val dbPart = if (doubanPool.isEmpty()) emptyList() else
                (0 until minOf(dbTake, doubanPool.size)).map { doubanPool[(hotPage * dbTake + it) % doubanPool.size] }
            // 两拨拼完再整体打乱，读起来才像「一批热搜」而不是拼盘
            (myPart + dbPart).shuffled(rnd)
        }
    }

    // 搜过的词直接给：电视上反复搜同一部片很常见，命中缓存省一整轮网络往返。
    // 放在 SearchMemo 里而不是 remember：从详情退回来时缓存还在，重搜同一个词是秒出的
    val searchCache = remember { SearchMemo.cache }
    // 连搜两个词时，前一个的后台补页不能把结果写到新的搜索里
    var searchSeq by remember { mutableStateOf(0) }

    /**
     * 给搜索结果补海报（补到一张刷一张）。
     *
     * 用户反馈：「tv 界面搜索外面没图片，详情页进去就有」。原因是采集站的
     * `ac=videolist&wd=` 搜索接口**经常不返回 vod_pic**，而同一部的
     * `ac=detail&ids=` 详情接口里 vod_pic 是全的 —— 电视端以前只有手机端接了
     * PosterBoost，搜索结果就一直是空白格。
     *
     * 走的是和手机搜索页完全同一套三级补图（[PosterBoost]）：
     *  ① 本地豆瓣榜单池（零请求，热播剧基本都在里面）
     *  ② 同源详情接口的 vod_pic（100% 对得上片，顺带把详情页预热了）
     *  ③ 豆瓣搜索兜底
     *
     * 只补**完全没有图**的条目：采集站自己有图的（哪怕慢）不动，避免拿豆瓣的
     * 另一张海报盖掉源站真实的那张。补图是后台并发跑的，不挡搜索结果上屏。
     */
    fun boostResultPosters(seq: Int, cacheKey: String, items: List<VodItem>) {
        val targets = items
            .filter { it.pic.isBlank() && it.name.length >= 2 }
            .distinctBy { it.name }
            .take(30)
        if (targets.isEmpty()) return
        scope.launch {
            coroutineScope {
                targets.forEach { item ->
                    launch(Dispatchers.IO) {
                        val url = runCatching { PosterBoost.resolve(item) }.getOrNull() ?: return@launch
                        withContext(Dispatchers.Main) {
                            // 用户已经换了搜索词：别把上一次的海报贴到新列表上
                            if (seq != searchSeq) return@withContext
                            results = results.map {
                                if (it.vodId == item.vodId && it.sourceApi == item.sourceApi) {
                                    it.copy(pic = url)
                                } else {
                                    it
                                }
                            }
                            // 缓存里那份同步更新，下次搜同一个词直接就有图
                            searchCache[cacheKey]?.let { cached ->
                                searchCache[cacheKey] = cached.map {
                                    if (it.vodId == item.vodId && it.sourceApi == item.sourceApi) {
                                        it.copy(pic = url)
                                    } else {
                                        it
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun doSearch(raw: String) {
        if (raw.isBlank()) return
        keyword = raw
        searched = true
        searchedKeyword = raw.trim()
        // 记入历史(去重，最多12条)
        history = (listOf(raw) + history.filter { it != raw }).take(12)
        prefs.edit().putString("history", history.joinToString("\n")).apply()

        val cacheKey = raw.trim().lowercase()
        searchCache[cacheKey]?.let {
            // 命中缓存：不转圈，立刻出
            results = it
            loading = false
            // 缓存命中也把上一次的在跑搜索作废，否则它回来会把这份结果盖掉
            searchSeq += 1
            val seq = searchSeq
            if (it.isNotEmpty()) {
                focusFirstPending = true
                // 缓存里那份可能也是没图的（之前补图没补上），补一次很便宜
                boostResultPosters(seq, cacheKey, it)
            }
            return
        }

        loading = true
        val seq = searchSeq + 1
        searchSeq = seq

        scope.launch {
            /*
             * 多源并发搜索 —— 「电视搜不到、手机能搜到」的根源就在这。
             *
             * 以前这里只问 apiUrl 一个源（测速最快的那条线路）。采集站之间片库不一样：
             * A 站有「余罪」没有「余罪 第二季」，B 站反过来。于是 TV 搜「余罪」只出一条，
             * 而手机推送网页（PushServer 里本来就走多源聚合）能出两条。
             *
             * 现在所有源并发问一遍，主源排在最前面先出，其余源陆续并进来；
             * 谁先回来谁先上屏，用户不用等最慢的那个源。
             */
            /*
             * ===== 只剩 jar（TVBox）站，采集源不再参与搜索 =====
             *
             * 用户 2026-12-01：「现在只有 jar 类，没有其他类型了」。
             * 采集源那轮并发请求（十几个 JSON 接口）直接不发，
             * 省下来的时间全部留给下面的 TVBox 并行搜索。
             */
            if (true) {
                loading = false
                results = emptyList()
                return@launch
            }
            @Suppress("UNREACHABLE_CODE")
            val sources = sourceManager.getVodSources()
            val primary = apiUrl.ifBlank { sources.firstOrNull()?.apiUrl.orEmpty() }
            var shown = false
            val outcome = searchAllSources(
                sources = sources,
                keyword = raw,
                perSourceMs = 5_000,
                totalMs = 14_000,
                maxConcurrent = 6,
                withDetails = false,
                priorityApi = primary
            ) { partial ->
                // 回调跑在主线程（collector 继承调用方 context），可以直接写 state
                if (seq != searchSeq) return@searchAllSources
                results = partial
                if (!shown && partial.isNotEmpty()) {
                    shown = true
                    loading = false
                    focusFirstPending = true
                }
            }
            if (seq != searchSeq) return@launch
            loading = false
            results = outcome.items
            if (outcome.items.isNotEmpty()) {
                focusFirstPending = true
                searchCache[cacheKey] = outcome.items
                // 只留最近 30 个词，别把内存吃满
                while (searchCache.size > 30) {
                    val oldest = searchCache.keys.firstOrNull() ?: break
                    searchCache.remove(oldest)
                }
                // 列表接口不给海报、详情接口给：后台按三级补一遍，补到一张刷一张
                boostResultPosters(seq, cacheKey, outcome.items)
            }
        }
    }

    fun openDetail(item: VodItem) {
        scope.launch {
            // 多源搜索后每条结果都可能来自不同采集站，vodId 只在自己的站里有效。
            // 固定用 apiUrl 去查会把别的站的 id 拿到主源上查 —— 轻则搜不到，重则串到别的片。
            val itemApi = item.sourceApi.ifBlank { apiUrl }
            val d = withContext(Dispatchers.IO) { VodApi.detail(itemApi, item.vodId) }
            if (d != null) onOpenDetail(d)
        }
    }

    // 手机网页推送过来的搜索词：requestId 变化就立刻搜一次
    LaunchedEffect(requestId) {
        if (requestId > 0 && initialKeyword.isNotBlank()) {
            doSearch(initialKeyword)
        }
    }

    /*
     * 联想：输入变化时搜一轮，防抖 350ms。
     *
     * 同样必须多源 —— 只问主源时，「余罪第」这种打了一半的词主源可能一条都对不上，
     * 联想区就空了，用户会以为这部片根本没有。这里按「主源 + 其余源」取前
     * [SUGGEST_MAX_SOURCES] 个，单源 2.5 秒、整轮 3.5 秒收口：
     * 联想是每按一下键盘就跑一次的操作，不能像正式搜索那样等十几秒。
     */
    var apiSuggests by remember { mutableStateOf<List<String>>(emptyList()) }
    var suggesting by remember { mutableStateOf(false) }
    LaunchedEffect(keyword) {
        if (keyword.isBlank()) {
            apiSuggests = emptyList()
            suggesting = false
            return@LaunchedEffect
        }
        // 这个词刚搜过：直接用搜索结果当联想，省一次一模一样的请求
        searchCache[keyword.trim().lowercase()]?.let { cached ->
            apiSuggests = cached.map { it.name }.distinct().take(24)
            suggesting = false
            return@LaunchedEffect
        }
        // 先等防抖再转圈：逐字输入时前一轮协程会被取消，
        // 原来的写法每按一键都闪一次「联想中...」，看着一直在抖
        kotlinx.coroutines.delay(350)
        suggesting = true
        val all = sourceManager.getVodSources()
        val primary = apiUrl.ifBlank { all.firstOrNull()?.apiUrl.orEmpty() }
        // 主源一定在前；其余源按原顺序取够数就停，不把 20 多个源全轰一遍
        val picked = all.sortedBy { if (it.apiUrl == primary) 0 else 1 }
            .take(SUGGEST_MAX_SOURCES)
        val outcome = withContext(Dispatchers.IO) {
            searchAllSources(
                sources = picked,
                keyword = keyword,
                perSourceMs = 2_500,
                totalMs = 3_500,
                maxConcurrent = 6,
                withDetails = false,
                priorityApi = primary
            )
        }
        apiSuggests = outcome.items.map { it.name }.distinct().take(24)
        suggesting = false
    }

    /*
     * 结果一上屏就把焦点落到第一张海报。
     *
     * 以前是「delay 80ms 再 requestFocus」的一次性尝试，实测时灵时不灵：
     * 电视盒子上海报解码、网格测量的快慢差很多，80ms 里没布局完就静默失败，
     * 焦点还留在键盘上。现在改成一小段时间内反复试，拿到就停：
     * requestFocus 成功会触发第一张的 onFocusChanged，把 focusFirstPending 置 false，
     * 下一轮循环直接退出 —— 不会在后面继续抢用户手动移走的焦点。
     */
    LaunchedEffect(results, loading, focusFirstPending) {
        if (!focusFirstPending || loading || results.isEmpty()) return@LaunchedEffect
        repeat(12) { i ->
            if (!focusFirstPending) return@LaunchedEffect
            if (i > 0) kotlinx.coroutines.delay(100)
            val req = resultFocus[resultKeyOf(results[0])] ?: return@repeat
            runCatching { req.requestFocus() }
        }
        focusFirstPending = false
    }

    Box(Modifier.fillMaxSize()) {

    /*
     * ===== 搜索分两页（用户 2026-12-01 提供参考图要求）=====
     *
     * 第 1 页：关键字 + 虚拟键盘 + 历史 + 建议
     * 第 2 页：搜索结果（标题 + 站点筛选 + 海报墙），**不显示键盘**
     *
     * 判据沿用原来的：只有「输入框里的词 == 真正搜过的词」才算结果页；
     * 用户一改字就自动退回第 1 页，继续看历史和联想。
     */
    val onResultsPage = searched && keyword.trim() == searchedKeyword

    Row(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        // ===== 左侧：关键字 + 虚拟键盘（结果页整块让位给海报墙）=====
        if (!onResultsPage) {
        Column(Modifier.width(480.dp)) {
            Text(
                if (keyword.isEmpty()) "关键字..." else keyword,
                color = if (keyword.isEmpty()) TextGray else Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(14.dp))

            // 中文输入框(点了"中文"键才出现，调起系统输入法)
            if (chineseMode) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    placeholder = { Text("输入中文片名", color = Color(0xFF6B7280)) },
                    modifier = Modifier.fillMaxWidth().focusRequester(chineseFocus),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = FocusBlue,
                        unfocusedBorderColor = Color(0xFF374151)
                    )
                )
                LaunchedEffect(chineseMode) {
                    kotlinx.coroutines.delay(200)
                    try { chineseFocus.requestFocus() } catch (_: Exception) {}
                }
                Spacer(Modifier.height(10.dp))
            }

            // 功能键行
            // 宽度按键盘栅格算：6 列 × 70dp + 5 × 8dp 间距 = 460dp，
            // 功能键 4 个铺满一行 → (460 - 3×8) / 4 = 109dp
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KeyButton("退格", 109.dp) { if (keyword.isNotEmpty()) keyword = keyword.dropLast(1) }
                KeyButton("清空", 109.dp) {
                    keyword = ""
                    searched = false
                    results = emptyList()
                }
                KeyButton("中文", 109.dp) { chineseMode = !chineseMode }
                KeyButton("搜索", 109.dp) { doSearch(keyword) }
            }
            Spacer(Modifier.height(8.dp))
            // 遥控器打字太慢：扫码用手机输片名，搜到的片子直接从手机推到这台电视上。
            // 二维码只在搜索页里叠一层，退出去关键字和结果都还在。
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 3 格宽 + 1 格：346 + 8 + 109 ≈ 一行满
                KeyButton("手机搜索", 343.dp) { showPhoneQr = true }
                KeyButton("返回", 109.dp) { onBack() }
            }
            Spacer(Modifier.height(10.dp))

            /*
             * 字母 + 数字键盘。
             *
             * 原来是 7 列：26 个字母排到第 4 行只剩 V~Z 六个，
             * 数字接着挤进来，最后 9 单独吊在第 6 行最左边，
             * 右边一大片空白，遥控器往下按还容易「按丢」。
             *
             * 现在改成 6 列 × 6 行 = 36 格，26 字母 + 10 数字刚好铺满，
             * 每一行都是满的，行末不会出现孤零零的键。
             */
            val keys: List<String> = ('A'..'Z').map { it.toString() } + (0..9).map { it.toString() }
            val keyWidth = 70.dp
            keys.chunked(6).forEach { rowKeys ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowKeys.forEach { k ->
                        KeyButton(k, keyWidth) { keyword = keyword + k }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        }  // end if (!onResultsPage)

        Spacer(Modifier.width(24.dp))

        // ===== 右侧：结果 / 历史 + 热搜 + 联想 =====
        Column(Modifier.weight(1f).fillMaxHeight()) {
            // 只有「这个词的结果确实在显示」才算结果页；改了字就回到历史 + 建议
            if (searched && keyword.trim() == searchedKeyword) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "「${searchedKeyword}」的搜索结果",
                        color = IosText, fontSize = 26.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(14.dp))
                    if (spiderSiteCount > 0) {
                        /*
                         * 搜索结果**只走 TVBox 站**（用户 2026-12-01）。
                         *
                         * 原来有两个页签（采集源 / TVBox），采集源那份还要单独发一轮
                         * 十几个接口的并发请求。用户明确要求搜索和详情统一走 TVBox，
                         * 所以这里只显示 TVBox 的站点数，不再给采集源入口。
                         *
                         * 没有 TVBox 站时（`spiderSiteCount == 0`）才退回采集源，
                         * 免得一些还没配订阅的用户搜出空白页。
                         */
                        TvChip(
                            "TVBox ${spiderGroups.count { it.hasResult }} 个站",
                            selected = true
                        ) {}
                    } else {
                        Text("共 ${results.size} 条", color = TextGray, fontSize = 15.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    TvChip("清除结果") {
                        searched = false
                        results = emptyList()
                        spiderGroups = emptyList()
                    }
                }
                /*
                 * ===== 站点筛选标签（参考图里的「全部 / DT盘·4K / 爱美剧·4K / …」）=====
                 *
                 * 只列**确实有结果的站**，空结果的站不占位置。
                 * 「全部」在最前面，点一下取消筛选。
                 */
                if (spiderSiteCount > 0) {
                    Spacer(Modifier.height(10.dp))
                    /*
                     * 站点切换（用户 2026-12-01：一页只显示一个站）。
                     *
                     * 去掉了「全部」—— 全部意味着把所有站的海报混在一屏，
                     * 正是用户说的「一排一个站点、看不出属于谁」。
                     * 现在默认停在第一个有结果的站，点左右切换。
                     *
                     * 名字用 `displayName`（配置里的原始站名，带中文和 emoji），
                     * 不要用 `key`（那是 `amj4k` 这种内部 id）。
                     */
                    val activeApi = siteFilter.ifBlank {
                        spiderGroups.firstOrNull { it.hasResult }?.site?.api.orEmpty()
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        spiderGroups.filter { it.hasResult }.forEach { g ->
                            TvChip(
                                "${g.site.displayName.ifBlank { g.site.key }} · ${g.items.size}",
                                selected = activeApi == g.site.api
                            ) { siteFilter = g.site.api }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                if (spiderSiteCount > 0) {
                    SpiderGroupedResults(
                        groups = listOfNotNull(
                            spiderGroups.filter { it.hasResult }
                                .firstOrNull { it.site.api == siteFilter }
                                ?: spiderGroups.firstOrNull { it.hasResult }
                        ),
                        loading = spiderLoading,
                        onOpen = onOpenSpider
                    )
                } else if (loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("搜索中...", color = TextGray, fontSize = 16.sp)
                    }
                } else if (results.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("没有可用的 TVBox 站点，去订阅页刷新一次", color = TextGray, fontSize = 16.sp)
                    }
                } else {
                    /*
                     * 列数自己算，不用 GridCells.Adaptive。
                     *
                     * 上面 handleResultKey 要按「行 = index ± 列数」算目标格子，
                     * 而 Adaptive 的列数是 LazyGrid 内部决定的，外面读不到；
                     * 这里用 BoxWithConstraints 按实际宽度算出来存进 resultColumns，
                     * 布局和按键用同一个数字，不会各说各话。
                     */
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val gap = 14.dp
                        val minCell = 132.dp
                        val cols = ((maxWidth + gap) / (minCell + gap)).toInt().coerceAtLeast(1)
                        if (cols != resultColumns) resultColumns = cols
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(cols),
                            state = resultGridState,
                            modifier = Modifier
                                .fillMaxSize()
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (ev.key) {
                                        Key.DirectionUp, Key.DirectionDown,
                                        Key.DirectionLeft, Key.DirectionRight -> {
                                            // 用户已经自己按方向键了，就别再自动抢光标
                                            focusFirstPending = false
                                            handleResultKey(ev.key)
                                        }
                                        else -> false
                                    }
                                },
                            contentPadding = PaddingValues(bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            // 必须给稳定 key：向上滚动会往前面插新格子，
                            // 没有 key 时焦点按 index 记忆，一插就错位到别的列。
                            // key 用「源 + vodId」：多源结果里 vodId 会撞车
                            gridItemsIndexed(results, key = { _, item -> resultKeyOf(item) }) { _, item ->
                                PosterCard(
                                    item,
                                    modifier = Modifier
                                        .focusRequester(
                                            resultFocus.getOrPut(resultKeyOf(item)) { FocusRequester() }
                                        )
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                focusedVodId = resultKeyOf(item)
                                                focusFirstPending = false
                                            }
                                        },
                                    adaptive = true
                                ) { openDetail(item) }
                            }
                        }
                    }
                }
            } else {
                // 历史
                if (history.isNotEmpty()) {
                    Text("历史", color = IosText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        history.forEach { h ->
                            TvChip(h) { doSearch(h) }
                        }
                    }
                    Spacer(Modifier.height(22.dp))
                }

                // 热搜 / 联想
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (keyword.isBlank()) "热搜" else "建议",
                        color = IosText, fontSize = 22.sp, fontWeight = FontWeight.Bold
                    )
                    if (keyword.isBlank()) {
                        Spacer(Modifier.width(14.dp))
                        // 池子里翻页，不发请求，点了立刻见效
                        TvChip("换一批") {
                            hotPage += 1
                            hotLoading = false
                        }
                        if (hotLoading) {
                            Spacer(Modifier.width(12.dp))
                            Text("更新中...", color = TextGray, fontSize = 14.sp)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (suggesting) {
                    Text("联想中...", color = TextGray, fontSize = 15.sp)
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val list = if (keyword.isBlank()) hotShown else apiSuggests
                        if (list.isEmpty()) {
                            Text(
                                if (keyword.isBlank())
                                    (if (hotLoading) "热搜加载中..." else "暂无")
                                else "没有匹配的影片，可直接点搜索",
                                color = TextGray, fontSize = 15.sp
                            )
                        } else {
                            list.forEach { w ->
                                TvChip(w) { doSearch(w) }
                            }
                        }
                    }
                }
            }
        }
    }
    // 手机搜索：整页二维码盖住搜索页。放在这一层而不是走全屏推送页，
    // 是为了让搜索页留在组合树里 —— 关掉二维码后关键字、搜索结果、滚动位置全都还在。
    if (showPhoneQr) {
        BackHandler { showPhoneQr = false }
        Box(
            Modifier.fillMaxSize().background(Color(0xFA0A0F17))
        ) {
            PushPanel(sourceManager) { showPhoneQr = false }
        }
    }
    }
}

// ==================== 播放历史页 ====================

@Composable
fun HistoryScreen(
    historyManager: HistoryManager,
    onPlayHistory: (PlayHistory) -> Unit,
    onBack: () -> Unit
) {
    var items by remember { mutableStateOf(historyManager.list()) }

    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("播放历史", color = IosText, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.width(12.dp))
            Text("${items.size}/10", color = TextGray, fontSize = 15.sp)
            Spacer(Modifier.weight(1f))
            TvChip("清空历史") {
                historyManager.clear()
                items = emptyList()
            }
            Spacer(Modifier.width(10.dp))
            TvChip("返回") { onBack() }
        }
        Spacer(Modifier.height(16.dp))

        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无播放历史，去播放一部影片吧", color = TextGray, fontSize = 16.sp)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(items) { h ->
                    HistoryRow(h) { onPlayHistory(h) }
                }
            }
        }
    }
}

@Composable
fun HistoryRow(h: PlayHistory, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(RoundedCornerShape(18.dp))
            .background(if (focused) Color(0x1FFFFFFF) else IosGlass)
            .then(
                if (focused) Modifier.border(2.5.dp, Color.White, RoundedCornerShape(18.dp))
                else Modifier.border(1.dp, IosHairline, RoundedCornerShape(18.dp))
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = h.pic,
            contentDescription = h.name,
            modifier = Modifier
                .width(68.dp)
                .height(92.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(IosCardHi),
            contentScale = ContentScale.Crop
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                h.name,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            val progress = if (h.durationMs > 0) {
                "${h.episodeName}  看到 ${formatTime(h.positionMs)} / ${formatTime(h.durationMs)}"
            } else {
                "${h.episodeName}  看到 ${formatTime(h.positionMs)}"
            }
            Text(progress, color = TextGray, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(16.dp))
        Text(
            "继续播放",
            color = if (focused) Color.White else Color(0xFF60A5FA),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

// ==================== 退出确认弹窗 ====================

/** 按返回键不再直接杀应用，先问一句 */
@Composable
fun ExitConfirmDialog(onCancel: () -> Unit, onConfirm: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(150)
        runCatching { cancelFocus.requestFocus() }
    }
    Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier
                .width(440.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xFF141A26))
                .border(1.dp, IosHairline, RoundedCornerShape(26.dp))
                .padding(horizontal = 30.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("退出 WBOX？", color = IosText, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text("退出后将停止当前播放", color = IosTextDim, fontSize = 14.sp)
            Spacer(Modifier.height(26.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                DialogAction("取消", cancelFocus, onCancel)
                DialogAction("退出", null, onConfirm)
            }
        }
    }
}

@Composable
private fun DialogAction(text: String, requester: FocusRequester?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(IosShapePill)
            .background(if (focused) Color.White else Color(0x1FFFFFFF))
            .clickable { onClick() }
            .padding(horizontal = 38.dp, vertical = 13.dp)
    ) {
        Text(
            text,
            color = if (focused) Color(0xFF0B0F16) else IosText,
            fontSize = 17.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

/** VIP 密码框要干哪件事 */
enum class VipIntent { ENABLE, UPDATE }

/**
 * 电视端 VIP 密码弹窗 —— 对齐手机端 `PhoneMine.VipPwdDialog`。
 *
 * 手机端是「我的 → VIP 订阅这一行 → 点按钮弹框 → 输密码 → 启用」，
 * 电视端原来把这块塞在 TVBox 订阅页里做成了页内展开，用户反馈位置不对。
 * 现在改成同样的弹窗形态：任何二级页都不进，只在当前页浮一层。
 *
 * 校验、加订阅、拉源全在 IO 线程；成功后 `onDone` 把结果文案带回去。
 * 注意 `refreshAll(includeVip = true)` —— 默认刷新会跳过 VIP，
 * 不传 true 就会出现「启用了但一个站都没有」。
 */
@Composable
fun TvVipPwdDialog(
    intent: VipIntent,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var pwd by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pwdFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(200)
        runCatching { pwdFocus.requestFocus() }
    }

    /**
     * 校验密码 → 加订阅 → 拉源。
     *
     * 抽成普通函数而不是写在 `DialogAction {}` 的 lambda 里：
     * lambda 参数不是 inline，里面不能用裸 `return` 早退，校验分支写起来很难看。
     */
    fun submitVip() {
        val input = pwd.trim()
        if (input.isBlank()) {
            err = "请输入密码"
            return
        }
        busy = true
        err = ""
        scope.launch {
            val kind = withContext(Dispatchers.IO) { VipSub.verify(ctx, input) }
            if (kind == null) {
                busy = false
                err = VipSub.lastError.ifBlank { "密码不对" }
                return@launch
            }
            /*
             * ===== 先落启用状态，再去拉源（用户 2026-11-30 反馈，与手机端一致）=====
             *
             * 原来 `resolveUrl()` 拉不到地址就 return，`activate()` 永远不执行 ——
             * 密码对了但本地没记下「已启用」，界面一直显示「开启」。
             */
            withContext(Dispatchers.IO) { VipSub.activate(ctx, kind) }
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val u = VipSub.resolveUrl(force = true) ?: return@runCatching null
                    /*
                     * VIP 现在有**两条**订阅（点播 + 体育），统一由 ensureSubs 补齐。
                     * 这里不再只加点播那一条 —— 否则体育要等进体育页时才偷偷补，
                     * 用户在订阅页看不到自己启用了什么（用户 2026-12-01 要求拆开显示）。
                     */
                    VipSub.ensureSubs(ctx)
                    SpiderSubs.list(ctx)
                        .filter { VipSub.matchesVip(it.url, it.name) }
                        .forEach { SpiderSubs.setEnabled(ctx, it.id, true) }
                    SpiderSubs.refreshAll(ctx, includeVip = true)
                }.getOrNull()
            }
            busy = false
            if (r == null) {
                err = "已启用，但暂时拉不到源（网络问题），稍后点「更新」重试"
                return@launch
            }
            val n = SpiderSites.list(ctx).size
            /*
             * 启用成功要把「30 天后过期」说清楚（用户 2026-11-27 要求，与手机端一致）。
             * 长期有效的那条路就明说长期，其余报剩余天数。
             */
            val validNote =
                if (VipSub.isPermanent(ctx)) "，长期有效"
                else "，将在 ${VipSub.remainingDays(ctx)} 天后过期"
            onDone(
                if (n > 0) "VIP 源已就绪：$n 个站$validNote"
                else "没取到站：${r.message.ifBlank { "检查网络后重试" }}"
            )
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier
                .width(520.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xFF141A26))
                .border(1.dp, IosHairline, RoundedCornerShape(26.dp))
                .padding(horizontal = 30.dp, vertical = 26.dp)
        ) {
            Text(
                if (intent == VipIntent.UPDATE) "更新 VIP 订阅" else "启用 VIP 订阅",
                color = IosText, fontSize = 21.sp, fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (intent == VipIntent.UPDATE) "输入密码后会重新拉取最新源，有效期重新计算。"
                else "请前往公众号获取密码后启用，启用后可访问全部 VIP 源。",
                color = IosTextDim, fontSize = 13.sp, lineHeight = 19.sp
            )
            Spacer(Modifier.height(6.dp))
            // 提前讲清 30 天倒计时，别等订阅被自动删了才发现（用户 2026-11-27 要求）
            Text(
                "启用后 30 天到期，到期后订阅与站点会自动移除。",
                color = IosTextFaint, fontSize = 12.sp, lineHeight = 18.sp
            )
            Spacer(Modifier.height(18.dp))
            // 电视盒子多半没输入法：允许遥控器 OK 唤出，也可以手机在同页扫码推送
            TvInput(
                value = pwd,
                onValueChange = { pwd = it; err = "" },
                placeholder = "请输入密码",
                modifier = Modifier.fillMaxWidth()
            )
            if (err.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(err, color = Color(0xFFFF6B6B), fontSize = 13.sp)
            }
            Spacer(Modifier.height(22.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DialogAction("取消", null) { if (!busy) onDismiss() }
                DialogAction(if (busy) "处理中…" else "确定", null) {
                    // 实际逻辑抽到 submitVip()（普通函数里才能用裸 return 早退）
                    if (!busy) submitVip()
                }
            }
        }
    }
}

// ==================== 直播源选择弹窗 ====================
/** 从 m3u 地址里取个能看懂的名字：优先主机名，取不到就用原串 */
private fun liveSourceName(url: String): String {
    if (url.isBlank()) return "未选择"
    val host = url.substringAfter("://", url).substringBefore('/').substringBefore(':')
    return host.ifBlank { url.take(20) }
}

/**
 * 直播源选择弹窗：选哪一份就只加载哪一份的频道列表。
 * 遥控器上下移动、OK 确认、返回键关闭；当前正在用的源带蓝色边框和「使用中」标记。
 */
@Composable
fun LiveSourcePickerDialog(
    sources: List<String>,
    activeUrl: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(150)
        runCatching { firstFocus.requestFocus() }
    }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 620.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1A2131))
                .padding(horizontal = 24.dp, vertical = 20.dp)
        ) {
            Text("选择直播源", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                if (sources.isEmpty()) "还没有直播源，请到「设置」里添加 m3u 地址"
                else "共 ${sources.size} 个，选中后只加载这一个源的频道",
                color = Color(0xFF9AA8BD), fontSize = 13.sp
            )
            Spacer(Modifier.height(14.dp))
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sources.forEachIndexed { i, url ->
                    LiveSourceRow(
                        index = i + 1,
                        name = liveSourceName(url),
                        url = url,
                        active = url == activeUrl,
                        requester = if (i == 0) firstFocus else null
                    ) { onPick(url) }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DialogAction("关闭", null, onDismiss)
            }
        }
    }
}

@Composable
private fun LiveSourceRow(
    index: Int,
    name: String,
    url: String,
    active: Boolean,
    requester: FocusRequester?,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(if (focused) FocusGlow else Color(0x1FFFFFFF), shape)
            .then(if (active) Modifier.border(2.dp, FocusBlue, shape) else Modifier)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$index", color = if (focused) Color.White else Color(0xFF6B7280), fontSize = 13.sp)
            Spacer(Modifier.width(12.dp))
            Text(
                name,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = if (focused || active) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (active) {
                Spacer(Modifier.width(10.dp))
                Text("使用中", color = Color(0xFF93C5FD), fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            url,
            color = Color(0xFF7C8AA0),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 顶栏的反馈入口（圆形图标按钮，遥控器可聚焦） */
@Composable
fun FeedbackButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (focused) Color.White else IosGlass)
            .border(
                width = 1.dp,
                color = if (focused) Color.White else Color(0xFF2B394F),
                shape = CircleShape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.Feedback,
            contentDescription = "反馈",
            tint = if (focused) Color.White else Color(0xFFB8C4D9),
            modifier = Modifier.size(18.dp)
        )
    }
}

/** 反馈弹窗：放微信公众号二维码，扫码关注后可以留言 */
@Composable
fun FeedbackDialog(onClose: () -> Unit) {
    BackHandler { onClose() }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141A26))
                .padding(horizontal = 30.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("反馈与交流", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("微信扫码关注「W.技术站」", color = TextGray, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)
            ) {
                Image(
                    painter = androidx.compose.ui.res.painterResource(
                        id = com.libretv.tv.R.drawable.wechat_qr
                    ),
                    contentDescription = "微信公众号二维码",
                    modifier = Modifier.size(240.dp)
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "用不惯、有问题、或者想加点什么功能，\n直接在公众号里留言就行",
                color = Color(0xFF6B7280), fontSize = 12.sp,
                textAlign = TextAlign.Center, lineHeight = 19.sp
            )
            Spacer(Modifier.height(18.dp))
            TvChip("关闭") { onClose() }
        }
    }
}

/**
 * 台标预热：把一批频道的台标拉进 Coil 缓存，顺手记下「这个台哪条镜像能用」。
 *
 * 一次只发 4 个：OkHttp 对同一个域名只放 5 个并发，一次全塞进去只会把
 * 屏幕上真正要显示的那几个请求排到两百个预热请求后面（以前台标要等一分钟才出来）。
 *
 * 列表页和播放页共用这一份 —— 开机自启是直接进播放页的，频道列表根本没被画过，
 * 也就没人预热台标，所以播放页必须自己也来一遍。
 */
private suspend fun prefetchLogos(
    ctx: android.content.Context,
    extras: LiveExtras,
    names: List<String>
) {
    if (names.isEmpty()) return
    // 体育页在抢带宽嗅探线路时，台标这类「锦上添花」的活先让路（用户 2026-11-28 要求）
    if (com.libretv.tv.data.BgGate.skip()) return
    LogoMemory.attach(ctx)
    val loader = LogoLoader.of(ctx)
    for (batch in names.chunked(4)) {
        coroutineScope {
            batch.map { name ->
                async(Dispatchers.IO) {
                    val urls = extras.logoUrls(name)
                    if (urls.isEmpty()) return@async
                    // 跳过已经被判死的域名，按顺序试最多 3 条候选：
                    // 以前这里只取第一条，自建库没收录的台（第一个地址 404）
                    // 就再也不会去试官方库那条 —— 用户看到的就是「台标加载不出来」。
                    val candidates = HostHealth.order(urls).take(3)
                    for (url in candidates) {
                        val req = coil.request.ImageRequest.Builder(ctx)
                            .data(url)
                            .memoryCacheKey(url)
                            .diskCacheKey(url)
                            // 和 ChannelLogo 里请求的尺寸保持一致，否则两边解出来的位图不一样，
                            // 预热等于白做：列表一滚还是当场解码
                            .size(LOGO_DECODE_PX)
                            .build()
                        val res = runCatching { loader.execute(req) }.getOrNull()
                        if (res is coil.request.SuccessResult) {
                            // key 跟 ChannelLogo 里用的是同一个（候选列表的第一条）
                            LogoMemory.put(urls.firstOrNull().orEmpty(), url)
                            // 顺手把解好的位图留在内存：列表第一次画的时候就不用等解码
                            LogoBitmaps.put(
                                url,
                                (res.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                            )
                            HostHealth.markOk(url)
                            break
                        } else {
                            // 区分「这张图不存在」和「这个镜像连不上」：
                            // 前者记进 deadLogoUrls 少跑一趟，后者交给 HostHealth 排后
                            val th = (res as? coil.request.ErrorResult)?.throwable
                            if (th != null && isHostLevelFailure(th)) HostHealth.markFail(url)
                            else deadLogoUrls.add(url)
                        }
                    }
                }
            }.forEach { it.await() }
        }
        // 批间歇一下，把连接让给前台正在滚动的列表
        kotlinx.coroutines.delay(20)
    }
}

/** 台标统一按这个像素尺寸解码：列表格子和播放页都够用，缓存 key 也才对得上 */
private const val LOGO_DECODE_PX = 96

/**
 * 点播首页预热缓存（进程内）。
 *
 * 开机自启、或者「启动页面」设成直播时，点播页从头到尾没被组合过：
 * 用户按返回回首页的那一刻，它才第一次去拉分类和片单，那几秒空屏就是「黑屏」。
 * 所以在启动时后台先把首页拉好放这儿，VodTab 首次进入直接取用，立刻有片可看。
 */
private object HomePrefetch {
    @Volatile
    var api: String = ""

    @Volatile
    var categories: List<VodCategory> = emptyList()

    @Volatile
    var recommend: List<VodItem> = emptyList()

    @Volatile
    var savedAt: Long = 0L

    fun save(api: String, cats: List<VodCategory>, rec: List<VodItem>) {
        this.api = api
        categories = cats
        recommend = rec
        savedAt = System.currentTimeMillis()
        // 顺手落盘：这次预热的数据下次冷启动就是「秒开」的那一份
        HomeCache.save(api, cats, rec)
    }

    /** 取一份还能用的预热结果；超过 10 分钟就当过期，让 VodTab 自己重拉 */
    fun use(): Triple<String, List<VodCategory>, List<VodItem>>? {
        if (api.isBlank() || recommend.isEmpty()) return null
        if (System.currentTimeMillis() - savedAt > 10 * 60_000L) return null
        return Triple(api, categories, recommend)
    }
}

/**
 * 台标地址记忆：某个台第一次试出能用的镜像后记下来。
 *
 * 列表滚出屏幕再滚回来、退出直播再进列表，都直接用这个地址，
 * 不再从第一个镜像重新排队。**而且会写进 SharedPreferences**：
 * 下次开机（开机自启直接进直播那种）也直接走记下的那条镜像，
 * 不用再从头把三条模板挨个试一遍 —— 开机时网络还没起来，那一轮试下来
 * 台标就一直是空的。
 *
 * 换了台标模板时 [clear]，旧地址全部作废。
 */
private object LogoMemory {
    private val good = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile
    private var app: android.content.Context? = null
    @Volatile
    private var loaded = false

    /** 尽早挂上 applicationContext：后面的读写才能落盘 */
    fun attach(ctx: android.content.Context) {
        if (app == null) app = ctx.applicationContext
        load()
    }

    private fun load() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val p = app?.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
            runCatching {
                p?.all?.forEach { (k, v) -> if (v is String && v.isNotEmpty()) good[k] = v }
            }
            loaded = true
        }
    }

    fun get(key: String): String? {
        load()
        return good[key]
    }

    fun put(key: String, url: String) {
        load()
        if (key.isBlank() || url.isBlank()) return
        if (good.put(key, url) == url) return
        val c = app ?: return
        // 用 commit + 单线程串行：apply() 是异步排队写盘，机顶盒「关机再开」那种
        // 直接断电的重启会把它丢掉，表现就是每次开机台标记忆全空、又要从头试一遍镜像。
        io.execute {
            runCatching {
                c.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .edit()?.putString(key, url)?.commit()
            }
        }
    }

    /** 换了模板，之前记下的「哪个地址能用」就全废了，一起清掉 */
    fun clear() {
        good.clear()
        loaded = true
        val c = app ?: return
        io.execute {
            runCatching {
                c.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE)
                    .edit()?.clear()?.commit()
            }
        }
    }

    /** 串行落盘线程：几百个台同一时刻进来也只排队写，不抢锁 */
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "logo-mem-write").apply { priority = Thread.MIN_PRIORITY }
    }

    private const val PREF = "libretv_logo_mem"
}

/**
 * 台标位图内存缓存。
 *
 * 磁盘缓存只省掉网络，退出播放回到列表时每个台标还得走一遍「读文件 → 解码 → 首帧绘制」。
 * 一屏几十个格子一起重来，屏幕上就是一片灰格子一张张慢慢填 —— 用户看到的就是
 * 「台标变灰又重新加载」。这里把解好的位图留在进程内存（24MB 上限，够存几千张 96px 台标），
 * 回来第一帧直接画，不再闪。
 */
private object LogoBitmaps {
    private val lru = object : android.util.LruCache<String, android.graphics.Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.byteCount
    }

    fun get(url: String?): android.graphics.Bitmap? =
        if (url.isNullOrEmpty()) null else runCatching { lru.get(url) }.getOrNull()

    fun put(url: String?, bmp: android.graphics.Bitmap?) {
        if (url.isNullOrEmpty() || bmp == null) return
        runCatching { lru.put(url, bmp) }
    }

    fun clear() = runCatching { lru.evictAll() }
}

/**
 * 台标专用图片加载器。
 *
 * 全局 ImageLoader 走的是 OkHttp 默认超时（连接 10 秒、读取 10 秒），海报大图需要这么长，
 * 但台标只有十几 KB，一条镜像挂掉时干等 10 秒才轮到下一条 —— 三条模板就是 30 秒，
 * 电视上早就换台了。这里给台标一套短超时：3 秒连不上就当它断了，立刻换下一条。
 */
private object LogoLoader {
    @Volatile
    private var built: coil.ImageLoader? = null

    /** 测速用：只发一个 HEAD/GET 看通不通，不解析图片 */
    private val probeClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    fun probe(url: String): Boolean = runCatching {
        probeClient.newCall(okhttp3.Request.Builder().url(url).build())
            .execute()
            .use { it.isSuccessful }
    }.getOrDefault(false)

    fun of(context: android.content.Context): coil.ImageLoader {
        built?.let { return it }
        return synchronized(this) {
            built ?: coil.ImageLoader.Builder(context.applicationContext)
                .callFactory(
                    okhttp3.OkHttpClient.Builder()
                        .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                        .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                        .build()
                )
                /*
                 * 台标图的磁盘缓存必须放 filesDir，不能用 Coil 默认的 cacheDir。
                 *
                 * 默认位置是 data/data/<pkg>/cache/image_cache —— 系统中「清理缓存」、
                 * 存储空间紧张时的自动清理、以及不少机顶盒重启时的一次性清扫都会把它整目录删掉。
                 * 于是每次重启机顶盒，几百个台标又得从头下一遍；而在 App 内重启进程时
                 * cacheDir 还在，看起来就「能缓存住」。之前排查半天以为是 SharedPreferences 没落盘，
                 * 其实映射一直在，丢的是图片本体。
                 *
                 * filesDir 只有卸载/清数据才会动，40MB 上限 + LRU 淘汰，够存几千张台标。
                 */
                .diskCache(
                    coil.disk.DiskCache.Builder()
                        .directory(java.io.File(context.applicationContext.filesDir, "logo_img"))
                        // 40MB 在 1400 个台的源上会互相挤：LRU 把先看过的台标淘汰掉，
                        // 第二遍再看又得重新下。96MB 足够把几千张全放下。
                        .maxSizeBytes(96L * 1024 * 1024)
                        .build()
                )
                .build()
                .also { built = it }
        }
    }
}

/**
 * 进程内「这张图确定没有」的地址表。
 *
 * 台标库按台名存图，源里写的是呼号（CQTV新闻）而库里是官方名（重庆新闻），
 * 一次前缀试错就要跑 2~4 个 404。404 本身很快，但每行列表都在重试就肉眼可见地卡；
 * 更麻烦的是它会被当成「镜像挂了」。记下来当场不再试，重启 App 自动清空。
 */
private val deadLogoUrls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/**
 * 这次失败是不是「域名挂了」。
 *
 * 4xx 是这一张图的问题（不存在 / 被拦），5xx 和连接层异常才说明域名不稳。
 * Coil 把 HTTP 错误包成 coil.fetch.HttpException，要顺着 cause 链找。
 */
private fun isHostLevelFailure(t: Throwable?): Boolean {
    var e = t
    var depth = 0
    while (e != null && depth++ < 6) {
        if (e is coil.network.HttpException) return e.response.code >= 500
        e = e.cause
    }
    return true
}

/**
 * 镜像健康度。
 *
 * 某条镜像整站挂掉时，不能让每个台都去踩一次超时 —— 连着失败两次就先把它吊起 10 分钟，
 * 这期间所有台直接跳过它，只试还活着的。成功一次立刻恢复。
 */
private object HostHealth {
    private const val BAN_MS = 10 * 60 * 1000L
    private val fails = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val bannedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun hostOf(url: String): String =
        runCatching { android.net.Uri.parse(url).host.orEmpty() }.getOrDefault("")

    fun isBanned(url: String): Boolean {
        val h = hostOf(url)
        if (h.isEmpty()) return false
        val until = bannedUntil[h] ?: return false
        if (until <= System.currentTimeMillis()) {
            bannedUntil.remove(h)
            fails.remove(h)
            return false
        }
        return true
    }

    fun markFail(url: String) {
        val h = hostOf(url)
        if (h.isEmpty()) return
        val n = (fails[h] ?: 0) + 1
        fails[h] = n
        if (n >= 2) bannedUntil[h] = System.currentTimeMillis() + BAN_MS
    }

    fun markOk(url: String) {
        val h = hostOf(url)
        if (h.isEmpty()) return
        fails.remove(h)
        bannedUntil.remove(h)
    }

    /**
     * 原谅一个域名：清掉失败记录，让它重新参与排队。
     *
     * 用在「开机那一刻整条链路还没通」这种场景 —— 那时候所有镜像都会失败一次，
     * 按原来的规则它们会被一起吊 10 分钟，台标就一直出不来。
     */
    fun forgive(url: String) {
        val h = hostOf(url)
        if (h.isEmpty()) return
        fails.remove(h)
        bannedUntil.remove(h)
    }

    /** 稳定排序：还活着的排前面，被吊起的沉到最后，同组保持原顺序 */
    fun order(urls: List<String>): List<String> = urls.sortedBy { if (isBanned(it)) 1 else 0 }

    /** 换了模板，之前积累的失败记录不再作数 */
    fun reset() {
        fails.clear()
        bannedUntil.clear()
    }
}

/**
 * 频道台标。
 *
 * 传进来的是候选地址列表：第一个取不到会自动试下一个（不同镜像），
 * 试出来的那个记在 [LogoMemory] 里（含落盘），下次这个台直接用它。
 *
 * 全挂了不会就此躺平：等几秒重来一轮。开机自启时网络往往还没起来，
 * 第一轮必然全失败，旧逻辑「全失败就不再申请」会让这块地方整个开机期间都是空的 ——
 * 用户看到的就是「播放页没台标，退出到列表才刷出来」。
 */
@Composable
fun ChannelLogo(
    urls: List<String>,
    width: Dp = 30.dp,
    height: Dp = 20.dp,
    fallback: String = ""
) {
    val key = urls.firstOrNull().orEmpty()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 台标地址表要能落盘，先把 applicationContext 挂上（只挂一次）
    remember(ctx) { LogoMemory.attach(ctx) }
    // 这个台上次已经试出能用的地址，就只加载那一个，别再从坏镜像开始排队
    val ordered = remember(key) {
        val hit = LogoMemory.get(key)
        val base = if (hit != null && hit in urls) listOf(hit) + urls.filter { it != hit } else urls
        // 整站挂掉的镜像沉到最后，别让每个台都去踩一次它的超时；
        // 已经确认「这张图不在」的地址直接不排（404 每次都白跑一趟，几行列表就卡出灰块）
        val sorted = HostHealth.order(base)
        sorted.filter { it !in deadLogoUrls }.ifEmpty { sorted }
    }
    var idx by remember(key) { mutableStateOf(0) }
    var allFailed by remember(key) { mutableStateOf(false) }
    var loaded by remember(key) { mutableStateOf(false) }
    var round by remember(key) { mutableStateOf(0) }
    val url = ordered.getOrNull(idx)
    // 内存里已经有这张图（预热过、或刚从播放页退回列表）：直接画出来，不等解码
    val cachedBmp = LogoBitmaps.get(url)

    /*
     * 全部镜像都失败时的补考。
     *
     * 开机那一刻 WiFi 可能刚连上、DNS 还没好，三条镜像一起失败属于正常现象。
     * 以前这时候就把 allFailed 定死，组件不重建就再也不会去取 —— 于是整个开机期间
     * 播放页的台标一直是空白，直到退出播放把这块组合销毁、列表页重新建一次才出来。
     * 现在隔一会儿重来一轮，最多 3 轮（2.5s / 6s / 12s），期间把人误判的域名也一并原谅。
     */
    LaunchedEffect(key, allFailed) {
        if (!allFailed || loaded || round >= 3) return@LaunchedEffect
        kotlinx.coroutines.delay(if (round == 0) 2_500L else if (round == 1) 6_000L else 12_000L)
        round++
        ordered.forEach { HostHealth.forgive(it) }
        // 记住的 404 别再试；全死光了才按 0 重来
        idx = ordered.indexOfFirst { it !in deadLogoUrls }.coerceAtLeast(0)
        allFailed = false
    }

    Box(
        Modifier
            .size(width, height)
            .clip(RoundedCornerShape(3.dp))
            .background(Color(0x14FFFFFF)),
        contentAlignment = Alignment.Center
    ) {
        // 首字先垫在底下：图还在路上时格子里不是一块空白，
        // 盒子网络慢的时候也不会整屏格子一块一块往外冒。
        if (fallback.isNotEmpty() && !loaded && cachedBmp == null) {
            Text(
                fallback.trim().take(1),
                color = Color(0xFF7C8AA3),
                fontSize = 11.sp,
                maxLines = 1
            )
        }
        if (cachedBmp != null) {
            // 内存命中：这一帧就画出来，不会出现「先灰一下再出图」
            Image(
                bitmap = cachedBmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(1.dp)
            )
        } else if (url != null && !allFailed) {
            AsyncImage(
                model = coil.request.ImageRequest.Builder(ctx)
                    .data(url)
                    // 台标几乎不变，磁盘缓存按地址长期留着。
                    // 退出直播再进列表时直接读本地，不用重新去镜像站排队。
                    .size(LOGO_DECODE_PX)
                    .memoryCacheKey(url)
                    .diskCacheKey(url)
                    .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                    .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                    .crossfade(false)
                    .build(),
                contentDescription = null,
                imageLoader = LogoLoader.of(ctx),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(1.dp),
                onSuccess = { st ->
                    // 解码结果留在进程内存，下次回到这个页面直接同步画
                    LogoBitmaps.put(url, (st.result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap)
                    loaded = true
                    LogoMemory.put(key, url)
                    HostHealth.markOk(url)
                },
                onError = { st ->
                    /*
                     * 只有「连不上」才算镜像挂了。
                     *
                     * 404 / 403 是这张图不在（台标库没这个台、中文名被 jsDelivr 拦），
                     * 域名本身活得好好的。以前一律 markFail：一个呼号名（CQTV新闻）
                     * 白跑两次就把 gh-proxy 罚 10 分钟，真正有图的那条候选也一起被跳过 ——
                     * 用户看到的是整个「重庆本地」分组都没有台标。
                     */
                    if (isHostLevelFailure(st.result.throwable)) {
                        HostHealth.markFail(url)
                    } else {
                        deadLogoUrls.add(url)
                        HostHealth.markOk(url)
                    }
                    // 换下一条：被吊起的、已经确定没有图的都直接略过
                    var next = idx + 1
                    while (next <= ordered.lastIndex &&
                        (HostHealth.isBanned(ordered[next]) || ordered[next] in deadLogoUrls)
                    ) next++
                    if (next <= ordered.lastIndex) idx = next else allFailed = true
                }
            )
        }
    }
}

/**
 * 单行滚动文字。
 * 文字比容器宽时自动来回滚动，比省略号更实用 —— 节目名经常长到看不清后面。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MarqueeText(
    text: String,
    color: Color,
    fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier = Modifier
) {
    Text(
        text,
        color = color,
        fontSize = fontSize,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
        // iterations / velocity 这两个参数在各版本间没变过，不用 delay 之类的易变参数
        modifier = modifier.basicMarquee(iterations = Int.MAX_VALUE, velocity = 40.dp)
    )
}

/** 公告等级对应的强调色：info 蓝 / warn 黄 / danger 红 */
private fun noticeColor(level: String): Color = when (level) {
    "warn" -> Color(0xFFFBBF24)
    "danger" -> Color(0xFFF87171)
    else -> Color(0xFF60A5FA)
}

/**
 * 顶部公告栏：横向滚动，多条每 8 秒轮换。
 *
 * 放在顶栏里、紧跟在品牌名右边，不额外占一行 —— TV 上垂直空间要给海报墙留着。
 * 可聚焦但不抢焦点，按 OK 打开全文。
 */
@Composable
fun AnnouncementBar(
    items: List<Announcement>,
    modifier: Modifier = Modifier,
    // 正文区的焦点：OK 打开全文
    focusRequester: FocusRequester? = null,
    // 右侧 ✕ 的焦点：OK 收起公告条，只留左边一颗小圆钮
    closeRequester: FocusRequester? = null,
    // 公告右边紧挨着的分类导航（点播页是「推荐」那颗）。
    // 只用于 →：公告和导航同一行，往右就是它。
    rightFocus: FocusRequester? = null,
    // ↓ 的落点：公告在整屏最顶上，往下应该是第二排的分类导航「当前那颗」。
    // 不接线的话默认几何搜索会去挑屏幕中间的海报，看着像「往下按能到的地方都不是它」。
    downFocus: FocusRequester? = null,
    /*
     * ← 的落点：公告左边就是品牌 logo 胶囊。
     *
     * 用户 2026-11-28 要求「公告往左按应该光标可以聚焦到 log，这样才能进隐藏界面」。
     * 不接线时 Compose 的默认几何搜索在左上角找不到落点，会乱跳到别处或原地不动。
     *
     * 只有主页（点播）会传非空值 —— logo 在非主页不可聚焦（见调用处的 topBarFocusable）。
     */
    leftFocus: FocusRequester? = null,
    onOpen: () -> Unit,
    onClose: () -> Unit
) {
    var index by remember(items) { mutableStateOf(0) }
    // 拉到新公告时从第一条重新轮播
    LaunchedEffect(items) {
        index = 0
        if (items.size <= 1) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(8000)
            index = (index + 1) % items.size
        }
    }
    val cur = items.getOrNull(index) ?: return
    /*
     * 正文和 ✕ 是两颗独立焦点。
     *
     * 以前整条只有一个焦点，✕ 只是个画上去的符号 —— 选中公告按 OK 只会打开全文，
     * 那个叉怎么按都关不掉。现在把 ✕ 做成真正可聚焦的按钮，遥控器能选中并按下它。
     */
    var bodyFocused by remember { mutableStateOf(false) }
    var closeFocused by remember { mutableStateOf(false) }
    val lit = bodyFocused || closeFocused

    Row(
        modifier
            .fillMaxWidth()
            .clip(IosShapePill)
            .background(if (lit) Color(0x24FFFFFF) else IosGlass)
            .border(
                if (lit) 2.dp else 1.dp,
                if (lit) Color.White else IosHairline,
                IosShapePill
            )
            // 右边只留 6dp：✕ 自己是个 32dp 的圆，再叠一圈内边距会把它挤成一小条
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // ===== 正文区：OK 打开全文，→ 去右边的 ✕ =====
        Row(
            Modifier
                .weight(1f)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged { bodyFocused = it.isFocused }
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        /*
                         * ← ：去左边的品牌 logo 胶囊（隐藏入口，按 OK 进体育）。
                         *
                         * 原来这里是 `Key.DirectionLeft, Key.DirectionUp -> true`，
                         * 把「左」当成「没邻居」直接吃掉 —— 用户 2026-11-28 反馈
                         * 「公告往左按应该光标可以聚焦到 log，这样才能进隐藏界面」。
                         * 现在接了 leftFocus 就走过去；没接（非主页）才继续吃掉。
                         */
                        Key.DirectionLeft -> {
                            val t = leftFocus
                            if (t == null) true else {
                                runCatching { t.requestFocus() }
                                true
                            }
                        }
                        // ↑ 是屏幕最顶，确实没有邻居
                        Key.DirectionUp -> true
                        Key.DirectionDown -> {
                            val t = downFocus
                            if (t == null) false else {
                                runCatching { t.requestFocus() }
                                true
                            }
                        }
                        Key.DirectionRight -> {
                            val t = closeRequester
                            if (t == null) false else {
                                runCatching { t.requestFocus() }
                                true
                            }
                        }
                        else -> false
                    }
                }
                .clickable { onOpen() }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 参考图左边是个小圆点状态灯，比写「公告」两个字省横向空间，
            // 颜色仍然按级别走（重要=橙红 / 普通=蓝灰），一眼能分辨轻重。
            Box(
                Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(noticeColor(cur.level))
            )
            Spacer(Modifier.width(10.dp))
            MarqueeText(
                // 重要公告的正文允许换行（弹窗里要分行看），顶栏这一行滚动必须压平
                text = cur.text.replace("\n", " "),
                color = IosTextDim,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
        }
        // ===== 右侧 ✕：独立按钮，OK 收起整条公告 =====
        Box(
            Modifier
                .size(32.dp)
                .then(if (closeRequester != null) Modifier.focusRequester(closeRequester) else Modifier)
                .onFocusChanged { closeFocused = it.isFocused }
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        // 回正文区（那边按 OK 才是「看全文」）
                        Key.DirectionLeft -> {
                            runCatching { focusRequester?.requestFocus() }
                            true
                        }
                        // 第一排上面没有东西，别让光标绕到别的行去
                        Key.DirectionUp -> true
                        // 往下和第二排/海报区接上
                        Key.DirectionDown -> {
                            val t = downFocus
                            if (t == null) false else {
                                runCatching { t.requestFocus() }
                                true
                            }
                        }
                        // 往右就是第一颗功能键（历史）
                        Key.DirectionRight -> {
                            val t = rightFocus
                            if (t == null) false else {
                                runCatching { t.requestFocus() }
                                true
                            }
                        }
                        else -> false
                    }
                }
                .clip(RoundedCornerShape(50))
                .background(if (closeFocused) Color.White else Color.Transparent)
                .clickable { onClose() },
            contentAlignment = Alignment.Center
        ) {
            Text(
                "✕",
                color = if (closeFocused) Color(0xFF0B0F16) else IosTextFaint,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/**
 * 公告收起后的圆形按钮。
 *
 * 不想看公告的人把这一行让出来，但也不至于从此找不回 —— 遥控器点它（OK）
 * 就重新展开公告条。位置固定在第二排最左，和公告条同一个起点。
 */
@Composable
fun NoticeDot(
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    // 收起状态下它就是第一排最左边那颗：↓ 去第二排分类、→ 去第一颗功能键
    downFocus: FocusRequester? = null,
    rightFocus: FocusRequester? = null,
    /*
     * ← 的落点：左边的品牌 logo 胶囊（隐藏入口）。
     * 用户 2026-11-28 要求「公告往左按能聚焦到 logo」，收起态同样适用。
     */
    leftFocus: FocusRequester? = null,
    onExpand: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            // 32dp：和分类导航的文字块一样高。原来 40dp 会把第二排整体顶高一截，
            // 连带着下面的海报往下挪。
            .size(32.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    // ← 去左边的品牌 logo（隐藏入口）；没接线（非主页）就停在原地
                    Key.DirectionLeft -> {
                        val t = leftFocus
                        if (t == null) true else { runCatching { t.requestFocus() }; true }
                    }
                    // 屏幕最顶，没有邻居
                    Key.DirectionUp -> true
                    Key.DirectionDown -> {
                        val t = downFocus
                        if (t == null) false else { runCatching { t.requestFocus() }; true }
                    }
                    Key.DirectionRight -> {
                        val t = rightFocus
                        if (t == null) false else { runCatching { t.requestFocus() }; true }
                    }
                    else -> false
                }
            }
            .clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else IosGlass)
            .border(
                if (focused) 2.dp else 1.dp,
                if (focused) Color.Transparent else IosHairline,
                RoundedCornerShape(50)
            )
            .clickable { onExpand() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "!",
            color = if (focused) Color(0xFF0B0F16) else IosBlue,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/**
 * 公告全文。
 *
 * 用全屏遮罩自己画，不套 Dialog —— TV 上 Dialog 的返回键和焦点不太好控。
 */
@Composable
fun NoticeDialog(items: List<Announcement>, onClose: () -> Unit) {
    BackHandler { onClose() }
    val okFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { okFocus.requestFocus() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            // 弹层打开时方向键一律停在这里。不拦的话焦点还在下层页面上，
            // 上下左右会在公告背后继续翻选项（返回和确认走的是另一条路，所以只有它们有效）。
            // 正文不再自己拿焦点：上下在这里直接滚，长公告照样能看完。
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        scope.launch { scroll.scrollTo((scroll.value - 80).coerceAtLeast(0)) }
                        true
                    }
                    Key.DirectionDown -> {
                        scope.launch { scroll.scrollTo((scroll.value + 80).coerceAtMost(scroll.maxValue)) }
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> true
                    Key.DirectionCenter, Key.Enter -> { onClose(); true }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        /*
         * 右侧的公众号二维码。
         *
         * 公告文件里某条写了 image 就用它；一条都没写就固定放 APK 内置的那张公众号码 ——
         * 这一列本来就是给"想关注的人"留的入口，不该因为 notice.json 没配图就空着。
         */
        val qrImage = remember(items) {
            items.firstOrNull { it.image.isNotBlank() }?.image ?: "builtin:wechat"
        }
        val panelShape = RoundedCornerShape(14.dp)
        Column(
            Modifier
                /*
                 * 宽度回到加二维码之前的 640dp。
                 * 加了右侧一列之后把整体撑到 900dp，整块面板比上一版大了一圈、
                 * 在电视上几乎顶满屏；二维码不需要那么大 —— 手机镜头隔半米就能扫，
                 * 132dp 在 4K 上也足够，所以把宽度还给正文，面板尺寸回到原样。
                 */
                .widthIn(max = 640.dp)
                .clip(panelShape)
                .background(Color(0xFF1A2131))
                .border(1.dp, IosHairline, panelShape)
                .padding(26.dp)
        ) {
            Text("公告", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // 长公告能滚：上下键由外层遮罩接管，这里不再 focusable，避免焦点离开弹层
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(max = 330.dp)
                        .verticalScroll(scroll)
                ) {
                    items.forEachIndexed { i, a ->
                        if (i > 0) Spacer(Modifier.height(14.dp))
                        Text(
                            text = "· ${a.text}",
                            color = Color(0xFFC9D4E4),
                            fontSize = 15.sp,
                            lineHeight = 23.sp
                        )
                    }
                }
                Spacer(Modifier.width(18.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // 白底 + 内边距：二维码要靠手机扫，TV 上贴着深色底容易扫不出来
                    val qrModifier = Modifier
                        .size(132.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White)
                        .padding(7.dp)
                    val builtin = builtinImageRes(qrImage)
                    if (builtin != null) {
                        // 打进 APK 的图：组合出来就在，不用等网络
                        Image(
                            painter = androidx.compose.ui.res.painterResource(id = builtin),
                            contentDescription = "公众号二维码",
                            contentScale = ContentScale.Fit,
                            modifier = qrModifier
                        )
                    } else {
                        SubcomposeAsyncImage(
                            model = qrImage,
                            contentDescription = "公众号二维码",
                            contentScale = ContentScale.Fit,
                            modifier = qrModifier,
                            loading = { Box(Modifier.fillMaxSize()) },
                            error = { Box(Modifier.fillMaxSize()) }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "公众号《W.技术站》",
                        color = IosTextDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "扫码关注",
                        color = IosTextFaint,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    "知道了",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .focusRequester(okFocus)
                        .clickable { onClose() }
                        .clip(RoundedCornerShape(6.dp))
                        .background(FocusBlue)
                        .padding(horizontal = 22.dp, vertical = 10.dp)
                )
            }
        }
    }
}

/**
 * 重要公告的宿主：没有待确认的公告就什么都不做。
 *
 * 单独包一层，是为了在 HomeScreen 的 4 个位置各挂一份 ——
 * 播放页 / 收藏页 / 历史页三个分支会提前 return，只挂在函数末尾时，
 * 启动页面设成「直播 · 上次频道」就永远弹不出来。
 */
@Composable
fun ImportantNoticeHost(items: List<Announcement>, onConfirm: () -> Unit) {
    if (items.isEmpty()) return
    ImportantNoticeDialog(items, onConfirm)
}

/**
 * 公告图如果是 APK 内置的那张，返回它的 drawable id；不是就返回 null（去拉网络）。
 *
 * 只认白名单：内置图必须是随包发布的固定资源，公告文件（远程、可改）没法凭空指向
 * 别的本地图。加新图在 [com.libretv.tv.data.BUILTIN_BY_FILE] 和这里各补一条。
 */
private fun builtinImageRes(image: String): Int? {
    if (!image.startsWith(com.libretv.tv.data.BUILTIN_IMAGE_PREFIX, true)) return null
    return when (image.substringAfter(':').trim().lowercase()) {
        "wechat" -> com.libretv.tv.R.drawable.wechat_qr
        else -> null
    }
}

/**
 * 重要公告弹窗（notice.json 里 `popup: true` 的那几条）。
 *
 * 跟 [NoticeDialog] 的区别：这个是自己弹出来的，不是用户点公告栏看全文；
 * 多条重要公告合在一个弹窗里，点一次确认全部记进账本。
 *
 * 返回键也当确认：TV 上不该有按不掉的弹窗，真卡住用户只能拔电源，
 * 那比「没看仔细」严重得多。
 */
@Composable
fun ImportantNoticeDialog(items: List<Announcement>, onConfirm: () -> Unit) {
    val okFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { runCatching { okFocus.requestFocus() } }
    BackHandler { onConfirm() }
    // 只有一条会带图（公众号二维码），多条重要公告时取第一张
    val image = remember(items) { items.firstOrNull { it.image.isNotBlank() }?.image }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xE6000000))
            // 同 NoticeDialog：四个方向键都停在弹层里，上下直接滚正文
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        scope.launch { scroll.scrollTo((scroll.value - 80).coerceAtLeast(0)) }
                        true
                    }
                    Key.DirectionDown -> {
                        scope.launch { scroll.scrollTo((scroll.value + 80).coerceAtMost(scroll.maxValue)) }
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> true
                    Key.DirectionCenter, Key.Enter -> { onConfirm(); true }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                // 同 NoticeDialog：加二维码不该把整块面板撑大，宽度固定回 680dp，
                // 二维码缩到 160dp 挪进右侧一列，正文宽度基本没少
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF1A2131))
                .border(2.dp, Color(0xFFF87171), RoundedCornerShape(16.dp))
                .padding(26.dp)
        ) {
            // 标题取第一条写了 title 的；都没写就统一叫「重要公告」
            Text(
                text = items.firstOrNull { it.title.isNotBlank() }?.title ?: "重要公告",
                color = Color(0xFFF87171),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // 长公告能滚：上下键由外层遮罩接管，这里不再 focusable
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(max = 400.dp)
                        .verticalScroll(scroll)
                ) {
                    items.forEachIndexed { i, a ->
                        if (i > 0) Spacer(Modifier.height(18.dp))
                        Text(
                            text = a.text,
                            color = when (a.level) {
                                "danger" -> Color(0xFFFCA5A5)
                                "warn" -> Color(0xFFFCD34D)
                                else -> Color(0xFFE5E7EB)
                            },
                            fontSize = 17.sp,
                            lineHeight = 28.sp
                        )
                    }
                }
                if (image != null) {
                    Spacer(Modifier.width(20.dp))
                    // 白底 + 内边距：二维码要靠手机扫，TV 上贴着深色底容易扫不出来
                    val qrModifier = Modifier
                        .size(160.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White)
                        .padding(8.dp)
                    val builtin = builtinImageRes(image)
                    if (builtin != null) {
                        // 打进 APK 的图：组合出来就在，不用等网络。
                        // 以前这张码走 GitHub 镜像拉，国内经常十几秒拉不下来，右边一直空着。
                        Image(
                            painter = androidx.compose.ui.res.painterResource(id = builtin),
                            contentDescription = "公众号二维码",
                            contentScale = ContentScale.Fit,
                            modifier = qrModifier
                        )
                    } else {
                        SubcomposeAsyncImage(
                            model = image,
                            contentDescription = "公众号二维码",
                            contentScale = ContentScale.Fit,
                            modifier = qrModifier,
                            loading = { Box(Modifier.fillMaxSize()) },
                            // 图拉不到就留空，不要让用户看到一张裂图
                            error = { Box(Modifier.fillMaxSize()) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    "我知道了",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .focusRequester(okFocus)
                        .clickable { onConfirm() }
                        .clip(RoundedCornerShape(8.dp))
                        .background(FocusBlue)
                        .padding(horizontal = 30.dp, vertical = 12.dp)
                )
            }
        }
    }
}

/**
 * 调试悬浮窗：一直挂在画面右上角，边操作边看日志。
 *
 * 跟全屏的 [DebugOverlay] 分开 —— 这个不可聚焦、不拦点击，纯粹用来看一眼，
 * 所以挂在首页 / 直播 / 搜索 / 播放页上都不影响遥控器操作。
 */
@Composable
fun DebugFloatPanel(modifier: Modifier = Modifier) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            tick++
        }
    }
    val recent = remember(tick) { DebugLog.linesSnapshot().takeLast(7) }

    Column(
        modifier
            .width(430.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xCC0A111E))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("调试日志", color = Color(0xFF4ADE80), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("设置页可关闭 / 导出", color = Color(0xFF4B5563), fontSize = 10.sp)
        }
        Spacer(Modifier.height(4.dp))
        if (recent.isEmpty()) {
            Text("暂无日志", color = Color(0xFF6B7280), fontSize = 10.sp)
        } else {
            recent.forEach { line ->
                Text(
                    text = line,
                    color = debugLineColor(line),
                    fontSize = 10.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                )
            }
        }
    }
}

/**
 * 调试浮层：设备信息 + 实时运行日志。
 *
 * 排查「播不了 / 加载慢 / 推送失败」时打开它，能看到每一次网络请求的结果和播放器报错原文，
 * 比让用户描述现象有效得多。只在 [DebugLog.enabled] 时才有数据，默认零开销。
 */
@Composable
fun DebugOverlay(onClose: () -> Unit, extraInfo: String = "") {
    BackHandler { onClose() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val density = androidx.compose.ui.platform.LocalDensity.current.density

    // 每 0.7 秒刷一次，别让日志界面自己拖慢主线程
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(700)
            tick++
        }
    }
    val lines = remember(tick) { DebugLog.linesSnapshot() }

    // 浮层一打开就把焦点抢过来，不然焦点还留在底下设置页的按钮上，
    // 遥控器按方向键是在看不见的地方乱跑
    val rootFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { rootFocus.requestFocus() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xF5070D18))
            .focusRequester(rootFocus)
            .focusable()
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("调试日志", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(12.dp))
                Text(
                    if (DebugLog.enabled) "记录中" else "未开启",
                    color = if (DebugLog.enabled) Color(0xFF4ADE80) else Color(0xFF6B7280),
                    fontSize = 12.sp
                )
                Spacer(Modifier.weight(1f))
                TvChip("清空") {
                    DebugLog.clear()
                    tick++
                }
                Spacer(Modifier.width(10.dp))
                TvChip("关闭") { onClose() }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                debugDeviceInfo(ctx, cfg.screenWidthDp, cfg.screenHeightDp, density) +
                        if (extraInfo.isNotBlank()) "\n$extraInfo" else "",
                color = Color(0xFF8B98AB), fontSize = 12.sp, lineHeight = 18.sp
            )
            // 实时性能：整机 CPU / 本进程内存 / 线程数（跟着 tick 一起刷）
            val perf = remember(tick) { runCatching { com.libretv.tv.data.PerfStats.summary() }.getOrDefault("") }
            if (perf.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(perf, color = Color(0xFF4ADE80), fontSize = 12.sp)
            }

            Spacer(Modifier.height(12.dp))
            Text(
                "运行日志 · 最近 ${lines.size} 条（最新在上）",
                color = Color(0xFF8B98AB), fontSize = 12.sp
            )
            Spacer(Modifier.height(6.dp))

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF141A26))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                if (lines.isEmpty()) {
                    Text(
                        "暂无日志。按返回键关掉浮层后，去播一个频道或刷新一下直播源，再回来看。",
                        color = Color(0xFF6B7280), fontSize = 13.sp
                    )
                } else {
                    // focusable 才能用遥控器上下键滚日志，不然列表拿不到焦点
                    LazyColumn(Modifier.fillMaxSize().focusable()) {
                        items(count = lines.size) { index ->
                            val line = lines[lines.size - 1 - index]
                            Text(
                                line,
                                color = debugLineColor(line),
                                fontSize = 12.sp,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                lineHeight = 17.sp,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text("方向键上下滚动日志 · OK 选中按钮 · 返回键关闭", color = Color(0xFF4B5563), fontSize = 11.sp)
        }
    }
}

/** 设备信息，排查问题时先看这些 */
private fun debugDeviceInfo(
    context: android.content.Context,
    widthDp: Int,
    heightDp: Int,
    density: Float
): String {
    val app = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "${info.versionName} ($code)"
    } catch (_: Exception) {
        "?"
    }
    return buildString {
        appendLine("机型：${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("系统：Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}）")
        appendLine("ABI：${android.os.Build.SUPPORTED_ABIS.joinToString(", ")}")
        appendLine("屏幕：${widthDp}×${heightDp}dp · ${density}x")
        // 判成手机/电视会整套界面都不一样，导出文件里必须有这一行
        appendLine("界面：${com.libretv.tv.cast.DeviceMode.describe(context)}")
        append("App：$app")
    }
}

/** 日志按内容着色：失败类标红，成功类标绿，其余灰白 */
private fun debugLineColor(line: String): Color = when {
    line.contains("失败") || line.contains("错误") || line.contains("Exception") -> Color(0xFFF87171)
    line.contains("播放中止") || line.contains("播放失败") -> Color(0xFFFBBF24)
    line.contains("HTTP 2") || line.contains("已更新") || line.contains("已开启") -> Color(0xFF4ADE80)
    else -> Color(0xFFCBD5E1)
}
