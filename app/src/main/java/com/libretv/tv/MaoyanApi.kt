package com.libretv.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

/**
 * 猫眼数据：搜索页热搜词池。
 *
 * 为什么不用 piaofang.maoyan.com/dashboard：
 * 专业版的 /encrypt/dashboard-ajax 走美团 H5guard（mtgsig 头）+ cookie 鉴权，
 * 裸请求一律 401 / 403，那套签名在电视端复刻不现实。
 *
 * 改用移动端 m.maoyan.com 的公开 JSON 接口：
 *   - movieOnInfoList 正在热映
 *   - comingList      即将上映，把池子撑大，「换一批」才有得翻
 * 两条都不带签名，直接回 JSON。
 */
object MaoyanApi {

    // 必须用移动端 UA，PC UA 会被跳去美团验证码页
    private const val UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"

    private const val ON_SHOW_URL = "https://m.maoyan.com/ajax/movieOnInfoList?token="
    private const val COMING_URL = "https://m.maoyan.com/ajax/comingList?token=&limit=20"

    private fun getJson(url: String, timeoutSec: Long = 4): JSONObject? = try {
        // 走 getWithCallTimeout 而不是自己 newCall：
        // 盒子时钟不准导致证书校验失败时，那边会自动对该域名降级重试一次
        val body = HttpClient.getWithCallTimeout(url, timeoutSec, UA)
        if (body.isNullOrBlank()) null else JSONObject(body)
    } catch (e: Throwable) {
        null
    }

    /** 正在热映的片名（搜索页热搜池用） */
    private fun onShowTitles(): List<String> {
        return try {
            val arr = getJson(ON_SHOW_URL)?.optJSONArray("movieList") ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optString("nm")?.trim()?.takeIf { it.isNotBlank() }
            }
        } catch (e: Throwable) {
            emptyList()
        }
    }

    /** 即将上映（补池子，让「换一批」多翻几页不重样） */
    private fun comingTitles(): List<String> {
        return try {
            val arr = getJson(COMING_URL)?.optJSONArray("coming") ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.optString("nm")?.trim()?.takeIf { it.isNotBlank() }
            }
        } catch (e: Throwable) {
            emptyList()
        }
    }

    /** 猫眼池：热映在前、待映在后，去重。任一路挂了另一路照用 */
    suspend fun hotTitles(): List<String> = coroutineScope {
        val j1 = async(Dispatchers.IO) { runCatching { onShowTitles() }.getOrDefault(emptyList()) }
        val j2 = async(Dispatchers.IO) { runCatching { comingTitles() }.getOrDefault(emptyList()) }
        val on = runCatching { j1.await() }.getOrDefault(emptyList())
        val cm = runCatching { j2.await() }.getOrDefault(emptyList())
        (on + cm).distinct()
    }
}
