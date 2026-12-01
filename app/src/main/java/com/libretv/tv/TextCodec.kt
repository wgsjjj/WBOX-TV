package com.libretv.tv.data

import okhttp3.MediaType
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 把下载到的字节转成文本，自动识别编码。
 *
 * 为什么需要它：国内 IPTV 的 m3u / txt 源大量是 GBK（Windows 记事本另存为的默认编码），
 * 而多数源站又不声明 charset。OkHttp 的 `body.string()` 在没有 charset 时一律按 UTF-8 解，
 * 每个汉字都会变成 U+FFFD（界面上就是一个个菱形问号），频道名整片作废。
 *
 * 判定顺序：BOM > 服务端声明的 charset（ISO-8859-1 / US-ASCII 是服务器默认值，不可信，跳过）
 * > 严格 UTF-8 校验 > GB18030 > 宽松 UTF-8 兜底。
 */
object TextCodec {

    /** GBK / GB2312 的超集，覆盖国内几乎所有 ANSI 编码的源 */
    private val GB18030: Charset = Charset.forName("GB18030")

    fun decode(bytes: ByteArray, contentType: MediaType? = null): String {
        if (bytes.isEmpty()) return ""

        // 1. BOM 最可靠，直接按它来
        bomCharset(bytes)?.let { (charset, skip) ->
            return String(bytes, skip, bytes.size - skip, charset)
        }

        // 2. 服务端声明的 charset。ISO-8859-1 / US-ASCII 基本是服务器自己填的默认值，不代表真实编码
        val declared = runCatching { contentType?.charset(null) }.getOrNull()
        if (declared != null &&
            declared != Charsets.UTF_8 &&
            declared != Charsets.ISO_8859_1 &&
            declared != Charsets.US_ASCII
        ) {
            strictDecode(bytes, declared)?.let { return it }
        }

        // 3. 先宽松按 UTF-8 解一遍，数一下坏字符（U+FFFD）
        val loose = String(bytes, Charsets.UTF_8)
        val bad = loose.count { it == '\uFFFD' }
        if (bad == 0) return loose

        // 坏字符零星出现（源站个别字节损坏）→ 保留 UTF-8，局部乱码好过整篇乱码
        if (bad * 500 < loose.length) return loose

        // 4. 坏字符成片出现 → 这份文件基本不是 UTF-8，按 GB18030 重解
        strictDecode(bytes, GB18030)?.let { return it }
        return loose
    }

    /** 严格解码：遇到非法字节序列返回 null，而不是塞一堆 U+FFFD 冒充成功 */
    private fun strictDecode(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    } catch (e: Exception) {
        null
    }

    private fun bomCharset(b: ByteArray): Pair<Charset, Int>? = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() ->
            Charsets.UTF_8 to 3
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() ->
            Charsets.UTF_16LE to 2
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() ->
            Charsets.UTF_16BE to 2
        else -> null
    }
}
