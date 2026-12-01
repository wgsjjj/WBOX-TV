package com.libretv.tv.cast

import android.content.Context
import android.net.wifi.WifiManager
import com.libretv.tv.data.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * SSDP 搜索：往 239.255.255.250:1900 发 M-SEARCH，收集设备回的 LOCATION，
 * 再把每个设备的 description.xml 拉下来，挑出带 AVTransport 的（也就是能投屏的）。
 *
 * 这里只做“控制点”这一侧，不需要应答别人的搜索，所以不用起服务、不用占 1900 端口。
 */
class SsdpDiscovery(private val context: Context) {

    // 描述文件都在局域网里，正常几十毫秒；2.5 秒还没回的那台就是死设备，
    // 拖着只会让「搜索结果收尾」变慢（逐台回调后已经不影响先出的设备上屏）
    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    private data class Hit(val location: String, val usn: String, val server: String)

    /**
     * @param onProgress 每解析出一台设备就回调一次，界面可以边搜边显示
     */
    suspend fun search(onProgress: (List<CastDevice>) -> Unit = {}): List<CastDevice> =
        withContext(Dispatchers.IO) {
            DebugLog.log(TAG, "开始搜索投屏设备")
            val hits = collectHits()
            DebugLog.log(TAG, "SSDP 收到 ${hits.size} 个设备描述地址")
            if (hits.isEmpty()) {
                DebugLog.log(TAG, "没有设备应答：确认手机和电视在同一 WiFi、路由器没禁组播")
                return@withContext emptyList()
            }

            val found = LinkedHashMap<String, CastDevice>()
            onProgress(emptyList())

            /*
             * 并行拉描述，**谁先解析出来谁先上屏**。
             *
             * 以前是 awaitAll() 之后再统一回调：网络里只要有一台设备的
             * description.xml 卡到超时（日志里那台 192.168.100.113 就要 4 秒），
             * 已经解析好的电视也得陪着等 —— 用户点投屏后要盯着「正在搜索」六七秒，
             * 看着就像「没自动搜」（2026-11-15 反馈，实测 7 秒才出设备）。
             *
             * 现在每台解析完就锁一下放进 map 并回调一次，第一台可用设备通常 1 秒内出现。
             */
            val gate = Mutex()
            coroutineScope {
                hits.forEach { hit ->
                    launch {
                        val device = runCatching { describe(hit) }.getOrNull() ?: return@launch
                        val snapshot = gate.withLock {
                            if (found[device.key] != null) null
                            else {
                                found[device.key] = device
                                found.values.toList()
                            }
                        }
                        if (snapshot != null) onProgress(snapshot)
                    }
                }
            }
            val list = found.values.toList()
            DebugLog.log(
                TAG,
                if (list.isEmpty()) "没解析出可投屏设备（描述里都没有 AVTransport）"
                else "可投屏设备 ${list.size} 台：" + list.joinToString { "${it.name}@${it.host}" }
            )
            list
        }

    private fun collectHits(): List<Hit> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        // 不拿这个锁，部分机型/盒子在省电策略下直接收不到组播回包
        val lock = runCatching {
            wifi?.createMulticastLock("libretv-cast")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        DebugLog.log(
            TAG,
            if (lock != null) "组播锁已获取"
            else "组播锁获取失败（不影响搜索，但省电策略下可能收不到回包）"
        )

        val hits = LinkedHashMap<String, Hit>()
        var socket: DatagramSocket? = null
        var packets = 0
        var sent = 0
        try {
            socket = DatagramSocket().apply { soTimeout = 300 }
            val group = InetAddress.getByName(SSDP_ADDR)
            val port = SSDP_PORT

            // 两轮：先精确搜 MediaRenderer，再搜 ssdp:all 兜底（有些老电视只认真实设备类型）
            val targets = listOf(
                "urn:schemas-upnp-org:device:MediaRenderer:1",
                "ssdp:all",
                "urn:schemas-upnp-org:device:MediaRenderer:1"
            )
            /*
             * 收包窗口 2 秒。
             *
             * 原来 2.6 秒、每种 ST 发两轮 —— 实测电视第一轮就回了（日志 10:16:51 首包），
             * 后面几轮全是同一个设备的重复应答，白等 1 秒多。
             * 现在每种 ST 发一轮、共 4 次（MediaRenderer / ssdp:all 各两遍兜底），
             * 1 秒内发完，剩下 1 秒收包。
             */
            val started = System.currentTimeMillis()
            val totalMs = 2_000L

            while (System.currentTimeMillis() - started < totalMs) {
                val elapsed = System.currentTimeMillis() - started
                if (sent < targets.size && elapsed >= sent * 250L) {
                    val st = targets[sent % targets.size]
                    val ok = runCatching {
                        val msg = buildString {
                            append("M-SEARCH * HTTP/1.1\r\n")
                            append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
                            append("MAN: \"ssdp:discover\"\r\n")
                            append("MX: 2\r\n")
                            append("ST: $st\r\n")
                            append("\r\n")
                        }.toByteArray(Charsets.UTF_8)
                        socket.send(DatagramPacket(msg, msg.size, group, port))
                    }
                    DebugLog.log(TAG, "M-SEARCH #${sent + 1} ${if (ok.isSuccess) "已发送" else "发送失败 ${ok.exceptionOrNull()?.javaClass?.simpleName}"} ST=$st")
                    sent++
                }

                val buf = ByteArray(4096)
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                    packets++
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    if (!text.startsWith("HTTP/1.1 200", true) && !text.contains("200 OK")) continue
                    val location = header(text, "LOCATION") ?: continue
                    val usn = header(text, "USN").orEmpty()
                    val server = header(text, "SERVER").orEmpty()
                    val key = usn.ifBlank { location }
                    if (hits[key] == null) {
                        hits[key] = Hit(location, usn, server)
                        DebugLog.log(TAG, "命中 ${server.ifBlank { "未知设备" }} → $location")
                    }
                } catch (e: java.net.SocketTimeoutException) {
                    // 正常：继续等下一包
                }
            }
        } catch (e: Exception) {
            // 组播被系统/路由器拦掉时这里会抛，交给上层显示"没搜到设备"
            DebugLog.throwable(TAG, e)
        } finally {
            DebugLog.log(TAG, "搜索结束：收包 $packets 个，唯一设备 ${hits.size} 个，耗时 ${sent} 轮请求")
            runCatching { socket?.close() }
            runCatching { lock?.release() }
        }
        return hits.values.toList()
    }

    /** 拉 description.xml 并解析出可投屏设备。不是渲染器就返回 null */
    private fun describe(hit: Hit): CastDevice? {
        val req = Request.Builder().url(hit.location).get().build()
        val xml = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                DebugLog.log(TAG, "描述拉取失败 HTTP ${resp.code} ${hit.location}")
                return null
            }
            resp.body?.string() ?: run {
                DebugLog.log(TAG, "描述响应为空 ${hit.location}")
                return null
            }
        }

        val devices = UpnpXml.parseDevices(xml, hit.location)
        if (devices.isEmpty()) {
            DebugLog.log(TAG, "描述里没解析出设备（${xml.length} 字节）${hit.location}")
            return null
        }
        // 一个描述文件里可能同时有 MediaServer 和 MediaRenderer，优先取渲染器
        val target = devices.filter { it.isRenderer }
            .sortedByDescending { it.deviceType.contains("MediaRenderer", true) }
            .firstOrNull() ?: run {
            DebugLog.log(TAG, "不是渲染器（${devices.joinToString { it.deviceType.substringAfterLast(':') }}）${hit.location}")
            return null
        }

        val avt = target.service("AVTransport") ?: run {
            DebugLog.log(TAG, "是渲染器但缺 AVTransport：${target.friendlyName.ifBlank { hit.location }}")
            return null
        }
        val rcs = target.service("RenderingControl")
        val cm = target.service("ConnectionManager")
        val host = runCatching { java.net.URL(hit.location).host }.getOrDefault("")

        return CastDevice(
            udn = target.udn.ifBlank { hit.usn },
            name = target.friendlyName.ifBlank { target.modelName.ifBlank { host } },
            host = host,
            location = hit.location,
            controlUrl = avt.controlUrl,
            controlType = avt.type,
            volumeUrl = rcs?.controlUrl,
            volumeType = rcs?.type,
            cmUrl = cm?.controlUrl,
            cmType = cm?.type,
            model = target.modelName
        ).also {
            DebugLog.log(
                TAG,
                "设备就绪 ${it.name} / ${target.modelName.ifBlank { "未知型号" }}${if (rcs == null) "（无音量控制）" else ""}"
            )
        }
    }

    private fun header(text: String, name: String): String? {
        for (line in text.lineSequence()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            if (line.substring(0, idx).trim().equals(name, true)) {
                return line.substring(idx + 1).trim()
            }
        }
        return null
    }

    companion object {
        private const val TAG = "投屏·搜索"
        private const val SSDP_ADDR = "239.255.255.250"
        private const val SSDP_PORT = 1900
    }
}
