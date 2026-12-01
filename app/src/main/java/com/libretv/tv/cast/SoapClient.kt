package com.libretv.tv.cast

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.libretv.tv.data.DebugLog
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 极简 UPnP SOAP 客户端：只发我们真正用到的动作。
 *
 * 没有引入任何 UPnP 库 —— 投屏用到的协议面很窄（一条 POST + 一层 XML），
 * 自己拼信封比引一个 2~3MB 的协议栈更划算，出问题也容易改。
 */
class SoapClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** 发一个动作，返回响应正文。失败抛 [IOException]，message 直接能显示给用户 */
    fun invoke(
        controlUrl: String,
        serviceType: String,
        action: String,
        args: List<Pair<String, String>> = emptyList()
    ): String {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body>")
            append("<u:").append(action).append(" xmlns:u=\"").append(serviceType).append("\">")
            append("<InstanceID>0</InstanceID>")
            for ((k, v) in args) {
                append('<').append(k).append('>')
                append(UpnpXml.escape(v))
                append("</").append(k).append('>')
            }
            append("</u:").append(action).append('>')
            append("</s:Body></s:Envelope>")
        }

        val req = Request.Builder()
            .url(controlUrl)
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("SOAPACTION", "\"$serviceType#$action\"")
            .post(body.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()

        val started = System.currentTimeMillis()
        // Get* 是轮询动作（2 秒一次），成功时不打日志：每次都打的话 5 分钟就把 300 条
        // 环形缓冲刷满，起播前后的关键信息会被挤没。失败一律打。
        val quiet = action.startsWith("Get")
        var errCode = ""
        try {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (text.contains("<UPnPError", true)) errCode = UpnpXml.pick(text, "errorCode")
                if (!resp.isSuccessful || errCode.isNotBlank()) {
                    throw IOException(faultText(text, resp.code))
                }
                if (!quiet) {
                    DebugLog.log(TAG, "$action ${System.currentTimeMillis() - started}ms OK")
                }
                return text
            }
        } catch (e: IOException) {
            // 连不上多半是电视关机 / 待机 / 手机换了网段，比 HTTP 错误更常见
            DebugLog.log(
                TAG,
                "$action 失败 ${System.currentTimeMillis() - started}ms" +
                        (if (errCode.isNotBlank()) " UPnPError $errCode" else "") +
                        " ${e.message}"
            )
            throw e
        }
    }

    /** 把 UPnP 的错误码翻成人话，直接显示给用户 */
    private fun faultText(xml: String, httpCode: Int): String {
        val code = UpnpXml.pick(xml, "errorCode")
        val desc = UpnpXml.pick(xml, "errorDescription")
        return when (code) {
            "401" -> "电视拒绝了这条指令（参数不被接受）"
            "402" -> "电视不支持这种格式"
            "501" -> "电视不支持这个操作"
            "701" -> "电视正在转码或忙，稍后再试"
            "714" -> "电视不支持这个播放位置"
            "715" -> "电视不支持这种媒体格式"
            "716" -> "电视存储空间不足"
            else -> if (desc.isNotBlank()) "电视返回错误：$desc" else "电视返回错误（HTTP $httpCode）"
        }
    }

    // ---------- AVTransport ----------

    fun setAvTransportUri(device: CastDevice, uri: String, metadata: String) {
        invoke(
            device.controlUrl, device.controlType, "SetAVTransportURI",
            listOf(
                "CurrentURI" to uri,
                "CurrentURIMetaData" to metadata
            )
        )
    }

    fun play(device: CastDevice) {
        invoke(
            device.controlUrl, device.controlType, "Play",
            listOf("Speed" to "1")
        )
    }

    fun pause(device: CastDevice) {
        invoke(device.controlUrl, device.controlType, "Pause")
    }

    fun stop(device: CastDevice) {
        invoke(device.controlUrl, device.controlType, "Stop")
    }

    fun seek(device: CastDevice, positionMs: Long) {
        invoke(
            device.controlUrl, device.controlType, "Seek",
            listOf(
                "Unit" to "REL_TIME",
                "Target" to formatTime(positionMs)
            )
        )
    }

    /** 返回 (当前进度, 总时长)，单位毫秒，拿不到的给 -1 */
    fun position(device: CastDevice): Pair<Long, Long> {
        val xml = invoke(device.controlUrl, device.controlType, "GetPositionInfo")
        return parseTime(UpnpXml.pick(xml, "RelTime")) to parseTime(UpnpXml.pick(xml, "TrackDuration"))
    }

    /** 返回 PLAYING / PAUSED_PLAYBACK / STOPPED / TRANSITIONING 等 */
    fun transportState(device: CastDevice): String {
        val xml = invoke(device.controlUrl, device.controlType, "GetTransportInfo")
        return UpnpXml.pick(xml, "CurrentTransportState")
    }

    // ---------- RenderingControl ----------

    fun volume(device: CastDevice): Int? {
        val url = device.volumeUrl ?: return null
        val type = device.volumeType ?: return null
        return runCatching {
            val xml = invoke(url, type, "GetVolume", listOf("Channel" to "Master"))
            UpnpXml.pick(xml, "CurrentVolume").toIntOrNull()
        }.getOrNull()
    }

    fun setVolume(device: CastDevice, value: Int) {
        val url = device.volumeUrl ?: return
        val type = device.volumeType ?: return
        runCatching {
            invoke(
                url, type, "SetVolume",
                listOf("Channel" to "Master", "DesiredVolume" to value.coerceIn(0, 100).toString())
            )
        }
    }

    // ---------- ConnectionManager ----------

    /** 设备声明支持哪些格式，用来判断能不能直接播 HLS。拿不到就返回空串 */
    fun sinkProtocolInfo(device: CastDevice): String {
        val url = device.cmUrl ?: return ""
        val type = device.cmType ?: "urn:schemas-upnp-org:service:ConnectionManager:1"
        return runCatching {
            val xml = invoke(url, type, "GetProtocolInfo")
            UpnpXml.pick(xml, "Sink")
        }.getOrDefault("")
    }

    companion object {
        private const val TAG = "投屏·指令"

        /** 00:12:34 / 00:12:34.500 / 1:02:03 → 毫秒。解析不了返回 -1 */
        fun parseTime(text: String): Long {
            val t = text.trim()
            if (t.isEmpty() || t.uppercase().contains("NOT_IMPLEMENTED")) return -1
            val parts = t.split(':')
            if (parts.size < 2) return -1
            return runCatching {
                // 用 Double 累加：秒字段有时带小数（00:12:34.500）
                var total = 0.0
                for (p in parts) {
                    total = total * 60 + (p.toDoubleOrNull() ?: return -1L)
                }
                (total * 1000).toLong()
            }.getOrDefault(-1L)
        }

        fun formatTime(ms: Long): String {
            val total = (ms / 1000).coerceAtLeast(0)
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return String.format("%02d:%02d:%02d", h, m, s)
        }
    }
}
