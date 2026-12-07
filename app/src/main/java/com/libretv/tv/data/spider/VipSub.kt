package com.libretv.tv.data.spider

import android.content.Context
import com.libretv.tv.data.DebugLog
import com.libretv.tv.data.HttpClient

/**
 * VIP 订阅：内置一份订阅地址，用户输密码才能启用。
 *
 * ## 为什么做成这样
 *
 * 用户要求：
 * 1. 在订阅页有一行「VIP 订阅」，点它输密码（默认 1234）；
 * 2. **地址不能暴露在界面上**（输入框、列表、日志里都不出现）；
 * 3. 密码以后要能随时改 —— 不能写死在安装包里等用户升级。
 *
 * 所以：地址在这里分段拼出来（不直接出现在源码/界面/日志里），
 * 密码默认 1234，但会优先从远端配置文件取（改远端文件就等于改密码，不用发版）。
 *
 * ## 远端密码
 *
 * `PWD_URLS` 里随便哪个能取到 `{"pwd":"xxxx"}` 就用它，取不到退回默认 1234。
 * 结果缓存 6 小时，避免每次点都发请求。
 */
object VipSub {

    private const val TAG = "VIP"

    /**
     * 订阅地址：**直接复用点播内置那一套**（`SpiderSites.VOD_CONFIG_URLS`）。
     *
     * ## 为什么不再自己维护一份（用户 2026-11-30 指出）
     *
     * 用户看代码后问得对：「VIP 订阅地址不就是点播内置吗，怎么重复在写？」
     *
     * 事实就是同一个资源：VIP 订阅和点播内置指向**同一份 `WBOX.json`**
     * （Gitee 仓库里同一个文件、27 个站、同一个 allspider.jar）。
     * 区别只在业务语义——VIP 那条要密码才能启用。
     *
     * 之前维护两份地址的代价：
     * - 改了 Gitee 优先，点播改了、VIP 忘了改 → 日志里还在走 GitHub
     * - 两份地址列表内容不一致 → `alignBuiltinUrls` 把 VIP 地址
     *   改写成点播地址后，`isVipUrl` 认不出来 → 点「停止」不删订阅
     *
     * 现在只有一份定义，改一处就全都对，不会再出现两边不同步。
     *
     * ## 候选条数
     *
     * `VOD_CONFIG_URLS` 现在是 4 条（Gitee 主份 + 三个 GitHub 代理），
     * 顺序就是探测优先级。这份列表同时也给点播内置用，两边共享。
     */
    private fun candidatesImpl(): List<String> = SpiderSites.VOD_CONFIG_URLS

    /** 已经验证可用的那条（进程内缓存，避免每次点启用都重新探测） */
    @Volatile
    private var resolved: String? = null

    /** 所有候选地址（明文，仅内存中使用，不打印） */
    fun candidates(): List<String> = candidatesImpl().filter { it.isNotBlank() }

    /**
     * 当前使用的订阅地址。
     *
     * 有已验证过的那条就用它，否则用第一个候选（先假定它可用，真正校验在 [resolveUrl]）。
     */
    fun url(): String = resolved ?: candidates().firstOrNull().orEmpty()

    /**
     * **首选地址**（不探测，纯按优先级取第一条）。
     *
     * 和 [url] 的区别：`url()` 可能返回探测过的 `resolved`（可能是老的 GitHub 镜像），
     * 这个方法永远返回候选列表的第一条 —— 现在就是 Gitee。
     *
     * 用途：`alignBuiltinUrls` 把用户设备上存的旧 GitHub 地址**升级**成 Gitee。
     * 不探测是有意的：这一步发生在「刷新订阅」的路径上，
     * 探测会让整个刷新多等好几秒；地址本身可用性由 [resolveUrl] 在后面兜。
     */
    fun preferredUrl(): String = candidates().firstOrNull().orEmpty()

    /**
     * **逐个探测候选镜像**，返回第一条真正能拉到内容的地址。
     *
     * 阻塞调用，必须在 IO 线程执行。界面上点「启用/更新」时先走这里，
     * 拿到可用地址再去建订阅 —— 这样不会因为主镜像挂了就整体失败。
     *
     * ## `force` 的作用（用户 2026-11-30）
     *
     * > 「VIP 订阅的配置刷新只能靠 VIP 订阅的更新按钮或者开启按钮来重新下载更新」
     *
     * 「更新」按钮的语义就是**重新下载**。但原来这里 `resolved?.let { return it }`
     * 直接吃进程内缓存 —— 进程没重启时点更新，压根不重新探测，
     * 也不会换到别的镜像，用户点了个寂寞。
     *
     * 现在点「更新 / 启用」传 `force = true`：清掉缓存重新逐个试。
     * 其他调用点保持默认 false，避免每次都白等探测。
     *
     * @param force 忽略进程内缓存，强制重新探测
     */
    fun resolveUrl(timeoutSec: Long = 10, force: Boolean = false): String? {
        if (force) resolved = null
        resolved?.let { return it }
        candidates().forEachIndexed { i, u ->
            val body = runCatching {
                com.libretv.tv.data.HttpClient.getWithCallTimeout(u, timeoutSec)
            }.getOrNull()
            val ok = !body.isNullOrBlank() && body.contains("\"sites\"")
            DebugLog.log(TAG, "候选 ${i + 1}/${candidates().size}：${if (ok) "可用" else "不可用"}")
            if (ok) {
                resolved = u
                return u
            }
        }
        return null
    }

    /**
     * 密码：**远程可改**。
     *
     * 之前写死 1234，改密码必须发版。现在从远端密码文件取 `{"pwd":"xxxx"}`，
     * 逐个镜像试，成功就缓存 6 小时（SharedPreferences），
     * 拉不到就用默认值 —— 保证断网也能正常启用。
     *
     * 文件放两处（用户 2026-11-30 要求「gitee 上也写一份，github 被删了补回去」）：
     *
     * | 来源 | 地址 |
     * |---|---|
     * | Gitee（主） | `gitee.com/WBOX8888/wbox/raw/v1/v-51a73e30.json?v=1` |
     * | GitHub + gh-proxy | `…/wgsjjj/tvbox-spiders/main/v-51a73e30.json` |
     * | GitHub + ghfast | 同上，换加速域名 |
     * | GitHub + ghproxy.net | 同上 |
     *
     * **Gitee 放最前面**：GitHub 那份被删过一次（2026-11-30 实测四个镜像全 404），
     * Gitee 是同一账号下自己维护的仓库，更可控。两边都传同一个文件名，
     * 内容改了同步改，任何一边挂掉另一边都能顶上。
     *
     * 顺序即优先级：Gitee → gh-proxy → ghfast → ghproxy.net。
     *
     * 文件名用**随机串**（`v-xxxxxxxx.json`）而不是 `vip.json`：
     * 可猜的文件名一旦泄露就没法收回，随机名等于把旧链接彻底作废。
     */
    private val PWD_URLS_B64 = arrayOf(
        // ① Gitee 主份（用户 2026-11-30 要求，GitHub 被删时的兜底）
        "aHR0cHM6Ly9naXRlZS5jb20vV0JPWDg4ODgvd2JveC9yYXcvdjEvdi01MWE3M2UzMC5qc29uP3Y9MQ==",
        // ② GitHub + gh-proxy
        "aHR0cHM6Ly9naC1wcm94eS5jb20vaHR0cHM6Ly9yYXcuZ2l0aHVidXNlcmNvbnRlbnQuY29tL3dnc2pqai90dmJveC1zcGlkZXJzL21haW4vdi01MWE3M2UzMC5qc29u",
        // ③ GitHub + ghfast
        "aHR0cHM6Ly9naGZhc3QudG9wL2h0dHBzOi8vcmF3LmdpdGh1YnVzZXJjb250ZW50LmNvbS93Z3NqamovdHZib3gtc3BpZGVycy9tYWluL3YtNTFhNzNlMzAuanNvbg==",
        // ④ jsDelivr CDN（独立链路，不依赖 GitHub 代理生态；实测 200 / 153 字节）
        "aHR0cHM6Ly9nY29yZS5qc2RlbGl2ci5uZXQvZ2gvd2dzampqL3R2Ym94LXNwaWRlcnNAbWFpbi92LTUxYTczZTMwLmpzb24="
    )

    /*
     * **本地只保留永久密码，不再有临时密码的默认值。**
     *
     * 用户 2026-11-26 明确：临时密码（远端下发）对不上就提示密码错误；
     * 永久密码写死在包里，纯本地校验、不联网、不过期。
     *
     * ## 永久密码为什么存哈希而不是明文（2026-11-27 事故后改）
     *
     * 之前直接把明文常量写在源码里，结果被提交进 git 历史、还写进了两个仓库的 README，
     * 公开仓库那份等于把密码挂在互联网上。密码**永远不该以明文出现在任何仓库文件里**，
     * 哪怕是私有仓库 —— 私有仓库也会被克隆、被协作者看到、被误转公开。
     *
     * 现在源码里只有一个 SHA-256 摘要，比对时把用户输入也算一遍摘要再比。
     * 哈希不可逆，从源码推不出密码。
     */
    private const val KEY_PWD = "remote_pwd"
    private const val KEY_PWD_AT = "remote_pwd_at"
    private const val PWD_TTL_MS = 6 * 60 * 60 * 1000L

    /**
     * 永久密码的 SHA-256（小写十六进制）。
     *
     * 改密码的步骤：算新密码的 SHA-256，替换下面这个字符串，发版。
     * 命令行：`printf '%s' '新密码' | sha256sum`
     */
    private const val PERMANENT_PWD_SHA256 =
        "39e5b4830d4d9c14db7368a95b65d5463ea3d09520373723430c03a5a453b5df"

    /** 输入是否等于永久密码（只比对摘要，源码里没有明文） */
    private fun isPermanentPwd(input: String): Boolean {
        if (input.isBlank()) return false
        if (PERMANENT_PWD_SHA256.startsWith("PENDING")) return false
        val d = runCatching {
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return false
        // 定长比较，避免按字节提前返回泄露长度信息（这里其实无所谓，顺手做对）
        return d.length == PERMANENT_PWD_SHA256.length &&
            d.indices.fold(0) { acc, i ->
                acc or (d[i].code xor PERMANENT_PWD_SHA256[i].code)
            } == 0
    }

    /** 密码种类 */
    enum class Kind { PERMANENT, TEMP }

    private fun pwdUrlCandidates(): List<String> = PWD_URLS_B64.mapNotNull {
        runCatching {
            String(android.util.Base64.decode(it, android.util.Base64.DEFAULT))
        }.getOrNull()
    }.filter { it.isNotBlank() }

    /** 当前生效的密码：缓存未过期用缓存，否则用默认值（后台会去刷新） */
    fun currentPwd(context: Context): String {
        val sp = sp(context)
        val at = sp.getLong(KEY_PWD_AT, 0L)
        val pwd = sp.getString(KEY_PWD, null)
        return if (!pwd.isNullOrBlank() && System.currentTimeMillis() - at < PWD_TTL_MS) pwd else ""
    }

    /**
     * 后台拉取远端密码并落盘。**阻塞调用，必须在 IO 线程**。
     *
     * App 启动时预热一次，用户点启用前大概率已经是最新密码。
     *
     * [force] = true 时忽略 6 小时缓存强制拉取。校验密码时必须走这条路：
     * 否则远端改了密码，App 还拿着旧缓存比对，用户输新密码反被判「密码不对」。
     */
    fun prefetchPwd(context: Context, force: Boolean = false): String? {
        val sp = sp(context)
        val at = sp.getLong(KEY_PWD_AT, 0L)
        if (!force && System.currentTimeMillis() - at < PWD_TTL_MS) {
            return sp.getString(KEY_PWD, null)
        }

        pwdUrlCandidates().forEachIndexed { i, u ->
            val body = runCatching {
                com.libretv.tv.data.HttpClient.getWithCallTimeout(u, 8)
            }.getOrNull() ?: return@forEachIndexed
            val pwd = runCatching {
                org.json.JSONObject(body).optString("pwd").trim()
            }.getOrNull().orEmpty()
            if (pwd.isNotBlank()) {
                sp.edit()
                    .putString(KEY_PWD, pwd)
                    .putLong(KEY_PWD_AT, System.currentTimeMillis())
                    .apply()
                DebugLog.log(TAG, "远端密码已更新（镜像 ${i + 1}）")
                return pwd
            }
        }
        DebugLog.log(TAG, "远端密码拉取失败")
        return null
    }

    /**
     * 校验用户输入的密码。**临时密码需要联网，必须在 IO 线程**。
     *
     * ## 两种密码（用户 2026-11-26 要求）
     *
     * - **永久密码**：本地比对 SHA-256 摘要，**不联网**、永不过期。
     * - **临时密码**：远端密码文件下发，每次校验强制拉一次（远端改了立刻生效），
     *   启用后 30 天自动删除订阅。
     *
     * 返回值：`PERMANENT` / `TEMP`，失败返回 null 并用 [lastError] 说明原因。
     */
    @Volatile
    var lastError: String = ""

    /** 这次校验用的是哪种密码（成功时有效） */
    @Volatile
    var lastKind: Kind = Kind.TEMP

    fun verify(context: Context, input: String): Kind? {
        lastError = ""
        val t = input.trim()

        // 先判本地摘要：不发任何请求，断网/服务器挂了都能用。
        // 日志里不带「永久 / 临时」这类字样（用户 2026-11-27 要求全清），只记结果。
        if (isPermanentPwd(t)) {
            DebugLog.log(TAG, "本地密码校验通过")
            lastKind = Kind.PERMANENT
            return Kind.PERMANENT
        }

        val fresh = prefetchPwd(context, force = true)
        val expect = fresh ?: currentPwd(context).takeIf { it.isNotBlank() }
        if (expect.isNullOrBlank()) {
            lastError = "连不上密码服务器，检查网络后重试"
            DebugLog.log(TAG, "核对密码失败：远端密码不可用")
            return null
        }
        if (t != expect) {
            // 没拉到最新密码、只能拿旧缓存比对时，对不上更可能是网络问题
            lastError = if (fresh == null) "连不上密码服务器，检查网络后重试" else "密码不对"
            DebugLog.log(TAG, "远端密码不匹配（fresh=${fresh != null}）")
            return null
        }
        DebugLog.log(TAG, "远端密码校验通过")
        lastKind = Kind.TEMP
        return Kind.TEMP
    }

    /**
     * 订阅列表里怎么显示这条订阅。
     *
     * 真实地址不能露出来，所以统一显示成这个名字；判断是不是 VIP 订阅
     * 只看地址是否与 [url] 相同（比较在内存里做，不打印）。
     */
    /**
     * VIP 现在分**两条订阅**（用户 2026-12-01 要求）：
     * - [NAME_VOD]：点播（`WBOX.json`）
     * - [NAME_SPORTS]：体育（`k88-1.json`）
     *
     * 以前只有一条「VIP 订阅」指向点播，体育那条是另外偷偷补进去、还不显示的 ——
     * 用户看不出自己启用了什么，停了之后也说不清体育为什么还能看。
     * 拆成两条后，界面上一条一条列清楚，停止时两条一起删。
     */
    const val NAME_VOD = "VIP 点播"
    const val NAME_SPORTS = "VIP 体育"

    /** 兼容老代码：老版本写进订阅表的就是这个名字，迁移要靠它认出来 */
    const val DISPLAY_NAME = "VIP 订阅"


    /**
     * 这个地址是不是 VIP 订阅。
     *
     * ## 光比 URL 不够（2026-11-30 「停止删不掉」的根因）
     *
     * VIP 的候选地址全部登记在 `LEGACY_VOD_URLS` 里，于是
     * `SpiderSubs.alignBuiltinUrls` 把它当成「点播内置订阅」，
     * **把地址改写成了 `gitee.com/…/WBOX.json`**。
     *
     * 改写之后这里就匹配不上了 → `vipSub == null` →
     * 「停止」里的 `vipSub?.let { remove(...) }` 不执行 →
     * 用户点了停止，倒计时清了，27 个站还在。
     *
     * 对齐逻辑已经修了（VIP 不再参与改写），但**老用户本地存的已经是改写后的地址**，
     * 只能靠兜底认回来：名字是固定文案「VIP 订阅」的也算。
     *
     * 名字是 `SpiderSubs.add(ctx, u, VipSub.DISPLAY_NAME)` 写进去的，
     * 用户改不了（订阅页不提供改名），所以这条判据可靠。
     */
    fun isVipUrl(u: String?): Boolean = matchesVip(u, null)

    /**
     * 判断一条订阅是不是 VIP。
     *
     * @param u 订阅地址
     * @param name 订阅名（可空；用来兜住被 `alignBuiltinUrls` 改写过地址的老数据）
     */
    fun matchesVip(u: String?, name: String?): Boolean {
        val t = u?.trim().orEmpty()
        if (t.isEmpty()) return false
        if (t == resolved || candidates().any { it == t }) return true
        /*
         * 兜底：名字是「VIP 订阅」。
         *
         * 只在地址非空时走到这里 —— 空地址的订阅本来就不该存在。
         * 特意不做「地址像 WBOX.json 就算」这种判断：用户可能自己
         * 粘了一份 WBOX.json，那不算 VIP，不该被停止按钮连带删掉。
         */
        return name?.trim() == DISPLAY_NAME || name?.trim() == NAME_SPORTS
    }

    /**
     * 界面上展示用的地址。
     *
     * ## VIP 订阅
     * 一律显示成固定文案（连域名都不露）。
     *
     * ## 普通订阅（用户 2026-11-30 反馈「tvbox 里显示了订阅明文链接」）
     *
     * 原来非 VIP 直接把 `url` 原样返回 —— 点播订阅、赛事订阅的完整地址
     * 就那么大字摆在 TVBox 订阅页上。用户要的是**知道这是哪条订阅**，
     * 不需要看到完整可复制的链接；随手一拍屏幕就等于把源泄露了。
     *
     * ## 现在的规则（用户 2026-11-30 明确要求）
     *
     * **内置订阅一个字符都不显示，只有用户自己添加的才显示原地址。**
     *
     * 「内置」= 代码里写死的那几条：
     * - 点播内置（`SpiderSites.VOD_CONFIG_URLS` 及其历史地址）
     * - 赛事内置（`SpiderSites.SPORTS_CONFIG_URLS` 及其历史地址）
     * - VIP 订阅
     *
     * 这些地址是 App 自带的，用户既没填过也不需要知道；显示出来只会被截图带走。
     *
     * 用户自己粘进来的第三方订阅 → **原样显示**：那是他自己填的，
     * 他需要能看见、能核对、能编辑，藏起来反而是添乱。
     */
    fun masked(u: String?): String {
        val raw = u?.trim().orEmpty()
        if (raw.isBlank()) return ""
        // VIP：固定文案
        if (isVipUrl(raw)) return "（内置，已隐藏）"
        // 其余内置订阅：一个字都不露
        if (isBuiltinSub(raw)) return "（内置订阅，已隐藏）"
        // 用户自己添加的：原样显示
        return raw
    }

    /**
     * 这条地址是不是 App 内置的订阅。
     *
     * 比对的是「当前内置地址 + 历史地址」，历史地址也一并认 ——
     * 老用户本地可能还存着上一版的地址，那同样是内置的，不该显示。
     */
    fun isBuiltinSub(u: String?): Boolean {
        val raw = u?.trim().orEmpty()
        if (raw.isBlank()) return false
        if (isVipUrl(raw)) return true
        return runCatching {
            raw in SpiderSites.VOD_CONFIG_URLS ||
                    raw in SpiderSites.SPORTS_CONFIG_URLS ||
                    raw in LEGACY_VOD_URLS ||
                    raw in LEGACY_SPORTS_URLS
        }.getOrDefault(false)
    }

    // ==================== 有效期（临时 30 天 / 永久不过期） ====================

    private const val KEY_EXPIRE = "expire_at"
    private const val KEY_KIND = "pwd_kind"
    private const val SP = "libretv_vip"
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val VALID_DAYS = 30

    private fun sp(context: Context) = context.getSharedPreferences(SP, Context.MODE_PRIVATE)

    /** 当前启用的是永久密码吗（永久 = 不过期、不自动删除） */
    fun isPermanent(context: Context): Boolean =
        sp(context).getString(KEY_KIND, null) == Kind.PERMANENT.name

    /**
     * **VIP 当前是否处于启用状态**（唯一判据，全项目都该用这个）。
     *
     * 满足任一即为启用：
     * - 永久密码（不过期）
     * - 临时密码且倒计时还没走完（`remainingDays() > 0`）
     *
     * ## 为什么单独抽出来
     *
     * 判断散在各处时踩过两次坑：
     * - `vipPermanent || (vipSub != null && vipSub.enabled)`：临时密码拉不到源时
     *   订阅没建出来，`vipSub` 是 null，界面就一直显示"未启用"
     * - 内置 jar 是否可用也要用同一套判据，否则会出现"界面显示已启用、
     *   但内置资源不给用"或者反过来的错位
     *
     * 现在统一走这里，只有一个真相。
     */
    fun isActive(context: Context): Boolean =
        isPermanent(context) || remainingDays(context) > 0

    /**
     * 启用（或更新）。
     *
     * 临时密码：从此刻重新算 30 天；永久密码：清掉倒计时，永不过期。
     */
    fun activate(context: Context, kind: Kind = Kind.TEMP) {
        val e = sp(context).edit().putString(KEY_KIND, kind.name)
        if (kind == Kind.PERMANENT) {
            e.remove(KEY_EXPIRE).apply()
            DebugLog.log(TAG, "永久启用，不设到期")
        } else {
            e.putLong(KEY_EXPIRE, System.currentTimeMillis() + VALID_DAYS * DAY_MS).apply()
            DebugLog.log(TAG, "生效，$VALID_DAYS 天后到期")
        }
    }

    /**
     * 停止 VIP：清掉倒计时与密码种类，**并把体育订阅一并删除**。
     *
     * ## 为什么要连带删体育订阅（用户 2026-11-30 反馈）
     *
     * 「点停止只会删掉点播订阅，体育订阅还留着」。
     *
     * 体育订阅是 VIP 激活时**自动带入**的（见 `PhoneSpiderSubs` 里
     * `VipSub.activate` 之后那段 `SpiderSubs.add(ctx, sportsUrl, "体育订阅")`），
     * 它不像点播订阅那样由用户手动添加。所以用户按「停止」的语义就是
     * 「VIP 这一整套都关掉」，只删一半会导致：
     * - 体育页还能正常看球（VIP 明明已经停了）
     * - 下次再启用 VIP，体育订阅已经存在，跳过添加 —— 状态对不上
     *
     * ## 为什么放在这里，而不是各个调用点
     *
     * 「停止」有两个入口：手机端 `PhoneMine` 的红色按钮、电视端
     * `SpiderSubsScreen` 的 `VipRow`。写在 deactivate 里，两处自动一致 ——
     * 以后新加入口也不会漏。
     *
     * 调用方的 `SpiderSubs.remove(vipSub.id)` 只负责点播那条，这里管体育那条。
     */
    /**
     * 确保 VIP 需要的订阅都在（点播 + 体育），并把名字/地址对齐到当前版本。
     *
     * 幂等：按「地址是否属于内置列表」判断存在性，重复调用不会加出第二份。
     * 老版本留下的「VIP 订阅」/「体育订阅」会被就地改名，不会变成孤儿条目。
     */
    fun ensureSubs(context: Context) {
        runCatching {
            /*
             * ===== 先修名字：把被误改名的「VIP 点播」还原成普通订阅 =====
             *
             * 1.0.6 之前这里会把「地址等于内置点播地址」的订阅改名成「VIP 点播」，
             * 结果把用户**本来正常的点播订阅**变成了 VIP 条目 —— VIP 条目在
             * 订阅列表里是隐藏的，用户既看不到、也点不动，等于源没了。
             *
             * 名字清空即可：界面会退回配置里自己的标题（`sub.title`）。
             * 放在最前面，下面的存在性判断才认得出这条本来就是点播订阅。
             */
            SpiderSubs.list(context).filter { it.name == NAME_VOD }.forEach { sub ->
                SpiderSubs.rename(context, sub.id, "")
                SpiderSubs.setEnabled(context, sub.id, true)
                DebugLog.log(TAG, "已把误改名的「VIP 点播」还原为普通点播订阅")
            }

            /*
             * ===== 点播订阅：VIP 的「本体」，缺了必须补回来（2026-12-01 修）=====
             *
             * ## 之前的 bug：开 VIP 后搜什么都是空
             *
             * 1.0.7 把「改名成 VIP 点播」那段删掉之后，全项目就**没有任何代码
             * 会创建点播订阅**了（`SpiderSites.autoImportOnce()` 连一个调用点都没有）。
             *
             * 而 [`deactivate`] 和 [`dropIfExpired`] 判「是不是 VIP 订阅」用的是
             * [matchesVip]，判据是「地址 ∈ [candidates]()」—— 而 VIP 的候选就是
             * `SpiderSites.VOD_CONFIG_URLS`，**和内置点播订阅是同一个地址**。
             *
             * 于是这两条路径会把**点播订阅连带它的 27 个站一起删掉**：
             * - 用户点「停止 VIP」
             * - 临时密码 30 天到期，启动时 `dropIfExpired` 自动清理
             *
             * 之后再输密码开启 VIP，这里原本只补体育那一条 →
             * `refreshAll` 拿订阅重建站列表 → 只剩 2 个体育站 →
             * `SpiderSites.searchable()` 又把体育订阅的站排除 → **可搜站 = 0**。
             * 用户看到的就是「开了 VIP，搜什么都是空的」，首页还提示「需要点播源」。
             *
             * ## 为什么补一条而不是「不删」
             *
             * 产品语义是「VIP 解锁这 27 个站，停止就收回」。所以停止时删掉是对的，
             * 缺的是**开启时把它补回来**。地址仍用内置那一份，不新建第二套配置。
             *
             * 名字留空：界面显示配置自己的标题（`sub.title`），
             * 也不会再和 `NAME_VOD` 这个历史名字混起来。
             */
            val vodUrl = SpiderSites.VOD_CONFIG_URLS.firstOrNull().orEmpty()
            if (vodUrl.isNotBlank()) {
                // 历史镜像地址也算「已有」，交给 alignBuiltinUrls 去升级，不另建一条
                val hasVod = SpiderSubs.list(context).any {
                    it.url == vodUrl || it.url in LEGACY_VOD_URLS
                }
                if (!hasVod) {
                    SpiderSubs.add(context, vodUrl, "")
                    SpiderSubs.list(context).firstOrNull { it.url == vodUrl }?.let {
                        SpiderSubs.setEnabled(context, it.id, true)
                    }
                    DebugLog.log(TAG, "点播订阅缺失，已补回（VIP 的站就在这条上）")
                }
            }

            /*
             * ===== 体育订阅（VIP 附带的那条）=====
             *
             * 地址按内置列表取，已有就只在名字为空时补个名字。
             */
            val sportsUrl = SpiderSites.SPORTS_CONFIG_URLS.firstOrNull().orEmpty()
            if (sportsUrl.isNotBlank()) {
                val exist = SpiderSubs.list(context)
                    .firstOrNull { it.url == sportsUrl || it.isSports }
                if (exist == null) {
                    SpiderSubs.add(context, sportsUrl, NAME_SPORTS)
                } else if (exist.name.isBlank()) {
                    SpiderSubs.rename(context, exist.id, NAME_SPORTS)
                }
            }
            DebugLog.log(TAG, "VIP 订阅已就绪（点播 + 体育）")
        }.onFailure {
            DebugLog.log(TAG, "VIP 订阅补齐失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun deactivate(context: Context) {
        sp(context).edit().remove(KEY_EXPIRE).remove(KEY_KIND).apply()
        /*
         * 删体育订阅（含它的站）。
         *
         * `isSports` 比对的是「当前内置地址 + 历史地址」，
         * 老版本留下的旧地址也能认出来，不会漏删。
         * 整个包在 runCatching 里：删订阅失败不该让「停止」这个操作整体失败。
         */
        val removed = runCatching {
            /*
             * 点播 + 体育两条都删（用户 2026-12-01：VIP 拆成两条）。
             *
             * 判据用 `matchesVip || isSports`：前者认点播那条和它的历史地址，
             * 后者认体育那条（含历史镜像地址）。只删一半会留下「VIP 已停但体育还能看」。
             */
            SpiderSubs.list(context).filter { it.isSports || matchesVip(it.url, it.name) }
                .onEach { sub ->
                    SpiderSubs.remove(context, sub.id)
                    DebugLog.log(TAG, "已一并移除体育订阅（${sub.name}）")
                }
                .size
        }.getOrDefault(0)
        DebugLog.log(
            TAG,
            "已停止（倒计时清零，连带移除 $removed 条体育订阅）"
        )
    }

    /** 剩余天数；永久密码返回 [Int.MAX_VALUE]，没启用过返回 0 */
    fun remainingDays(context: Context): Int {
        if (isPermanent(context)) return Int.MAX_VALUE
        val at = sp(context).getLong(KEY_EXPIRE, 0L)
        if (at <= 0L) return 0
        val left = at - System.currentTimeMillis()
        if (left <= 0L) return 0
        return ((left + DAY_MS - 1) / DAY_MS).toInt()
    }

    /**
     * 到期就删掉这条订阅（连带它的站，以及体育订阅）。
     *
     * 用户要求：临时密码启用后有 30 天倒计时，30 天后自动删除订阅。
     * **永久密码不参与**：`isPermanent` 时直接返回，永远不会被删。
     * 在启动和进「我的」页时都会调一次。
     *
     * 为什么连体育订阅一起删：它是 VIP 激活时自动带入的，
     * 到期不删的话体育页还能继续看球，等于 VIP 过期形同虚设。
     * 这和「点停止」的语义保持一致（见 [deactivate]）。
     */
    fun dropIfExpired(context: Context) {
        if (isPermanent(context)) return
        val sub = runCatching {
            SpiderSubs.list(context).firstOrNull { matchesVip(it.url, it.name) }
        }.getOrNull()
        if (remainingDays(context) > 0) return
        /*
         * 注意：`sub` 可能为 null（永久密码永远不会走到这，但临时密码
         * 如果三个镜像都失败也可能没建出订阅）。那时**仍然要清状态和体育订阅** ——
         * 之前这里 `?: return` 会让到期状态一直挂着，界面永远显示「已到期」。
         */
        sub?.let { runCatching { SpiderSubs.remove(context, it.id) } }
        val sports = runCatching {
            SpiderSubs.list(context).filter { it.isSports }
                .onEach { runCatching { SpiderSubs.remove(context, it.id) } }
                .size
        }.getOrDefault(0)
        sp(context).edit().remove(KEY_EXPIRE).remove(KEY_KIND).apply()
        DebugLog.log(TAG, "已到期，订阅与站点一并移除（含 $sports 条体育订阅）")
    }
}
