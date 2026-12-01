package com.libretv.tv.data

import android.content.Context
import android.content.SharedPreferences

/** 一条节目：标题 + 起止时间(毫秒) */
data class EpgProgram(val title: String, val startAt: Long, val stopAt: Long) {
    /** 已经播了多久(0~1)，用于画进度条 */
    fun progress(now: Long): Float {
        val total = (stopAt - startAt).coerceAtLeast(1)
        return ((now - startAt).toFloat() / total).coerceIn(0f, 1f)
    }
}

/**
 * 直播增强配置：台标模板 + EPG 地址。
 *
 * 两样都做成「可关 + 可改地址」，默认给一套实测能用的，用户想换随时在设置里改。
 * 台标模板里用 `{name}` 占位，替换成频道名（URL 编码后）。
 */
class LiveExtras(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("libretv_live_extras", Context.MODE_PRIVATE)

    val appContext: Context = context.applicationContext

    init {
        // 默认值升级：只在「用户没自己改过」时才覆盖（即当前值等于某个历史默认值）。
        // 用 tpl_ver 记一次性迁移，不用每次启动都去比字符串。
        if (prefs.getInt("logo_tpl_ver", 0) < LOGO_TPL_VERSION) {
            val saved = prefs.getString("logo_template", null)
            val edit = prefs.edit().putInt("logo_tpl_ver", LOGO_TPL_VERSION)
            if (saved.isNullOrBlank() || sameLinesAsAnyLegacy(saved)) {
                edit.putString("logo_template", DEFAULT_LOGO_TEMPLATE)
            }
            edit.apply()
        }
        // 旧 EPG 源（51zmt 停更、频道名匹配不上）自动换成国内 gz 镜像。
        // 版本化一次性迁移：只动「没改过、或等于历史默认值」的，用户自己填的地址不覆盖。
        if (prefs.getInt("epg_url_ver", 0) < EPG_URL_VERSION) {
            val saved = prefs.getString("epg_url", null)
            val edit = prefs.edit().putInt("epg_url_ver", EPG_URL_VERSION)
            if (saved.isNullOrBlank() ||
                saved == LEGACY_EPG_URL ||
                saved == OLD_DUAL_EPG_URL ||
                saved == PREV_DEFAULT_EPG_URL ||
                saved == PREV_EPG_URL_E9_FIRST ||
                saved == PREV_EPG_URL_EPGPW_E9
            ) {
                edit.putString("epg_url", DEFAULT_EPG_URL)
            }
            edit.apply()
        }
    }

    var logoEnabled: Boolean
        get() = prefs.getBoolean("logo_enabled", true)
        set(v) = prefs.edit().putBoolean("logo_enabled", v).apply()

    var logoTemplate: String
        get() = prefs.getString("logo_template", DEFAULT_LOGO_TEMPLATE).orEmpty()
        set(v) = prefs.edit().putString("logo_template", v).apply()

    var epgEnabled: Boolean
        get() = prefs.getBoolean("epg_enabled", true)
        set(v) = prefs.edit().putBoolean("epg_enabled", v).apply()

    var epgUrl: String
        get() = prefs.getString("epg_url", DEFAULT_EPG_URL).orEmpty()
        set(v) = prefs.edit().putString("epg_url", v).apply()

    /** 按频道名拼台标地址；关闭或模板为空时返回 null */
    fun logoUrl(channelName: String): String? = logoUrls(channelName).firstOrNull()

    /** 台标模板列表：一行一个，空行和没写 `{name}` 的行自动忽略 */
    fun logoTemplates(): List<String> =
        logoTemplate.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains("{name}") }

    /**
     * 同一张台标的多个候选地址，按顺序尝试。
     *
     * 台标库常见问题是「名字对不上」和「镜像挂了」，所以：
     * 1. 先把频道名映射成台标库里的文件名（CCTV 系列带前导横线，如 `-CCTV1`）
     * 2. 地方台还有别名（`CQTV新闻` 在库里的文件名是 `重庆新闻`），别名排在原名之后
     * 3. 按用户填的模板顺序轮着拼，主名先把每个模板走一遍，再轮到别名
     */
    fun logoUrls(channelName: String): List<String> {
        if (!logoEnabled) return emptyList()
        val tpls = logoTemplates()
        if (tpls.isEmpty()) return emptyList()
        val names = logoNames(channelName)
        if (names.isEmpty()) return emptyList()

        val out = LinkedHashSet<String>()
        fun add(template: String, name: String) {
            val encoded = try {
                android.net.Uri.encode(name)
            } catch (_: Exception) {
                name
            }
            out.add(template.replace("{name}", encoded))
        }

        // 主名字：所有模板按填写的先后顺序各拼一次
        tpls.forEach { add(it, names[0]) }
        // 只填了一条时补内置镜像，别让唯一地址挂掉就全线没图
        if (tpls.size < 2) {
            add(ALT_LOGO_TEMPLATE, names[0])
            add(ALT_LOGO_TEMPLATE_2, names[0])
        }
        // 别名（CQTV新闻 → 重庆新闻）排在正名后面，只有正名全挂才用得上
        names.drop(1).forEach { n -> tpls.forEach { add(it, n) } }
        return out.toList().take(8)
    }

    fun resetDefaults() {
        prefs.edit()
            .putBoolean("logo_enabled", true)
            .putString("logo_template", DEFAULT_LOGO_TEMPLATE)
            .putBoolean("epg_enabled", true)
            .putString("epg_url", DEFAULT_EPG_URL)
            .putInt("epg_url_ver", EPG_URL_VERSION)
            .apply()
    }

    companion object {
        /**
         * 台标：多源轮询，一个地址取不到自动换下一个。
         *
         * 2026-11-05 直连实测（同一张图、不走代理）：
         * - ghfast.top：12 秒超时，一个字节都没回来
         * - jsDelivr：CCTV1 约 1 秒，但「湖南卫视」这类中文台名直接 403
         * - gh-proxy.com：CCTV1 1.7 秒、湖南卫视 2.3 秒，都是 200
         *
         * 所以主通道用 gh-proxy.com，jsDelivr / ghfast 放后面当备用通道。
         * 图库也配了两套：自建库(WebP，只有国内+已补部分)在先，官方 myTVlogo 全量兜底，
         * 自建库缺的台(没补到的境外台)会自然落到第二条。
         * 取不到会自动换下一条；整站挂掉的域名还会被 HomeScreen 里的 HostHealth
         * 暂时排到最后，不让它拖慢所有台。
         */
        val DEFAULT_LOGO_TEMPLATE = """
            https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/LibreTV-Logo/main/img/{name}.webp
            https://gh-proxy.com/https://raw.githubusercontent.com/mytv-android/myTVlogo/main/img/{name}.png
            https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/LibreTV-Logo/main/img/{name}.webp
            https://cdn.jsdelivr.net/gh/mytv-android/myTVlogo@main/img/{name}.png
        """.trimIndent()

        /** 自建台标库（wgsjjj/LibreTV-Logo，WebP 256px，体积约为官方库的四分之一） */
        const val SELF_LOGO_TEMPLATE =
            "https://gh-proxy.com/https://raw.githubusercontent.com/wgsjjj/LibreTV-Logo/main/img/{name}.webp"

        /** 同一套图的其他镜像，用户自己填的模板不足两条时补在后面 */
        const val ALT_LOGO_TEMPLATE =
            "https://cdn.jsdelivr.net/gh/mytv-android/myTVlogo@main/img/{name}.png"

        const val ALT_LOGO_TEMPLATE_2 =
            "https://testingcf.jsdelivr.net/gh/mytv-android/myTVlogo@main/img/{name}.png"

        /** 另一个常用台标库（按频道名直接取图） */
        const val ALT_LOGO_TEMPLATE_3 =
            "https://live.fanmingming.com/tv/{name}.png"

        /** 默认模板的版本号，用来把老默认值一次性换成新的 */
        private const val LOGO_TPL_VERSION = 4

        /** 早期用过的 jsDelivr 默认值，升级时自动换掉 */
        private const val LEGACY_LOGO_TEMPLATE =
            "https://cdn.jsdelivr.net/gh/mytv-android/myTVlogo@main/img/{name}.png"

        /** 2.2.14 及之前的默认值，直连实测 12 秒超时，升级时自动换掉 */
        private const val LEGACY_LOGO_TEMPLATE_2 =
            "https://ghfast.top/https://raw.githubusercontent.com/mytv-android/myTVlogo/main/img/{name}.png"

        /** 2.2.15 的单条默认值，升级成多条轮询 */
        private const val LEGACY_LOGO_TEMPLATE_3 =
            "https://gh-proxy.com/https://raw.githubusercontent.com/mytv-android/myTVlogo/main/img/{name}.png"

        /** 2.2.16 的三条同库默认值，2026-11-06 升级成跨库多源 */
        private const val LEGACY_LOGO_TEMPLATE_4 = """
            https://gh-proxy.com/https://raw.githubusercontent.com/mytv-android/myTVlogo/main/img/{name}.png
            https://cdn.jsdelivr.net/gh/mytv-android/myTVlogo@main/img/{name}.png
            https://testingcf.jsdelivr.net/gh/mytv-android/myTVlogo@main/img/{name}.png
        """

        private val LEGACY_LOGOS = listOf(
            LEGACY_LOGO_TEMPLATE,
            LEGACY_LOGO_TEMPLATE_2,
            LEGACY_LOGO_TEMPLATE_3,
            LEGACY_LOGO_TEMPLATE_4
        )

        /** 按「有效行」比较，忽略缩进/空行差异——老版本存进去的可能是带缩进的原始字符串 */
        private fun sameLinesAsAnyLegacy(saved: String): Boolean {
            val cur = saved.lines().map { it.trim() }.filter { it.isNotEmpty() }
            return LEGACY_LOGOS.any { legacy ->
                legacy.lines().map { it.trim() }.filter { it.isNotEmpty() } == cur
            }
        }

        /**
         * EPG，可以填多个（每行一个，竖线/逗号/分号也行），先配的优先（同频道以第一个为准）。
         *
         * 2026-11-08 实测换源（之前那批基本都废了）：
         *  - `e.erw.cc/e.xml`：域名已经**没有 A 记录**，本机和 8.8.8.8 都解析不出来，彻底不通；
         *  - `epg.51zmt.top:8000/e.xml`（含 e1/e2）：302 跳 `s.102031.xyz`，能下，但**节目停在
         *    11-06 23:59 不再更新**，频道数也从一千多掉到 101/283/223，是免费降级版；
         *  - `epg.tv.darwinchow.com/epg.xml`：**只有 HTTP 通、HTTPS 握手直接失败**，43 个台全是央视，
         *    下 1.8MB 要一分钟以上，页面自己写着「国内EPG需赞助」；
         *  - `epg.pw/xmltv/epg_CN.xml`：可用但 7.3MB / 20 秒，实际内容就是下面 epgpw_cn 的上游。
         *
         * 两个 gitee 镜像都用，**epgpw 排第一**：
         *  - epgpw_cn：396KB / 1.3 秒 / 712 频道 / 节目细（浙江卫视一天 32 条，有「新闻深一度」
         *    「专题片:西湖」这种具体名）/ 数据给到一周后
         *  - 112114：227KB / 1.0 秒 / 540 频道 / 只有当天，但台名干净、和央视完全对得上，用来补缺
         *
         * e9（gsls200808）已经整个去掉：它覆盖 1452 个台看着最全，但同一个台在里面有
         * 「CCTV1 / CCTV1标清 / CCTV1高清」三份一模一样的数据，地方台节目表又是粗拼的
         * （浙江卫视一天 16 条、「纪录片」连排 4 档）。跟 epgpw 一掺，节目单就会
         * 同一档节目连出几行、日期在两周之间来回跳 —— 这一版不再用它。
         */
        const val DEFAULT_EPG_URL =
            "https://gitee.com/taksssss/tv/raw/main/epg/epgpw_cn.xml.gz\n" +
                    "https://gitee.com/taksssss/tv/raw/main/epg/112114.xml.gz"

        /** 单源时代的默认值 */
        private const val LEGACY_EPG_URL = "http://epg.51zmt.top:8000/e.xml"

        /** 上一版双源默认值，升级时一并换掉 */
        private const val OLD_DUAL_EPG_URL =
            "http://epg.51zmt.top:8000/e.xml\nhttp://epg.pw/xmltv/epg_CN.xml"

        /** 2.5.x 的默认值（TakSSS 双源），迁移到 e9 时一并换掉 */
        private const val PREV_DEFAULT_EPG_URL =
            "https://gitee.com/taksssss/tv/raw/main/epg/epgpw_cn.xml.gz\n" +
                    "https://gitee.com/taksssss/tv/raw/main/epg/112114.xml.gz"

        /** 2.5.5 的默认值（e9 打头，地方台节目太糊），这一版顺序倒过来 */
        private const val PREV_EPG_URL_E9_FIRST =
            "https://gitee.com/gsls200808/xmltvepg/raw/master/e9.xml.gz\n" +
                    "https://gitee.com/taksssss/tv/raw/main/epg/epgpw_cn.xml.gz"

        /**
         * 2.5.7 的默认值（epgpw + e9）。
         *
         * e9 虽然覆盖 1452 个台，但同一个台在里面有「CCTV1 / CCTV1标清 / CCTV1高清」
         * 三份重复数据，而且地方台节目表是粗拼的；跟 epgpw 一掺，节目单上就会出现
         * 同一档节目连着几行、日期在两周之间来回跳。这一版把 e9 整个去掉。
         */
        private const val PREV_EPG_URL_EPGPW_E9 =
            "https://gitee.com/taksssss/tv/raw/main/epg/epgpw_cn.xml.gz\n" +
                    "https://gitee.com/gsls200808/xmltvepg/raw/master/e9.xml.gz"

        /** 默认 EPG 的版本号，改默认值时 +1 才能触发老用户迁移 */
        private const val EPG_URL_VERSION = 5

        /**
         * 频道名归一化，用来喂给 EPG。
         *
         * 直播源里的名字五花八门：`CCTV-13新闻`、`CCTV1综合`、`湖南卫视HD`、`重庆卫视 线路2`，
         * 而 EPG 里是 `CCTV13`、`CCTV1`、`湖南卫视`、`重庆卫视`。
         * 所以要把「-」「台名后缀」这些都去掉，否则一条都对不上。
         */
        fun normalizeChannelName(raw: String): String {
            val s = baseClean(raw)
            val m = CCTV_PATTERN.find(s) ?: return s
            val num = m.groupValues[1]
            val plus = m.groupValues[2]
            val rest = m.groupValues[3]
            // 4K/8K 是独立频道。注意 num 已经把「4K」里的 4 吃掉了，这里只补 K
            val k = when {
                s.contains("4K", true) || s.contains("8K", true) -> "K"
                else -> ""
            }
            if (k.isNotEmpty()) return "CCTV$num$k"
            // 51zmt 的 EPG 里，CCTV4 欧洲/美洲 分别叫 CCTV4EUO / CCTV4AME
            val region = when {
                rest.contains("欧洲") -> "EUO"
                rest.contains("美洲") -> "AME"
                else -> ""
            }
            return "CCTV$num$plus$region"
        }

        /**
         * 频道名 → 台标候选文件名（可能有多个）。
         *
         * 地方台在直播源里常写成呼号（`CQTV新闻`），而台标库里存的是官方名（`重庆新闻`）。
         * 所以除了原名，再按前缀别名生成一个候选。
         */
        fun logoNames(rawName: String): List<String> {
            val base = baseClean(rawName)
            if (base.isEmpty()) return emptyList()
            val out = LinkedHashSet<String>()
            /*
             * 官方名排前面，呼号（CQTV新闻 / GDTV体育）垫底。
             *
             * 台标库里存的全是官方名（`重庆新闻.png`），从来没有 `CQTV新闻.png`。
             * 以前先试呼号：这一个 404 不但白等一次往返，还会被 HostHealth 当成
             * 「这个镜像挂了」罚 10 分钟 —— 结果整个「重庆本地」分组全都没台标，
             * 用户看到的就是「重庆这边加载不出来」（2.7.5）。反正 404 不花钱，
             * 官方名先试，一次就中。
             */
            val alias = aliasOf(base)
            if (alias != null) {
                NAME_FIX[alias]?.let { out.add(logoName(it)) }
                NAME_FIX[base]?.let { out.add(logoName(it)) }
                out.add(logoName(alias))
            } else {
                // 原名本身就在补全表里（如 重庆社会 → 重庆社会与法）
                NAME_FIX[base]?.let { out.add(logoName(it)) }
            }
            /*
             * 「深圳卫视4K」这种：台标库里存的就是「深圳卫视」，没有 4K 版。
             *
             * 归并时我们已经不再把 4K 当画质后缀剥掉了（那是独立频道，剥了会跟高清版
             * 撞成一个台），所以这里显式再补一条削掉画质后缀的候选，专门用来找图。
             */
            val noQuality = base
                .replace(Regex("(?i)\\s*(4K|8K|超高清|高清|超清)$"), "")
                .trim()
            if (noQuality.isNotEmpty() && noQuality != base) out.add(logoName(noQuality))
            out.add(logoName(base))
            return out.toList()
        }

        /** 地方台呼号 → 台标库用的官方名前缀 */
        private val PREFIX_ALIAS = listOf(
            "CQTV" to "重庆",
            "GDTV" to "广东",
            "ZJTV" to "浙江",
            "JSTV" to "江苏",
            "SCTV" to "四川",
            "HNTV" to "湖南",
            "SDTV" to "山东",
            "BTV" to "北京",
            "TJTV" to "天津",
            "HBTV" to "湖北",
            "FJTV" to "福建"
        )

        /** 台标库里的名字和呼号缩写对不上的几个，单独补 */
        private val NAME_FIX = mapOf(
            // 重庆本地：直播源里叫「CQTV影视剧」，台标库里是「重庆影视」
            "重庆影视剧" to "重庆影视",
            "重庆电视剧" to "重庆影视",
            "重庆影视频道" to "重庆影视",
            "重庆新闻综合" to "重庆新闻",
            "重庆社会" to "重庆社会与法",
            "重庆红叶" to "重庆红岩文化",
            "重庆红" to "重庆红岩文化"
        )

        private fun aliasOf(name: String): String? {
            for ((prefix, local) in PREFIX_ALIAS) {
                if (name.startsWith(prefix, ignoreCase = true)) {
                    val rest = name.substring(prefix.length).trimStart('-', '_', ' ', '－')
                    if (rest.isNotEmpty()) return local + rest
                }
            }
            return null
        }

        /** 去掉线路标记、括号备注、画质后缀，台标和 EPG 都用它做前置清洗 */
        private fun baseClean(raw: String): String {
            var s = raw.trim()
            // 我们自己给多线路频道加的「 线路N」后缀
            s = s.substringBefore(" 线路").substringBefore("线路")
            // 括号里的备注：全角/半角
            s = s.replace(Regex("[（(\\[【].*?[）)\\]】]"), "")
            // 常见画质后缀
            s = s.replace(
                Regex("(?i)\\s*[-_ ]?\\s*(高清|超清|标清|蓝光|原画|FHD|UHD|HD|SD)$"),
                ""
            )
            return s.trim()
        }

        /** CCTV 系列：数字 + 可选加号 + 后面的中文描述（综合/新闻/欧洲…） */
        private val CCTV_PATTERN = Regex("^CCTV[-_ ]?(\\d+)(\\+)?(.*)$", RegexOption.IGNORE_CASE)

        /**
         * 频道名 → 台标库里的文件名。
         *
         * myTVlogo 这套图的命名规则是：CCTV 系列带一个前导横线（`-CCTV1.png`、`-CCTV5+.png`、
         * `-CCTV4欧洲.png`、`-CCTV4K.png`），其它台直接用台名（`重庆卫视.png`）。
         */
        fun logoName(rawName: String): String {
            val s = baseClean(rawName)
            val m = CCTV_PATTERN.find(s) ?: return s
            val num = m.groupValues[1]
            val plus = m.groupValues[2]
            val rest = m.groupValues[3]
            // 只有语种和 4K/8K 有独立图，其余（综合/新闻/电影…）都归到台号本身
            val suffix = when {
                rest.contains("欧洲") -> "欧洲"
                rest.contains("美洲") -> "美洲"
                s.contains("4K", true) -> "4K"
                s.contains("8K", true) -> "8K"
                else -> ""
            }
            return "-CCTV$num$plus$suffix"
        }
    }
}

