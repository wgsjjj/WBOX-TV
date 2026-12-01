package com.libretv.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.libretv.tv.data.spider.SpiderSite
import com.libretv.tv.data.spider.SpiderSites
import com.libretv.tv.data.spider.SpiderSub
import com.libretv.tv.data.spider.SpiderSubs
import com.libretv.tv.data.spider.VipSub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 电视端「TVBox 订阅」页。
 *
 * 这里只管**订阅地址**（那种返回 `{"sites":[...],"spider":"..."}` 的 JSON 配置），
 * 和「点播源」页的 CMS 采集站是两套东西：
 *
 * - 采集站：`https://xxx/api.php/provide/vod/`，检索走 HTTP，结果全站合并去重
 * - TVBox 订阅：一份配置里含几十个站，每个站的检索要跑 jar 里的类，结果按站分组展示
 *
 * 两者混在一个页面上，用户根本分不清该往哪个框里粘地址 —— 所以单独一页。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpiderSubsScreen(onChanged: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var subs by remember { mutableStateOf<List<SpiderSub>>(emptyList()) }
    var sites by remember { mutableStateOf<List<SpiderSite>>(emptyList()) }
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var expandSites by remember { mutableStateOf(false) }
    // 手机扫码推送面板是否展开（替代原来的「添加内置订阅」按钮）
    var showSync by remember { mutableStateOf(false) }
    /**
     * VIP 状态刷新计数。
     *
     * 启用/停止之后改它，让 VIP 那一行重新读 `remainingDays` / `isPermanent`。
     * （VIP 的「启用」在设置页，「停止」在本页，两边都要能刷新。）
     */
    var rev by remember { mutableStateOf(0) }

    fun reload() {
        subs = SpiderSubs.list(ctx)
        sites = SpiderSites.list(ctx)
    }

    LaunchedEffect(Unit) {
        // 老版本只有一份全局配置：先补成一条订阅，页面才不是空的。
        // 内部不发起网络请求，升级后第一次进来不会卡。
        withContext(Dispatchers.IO) { SpiderSubs.migrateIfNeeded(ctx) }
        reload()
    }

    fun refreshAll() {
        if (busy) return
        busy = true
        msg = "正在刷新全部订阅…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { SpiderSubs.refreshAll(ctx) }
            msg = r.message
            busy = false
            reload()
            // 订阅里的采集站已经写进「点播源」了，宿主要重读一次列表
            onChanged()
        }
    }

    fun addSub(raw: String) {
        val u = raw.trim()
        if (busy) return
        if (u.isBlank()) {
            msg = "先把订阅地址粘到上面的框里（按 OK 会弹出输入法）"
            return
        }
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            msg = "地址要以 http:// 或 https:// 开头"
            return
        }
        val added = SpiderSubs.add(ctx, u)
        url = ""
        reload()
        if (!added) {
            msg = "这条地址已经在列表里了"
            return
        }
        // 加完立刻拉一次：用户不用再自己按「刷新全部」才知道对不对
        refreshAll()
    }

    fun toggle(sub: SpiderSub) {
        SpiderSubs.setEnabled(ctx, sub.id, !sub.enabled)
        reload()
    }

    // enableVip() 已随 VIP 区块一起移走，实现在 HomeScreen 里（用户 2026-11-27 要求）

    fun remove(sub: SpiderSub) {
        SpiderSubs.remove(ctx, sub.id)
        reload()
        onChanged()
        // 删掉订阅后合并列表里还留着它的站，得刷一次才会消失。
        // 这里不自动刷（可能还有别的订阅要联网），只提示一句。
        msg = "已删除「${sub.title}」，按「刷新全部」后它的站才会从搜索里消失"
    }

    /**
     * 「添加内置订阅」已改版（用户 2026-11-27 要求）。
     *
     * 以前这个按钮直接把内置的体育订阅塞进列表 —— 用户既看不出加了什么，
     * 也没法加自己想加的。现在改成**手机扫码推送**：按钮换成「手机扫码推送」，
     * 点开 [com.libretv.tv.push.PushPanel]，手机扫电视上的二维码后在「订阅」页签里
     * 粘地址推送，长地址不用再拿遥控器一个个敲。
     *
     * 体育订阅仍然会在 VIP 激活 / 进体育页时自动补齐，不需要用户手动加。
     */

    Column(Modifier.fillMaxWidth()) {
        Text(
            "TVBox / 蜂蜜影视 订阅",
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "粘一份 TVBox 配置地址（返回 sites 数组的那种 JSON），" +
                "里面几十个站会一起加进来。可以加多条，刷新时合并去重。",
            color = IosTextFaint,
            fontSize = 12.sp,
            lineHeight = 18.sp
        )
        Spacer(Modifier.height(14.dp))

        // ===== VIP 订阅已移出本页 =====
        // 用户 2026-11-27 要求：和手机端一样放在「设置」首页顶层，
        // 一行带「更新 / 启用」两个按钮，点按钮弹密码框，不做二级页面。

        Spacer(Modifier.height(16.dp))

        // 输入行：遥控器按 OK 弹输入法；电视盒子没输入法的，用手机在这个页面上方扫码也行
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TvInput(
                value = url,
                onValueChange = { url = it },
                placeholder = "https://…/xxx.json",
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            TvChip(if (busy) "处理中…" else "添加", enabled = !busy) { addSub(url) }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 「添加内置订阅」→「手机扫码推送」（用户 2026-11-27 要求）
            TvChip("手机扫码推送", enabled = !busy) { showSync = !showSync }
            TvChip("刷新全部", enabled = !busy) { refreshAll() }
            if (msg.isNotBlank()) {
                Text(
                    msg,
                    color = if (msg.contains("失败") || msg.contains("没拉到")) Color(0xFFFFB020)
                    else IosTextDim,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // ===== 手机扫码推送面板（点「手机扫码推送」展开）=====
        if (showSync) {
            Spacer(Modifier.height(14.dp))
            SubsQrBox()
        }

        Spacer(Modifier.height(16.dp))

        if (subs.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0x14FFFFFF), RoundedCornerShape(14.dp))
                    .padding(18.dp)
            ) {
                Text(
                    "还没有订阅。点「手机扫码推送」，用手机扫电视上的二维码，" +
                        "在「订阅」页里粘地址推送即可；也可以直接把地址粘到上面的框里再按「添加」。",
                    color = IosTextFaint,
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            }
        } else {
            /*
             * ===== VIP 订阅单独一块（用户 2026-11-28 要求）=====
             *
             * 「停止」从设置页挪到这里：设置页那一行现在是整行可点弹密码框，
             * 放不下第二个动作；而订阅页本来就在管「有哪些订阅」，放这儿最顺。
             *
             * **地址一律不显示** —— 只给名字和状态，`VipSub.masked` 也不吐真地址。
             */
            val vipSub = remember(rev) {
                runCatching { SpiderSubs.findVip(ctx) }
                    .getOrNull()
            }
            if (vipSub != null) {
                val vipDays = remember(rev) { VipSub.remainingDays(ctx) }
                val vipPermanent = remember(rev) { VipSub.isPermanent(ctx) }
                VipRow(
                    enabled = vipSub.enabled,
                    subtitle = when {
                        vipPermanent -> "已启用 · 长期有效"
                        vipDays > 0 -> "剩余 $vipDays 天"
                        else -> "已到期"
                    },
                    busy = busy,
                    onStop = {
                        if (!busy) {
                            busy = true
                            msg = "正在停止 VIP 订阅…"
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        SpiderSubs.remove(ctx, vipSub.id)
                                        VipSub.deactivate(ctx)
                                    }
                                }
                                busy = false
                                rev++
                                reload()
                                onChanged()
                                msg = "已停止 VIP 订阅，它的站已移除"
                            }
                        }
                    }
                )
                Spacer(Modifier.height(10.dp))
            }
            /*
             * 体育订阅**不列出来**（用户 2026-11-27 要求隐藏）。
             * 它是内置的，由 VIP 激活 / 进体育页时自动补齐，用户不需要管理它。
             * 数据仍在订阅表里，体育页照常能读到。
             */
            subs.filterNot { it.isSports || VipSub.matchesVip(it.url, it.name) }.forEach { sub ->
                SubRow(
                    sub = sub,
                    liveCount = SpiderSubs.siteCountIn(ctx, sub.id),
                    onToggle = { toggle(sub) },
                    onRemove = { remove(sub) }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "当前可搜站点 ${sites.count { it.searchable }} / 共 ${sites.size} 个" +
                    subs.filter { it.enabled }.sumOf { it.cmsSites.size }
                        .let { if (it > 0) " · 采集站 $it 个" else "" },
                color = IosTextDim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            TvChip(if (expandSites) "收起站点" else "查看站点") { expandSites = !expandSites }
        }

        if (expandSites) {
            Spacer(Modifier.height(10.dp))
            if (sites.isEmpty()) {
                Text(
                    "站点是空的。先添加订阅再点「刷新全部」。",
                    color = IosTextFaint,
                    fontSize = 12.sp
                )
            } else {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = 8
                ) {
                    sites.take(48).forEach { s ->
                        Text(
                            if (s.searchable) s.key else "${s.key}·仅浏览",
                            color = if (s.searchable) IosTextDim else IosTextFaint,
                            fontSize = 11.sp,
                            maxLines = 1,
                            modifier = Modifier
                                .background(Color(0x12FFFFFF), RoundedCornerShape(8.dp))
                                .border(1.dp, IosHairline, RoundedCornerShape(8.dp))
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                    if (sites.size > 48) {
                        Text(
                            "…还有 ${sites.size - 48} 个",
                            color = IosTextFaint,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(vertical = 5.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "说明：这些站靠安装包里自带的解析组件跑起来，不用另外装东西。" +
                "本版只接直连站（4K / m3u8），网盘站（夸克 / UC / 百度）导入时会自动跳过。",
            color = IosTextFaint,
            fontSize = 12.sp,
            lineHeight = 18.sp
        )
    }
}


/**
 * 一条订阅：名字 + 地址 + 上次结果，右侧两个操作。
 *
 * VIP 订阅按**手机端（[com.libretv.tv.phone.PhoneSpiderSubs]）同一套规则**显示：
 * 标题固定成 [com.libretv.tv.data.spider.VipSub.DISPLAY_NAME]，
 * 地址一律走 [com.libretv.tv.data.spider.VipSub.masked] 换成「（内置，已隐藏）」，
 * 有效期写在站数后面。以前电视端直接打印 `sub.url`，等于把订阅地址摆在屏幕上。
 */
@Composable
private fun SubRow(
    sub: SpiderSub,
    liveCount: Int,
    onToggle: () -> Unit,
    onRemove: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val isVip = remember(sub.url) {
        runCatching { com.libretv.tv.data.spider.VipSub.matchesVip(sub.url, sub.name) }.getOrDefault(false)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (sub.enabled) Color(0x14FFFFFF) else Color(0x0AFFFFFF), RoundedCornerShape(14.dp))
            .border(
                1.dp,
                if (sub.enabled) IosHairline else Color(0x10FFFFFF),
                RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        // VIP 订阅固定显示这个名字，不跟着配置里的标题变（与手机端一致）
                        if (isVip) com.libretv.tv.data.spider.VipSub.DISPLAY_NAME else sub.title,
                        color = if (sub.enabled) IosText else IosTextFaint,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!sub.enabled) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "已停用",
                            color = Color(0xFFFFB020),
                            fontSize = 11.sp,
                            modifier = Modifier
                                .background(Color(0x22FFB020), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    /*
                     * 地址一律走 `VipSub.masked`：
                     * - VIP / 内置订阅 → 「（内置，已隐藏）」「（内置订阅，已隐藏）」
                     * - 用户自己粘的第三方订阅 → 原样显示（那是他自己填的，需要能核对）
                     *
                     * **兜底不能是 `sub.url`**。原来写的是 `.getOrDefault(sub.url)`，
                     * 一旦 `masked` 抛异常，屏幕上就直接打印出真实订阅地址 ——
                     * 用户随手一拍就把源泄露了。现在兜底也返回隐藏文案。
                     */
                    runCatching { com.libretv.tv.data.spider.VipSub.masked(sub.url) }
                        .getOrDefault("（地址已隐藏）"),
                    color = IosTextFaint,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    buildString {
                        append("$liveCount 个站")
                        /*
                         * VIP 订阅额外显示有效期。长期有效的**不再写「永久」二字**
                         * （用户 2026-11-27 要求：界面上不要出现永久密码/永久有效），
                         * 有剩余天数就写天数，无限期就写「长期有效」。
                         */
                        if (isVip) {
                            append(" · ")
                            append(
                                if (runCatching {
                                        com.libretv.tv.data.spider.VipSub.isPermanent(ctx)
                                    }.getOrDefault(false)
                                ) "长期有效"
                                else "剩余 " + runCatching {
                                    com.libretv.tv.data.spider.VipSub.remainingDays(ctx)
                                }.getOrDefault(0) + " 天"
                            )
                        }
                        if (sub.lastAt > 0) {
                            append(" · ")
                            append(agoText(sub.lastAt))
                            append("刷新")
                        }
                        if (sub.lastMsg.isNotBlank()) {
                            append(" · ")
                            append(sub.lastMsg)
                        }
                    },
                    color = if (sub.lastMsg.contains("失败") || sub.lastMsg.contains("拉"))
                        Color(0xFFFFB020) else IosTextFaint,
                    fontSize = 11.sp,
                    maxLines = 2,
                    lineHeight = 16.sp,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(12.dp))
            TvChip(if (sub.enabled) "停用" else "启用") { onToggle() }
            Spacer(Modifier.width(8.dp))
            TvChip("删除") { onRemove() }
        }
    }
}

/** 「3 分钟前」这种短文案；超过一天就给日期，避免「1440 分钟前」 */private fun agoText(at: Long): String {
    val gap = System.currentTimeMillis() - at
    return when {
        gap < 60_000L -> "刚刚"
        gap < 3600_000L -> "${gap / 60_000L} 分钟前"
        gap < 8640_0000L -> "${gap / 3600_000L} 小时前"
        else -> {
            val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
            fmt.format(java.util.Date(at))
        }
    }
}

/**
 * 手机扫码推送面板。
 *
 * 电视上敲长地址是反人类的：遥控器方向键一格一格挪、还没有输入法。
 * 这块直接把 [com.libretv.tv.push.PushServer] 的二维码摆出来，手机扫完在
 * 「订阅」页签里粘地址推送，电视这边立刻就能用。
 *
 * 服务是 App 级常驻的（[com.libretv.tv.push.PushServer.obtain]），
 * 离开本页不关端口，二维码一直有效。
 */
@Composable
private fun SubsQrBox() {
    val ctx = LocalContext.current
    val url = remember {
        runCatching {
            // sourceManager 只用来取当前源列表，这里给 null 也能起服务
            com.libretv.tv.push.PushServer.obtain(
                ctx,
                com.libretv.tv.data.SourceManager(ctx)
            )?.accessUrl.orEmpty()
        }.getOrDefault("")
    }
    val qr = remember(url) {
        if (url.isBlank()) null
        else runCatching { com.libretv.tv.push.QrUtil.make(url, 420) }.getOrNull()
    }

    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0x1A2F6FED), RoundedCornerShape(14.dp))
            .border(1.dp, Color(0x552F6FED), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左：二维码
        Box(
            Modifier
                .size(132.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White)
                .padding(6.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                url.isBlank() -> Text(
                    "服务\n启动失败",
                    color = Color(0xFFB02020),
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
                qr == null -> Text("生成中…", color = Color(0xFF888888), fontSize = 11.sp)
                else -> androidx.compose.foundation.Image(
                    bitmap = qr.asImageBitmap(),
                    contentDescription = "订阅推送二维码",
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        // 右：说明
        Column(Modifier.weight(1f)) {
            Text(
                "手机扫码 · 推送订阅",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(5.dp))
            Text(
                "手机连同一个 WiFi，扫左边二维码 → 打开「订阅」页 → 粘 TVBox 配置地址推送。\n" +
                    "支持一次粘多行，一行一条。",
                color = IosTextFaint,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            if (url.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    url,
                    color = Color(0xFF60A5FA),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "手机和电视不在同一网段时，手动在浏览器打开上面的地址。",
                color = Color(0xFF6B7280),
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }
    }
}

/**
 * VIP 订阅那一行（TVBox 订阅页顶部）。
 *
 * ## 为什么单独做一行，而且只有「停止」
 *
 * 用户 2026-11-28 的要求：
 * - 「停止」从设置页挪到这儿（设置页那行改成整行可点弹密码框，放不下第二个动作）
 * - **绝不显示订阅地址** —— 只给名字和状态
 *
 * 启用/更新仍然在「设置 → VIP 订阅」里做（那里要输密码）。
 * 这里只负责「已经启用的，想停掉」这一条路径。
 */
@Composable
private fun VipRow(
    enabled: Boolean,
    subtitle: String,
    busy: Boolean,
    onStop: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0x1A2F6FED), RoundedCornerShape(14.dp))
            .border(1.dp, Color(0x552F6FED), RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    VipSub.DISPLAY_NAME,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    color = if (enabled) Color(0xFF7DD3A0) else IosTextFaint,
                    fontSize = 12.sp
                )
            }
            Spacer(Modifier.width(12.dp))
            // 红色：破坏性操作，遥控器上不容易误点
            TvChip(if (busy) "停止中…" else "停止", danger = true, enabled = !busy) { onStop() }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "订阅地址已隐藏。要更新密码请到「设置 → VIP 订阅」。",
            color = IosTextFaint,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )
    }
}
