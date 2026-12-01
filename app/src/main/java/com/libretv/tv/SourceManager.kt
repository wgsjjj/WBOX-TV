package com.libretv.tv.data

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * 源配置管理：直播源(m3u)和点播源(Apple CMS)的增删改查，持久化到 SharedPreferences。
 *
 * 直播源有两种形态，都存在 `live_sources` 这一个列表里：
 * - `http(s)://…` 订阅地址，由 [LiveSourceLoader] 联网拉；
 * - `local:文件名.m3u` 本地文件，导入 m3u 时把正文落在 `filesDir/live_m3u/` 下。
 *   之所以不把正文塞进 SharedPreferences：一份 IPTV 列表动辄几百 KB 到几 MB，
 *   塞进 XML 会让整个 prefs 读取变慢，还容易触发系统对单个值的限制。
 *   存文件后电视和手机都能直接用 —— 两端是同一个 App、同一个私有目录。
 */
class SourceManager(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("libretv_sources", Context.MODE_PRIVATE)

    init {
        // 1.3.3 曾把「如意资源网」插到最前面，导致推荐页整体切到了这个源。
        // 1.3.4 起改为追加到末尾：保留这个源，但不抢推荐页的默认位置。
        // 同时修正 1.3.3 存进 prefs 的错误名称(当时写成了"日源资源")。
        if (!prefs.getBoolean("migrated_134", false)) {
            val saved = prefs.getString("vod_sources", null)
            val edit = prefs.edit().putBoolean("migrated_134", true)
            if (!saved.isNullOrBlank()) {
                // 去掉可能存在的旧条目(含 1.3.3 错误的"日源资源"名称)，统一追加到末尾
                val others = saved.split("\n")
                    .filter { it.isNotBlank() && !it.contains("ryzyw.com") }
                edit.putString("vod_sources", (others + RYZY_LINE).joinToString("\n"))
            }
            edit.apply()
        }

        // 1.3.14 起点播源也不再内置(用户要求全部走 txt 导入/手动添加)。
        // 这里只清掉老的卧龙源(接口已失效)，其余用户自己加的一概不动。
        if (!prefs.getBoolean("migrated_no_default_vod", false)) {
            val saved = prefs.getString("vod_sources", null)
            val edit = prefs.edit().putBoolean("migrated_no_default_vod", true)
            if (!saved.isNullOrBlank()) {
                val kept = saved.split("\n").filter { it.isNotBlank() }
                    .filterNot { it.contains("wolongzyw.com") }
                edit.putString("vod_sources", kept.joinToString("\n"))
            }
            edit.apply()
        }

        // 1.3.11 起不再内置直播源(用户要求全部走自己添加)。
        // 老设备里那条内置地址可能已经被写进 prefs(用户在设置页添加过别的源时，
        // 界面上的默认项会跟着一起存下来)，所以这里主动清一次，避免"删不掉的内置源"。
        if (!prefs.getBoolean("migrated_no_default_live", false)) {
            val saved = prefs.getString("live_sources", null)
            val edit = prefs.edit().putBoolean("migrated_no_default_live", true)
            if (!saved.isNullOrBlank()) {
                val kept = saved.split("\n").filter { it.isNotBlank() && it !in LEGACY_LIVE_SOURCES }
                edit.putString("live_sources", kept.joinToString("\n"))
                if (kept.isEmpty()) edit.remove("live_active_url")
            }
            edit.apply()
        }
    }

    companion object {
        /** 本地 m3u 源在 `live_sources` 里的前缀：`local:央视.m3u` */
        private const val LOCAL_LIVE_PREFIX = "local:"

        /** 直播源别名的 JSON 存放在同一个 prefs 里的键名 */
        private const val KEY_LIVE_ALIAS = "live_aliases"

        /** [liveDisplayName] / [liveAlias] 要读 prefs，由 [attach] 注入 */
        @Volatile
        private var appCtx: Context? = null

        /**
         * 本地 m3u 的落地目录。
         *
         * 必须是静态的：[LiveSourceLoader] 是无状态 object，手上没有 Context，
         * 却要在加载直播源时读这个目录。由 [LibreTVApp.onCreate] 在进程启动时喂一次，
         * 之后所有读取都走这里 —— 漏掉那次 attach 的表现是"导入成功但频道是空的"。
         */
        @Volatile
        private var m3uDir: File? = null

        fun attach(context: Context) {
            val dir = File(context.filesDir, "live_m3u")
            runCatching { dir.mkdirs() }
            m3uDir = dir
            // 别名也在这里挂上：liveDisplayName 是无状态静态方法，
            // 而「我的 → 直播源」和电视端选源弹窗都走它，不挂就还得两处各传一次 context
            appCtx = context.applicationContext
        }

        /** 是不是本地文件型直播源 */
        fun isLocalLive(ref: String): Boolean = ref.startsWith(LOCAL_LIVE_PREFIX)

        /**
         * 直播源别名：`ref -> 用户起的名字`。
         *
         * 单独存一份而不是把名字塞进 `live_sources` 里，是因为那个列表的每一行
         * 就是源的唯一标识（`local:xxx.m3u` 还被拿去拼文件名、以及「使用中」记录比对）。
         * 一旦混进名字，改个名就等于换了个源。
         */
        private fun aliasPrefs(): SharedPreferences? =
            appCtx?.getSharedPreferences("libretv_sources", Context.MODE_PRIVATE)

        private fun aliasMap(): Map<String, String> {
            val raw = aliasPrefs()?.getString(KEY_LIVE_ALIAS, null) ?: return emptyMap()
            return runCatching {
                val o = org.json.JSONObject(raw)
                o.keys().asSequence().associateWith { o.optString(it, "") }
            }.getOrDefault(emptyMap())
        }

        /** 读某个源的名字；没起过名就是空串 */
        fun liveAlias(ref: String): String = aliasMap()[ref].orEmpty()

        /** 起名/改名；传空串等于删掉名字，回退成网址或文件名 */
        fun setLiveAlias(ref: String, name: String) {
            val p = aliasPrefs() ?: return
            if (ref.isBlank()) return
            val map = aliasMap().toMutableMap()
            val n = name.trim()
            if (n.isBlank()) map.remove(ref) else map[ref] = n
            val o = org.json.JSONObject()
            map.forEach { (k, v) -> runCatching { o.put(k, v) } }
            p.edit().putString(KEY_LIVE_ALIAS, o.toString()).apply()
        }

        /**
         * 界面显示用的名字。
         *
         * 优先级：用户起的名字 → 本地源「本地 · 央视」→ 订阅地址原样。
         * 起了名就完全按名字显示（含电视端选源弹窗），因为用户看得懂自己的备注，
         * 看不懂一串带参数的 URL。
         */
        fun liveDisplayName(ref: String): String {
            val alias = liveAlias(ref)
            if (alias.isNotBlank()) return alias
            return when {
                isLocalLive(ref) ->
                    "本地 · " + ref.removePrefix(LOCAL_LIVE_PREFIX).removeSuffix(".m3u")
                /*
                 * 单路流源（rtsp/rtp/udp…）：直接拿整串 URL 当名字会把列表撑爆，
                 * 而且几条 rtsp 地址长得一模一样，用户根本分不清是哪路。
                 * 用「协议 · 地址尾段」当显示名，编辑弹窗里仍然能看到完整地址。
                 */
                LiveSourceLoader.isDirectChannel(ref) -> LiveSourceLoader.directChannelName(ref)
                else -> ref
            }
        }

        /**
         * 当前使用的点播源。
         *
         * 和 `getBestVodApi()` 分开存：那个是自动测速算出来的「最快的」，下一次测速
         * 就换人了；这里是用户自己点「设为当前」定的，语义是「我就用这个」。
         * 空串 = 没定过，界面照旧按 [candidateApis] 的主力源规则挑。
         *
         * 放静态是为了让 [candidateApis] 这种没有 Context 的地方也能读到 ——
         * 它决定了首页、分类、详情、换源全链路的首选源，不能只有某一处认。
         */
        fun activeVodApi(): String = aliasPrefs()?.getString("vod_active_api", "").orEmpty()

        fun setActiveVodApi(api: String) {
            aliasPrefs()?.edit()?.putString("vod_active_api", api.trim())?.apply()
        }

        /** 读本地 m3u 正文；文件被清掉/没 attach 过都返回 null */
        fun readLocalLive(ref: String): String? {
            val dir = m3uDir ?: return null
            val name = ref.removePrefix(LOCAL_LIVE_PREFIX)
            if (name.isBlank() || name.contains('/') || name.contains('\\')) return null
            return runCatching { File(dir, name).takeIf { it.isFile }?.readText() }.getOrNull()
        }

        /** 删掉本地源对应的文件（删源时调；文件没了也不报错） */
        fun deleteLocalLive(ref: String) {
            val dir = m3uDir ?: return
            val name = ref.removePrefix(LOCAL_LIVE_PREFIX)
            if (name.isBlank()) return
            runCatching { File(dir, name).delete() }
        }

        /**
         * 存一份本地 m3u，返回 `local:文件名`。
         *
         * 用原文件名（非法字符替换掉），同名直接覆盖 —— 用户重导同一个文件
         * 应该是"更新频道"而不是多出一条一模一样的源。
         */
        private fun saveLocalLive(fileName: String, text: String): String? {
            val dir = m3uDir ?: return null
            runCatching { dir.mkdirs() }
            val base = fileName.substringAfterLast('/')
                .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
                .take(48)
                .ifBlank { "playlist" }
            val name = if (base.endsWith(".m3u", true)) base else "$base.m3u"
            if (!runCatching { File(dir, name).writeText(text) }.isSuccess) return null
            return LOCAL_LIVE_PREFIX + name
        }

        /**
         * 解析用户导入的直播 txt / m3u。
         *
         * 点播源和直播源的 txt 长得像、但内容完全不同，不能共用一套解析：
         * - 带 `#EXTINF` / `#EXTM3U` 的是**频道列表**，整份存成本地源；
         * - 其余按"订阅地址清单"处理，每行一个 m3u 地址，写法认 `名称,地址` / 裸地址。
         *   点播接口（api.php/provide/vod）在这里会被跳过 —— 那是点播源的活。
         */
        fun importLiveText(text: String, fileName: String): LiveImport {
            val head = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t').take(400)
            /*
             * 频道列表有三种形态，都得认：
             *   1. 标准 m3u：#EXTM3U / #EXTINF
             *   2. TVBox 国标 txt：带 `分组,#genre#` 行
             *   3. 国标 txt 但连分组行都没有：整份就是「频道名,播放地址」
             *
             * 第 3 种以前被当成「订阅地址清单」，把每一路直播地址都加成了独立的源 ——
             * 用户导入一份频道表，源列表里冒出几百条，而且每条只有一个台，
             * 同一个 CCTV1 因为有好几路地址就连着出现好几个 —— 这正是
             * 「导入 txt 后线路被当成了源」的来历。
             */
            if (head.startsWith("#EXTM3U", true) || text.contains("#EXTINF") ||
                text.contains("#genre#") || text.contains("#group#") ||
                looksLikeChannelList(text)
            ) {
                val channels = M3uParser.parse(text).size
                if (channels == 0) return LiveImport(error = "这个文件里没解析出频道，可能不是频道表格式")
                val ref = saveLocalLive(fileName, text)
                    ?: return LiveImport(error = "保存失败，手机存储空间可能不够")
                return LiveImport(localRef = ref, localChannels = channels)
            }

            val urls = parseLiveUrls(text)
            if (urls.isEmpty()) {
                return LiveImport(error = "没找到直播地址（要 m3u 链接或 #EXTM3U 频道列表）")
            }
            return LiveImport(urls = urls)
        }

        /**
         * 没有任何标记的纯 txt：靠「像不像频道表」来判断。
         *
         * 判据是两类行的数量对比：
         *  - **直接可播的流**（.m3u8 / .ts / .flv / .mp4 / rtsp / rtp / udp / 面板接口）
         *    是频道表的一行一个台；
         *  - **指向播放列表的链接**（.m3u / .txt）是订阅清单，一行一个源。
         * 直接流满 3 行、且明显多于播放列表链接，就按频道表处理。
         */
        private fun looksLikeChannelList(text: String): Boolean {
            var direct = 0
            var playlist = 0
            for (raw in text.lineSequence()) {
                val line = raw.removePrefix("\uFEFF").trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
                val comma = line.lastIndexOf(',')
                if (comma <= 0) continue
                if (line.substring(0, comma).isBlank()) continue
                // `地址|请求头` / `地址1#地址2` 都按第一个地址判类型
                val url = line.substring(comma + 1).trim()
                    .substringBefore('|').substringBefore('#').trim()
                if (url.isEmpty()) continue
                val lower = url.lowercase()
                val known = listOf(
                    "http://", "https://", "rtsp://", "rtp://",
                    "udp://", "rtmp://", "rtmps://", "mms://"
                ).any { lower.startsWith(it) }
                if (!known) continue
                val path = lower.substringBefore('?')
                if (path.endsWith(".m3u") || path.endsWith(".txt")) playlist++ else direct++
            }
            return direct >= 3 && direct > playlist
        }

        /**
         * 从 txt 里捞出直播订阅地址。
         * 认这几种写法（和点播源一致，用户不用记两套规则）：
         * ```
         * 央视频道,http://xxx/playlist.m3u
         * 卫视|http://xxx/tv.m3u8
         * http://xxx/all.m3u
         * ```
         */
        private fun parseLiveUrls(raw: String): List<String> {
            val out = mutableListOf<String>()
            val seen = mutableSetOf<String>()
            for (rawLine in raw.lineSequence()) {
                val line = rawLine.removePrefix("\uFEFF").trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#") || line.startsWith("//")) continue
                val (_, urlPart) = splitNameUrl(line)
                val url = urlPart.trim()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
                // 点播接口不是直播源，别混进来（用户常把两份清单放一起）
                if (url.substringBefore("?").contains("/provide/vod", true)) continue
                if (!seen.add(url)) continue
                out.add(url)
            }
            return out
        }

        /** 1.3.4 新增的点播源，格式与持久化一致：名称|接口地址 */
        private const val RYZY_LINE = "如意资源网|https://www.ryzyw.com/api.php/provide/vod"

        // 以前内置过的直播源。1.3.11 起不再内置，这个列表只用于把老设备 prefs 里的残留清掉
        private val LEGACY_LIVE_SOURCES = listOf(
            "http://171751.xyz:1314/playlist.m3u"
        )

        /**
         * 1.3.13 曾作为"新增源"追加给老设备的清单。
         * 1.3.14 起点播源一律不内置，它已经没有任何写入路径 —— 2026-11-08 连同过时的
         * 5 个源一起删掉，只留下这条说明：老设备上的那些源如果还在，是用户自己加的，不归这里管。
         */

        /**
         * 设置页「填入示例清单」用的初始点播源。
         *
         * **1.3.14 起不再内置**：全新安装点播源为空，需要用户导入 txt、手动添加，
         * 或点「填入示例清单」。App 不会自动使用它。
         *
         * 2026-11-08 精简：原来 21 个源，推荐页每条都要挨个测速，慢源一多整轮就被拖长。
         * 现在只保留 4 个 —— 暴风资源(用户要求必留，资源量 17 万，留第一位当兜底)
         * 加上其余源里实测首屏最快的前 3 个（同一网络下各测 3 次取中位数）：
         *   猫眼资源 418ms / 360资源 797ms / 如意资源网 1179ms
         * 这 4 个都验证过能按片名搜到结果且带 vod_play_url，不是"只有列表能拉"的空壳站。
         */
        val SAMPLE_VOD_SOURCES = listOf(
            VodSource("暴风资源", "https://bfzyapi.com/api.php/provide/vod"),
            VodSource("猫眼资源", "https://api.maoyanapi.top/api.php/provide/vod"),
            VodSource("360资源", "https://360zy.com/api.php/provide/vod"),
            VodSource("如意资源网", "https://www.ryzyw.com/api.php/provide/vod")
        )

        /**
         * 解析用户导入的 txt 清单。
         *
         * 支持这几种写法(混在一个文件里也认)：
         * ```
         * # 井号开头是注释
         * 暴风资源,http://bfzyapi.com/api.php/provide/vod
         * 量子资源|http://cj.lziapi.com/api.php/provide/vod
         * 非凡影视 = http://cj.ffzyapi.com/api.php/provide/vod
         * http://api.zuidapi.com/api.php/provide/vod          ← 只有地址，名称取域名
         * ```
         * 空行、注释行、非 http 的行、m3u/m3u8 直播地址都会被跳过（点播源只吃 CMS 接口）。
         */
        fun parseVodText(raw: String): List<VodSource> {
            val out = mutableListOf<VodSource>()
            val seen = mutableSetOf<String>()
            for (rawLine in raw.lineSequence()) {
                val line = rawLine.removePrefix("\uFEFF").trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#") || line.startsWith("//")) continue

                val (namePart, urlPart) = splitNameUrl(line)
                val url = urlPart.trim()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
                // 直播列表不是点播源，别混进来
                val pathOnly = url.substringBefore("?").lowercase()
                if (pathOnly.endsWith(".m3u") || pathOnly.endsWith(".m3u8")) continue

                val key = normalizeApi(url)
                if (!seen.add(key)) continue
                val name = namePart.trim().takeIf { it.isNotBlank() && !isMojibake(it) } ?: guessName(url)
                out.add(VodSource(name, url))
            }
            return out
        }

        /** 一行里拆出「名称 + 地址」。写法认不出来时，整行当地址 */
        private fun splitNameUrl(line: String): Pair<String, String> {
            val idx = line.indexOfFirst { it == '|' || it == ',' || it == '，' || it == '=' }
            if (idx > 0) {
                val a = line.substring(0, idx).trim()
                val b = line.substring(idx + 1).trim()
                if (b.startsWith("http", true)) return a to b
                // 反过来写的：地址在前、名称在后
                if (a.startsWith("http", true)) return b to a
            }
            return "" to line.trim()
        }

        /** 只有地址时，用域名当名字：`https://www.ryzyw.com/api.php...` → `ryzyw.com` */
        private fun guessName(url: String): String {
            val host = url.substringAfter("://", "")
                .substringBefore("/")
                .substringBefore(":")
                .removePrefix("www.")
            return host.ifBlank { "未命名源" }
        }

        /**
         * 名字里大面积为 U+FFFD 才算解码失败。
         * 零星一两个坏字符不影响辨认（比如「暴风资源」只坏了最后一个字），
         * 以前「含一个就整条丢掉」会把好名字也换成域名。
         */
        private fun isMojibake(s: String): Boolean {
            if (s.isEmpty()) return false
            val bad = s.count { it == '\uFFFD' }
            return bad > 0 && bad * 3 >= s.length
        }

        /** 判重用：大小写、结尾斜杠、查询串都不影响"是不是同一个接口" */
        private fun normalizeApi(url: String): String =
            url.trim().lowercase().substringBefore("?").trimEnd('/')
    }

    /**
     * 直播源列表。1.3.11 起没有内置项，全新安装返回空列表，
     * 需要用户在「设置 → 直播源」或手机推送页自己添加 m3u 地址。
     */
    fun getLiveSources(): List<String> {
        val saved = prefs.getString("live_sources", null) ?: return emptyList()
        return saved.split("\n")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun saveLiveSources(sources: List<String>) {
        prefs.edit().putString("live_sources", sources.joinToString("\n")).apply()
    }

    /**
     * 导入直播源文件（txt 订阅清单 / m3u 频道列表）。
     *
     * 两种结果形态：
     * - m3u 频道列表 → 正文存进私有目录，列表里加一条 `local:xxx.m3u`；
     * - txt 地址清单 → 逐条去重后追加，返回新增 / 重复数量给界面拼提示。
     */
    fun importLiveSources(fileName: String, text: String): LiveImport {
        val parsed = importLiveText(text, fileName)
        if (!parsed.ok) return parsed

        if (parsed.localRef.isNotBlank()) {
            val current = getLiveSources()
            /*
             * 顺手清理「上一次被误当成源加进来的单路地址」。
             *
             * 老版本把国标 txt 当订阅清单处理，一份频道表能加出几百条源，
             * 每条只有一个台。现在这些地址都在刚导入的这份频道表里，
             * 留着只会让源列表一堆同名条目，所以按「地址出现在表里」精确清掉 ——
             * 和这份表无关的源一条都不动。
             */
            val importedUrls = M3uParser.parse(text).mapTo(HashSet()) { it.url }
            val kept = current.filterNot { !isLocalLive(it) && it in importedUrls }
            val removed = current.size - kept.size
            val next = if (parsed.localRef in kept) kept else kept + parsed.localRef
            // 同名文件重导等于「更新频道」：引用不变，就不该多出一条
            if (next != current) saveLiveSources(next)
            DebugLog.log(
                "直播源",
                "导入本地频道表「$fileName」：${parsed.localChannels} 个频道" +
                        if (removed > 0) "，顺带清掉 $removed 条误加的单路源" else ""
            )
            return parsed.copy(removedSources = removed)
        }

        val current = getLiveSources().toMutableList()
        var added = 0
        var dup = 0
        for (u in parsed.urls) {
            if (current.any { it.equals(u, true) }) {
                dup++
            } else {
                current.add(u)
                added++
                DebugLog.log("直播源", "新增订阅地址 ${u.take(60)}")
            }
        }
        if (added > 0) saveLiveSources(current)
        return parsed.copy(added = added, dup = dup, urls = emptyList())
    }

    /**
     * 删一个直播源。
     *
     * 三件事必须一起做，漏一个都会留下脏状态：
     * 1. 从列表里去掉；
     * 2. 本地文件型源要把落地文件删掉（否则占着存储、且重导同名文件会"复活"旧内容）；
     * 3. 如果删的正好是「使用中」那个，得把记录清掉 —— 不然下次进直播页
     *    还会照着这个已经不存在的源去加载，表现为"删了源却一直黑屏"。
     */
    fun deleteLiveSource(ref: String) {
        val current = getLiveSources()
        if (ref !in current) return
        saveLiveSources(current - ref)
        if (isLocalLive(ref)) deleteLocalLive(ref)
        // 别名跟着源一起删：不然下次再添同一个地址，会莫名其妙带着上次起的旧名字
        setLiveAlias(ref, "")
        if (getActiveLiveUrl() == ref) prefs.edit().remove("live_active_url").apply()
        LiveSourceLoader.invalidate(ref)
    }

    /** 记住用户当前选中的直播源，下次进直播页直接用它，不用每次重选 */
    fun saveActiveLiveUrl(url: String) {
        prefs.edit().putString("live_active_url", url).apply()
    }

    fun getActiveLiveUrl(): String = prefs.getString("live_active_url", "").orEmpty()

    /**
     * 点播源列表。1.3.14 起没有内置项，全新安装返回空列表。
     * 需要用户在「设置 → 点播源」导入 txt、手动添加，或用手机推送页添加。
     */
    fun getVodSources(): List<VodSource> {
        val saved = prefs.getString("vod_sources", null) ?: return emptyList()
        val list = saved.split("\n").filter { it.isNotBlank() }.map { line ->
            val parts = line.split("|")
            if (parts.size >= 2) VodSource(parts[0], parts[1])
            else VodSource(parts[0], parts[0])
        }
        // 地址是空的条目留着没用：首页会拿它当接口去请求，搜索页也会挨个试一遍
        return list.filter { it.apiUrl.isNotBlank() }
            .map { fixKnownName(it) }
            /*
             * 站方换域名的（暴风 bfzyapi.com→bfzy.tv、樱花 .cc→.xyz）在这里统一改写。
             *
             * 用户的源是导入时写死的，站方一换域名就永远超时，而他看到的只是「搜不到」。
             * 改写在读取时做，列表里显示的地址也跟着变成新域名，不用重新导入。
             */
            .map { s ->
                val fixed = com.libretv.tv.data.SourceFix.migrate(s.apiUrl)
                if (fixed == s.apiUrl) s else s.copy(apiUrl = fixed)
            }
    }

    /**
     * 导入 txt 清单：解析 → 跳过与现有重复的 → 追加保存。
     * 返回 (新增数量, 跳过数量)，设置页拿它拼提示文案。
     */
    fun importVodSourcesText(text: String): Pair<Int, Int> {
        val parsed = parseVodText(text)
        if (parsed.isEmpty()) return 0 to 0

        val existing = getVodSources().toMutableList()
        val pos = HashMap<String, Int>()
        existing.forEachIndexed { i, s -> pos[normalizeApi(s.apiUrl)] = i }

        val added = mutableListOf<VodSource>()
        var dup = 0
        var renamed = 0
        for (p in parsed) {
            val key = normalizeApi(p.apiUrl)
            val idx = pos[key]
            if (idx == null) {
                pos[key] = -1 // 已进 added，同 key 再来就算重复
                added.add(p)
                continue
            }
            dup++
            // 早前按错误编码导入的源，名字已经是一串 U+FFFD（菱形问号）且无法还原。
            // 这份清单里的名字是对的，直接覆盖，用户重导一次就能把乱码洗干净。
            // 旧名字是乱码、或者已经退化成域名（都说明上次解码失败过），就用清单里的真名覆盖
            val oldName = existing[idx].name
            val degraded = isMojibake(oldName) || oldName == guessName(existing[idx].apiUrl)
            val realName = !isMojibake(p.name) && p.name != guessName(p.apiUrl)
            if (degraded && realName) {
                existing[idx] = existing[idx].copy(name = p.name)
                renamed++
            }
        }
        if (added.isNotEmpty() || renamed > 0) saveVodSources(existing + added)
        return added.size to dup
    }

    /** 把当前点播源导出成 txt 文本，方便换设备时复制带走 */
    fun exportVodSourcesText(): String =
        getVodSources().joinToString("\n") { "${it.name},${it.apiUrl}" }

    /**
     * 统一修正已知源的显示名。
     * 1.3.3 曾把它错写成"日源资源"，存进 prefs 的老设备、以及误用旧默认列表的新装设备都会带着错名字，
     * 与其依赖一次性迁移，不如每次读取时按接口地址归一，永远显示对。
     */
    private fun fixKnownName(src: VodSource): VodSource = when {
        src.apiUrl.contains("ryzyw.com") -> src.copy(name = "如意资源网")
        else -> src
    }

    fun saveVodSources(sources: List<VodSource>) {
        val data = sources.joinToString("\n") {
            // 名字里的竖线和换行会把「名称|地址」这条格式撑坏：
            // 读回来时一行变两行、或者地址被截成半个名字，首页就会拿着一个
            // 根本不是 URL 的字符串去发起请求。落盘前统一洗一遍。
            val n = it.name.replace("\r", " ").replace("\n", " ").replace("|", "/").trim()
            "$n|${it.apiUrl.trim()}"
        }
        prefs.edit().putString("vod_sources", data).apply()
        // 「当前使用的源」被删掉（或换了地址）之后这个记录就是悬空的：
        // 首页会拿着一个清单里已经不存在的 api 去请求。跟着清掉，让它退回按规则挑。
        val act = activeVodApi()
        if (act.isNotBlank() && sources.none { it.apiUrl == act }) {
            prefs.edit().remove("vod_active_api").apply()
        }
    }

    /** 记住上次测速选出的最快源，供搜索页等场景复用，避免每次重新探测 */
    fun saveBestVodApi(api: String) {
        prefs.edit().putString("best_vod_api", api).apply()
    }

    fun getBestVodApi(): String = prefs.getString("best_vod_api", "").orEmpty()

    /**
     * 改一个直播源的地址。
     *
     * `live_sources` 里那一行就是源的唯一标识（别名表、「使用中」记录都按它存），
     * 所以换地址不是"改个字段"，是**换身份**：
     * 1. 旧行从列表里去掉、新地址填回原来的位置（顺序不能乱，用户按下标删除）；
     * 2. 名字跟着搬过去，旧 key 下的别名清掉（否则下次再添回老地址会带着旧名字）；
     * 3. 如果换的正好是「使用中」那个，记录也要指向新地址，否则进直播页会照着
     *    一个已经不存在的 ref 去加载，表现是"改完地址就黑屏"；
     * 4. 旧地址的频道缓存作废。
     *
     * 新地址已经在列表里时按「合并」处理：删掉本行、保留原来那条，不产生重复项。
     */
    fun replaceLiveSource(oldRef: String, newUrl: String, name: String = "") {
        val list = getLiveSources().toMutableList()
        val at = list.indexOf(oldRef)
        val url = newUrl.trim()
        if (at < 0 || url.isBlank()) return

        if (url == oldRef) {
            // 只改了名字
            setLiveAlias(url, name)
            return
        }

        if (list.contains(url)) {
            list.removeAt(at)
        } else {
            list[at] = url
        }
        saveLiveSources(list)

        if (name.isNotBlank()) setLiveAlias(url, name)
        setLiveAlias(oldRef, "")
        if (getActiveLiveUrl() == oldRef) saveActiveLiveUrl(url)
        LiveSourceLoader.invalidate(oldRef)
    }
}

/**
 * 导入直播源的结算结果。
 *
 * 只有两种成功形态：
 * - 落地成一份本地频道文件（[localRef] 非空，[localChannels] 是其中的频道数）；
 * - 追加了若干订阅地址（[added] 新增 / [dup] 已在列表里）。
 * [error] 非空表示整份文件没法用，界面直接把这句话显示出来。
 */
data class LiveImport(
    val localRef: String = "",
    val localChannels: Int = 0,
    val added: Int = 0,
    val dup: Int = 0,
    /** 这次导入顺带清掉的「误加单路源」条数（老版本把频道表当订阅清单留下的） */
    val removedSources: Int = 0,
    val error: String = "",
    /** 解析出的订阅地址，只在类内流转；对外结算见 [SourceManager.importLiveSources] */
    val urls: List<String> = emptyList()
) {
    val ok: Boolean get() = error.isBlank()
}
