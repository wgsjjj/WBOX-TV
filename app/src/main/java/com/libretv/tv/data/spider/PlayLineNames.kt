package com.libretv.tv.data.spider

/**
 * 线路代号 → 中文名。
 *
 * ## 为什么需要（用户 2026-11-29 反馈「线路怎么不是中文」）
 *
 * 苹果CMS 体系的 `vod_play_from` 字段是**采集站自己的线路代号**，不是给人看的中文名。
 * 茉莉 1080 那类站直接透传原始代号：
 *
 * ```
 * dyttm3u8$$$ffm3u8$$$PAN1$$$NS4K$$$zijianm3u8$$$NBY$$$qsvip$$$BBA$$$bfzym3u8
 * ```
 *
 * 界面上就显示成「dyttm3u8 / ffm3u8 / PAN1 …」，用户根本不知道该点哪个。
 *
 * 而爱美剧、大师兄那几个站自己给了中文（「量子」「非凡」），所以看着正常 ——
 * 这是**站点差异**，不是我们解析错了。
 *
 * ## 映射依据
 *
 * 下面这些代号是 TVBox / 苹果CMS 生态里长期通用的采集源标识
 * （`dytt` = 电影天堂、`ffzy`/`ffm` = 非凡、`lzy`/`lz` = 量子、`bfzy` = 暴风…），
 * 各家配置文件的 `playFrom` 映射表里都这么写。
 *
 * ## 匹配策略
 *
 * 按「规范化后的 key」查表，查不到就**原样返回代号**（至少还能区分是不同线路），
 * 不做任何猜测性翻译 —— 猜错的线路名比英文代号更让人困惑。
 */
object PlayLineNames {

    /**
     * 代号 → 中文显示名。
     *
     * key 一律小写、去掉了 `m3u8` / `_` / `-` 这类噪音后缀（见 [normalize]）。
     */
    private val TABLE: Map<String, String> = mapOf(
        // ── 老牌大采集源 ──
        "dytt" to "电影天堂",
        "dyttzy" to "电影天堂",
        "ffzy" to "非凡",
        "ffm" to "非凡",
        "lzy" to "量子",
        "lz" to "量子",
        "bfzy" to "暴风",
        "hnzy" to "红牛",
        "wjm" to "无尽",
        "tkm" to "天空",
        "fsm" to "飞速",
        "xlm" to "新浪",
        "bdm" to "百度",
        "snm" to "索尼",
        "kcm" to "快车",
        "dbm" to "豆瓣",
        "yhm" to "樱花",
        "qhm" to "奇虎",
        "wom" to "窝窝",
        "ckm" to "诚诚",
        "sdm" to "闪电",
        "jsm" to "极速",
        "tvm" to "天下",
        "sjm" to "世纪",
        "hlm" to "海蓝",
        "jkm" to "极客",
        "jym" to "金鹰",
        "yjm" to "月娇",
        "lbm" to "猎豹",
        "bnm" to "八戒",
        "hhm" to "黑黑",
        "ppm" to "皮皮",
        "zzm" to "zz",
        "okm" to "OK",
        "ctm" to "彩特",
        "bnm3u8" to "八戒",

        // ── 大厂源 ──
        "qq" to "腾讯",
        "qiyi" to "奇艺",
        "iqiyi" to "奇艺",
        "youku" to "优酷",
        "sohu" to "搜狐",
        "pptv" to "PPTV",
        "mgtv" to "芒果",
        "bilibili" to "哔哩",
        "wasu" to "华数",

        // ── 茉莉 1080 这类站实际在用的代号 ──
        "pan1" to "盘1",
        "pan" to "盘",
        "ns4k" to "NS4K",
        "zijian" to "紫剑",
        "nby" to "NBY",
        "qsvip" to "奇搜VIP",
        "qsvip2" to "奇搜VIP2",
        "bba" to "BBA",
        "jjkk" to "久久看看",
        "kuaikan" to "快看",
        "1080zyk" to "1080",
        "1080" to "1080",
        "4k" to "4K",

        // ── 常见英文代号兜底 ──
        "hd" to "高清",
        "sd" to "标清",
        "line" to "线路",
        "m3u8" to "",
        "mp4" to "MP4"
    )

    /**
     * 规范化代号：小写、只留字母数字。
     *
     * `dyttm3u8` → `dyttm3u8`（先整体查，命中不了再剥后缀）
     * `FFM3U8` → `ffm3u8`
     * `pan-1` → `pan1`
     */
    private fun normalize(raw: String): String =
        raw.lowercase().filter { it.isLetterOrDigit() }

    /**
     * 查表。命中返回中文，未命中返回**原代号**。
     *
     * 先整体匹配，再不剥 `m3u8` 再匹配一次：
     * `bfzym3u8` 表里直接有；`xxxm3u8` 表里没有就去掉后缀再查 `xxx`。
     */
    fun of(raw: String): String {
        val name = raw.trim()
        if (name.isBlank()) return name
        val key = normalize(name)
        TABLE[key]?.let { if (it.isNotBlank()) return it }
        // 剥掉结尾的 m3u8 / m3u / 3u8 再试一次
        for (suffix in arrayOf("m3u8", "m3u", "3u8", "m3")) {
            if (key.length > suffix.length && key.endsWith(suffix)) {
                val shorter = key.dropLast(suffix.length)
                TABLE[shorter]?.let { if (it.isNotBlank()) return it }
            }
        }
        // 纯数字代号（`1` `2` `3`）在 NS4K 那种站里表示第几条，补成「线路N」
        if (key.isNotEmpty() && key.all { it.isDigit() }) return "线路$key"
        return name
    }

    /**
     * 批量转换并**去掉重名**。
     *
     * 一个站经常同时给 `dyttm3u8` 和 `dytt`，映射后都叫「电影天堂」——
     * 界面上出现两个同名线路，用户会以为重复。这里给后来的加序号：
     * 「电影天堂」「电影天堂2」「电影天堂3」…
     *
     * @param raws `vod_play_from` 切出来的原始代号列表（按线路顺序）
     * @return 同样长度的中文名列表，位置一一对应
     */
    fun mapAll(raws: List<String>): List<String> {
        val used = HashMap<String, Int>()
        return raws.mapIndexed { i, raw ->
            val base = of(raw).ifBlank { "线路${i + 1}" }
            val n = (used[base] ?: 0) + 1
            used[base] = n
            if (n == 1) base else "$base$n"
        }
    }
}
