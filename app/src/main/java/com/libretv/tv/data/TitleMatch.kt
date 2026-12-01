package com.libretv.tv.data

/**
 * 片名匹配：判断采集站返回的条目到底是不是用户点的那部片。
 *
 * 为什么要有这个文件：
 *
 * 豆瓣榜单上的卡片只有片名，点开必须拿着片名去采集站搜。原来挑结果的两级兜底是
 * 「完全相同 → 归一后相同 → **硬取第一条**」，最后那级等于「只要有结果就算命中」——
 * 搜「小城良方」时源站回了一批不相干的片，于是详情页开出来的是
 * 「老处女的私密诱惑」，相关剧集里也跟着挂上两个风马牛不相及的名字（2026-11-13 用户报）。
 *
 * 现在的规则：完全相同 → 归一后相同 → 互相包含（接住副标题差异）→
 * 最长公共子序列占比 ≥ 0.6。**对不上就是没找到**，宁可不播，也不能放错片。
 */
object TitleMatch {

    /** 括号注释：「(2024)」「【高清】」「（粤语版）」 */
    private val BRACKET = Regex("[（(【\\[][^)）】\\]]*[)）】\\]]")

    /** 季/部后缀：「第二季」「第3部」；归一后「庆余年第一季」和「庆余年」视为同名 */
    private val SEASON_CN = Regex("第[一二三四五六七八九十百千0-9]+[季部]")

    /** 英文季标：「Season 2」「S02」 */
    private val SEASON_EN = Regex("(?i)(?:season|series)\\s*\\d{1,2}|\\bs\\d{1,2}\\b")

    /** 标点、空格、「：」这类分隔符：各站的写法根本不统一，比之前一律去掉 */
    private val PUNCT = Regex("[\\s·・:：\\-—_~～.,，。!！?？'\"“”‘’、/\\\\|+《》〈〉「」『』]+")

    /**
     * 版本尾巴：「繁花 国语版」「XX 高清」「XX 未删减版」。
     *
     * 这些不是另一部片，是同一部片的另一个拷片。不剥掉的话，2 个字的片名
     * 只要带上「国语版」就判定成不匹配（「繁花」vs「繁花国语版」实测就漏了）。
     * 只剥「语言 / 清晰度 / 剪辑」这三类，电影版 / 剧场版 / 电视剧版 不剥 ——
     * 那是货真价实的两部作品，剥了会把剧版当影版。
     */
    private val VERSION = Regex(
        "(?i)(?:国语|粤语|普通话|中字|双语)版?$|(?:高清|超清|蓝光|4k|8k)版?$|(?:未删减|完整|加长|特别)版$"
    )

    /** 解说、预告、花絮这类衍生条目：能认出来，但排在正片后面 */
    private val SIDE_PIECE = Regex("(解说|预告|花絮|特辑|片段|混剪|盘点|片花|彩蛋)")

    /** 归一化：去括号注、去季部后缀、去标点空格、去版本尾巴。空串表示这个名字没法比 */
    fun normalize(raw: String): String {
        var s = raw
            .replace(BRACKET, "")
            .replace(SEASON_CN, "")
            .replace(SEASON_EN, "")
            .replace(PUNCT, "")
        // 版本尾巴可能连着写两个（「繁花 国语版 高清」），剥到剥不动为止
        while (true) {
            val next = VERSION.replace(s, "")
            if (next == s) break
            s = next
        }
        return s.trim()
    }

    /**
     * 两个片名像不像同一部片。
     *
     * 阈值是照着实际片名定的：
     *  - 「小城良方」vs「小城故事」：公共子序列 2 个字、占比 0.5 → 否（4 字片名少一个字就是另一部片）
     *  - 「狂飙」vs「狂飙之浴血玫瑰」：前缀包含但没到重合阈值 → 否（蹭名的另一部剧）
     *  - 「流浪地球」vs「流浪地球2」：包含 → 是
     *  - 「死神千年血战篇」vs「死神 千年血战篇 -祸进谭-」：归一后包含 → 是
     *  - 「小城良方」vs「老处女的私密诱惑」：公共子序列 0 → 否
     */
    fun same(a: String, b: String): Boolean {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return true
        val short = if (na.length <= nb.length) na else nb
        val long = if (na.length <= nb.length) nb else na
        /*
         * 互相包含：副标题、续集数字、采集站自己加的前后缀都能接住。
         *
         * 只对 4 个字以上的片名开放。「狂飙」是「狂飙之浴血玫瑰」的前缀，但那是
         * 蹭名字的另一部网剧 —— 短名按包含判定，等于把所有「XX 之 XXX」都当成正主。
         * 而 2~3 字的短名基本都有「第X季」写法规避（归一后直接相等），不需要这条。
         */
        if (short.length >= 4 && long.contains(short)) return true
        // 漏字 / 别名：公共子序列至少 3 个字，且占长标题的 60% 以上
        val lcs = lcsLength(na, nb)
        return lcs >= 3 && lcs.toDouble() / long.length >= 0.6
    }

    /**
     * 在搜索结果里挑出和 [name] 对应的那一条，挑不到返回 null。
     *
     * @param title 从元素里取片名的函数（VodDetail / VodItem 都有 name 字段，但这是两个类）
     */
    fun <T> pick(list: List<T>, name: String, title: (T) -> String): T? {
        if (list.isEmpty() || name.isBlank()) return null
        val want = normalize(name)
        /*
         * 同一条结果常常有好几个「合格」的（正片、国语版、带副标题的版本），
         * 以前按顺序取第一个，于是「死神千年血战篇」搜出「[电影解说]」就选了它 ——
         * 用户点开是别人讲剧情。现在：解说 / 预告 / 花絮直接跳过，
         * 剩下的按「完全同名 → 归一相同 → 模糊」取分最小的。
         */
        var best: T? = null
        var bestScore = Int.MAX_VALUE
        list.forEach { item ->
            val t = title(item)
            // 解说 / 预告 / 花絮不是正片：源站只有这种条目时宁可当没找到，换下一个源
            if (SIDE_PIECE.containsMatchIn(t)) return@forEach
            val nt = normalize(t)
            val score = when {
                t == name -> 0
                want.isNotEmpty() && nt == want -> 1
                same(nt, want) -> 2
                else -> Int.MAX_VALUE
            }
            if (score < bestScore) {
                bestScore = score
                best = item
            }
        }
        if (best != null) return best
        DebugLog.d("片名匹配") {
            "「$name」搜到 ${list.size} 条，都不匹配，已丢弃（首条是「${title(list.first())}」）"
        }
        return null
    }

    /** 最长公共子序列长度（滚动数组，标题一般不超过 30 字，开销可以忽略） */
    private fun lcsLength(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var prev = IntArray(b.length + 1)
        var cur = IntArray(b.length + 1)
        for (i in a.indices) {
            for (j in b.indices) {
                cur[j + 1] = if (a[i] == b[j]) prev[j] + 1 else maxOf(prev[j + 1], cur[j])
            }
            val t = prev
            prev = cur
            cur = t
            cur.fill(0)
        }
        return prev[b.length]
    }
}
