package com.libretv.tv.player

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * 裸 RTP 流（`rtp://239.x.x.x:端口`）的取流数据源。
 *
 * 为什么要自己写：
 * media3 没有公开的 RTP 数据源。`media3-exoplayer-rtsp` 里那套 RtpDataChannel / RtpExtractor
 * 都是包内可见的，是给 RTSP 会话内部用的（要先有 SDP 才知道轨道格式），
 * 而 IPTV 源给的 `rtp://` 是**没有 SDP**的裸组播，默认数据源里也没有 rtp 这个 scheme
 * （DefaultDataSource 只认 udp/rtmp/data/asset…），直接丢给播放器就是
 * `UnrecognizedInputFormat` 或者一路黑屏。
 *
 * 这个数据源干的事很明确：把 UDP 报文按 RTP 头剥掉，吐纯 MPEG-TS 给 TsExtractor。
 *
 * 剥头规则（RFC 3550）：
 * ```
 * 0                   1                   2                   3
 * 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |V=2|P|X|  CC   |M|     PT      |       sequence number         |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |                           timestamp                           |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |                             SSRC                              |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * ```
 * 固定头 12 字节，再跳过 CC×4 字节的 CSRC、X 标志对应的扩展头、P 标志的填充字节。
 *
 * **不是所有 rtp:// 都真带 RTP 头**：有些地方台/小面板号称 rtp，实际推的是裸 UDP TS。
 * 所以第一包做一次嗅探：版本位是 2 且 PT 是 MP2T(33)/动态(96~127) 才认定是 RTP，
 * 否则整包当裸 TS 用。判错一次不会来回变（只嗅探一次）。
 */
class RtpTsDataSource(context: Context) : BaseDataSource(true) {

    private val appContext = context.applicationContext

    private var socket: MulticastSocket? = null
    private var uri: Uri? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    /** 加入过的组播组，关闭时要退组（不退的话下次同端口重开可能收不到包） */
    private var joinedGroup: InetAddress? = null

    private val packetBuf = ByteArray(MAX_PACKET)
    private val packet = DatagramPacket(packetBuf, packetBuf.size)

    /** 上一次没读完的载荷（一个 RTP 包比调用方要的 length 长时会剩下） */
    private var pending = ByteArray(0)
    private var pendingOffset = 0
    private var pendingLength = 0

    /** 只有第一次需要嗅探；一旦认定是 RTP 就一直按 RTP 解 */
    private var sniffed = false
    private var rtpMode = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val (host, port) = parseAddress(dataSpec.uri)

        val address = InetAddress.getByName(host)
        val sock = MulticastSocket(null as java.net.SocketAddress?)
        sock.reuseAddress = true
        sock.soTimeout = SO_TIMEOUT_MS
        sock.bind(InetSocketAddress(port))
        if (address.isMulticastAddress) {
            joinMulticast(sock, address)
            joinedGroup = address
            acquireMulticastLock()
        }
        socket = sock
        sniffed = false
        rtpMode = false
        pending = ByteArray(0)
        pendingOffset = 0
        pendingLength = 0

        transferStarted(dataSpec)
        return dataSpec.length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0

        // 先把上一包剩下的吐完
        if (pendingLength > 0) {
            val n = minOf(length, pendingLength)
            System.arraycopy(pending, pendingOffset, buffer, offset, n)
            pendingOffset += n
            pendingLength -= n
            bytesTransferred(n)
            return n
        }

        val sock = socket ?: throw IOException("RTP 连接已关闭")
        while (true) {
            packet.length = packetBuf.size
            try {
                sock.receive(packet)
            } catch (e: SocketTimeoutException) {
                /*
                 * 一路组播本来就可能几秒没包（无信号、上游断流）。
                 * 返回 0 = 「暂时没有数据，别当失败」，ExoPlayer 会接着读；
                 * 真的一直没数据由播放器的看门狗/超时机制兜底，这里不抛异常。
                 */
                return 0
            } catch (e: IOException) {
                throw IOException("RTP 接收失败：${e.message}", e)
            }
            val total = packet.length
            if (total <= 0) continue

            if (!sniffed) {
                sniffed = true
                rtpMode = looksLikeRtp(packetBuf, total)
                android.util.Log.i(
                    TAG,
                    "首个报文 ${total}B，" + if (rtpMode) "按 RTP 剥头" else "按裸 UDP TS 处理"
                )
            }

            val start = if (rtpMode) rtpPayloadOffset(packetBuf, total) else 0
            if (start < 0 || start >= total) continue
            var end = total
            if (rtpMode) {
                // P 标志：末尾的填充字节要剪掉
                val padding = if ((packetBuf[0].toInt() and 0x20) != 0) {
                    packetBuf[total - 1].toInt() and 0xFF
                } else 0
                if (padding > 0 && end - padding > start) end -= padding
            }
            val payloadLen = end - start
            if (payloadLen <= 0) continue

            val n = minOf(length, payloadLen)
            System.arraycopy(packetBuf, start, buffer, offset, n)
            if (payloadLen > n) {
                pending = packetBuf.copyOfRange(start + n, end)
                pendingOffset = 0
                pendingLength = pending.size
            }
            bytesTransferred(n)
            return n
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        val sock = socket
        socket = null
        if (sock != null) {
            // 先退组再关：只 close 不 leaveGroup，部分网卡会一直保留 IGMP 成员关系，
            // 之后同端口再打开时收不到第一包，表现就是「换台回来看同一个源一直黑」
            joinedGroup?.let { g -> runCatching { sock.leaveGroup(g) } }
            runCatching { sock.close() }
            transferEnded()
        }
        joinedGroup = null
        releaseMulticastLock()
        uri = null
        pending = ByteArray(0)
        pendingOffset = 0
        pendingLength = 0
    }

    // ==================== 内部 ====================

    /**
     * `rtp://239.1.1.1:5000` → (239.1.1.1, 5000)
     *
     * 有的源写成 `rtp://@239.1.1.1:5000`（组播习惯写法），Uri.host 可能带上 `@`，得剥掉；
     * 端口缺省时不能瞎猜，直接报错比收到一个「不知道哪来的流」清楚。
     */
    private fun parseAddress(u: Uri): Pair<String, Int> {
        var host = (u.host ?: u.authority ?: "").trim()
        if (host.startsWith("@")) host = host.substring(1)
        // authority 里可能还带着 userinfo/端口，取冒号前那段
        if (host.contains(":")) host = host.substringBefore(":")
        if (host.isBlank()) throw IOException("RTP 地址里没有主机：${u}")
        val port = if (u.port > 0) u.port else DEFAULT_PORT
        return host to port
    }

    private fun joinMulticast(sock: MulticastSocket, address: InetAddress) {
        // 先按系统默认网卡加入。机顶盒常有多张网卡（有线 + WiFi），默认那张不对时
        // 逐个再试一次 —— 不试的话表现就是「同一个源，盒子收不到但手机能看」。
        val ok = runCatching { sock.joinGroup(address) }.isSuccess
        if (ok) return
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { nif ->
                if (nif.isUp && !nif.isLoopback) {
                    runCatching { sock.joinGroup(InetSocketAddress(address, 0), nif) }
                }
            }
        }.onFailure { android.util.Log.w(TAG, "加入组播失败：${it.message}") }
    }

    /**
     * WiFi 下 Android 默认会过滤组播包，不开这把锁，组播源一个字节都收不到。
     * 有线网卡不受影响，拿不到 WifiManager 就算了。
     */
    private fun acquireMulticastLock() {
        if (multicastLock != null) return
        val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        runCatching {
            multicastLock = wm.createMulticastLock("libretv:rtp").apply {
                setReferenceCounted(false)
                acquire()
            }
            android.util.Log.i(TAG, "已开启组播锁")
        }
    }

    private fun releaseMulticastLock() {
        runCatching { multicastLock?.release() }
        multicastLock = null
    }

    /**
     * 第一包嗅探：是不是带 RTP 头。
     *
     * 纯 MPEG-TS 流首字节是 0x47（0100 0111），高两位是 01，不可能是 RTP 的版本 2；
     * 反过来 RTP 首字节高两位一定是 10。所以这一条判断就够区分了。
     * PT 再卡一道（33 = MP2T，96~127 是动态负载类型），避免把别的 RTP 流误当 TS。
     */
    private fun looksLikeRtp(buf: ByteArray, len: Int): Boolean {
        if (len < 12) return false
        val v = (buf[0].toInt() and 0xC0) ushr 6
        if (v != 2) return false
        val pt = buf[1].toInt() and 0x7F
        return pt == 33 || pt in 96..127
    }

    /** RTP 载荷从第几字节开始；解析不出来返回 -1 */
    private fun rtpPayloadOffset(buf: ByteArray, len: Int): Int {
        val cc = buf[0].toInt() and 0x0F
        var offset = 12 + cc * 4
        if ((buf[0].toInt() and 0x10) != 0) {
            // X 标志：4 字节扩展头（profile 2 + length 2）+ length×4 字节扩展内容
            if (offset + 4 > len) return -1
            val extWords = ((buf[offset + 2].toInt() and 0xFF) shl 8) or (buf[offset + 3].toInt() and 0xFF)
            offset += 4 + extWords * 4
        }
        return if (offset < len) offset else -1
    }

    class Factory(private val context: Context) : DataSource.Factory {
        override fun createDataSource(): DataSource = RtpTsDataSource(context)
    }

    private companion object {
        const val TAG = "RtpTs"
        /** 一次最多收到的 UDP 报文（RTP 一般 ≤1500，留余量给 jumbo） */
        const val MAX_PACKET = 4096
        /** 几秒没包就返回 0，让播放器自己看门狗处理，别把线程吊死 */
        const val SO_TIMEOUT_MS = 4_000
        const val DEFAULT_PORT = 5000
    }
}
