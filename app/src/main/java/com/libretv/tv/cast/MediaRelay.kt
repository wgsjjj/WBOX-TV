package com.libretv.tv.cast

import android.content.Context
import android.net.ConnectivityManager
import android.util.Base64
import com.libretv.tv.data.DebugLog
import fi.iki.elonen.NanoHTTPD
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * 手机侧媒体中转。
 *
 * 为什么需要它：资源站的 m3u8/mp4 基本都校验 Referer / User-Agent，
 * 电视的 DLNA 接收端只会裸着去拉，十有八九 403。做法是电视改拉手机，
 * 手机补上头再去拉源站，边收边转。
 *
 * 关键细节：
 * - m3u8 里的分片地址必须改写成走本机，否则分片还是电视直接去拉，照样 403；
 *   多级播放列表（master → variant）靠“拉回来发现还是 m3u8”递归覆盖。
 * - Range 必须透传，不然后端不支持拖进度。
 * - 这里只处理 GET，不存在 NanoHTTPD 认不出 SUBSCRIBE 的问题。
 */
class MediaRelay(private val context: Context) {

    private var server: NanoHttp? = null

    @Volatile
    private var headers: Map<String, String> = emptyMap()

    @Volatile
    var port: Int = 0
        private set

    @Volatile
    private var lastIp: String = ""

    /** 电视一共拉了多少次；第一下和每 50 次记一条，避免分片请求把日志刷爆 */
    private val served = java.util.concurrent.atomic.AtomicInteger(0)

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 起服务（幂等），返回本机端口 */
    @Synchronized
    fun ensureStarted(extraHeaders: Map<String, String>): Int {
        headers = extraHeaders
        val old = server
        if (old != null && old.isAlive) return port
        val s = NanoHttp(this)
        // 端口 0 = 让系统分配，避免撞上 PushServer 或别的 App
        runCatching {
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        }.onFailure {
            DebugLog.throwable(TAG, it)
            DebugLog.log(TAG, "中转服务启动失败：${it.message}")
            return 0
        }
        server = s
        port = s.listeningPort
        DebugLog.log(TAG, "中转服务已启动 端口 $port 本机 ${localIpv4()}")
        if (extraHeaders.isNotEmpty()) {
            DebugLog.log(TAG, "转发时附加请求头：" + extraHeaders.keys.joinToString())
        }
        return port
    }

    @Synchronized
    fun stop() {
        val p = port
        runCatching { server?.stop() }
        server = null
        port = 0
        if (p > 0) DebugLog.log(TAG, "中转服务已关闭 端口 $p")
    }

    fun isRunning(): Boolean = server?.isAlive == true

    /** 把源地址包装成电视能访问的手机地址 */
    fun proxyUrl(origin: String): String {
        val ip = localIpv4()
        // 选错网卡是「能搜到电视、一点投屏就连不上」的头号原因，IP 一变就记一条
        if (ip != lastIp) {
            lastIp = ip
            DebugLog.log(TAG, "中转地址用的本机 IP：$ip（有线/无线同时在网时最容易选错）")
        }
        val token = Base64.encodeToString(
            origin.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        // 路径上带个假扩展名：不少电视固件靠扩展名判断格式，
        // 光有 ?u=xxx 会让它把 m3u8 当未知文件直接拒绝。
        val ext = extensionOf(origin)
        return "http://$ip:$port/m.$ext?u=$token"
    }

    private fun extensionOf(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/')
        val ext = if (name.contains('.')) name.substringAfterLast('.').lowercase() else ""
        return if (ext.length in 2..5 && ext.all { it.isLetterOrDigit() }) ext else "bin"
    }

    private inner class NanoHttp(private val owner: MediaRelay) : NanoHTTPD(0) {

        override fun serve(session: IHTTPSession): Response {
            val n = served.incrementAndGet()
            if (n == 1) {
                DebugLog.log(TAG, "电视开始拉流，来自 ${session.remoteIpAddress}")
            }

            val token = session.parameters["u"]?.firstOrNull()
            if (token == null) {
                // 播放列表里还有没被改写到的相对地址时，电视就会请求这种裸路径
                DebugLog.log(TAG, "电视请求里没有 u 参数：${session.uri}（播放列表可能漏改了地址）")
                return newFixedLengthResponse(
                    Response.Status.BAD_REQUEST, "text/plain", "missing u"
                )
            }

            val origin = try {
                String(Base64.decode(token, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
            } catch (e: Exception) {
                DebugLog.log(TAG, "中转令牌解不开：${e.javaClass.simpleName}")
                return newFixedLengthResponse(
                    Response.Status.BAD_REQUEST, "text/plain", "bad u"
                )
            }

            return try {
                proxy(origin, session)
            } catch (e: Exception) {
                DebugLog.throwable(TAG, e)
                DebugLog.log(TAG, "中转失败 ${shortUrl(origin)}：${e.message}")
                newFixedLengthResponse(
                    Response.Status.INTERNAL_ERROR, "text/plain", e.message.orEmpty()
                )
            }
        }
    }

    private fun proxy(origin: String, session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        val builder = Request.Builder().url(origin).get()
        for ((k, v) in headers) {
            runCatching { builder.header(k, v) }
        }
        // 电视要拖进度时会把 Range 带过来，原样转给源站
        session.headers["range"]?.let { runCatching { builder.header("Range", it) } }

        val resp = http.newCall(builder.build()).execute()
        if (resp.code >= 400) {
            // 这就是「投上去电视黑屏」最常见的原因：源站不让裸拉
            DebugLog.log(
                TAG,
                "源站 ${resp.code} ${shortUrl(origin)}" +
                        if (headers.isEmpty()) "（没带请求头，多半要 Referer/UA）" else "（已带 ${headers.size} 个请求头）"
            )
        }
        val body = resp.body
            ?: return NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.NOT_FOUND, "text/plain", "no body"
            )

        val finalUrl = resp.request.url.toString()
        val mime = resp.header("Content-Type")
            ?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }
            ?: MediaMeta.mimeOf(origin)

        // 有些采集站把 m3u8 当 text/plain 发、地址也没有 .m3u8 后缀，
        // 光看响应头判断不出来。peek 前 7 个字节认一下 #EXTM3U 头。
        val sniffedHls = !isPlaylist(finalUrl, mime) && runCatching {
            val peek = body.source().peek()
            peek.request(7)
            peek.readUtf8(7).startsWith("#EXTM3U")
        }.getOrDefault(false)

        // 播放列表要改写成分片也走手机；分片/视频则原样透传
        if (isPlaylist(finalUrl, mime) || sniffedHls) {
            val text = body.string()
            val rewritten = rewritePlaylist(text, finalUrl)
            body.close()
            DebugLog.log(
                TAG,
                "改写播放列表：${text.lineSequence().count { it.isNotBlank() && !it.trimStart().startsWith("#") }} 个地址" +
                        "${if (sniffedHls && !isPlaylist(finalUrl, mime)) "（靠 #EXTM3U 头认出来的）" else ""}"
            )
            return NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.OK,
                "application/vnd.apple.mpegurl",
                rewritten
            ).apply {
                addHeader("Cache-Control", "no-cache")
            }
        }

        val status = if (resp.code == 206) NanoHTTPD.Response.Status.PARTIAL_CONTENT
        else NanoHTTPD.Response.Status.OK

        val length = body.contentLength()
        val stream: InputStream = body.byteStream()
        val response = if (length >= 0) {
            NanoHTTPD.newFixedLengthResponse(status, mime, stream, length)
        } else {
            NanoHTTPD.newChunkedResponse(status, mime, stream)
        }
        response.addHeader("Accept-Ranges", "bytes")
        resp.header("Content-Range")?.let { response.addHeader("Content-Range", it) }
        resp.header("Content-Encoding")?.let { response.addHeader("Content-Encoding", it) }
        if (shouldLogChunk()) {
            DebugLog.d(TAG) {
                "转发 $mime ${if (status == NanoHTTPD.Response.Status.PARTIAL_CONTENT) "206" else "200"}" +
                        " ${if (length >= 0) "${length}B" else "长度未知"} 第 ${served.get()} 次 ${shortUrl(finalUrl)}"
            }
        }
        return response
    }

    /**
     * 分片请求一秒可能好几个，逐条打会把 300 条环形缓冲刷爆、把起播前后的关键信息挤掉。
     * 只记第一下和每 50 次一条 —— 足够看出"电视还在不在拉"。
     */
    private fun shouldLogChunk(): Boolean {
        val n = served.get()
        return n <= 1 || n % 50 == 0
    }

    /** 日志用：URL 只留到路径，query 丢掉（签名参数动辄几百字符） */
    private fun shortUrl(url: String): String = url.substringBefore("?").take(100)

    private fun isPlaylist(url: String, mime: String): Boolean =
        mime.contains("mpegurl", true) || url.substringBefore('?').lowercase().endsWith(".m3u8")

    /**
     * 把播放列表里的地址全部改写成走手机。
     * 分片、二级播放列表、加密密钥（#EXT-X-KEY）、初始化段（#EXT-X-MAP）都要管，
     * 漏掉密钥的话电视拿不到 key，画面直接黑，日志里只有一句 403。
     */
    private fun rewritePlaylist(text: String, baseUrl: String): String {
        val sb = StringBuilder(text.length + 512)
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> sb.append(raw)
                line.startsWith("#") -> sb.append(rewriteTagUris(line, baseUrl))
                else -> sb.append(proxyUrl(resolve(baseUrl, line)))
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private val uriAttr = Regex("URI=\"([^\"]+)\"", RegexOption.IGNORE_CASE)

    private fun rewriteTagUris(line: String, baseUrl: String): String =
        uriAttr.replace(line) { m ->
            "URI=\"" + proxyUrl(resolve(baseUrl, m.groupValues[1])) + "\""
        }

    private fun resolve(base: String, ref: String): String {
        if (ref.startsWith("http://", true) || ref.startsWith("https://", true)) return ref
        return runCatching { URL(URL(base), ref).toString() }.getOrDefault(ref)
    }

    /** 拿本机内网 IPv4。有线/无线都可能，优先 wlan/eth，排除回环和链路本地 */
    private fun localIpv4(): String {
        val candidates = ArrayList<Pair<Int, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                val rank = when {
                    name.startsWith("wlan") -> 0
                    name.startsWith("eth") -> 1
                    name.startsWith("ap") || name.startsWith("swlan") -> 5
                    else -> 3
                }
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        candidates.add(rank to (addr.hostAddress ?: continue))
                    }
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second ?: fallbackIp()
    }

    companion object {
        private const val TAG = "投屏·中转"

        @Volatile
        private var INSTANCE: MediaRelay? = null

        /**
         * 中转必须全进程只有一个。
         *
         * 服务（[CastRelayService]）负责保活和通知，控制器负责发指令，
         * 两边各 new 一个就会各起一个 NanoHTTPD、各占一个端口，
         * 电视拉到的是控制器那个，服务停的时候关掉的是另一个 —— 表现就是
         * 通知栏显示「正在投屏」，电视那边却已经断了。
         */
        fun shared(context: Context): MediaRelay =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: MediaRelay(context.applicationContext).also { INSTANCE = it }
            }
    }

    /** 网络接口枚举失败时，从系统网络信息里兜一个地址 */
    private fun fallbackIp(): String {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return@runCatching "127.0.0.1"
            val props = cm.getLinkProperties(network) ?: return@runCatching "127.0.0.1"
            props.linkAddresses.map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress ?: "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }
}
