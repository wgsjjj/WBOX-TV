package com.libretv.tv.cast

/**
 * 局域网里搜到的一台可投屏设备（DLNA 的 MediaRenderer，也就是“接收端”）。
 *
 * 三个地址都是绝对 URL：设备描述里的 controlURL 经常是相对路径，
 * 解析时必须相对 LOCATION 补全，否则 SOAP 请求会打到我们自己的服务器上。
 */
data class CastDevice(
    /** 设备唯一标识，同一个设备重启后不变，用来去重 */
    val udn: String,
    val name: String,
    val host: String,
    val location: String,
    /** AVTransport 控制地址：投屏、播放、暂停、进度都走它 */
    val controlUrl: String,
    /** AVTransport 的服务类型，必须用设备自己声明的那个（有的写 :1，有的写 :2） */
    val controlType: String = "urn:schemas-upnp-org:service:AVTransport:1",
    /** RenderingControl 控制地址：音量。有的设备不提供 */
    val volumeUrl: String? = null,
    val volumeType: String? = null,
    /** ConnectionManager：声明设备能播哪些格式，用来提前判断 HLS 能不能放 */
    val cmUrl: String? = null,
    val cmType: String? = null,
    /** ConnectionManager 声明支持的格式，用来判断能不能播 HLS */
    val protocolInfo: String = "",
    val model: String = ""
) {
    val key: String get() = udn.ifBlank { host }
}

/** 投屏中手机看到的状态。Idle 之外的状态都会让播放页显示控制条 */
sealed class CastState {
    object Idle : CastState()

    /** 正在搜索，[devices] 是边搜边出的结果 */
    data class Searching(val devices: List<CastDevice> = emptyList()) : CastState()

    data class Connecting(val device: CastDevice) : CastState()

    data class Playing(
        val device: CastDevice,
        val title: String,
        val positionMs: Long,
        val durationMs: Long,
        val paused: Boolean,
        /** 是否走了手机中转（源站需要 Referer/UA 时） */
        val relayed: Boolean
    ) : CastState()

    data class Failed(val device: CastDevice?, val message: String) : CastState()
}

/** 一条待投的媒体。url 是已经解析好的最终直链，headers 是拉它需要的请求头 */
data class CastMedia(
    val url: String,
    val title: String,
    val headers: Map<String, String> = emptyMap(),
    val hls: Boolean = false
)
