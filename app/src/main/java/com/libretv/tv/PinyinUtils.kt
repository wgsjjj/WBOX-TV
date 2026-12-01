package com.libretv.tv.data

import android.os.Build
import java.text.Normalizer

/**
 * 拼音工具：把中文影片名转成拼音，用于遥控器键盘的拼音首字母搜索。
 * 例："蜘蛛侠" -> 首字母 "zzx"，全拼 "zhizhuxia"
 */
object PinyinUtils {

    private val fullCache = HashMap<String, String>()
    private val initialsCache = HashMap<String, String>()

    /** 转成不带声调的全拼，如 "蜘蛛侠" -> "zhizhuxia" */
    fun fullPinyin(text: String): String {
        fullCache[text]?.let { return it }
        val result = try {
            if (Build.VERSION.SDK_INT >= 24) {
                val t = android.icu.text.Transliterator.getInstance("Han-Latin")
                val raw = t.transliterate(text)                       // zhī zhū xiá
                val noTone = Normalizer.normalize(raw, Normalizer.Form.NFD)
                    .replace(Regex("\\p{Mn}+"), "")                  // zhi zhu xia
                noTone.replace(Regex("[\\s'\\-]"), "").lowercase()   // zhizhuxia
            } else ""
        } catch (e: Throwable) {
            ""
        }
        fullCache[text] = result
        return result
    }

    /** 转成拼音首字母，如 "蜘蛛侠" -> "zzx" */
    fun initials(text: String): String {
        initialsCache[text]?.let { return it }
        val result = try {
            if (Build.VERSION.SDK_INT >= 24) {
                val t = android.icu.text.Transliterator.getInstance("Han-Latin")
                val raw = t.transliterate(text)
                val noTone = Normalizer.normalize(raw, Normalizer.Form.NFD)
                    .replace(Regex("\\p{Mn}+"), "")
                // 按空格/引号切音节，取每段首字母
                noTone.split(' ', '\'', '-')
                    .mapNotNull { it.firstOrNull { c -> c.isLetterOrDigit() } }
                    .joinToString("")
                    .lowercase()
            } else ""
        } catch (e: Throwable) {
            ""
        }
        initialsCache[text] = result
        return result
    }

    /** 判断影片名是否匹配输入的拼音/首字母/原文 */
    fun matches(name: String, input: String): Boolean {
        if (input.isBlank()) return false
        val kw = input.lowercase()
        if (name.lowercase().contains(kw)) return true
        if (fullPinyin(name).contains(kw)) return true
        if (initials(name).contains(kw)) return true
        return false
    }
}
