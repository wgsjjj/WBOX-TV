package com.libretv.tv.data

/** 归并结果：显示用的频道列表 + 每个频道名对应的全部线路 */
data class MergedLive(
    val channels: List<LiveChannel>,
    val lines: Map<String, List<LiveChannel>>
)

/**
 * 把「同一个台的多路源」合并成一条。
 *
 * 现在的源普遍长这样：同一份 m3u 里 CNN 出现在好几个分组下，
 * 或者几个 m3u 源各提供一份 CNN —— 列表里就是一屏七八个 CNN。
 * 合并后列表只留一条（用第一条的地址做测速/起播），
 * 其余线路收进 lines，播放时用左右键切换。
 */
object LiveMerge {

    /**
     * 清晰度 / 备用 之类的尾巴，比较台名前先剥掉。
     *
     * **4K / 8K 不在这个表里**（2.7.5 拿掉的）：它们是独立的频道，不是画质后缀。
     * 以前「深圳卫视4K」会被剥成「深圳卫视」，再跟卫视频道里那个同名台合并成一条，
     * 结果 4K 分组里只剩几个名字没撞上的台 —— 用户看到的就是「我 4K 频道不止这么点」。
     */
    private val SUFFIXES = listOf(
        "超高清", "高清", "超清", "蓝光", "标清", "原画",
        "hd", "fhd", "uhd", "1080p", "1080i", "720p", "576p",
        "ipv6", "备用", "备用源", "备用线路"
    ).sortedByDescending { it.length }

    private val BRACKETS = mapOf(")" to "(", "）" to "（", "】" to "【", "]" to "[")

    /**
     * 去掉「线路2」「高清」「(备用)」这类尾巴，得到用于显示的台名。
     * 规则刻意保守：只剥明确的结尾标记，认不出来的原样保留，
     * 宁可分成两条，也不要把两个不同的台误并成一个。
     */
    fun baseName(raw: String): String {
        var n = raw.trim()
        // 解析器给多线路加的后缀：「CNN 线路2」
        n = n.substringBefore(" 线路").trim()
        var changed = true
        while (changed && n.isNotEmpty()) {
            changed = false
            val tail = n.takeLast(1)
            val open = BRACKETS[tail]
            if (open != null) {
                val at = n.lastIndexOf(open)
                if (at > 0) {
                    n = n.substring(0, at).trim()
                    changed = true
                    continue
                }
            }
            val low = n.lowercase()
            for (s in SUFFIXES) {
                if (n.length > s.length && low.endsWith(s)) {
                    n = n.dropLast(s.length).trim().trimEnd('-', '_', '·', ' ', '.')
                    changed = true
                    break
                }
            }
        }
        return n.ifBlank { raw.trim() }
    }

    /** 比较用的 key：忽略大小写和空格，「CNN HD」和「cnn」算同一个 */
    fun keyOf(raw: String): String =
        baseName(raw).lowercase().replace(" ", "").replace("\u3000", "")

    fun merge(channels: List<LiveChannel>): MergedLive {
        val order = mutableListOf<String>()
        val bucket = LinkedHashMap<String, MutableList<LiveChannel>>()
        // 归并键 → 这个台出现过的全部分组
        val groupsOf = HashMap<String, LinkedHashSet<String>>()
        channels.forEach { ch ->
            val k = keyOf(ch.name)
            val list = bucket[k]
            if (list == null) {
                bucket[k] = mutableListOf(ch)
                order.add(k)
            } else if (list.none { it.url == ch.url }) {
                // 同一个地址不重复收（有些源会把同一路列两次）
                list.add(ch)
            }
            if (ch.group.isNotBlank()) {
                groupsOf.getOrPut(k) { LinkedHashSet() }.add(ch.group)
            }
        }

        /*
         * 一条记录记住它出现过的所有分组。
         *
         * 以前只留第一条的 group，同一份源里「深圳卫视」既在卫视频道、又在 4K频道时，
         * 只算进了先出现的那个分组 —— 4K 分组里就少了台，用户看到的是
         * 「4K频道怎么只剩 4 个」。现在两个分组都能查到同一个台，列表里又不会重复。
         */
        val display = order.map { k ->
            val first = bucket.getValue(k).first()
            first.copy(name = baseName(first.name), groups = groupsOf[k].orEmpty())
        }
        val linesByName = LinkedHashMap<String, List<LiveChannel>>()
        display.forEachIndexed { i, ch ->
            linesByName[ch.name] = bucket.getValue(order[i])
        }
        return MergedLive(display, linesByName)
    }
}
