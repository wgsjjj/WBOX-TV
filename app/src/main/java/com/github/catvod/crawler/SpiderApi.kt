package com.github.catvod.crawler

import com.google.gson.JsonArray
import com.libretv.tv.data.DebugLog

/**
 * TVBox 的 spider 回调接口。
 *
 * 666.jar 里的站会调 `Spider.initApi(SpiderApi)` 拿到它，用其中几个方法：
 * - [getAddress] / [getPort]：TVBox 内置的本地代理（网盘类站点靠它转直链）
 * - [log]：站内日志
 * - [multiReq]：一次发多个请求，用于"多线程测速/并线"
 * - [webParse]：调网页嗅探解析（配置里的 parses 段）
 *
 * **这个类不能省**：666.jar 只引用了它、没有定义它，缺了以后连
 * `Spider.initApi` 这个方法都解析不出来，整个站类加载就会失败。
 *
 * 目前是**最小实现**：不提供本地代理、不提供网页解析。
 * 依赖代理的站（网盘直链那类）会拿不到地址，其余站不受影响。
 * 后面要补的时候，改这里即可 —— 签名必须与 TVBox 原版一致，
 * 一个字都不能变，否则 jar 里那些 invoke-virtual 会对不上。
 */
class SpiderApi {

    /** 本地代理地址。返回空串＝没有代理，站点会走自己的直连逻辑 */
    fun getAddress(local: Boolean): String = ""

    /** 本地代理端口 */
    fun getPort(): String = ""

    fun log(msg: String) {
        DebugLog.log("Spider", msg)
    }

    /**
     * 批量请求：入参是 `["url1","url2"]`，返回每个地址的响应体数组。
     * 暂未实现，返回空数组 —— 站自己会退化成串行请求。
     */
    fun multiReq(array: JsonArray?): String = "[]"

    /** 网页嗅探解析。TVBox 配置的 parses 段，本项目暂不支持 */
    fun webParse(url: String?, json: String?): String = ""
}
