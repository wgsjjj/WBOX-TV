package com.libretv.tv.cast

/**
 * 投屏元数据（DIDL-Lite）与格式判断。
 *
 * 格式这一块比想象中重要：很多电视的 DLNA 接收端只认 mp4/mpeg-ts，
 * 看到 m3u8 直接拒绝或者黑屏。投之前用 ConnectionManager 的 Sink 列表
 * 对一下，能提前给出“这台电视播不了 HLS”的提示，而不是让用户对着黑屏猜。
 */
object MediaMeta {

    /** 按扩展名推断 MIME。带 query 的地址也能认（先切掉 ? 和 #） */
    fun mimeOf(url: String, hls: Boolean = false): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") || hls -> "application/vnd.apple.mpegurl"
            path.endsWith(".mp4") || path.endsWith(".m4v") -> "video/mp4"
            path.endsWith(".ts") -> "video/mp2t"
            path.endsWith(".mkv") -> "video/x-matroska"
            path.endsWith(".flv") -> "video/x-flv"
            path.endsWith(".webm") -> "video/webm"
            path.endsWith(".mov") -> "video/quicktime"
            path.endsWith(".m4s") -> "video/iso.segment"
            path.endsWith(".aac") -> "audio/aac"
            path.endsWith(".mp3") -> "audio/mpeg"
            else -> "video/mp4"
        }
    }

    fun isHls(url: String, hint: Boolean): Boolean =
        hint || url.substringBefore('?').lowercase().endsWith(".m3u8")

    /**
     * 设备的 Sink 列表里有没有 HLS / MPEG-TS。
     * 拿不到列表（空串）时返回 true —— 宁可让用户试，也别提前拦住。
     */
    fun supportsHls(sink: String): Boolean {
        if (sink.isBlank()) return true
        val s = sink.lowercase()
        return s.contains("mpegurl") || s.contains("mp2t") || s.contains("mpegts") ||
            s.contains("video/mpeg") || s.contains("x-matroska") || s.contains("video/mp4")
    }

    /** 拼 DIDL-Lite。标题里的特殊字符必须转义，否则整条指令会被电视判为格式错误 */
    fun buildDidl(title: String, url: String, mime: String): String {
        val safeTitle = UpnpXml.escape(title.ifBlank { "WBOX" })
        val safeUrl = UpnpXml.escape(url)
        return buildString {
            append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\"")
            append(" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"")
            append(" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">")
            append("<item id=\"0\" parentID=\"-1\" restricted=\"1\">")
            append("<dc:title>").append(safeTitle).append("</dc:title>")
            append("<upnp:class>object.item.videoItem</upnp:class>")
            append("<res protocolInfo=\"http-get:*:").append(mime).append(":*\">")
            append(safeUrl)
            append("</res></item></DIDL-Lite>")
        }
    }
}
