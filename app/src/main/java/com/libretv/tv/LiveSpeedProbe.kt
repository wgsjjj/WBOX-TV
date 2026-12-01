package com.libretv.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Request
import java.net.ProtocolException
import java.util.concurrent.TimeUnit

/**
 * 单个直播频道的测速结果。
 *
 * @param latencyMs 首字节延迟(毫秒)，失败为 -1
 * @param kbps      粗略吞吐(KB/s)，数据量太少时给 0(不瞎编数字)
 */
data class LiveSpeed(
    val url: String,
    val ok: Boolean,
    val latencyMs: Long,
    val kbps: Int = 0,
    val message: String = ""
) {
    /**
     * 「测不出」——协议层抽风、服务器回了个看不懂的东西。
     *
     * 跟「不可用」必须分开：用户实测过一整列红点、点进去却能播，那些红点全是这种假警。
     * 测速只是在旁边敲一下门，敲不开不等于门后没人。
     */
    val uncertain: Boolean
        get() = !ok && message == LiveSpeedProbe.MSG_UNKNOWN
}

/**
 * 直播频道测速：只做一件事——连上去、拿到首批数据、量一下耗时。
 *
 * ## 为什么这里写得这么「小气」
 *
 * 这类 IPTV 面板（尤其是「组播转单播」那一类，响应头里有 `R2H-Upstream-Protocol`）
 * 是按**会话**给你分配上游通道的，一个请求一条通道，而且对**并发会话数**卡得很死。
 * 实测：同一条线，6 路并发去测 6 个不同频道，第四批就开始回 `503 Service Unavailable`，
 * 而且之后连正常播放都会被一起掐掉（用户的原话是「点了测速以后全部播不了」）。
 *
 * 所以：
 *  - **全局串行**，同一时刻只允许一个探测在飞（[gate]），进不来就直接放弃，
 *    绝不排队——排队等于把连接攒起来，那正是要躲的东西；
 *  - 拿到 48KB 或 1.2 秒就收工，不多要；
 *  - 一旦看到 503，就记一个冷却期（[cooldownUntil]），冷却期内不再打扰服务器；
 *  - 读流量和读时长都很短，所以光标在列表里划过去、探测被取消，最多也就多占 1.2 秒。
 */
object LiveSpeedProbe {

    /**
     * 探测专用客户端，**刻意不复用连接**（`ConnectionPool(0, …)`）。
     *
     * 这不是洁癖。用户实测截图里出现过一种很有规律的现象：同一批频道，一个红一个绿地交替，
     * 红的都报 `Unexpected status line`，而点进去照样能播。这正是连接复用的典型症状：
     * 上一个探测只读了 48KB 就把 body 关了，这类「组播转单播」面板往往还挂着一个
     * `Connection: close` 的半截流，复用到下一次请求时，socket 里残留的流数据被当成
     * HTTP 状态行去解析 → `ProtocolException: Unexpected status line`。
     *
     * 测速本来就只跑一次、拿完就扔，握手开销（同城/同网 几十毫秒）远比一次误判便宜。
     * 所以这里直接把连接池关掉：每次探测都是干净的新连接，池子里有什么脏东西都跟它无关。
     */
    private val client by lazy {
        HttpClient.client.newBuilder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /** 全局只允许一路探测：见类注释里的实测数据 */
    private val gate = Mutex()

    /** 服务器回过 503 就歇一会儿，冷却期内直接给「限流」，不再发请求 */
    @Volatile
    private var cooldownUntil = 0L

    private const val MAX_BYTES = 48 * 1024
    private const val MAX_MILLIS = 1200L
    private const val MIN_BYTES_FOR_SPEED = 32 * 1024

    /** 服务器限流时的统一提示（界面按这个文案识别，别随手改） */
    const val MSG_THROTTLED = "服务器限流"

    /** 已经有一路在测，这次让路（不是这个台的问题，别拿它当结果存下来） */
    const val MSG_SKIPPED = "跳过"

    /**
     * 测不出来（协议层异常、服务器回了个看不懂的东西）。
     *
     * 跟「不可用」必须分开：用户实测过「一整列红点，点进去却能播」——那些红点全是这个
     * 报出来的假警。测速只是在旁边敲一下门，敲不开不等于门后没人，
     * 所以这种结果在界面上只能算「未知」，不能判死刑。
     */
    const val MSG_UNKNOWN = "测不出"

    private const val UA =
        "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0 Safari/537.36"

    /** 还在冷却期就别再碰服务器了 */
    fun isCoolingDown(): Boolean = System.currentTimeMillis() < cooldownUntil

    suspend fun probe(url: String, headers: Map<String, String> = emptyMap()): LiveSpeed =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) return@withContext LiveSpeed(url, false, -1, message = "地址为空")

            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme.isNotEmpty() && scheme != "http" && scheme != "https") {
                /*
                 * 组播 / RTSP / RTP 这几类没法用 HTTP 敲一下来测速：能播，但测不出「多少 Kbps」。
                 *
                 * 一律给绿点 + 一个说明。以前 rtsp/rtp 走 else 分支标成 `不支持`，
                 * 用户看到的是整列红点 —— 现在这两个协议已经能播了，红色只会误导
                 * （「别的 App 能放，这里说红」这类反馈有一半是这么来的）。
                 */
                return@withContext when (scheme) {
                    "udp" -> LiveSpeed(url, true, 0, 0, "组播源")
                    "rtsp" -> LiveSpeed(url, true, 0, 0, "RTSP 源")
                    "rtp" -> LiveSpeed(url, true, 0, 0, "RTP 源")
                    else -> LiveSpeed(url, false, -1, message = "$scheme 不支持")
                }
            }
            if (System.currentTimeMillis() < cooldownUntil) {
                return@withContext LiveSpeed(url, false, -1, message = MSG_THROTTLED)
            }
            // 已经有一路在测：直接让路。排队只会把并发数越攒越高。
            if (!gate.tryLock()) {
                return@withContext LiveSpeed(url, false, -1, message = MSG_SKIPPED)
            }
            try {
                // 协议层抽风（Unexpected status line 之类）时给一次重试：
                // 这类面板时不时回一串不带状态行的裸流，重来一次通常就正常了。
                val first = probeLocked(url, headers)
                if (first.ok || first.message != MSG_UNKNOWN) first
                else probeLocked(url, headers)
            } finally {
                gate.unlock()
            }
        }

    private fun probeLocked(url: String, headers: Map<String, String>): LiveSpeed {
        val t0 = System.currentTimeMillis()
        return try {
            val builder = Request.Builder().url(url).header("User-Agent", UA)
            headers.forEach { (k, v) -> if (k.isNotEmpty()) builder.header(k, v) }
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    // 503/429/403 基本就是被限流或挡了：冷却 20 秒，这段时间谁也别再试
                    if (resp.code == 503 || resp.code == 429 || resp.code == 403) {
                        cooldownUntil = System.currentTimeMillis() + 20_000
                    }
                    return LiveSpeed(url, false, -1, message = "HTTP ${resp.code}")
                }
                val firstByteMs = System.currentTimeMillis() - t0
                val body = resp.body ?: return LiveSpeed(url, false, -1, message = "无响应体")

                val stream = body.byteStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                var head: ByteArray? = null
                val t1 = System.currentTimeMillis()

                while (total < MAX_BYTES) {
                    val n = try {
                        stream.read(buf)
                    } catch (e: Exception) {
                        break
                    }
                    if (n <= 0) break
                    if (head == null) head = buf.copyOf(minOf(n, 512))
                    total += n
                    if (System.currentTimeMillis() - t1 > MAX_MILLIS) break
                }
                runCatching { stream.close() }

                // 地址失效时很多服务器照样回 HTTP 200，只是正文变成了「地址格式错误」
                // 这种一句话文本。光看延迟会给成绿点，用户点了才发现播不了 —— 按内容排掉。
                val h = head
                if (h == null || total <= 0) {
                    // 连上了但一个字节都没给：可能是刚被占满的通道，也可能是我们误判，
                    // 同样是「测不出」而不是「不可用」
                    return LiveSpeed(url, false, firstByteMs, 0, MSG_UNKNOWN)
                }
                if (!isMediaHead(h)) {
                    return LiveSpeed(url, false, firstByteMs, 0, "地址失效")
                }

                val elapsed = (System.currentTimeMillis() - t1).coerceAtLeast(1)
                val kbps = if (total >= MIN_BYTES_FOR_SPEED) {
                    ((total / 1024.0) / (elapsed / 1000.0)).toInt()
                } else 0

                LiveSpeed(url, true, firstByteMs, kbps)
            }
        } catch (e: CancellationException) {
            // 光标划过去了 / 用户点了别的：这是正常取消，别当成测速失败
            throw e
        } catch (e: Exception) {
            val msg = when (e) {
                is java.net.SocketTimeoutException -> "超时"
                is java.net.UnknownHostException -> "域名错误"
                is java.net.ConnectException -> "连不上"
                // 不是「台坏了」，是「我们没看懂它回了什么」：只记「测不出」，不判死刑
                is ProtocolException -> MSG_UNKNOWN
                else -> {
                    val text = e.message.orEmpty()
                    if (text.contains("unexpected status line", true) ||
                        text.contains("unexpected end of stream", true)
                    ) MSG_UNKNOWN else (text.ifBlank { "失败" }).take(20)
                }
            }
            LiveSpeed(url, false, -1, message = msg)
        }
    }

    /**
     * 首批字节是不是真的媒体流。
     * 认 TS 包头(0x47)、MPEG-PS、MP4(ftyp)、FLV、Ogg、RIFF、ID3，以及 HLS 的 #EXTM3U；
     * 其余（HTML 错误页、「地址格式错误」这类一句话文本）一律当不可用。
     */
    private fun isMediaHead(b: ByteArray): Boolean {
        if (b.isEmpty()) return false
        if (b[0] == 0x47.toByte()) return true
        if (b.size >= 3 && b[0] == 0.toByte() && b[1] == 0.toByte() && b[2] == 1.toByte()) return true
        val magic = String(b, 0, minOf(b.size, 4), Charsets.ISO_8859_1)
        if (magic.startsWith("FLV") || magic == "OggS" || magic == "RIFF" || magic.startsWith("ID3")) {
            return true
        }
        if (b.size >= 8 && String(b, 4, 4, Charsets.ISO_8859_1) == "ftyp") return true
        val text = String(b, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        return text.startsWith("#EXTM3U")
    }
}
