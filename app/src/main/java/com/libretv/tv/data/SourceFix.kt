package com.libretv.tv.data

/**
 * 采集源域名迁移表。
 *
 * 这些站换域名是常态（一年好几次），而用户的源列表是**导入时写死**的：
 * 站方换了域名，旧地址就永远 502/超时，用户只会看到「搜不到/超时」，
 * 根本不知道是域名过期。
 *
 * 这里把已知的旧域名在**请求时**改写成新域名 —— 不用用户重新导入、也不用改数据库。
 * 只改 host，路径和参数原样保留。
 *
 * 维护约定：只放**已确认迁移**的，且新旧指向同一个站；不确定的宁可不加。
 */
object SourceFix {

    private val HOST_MAP = mapOf(
        /*
         * 2026-11-23：暴风换了接口域名。官网帮助页写明：
         *   主接口 https://apibfzy.com/api.php/provide/vod/
         *   备用   https://bfzyapi.com/api.php/provide/vod/
         * 旧的 bfzyapi.com 现在多半 502，统一改到主接口。
         */
        "bfzyapi.com" to "apibfzy.com",
        "www.bfzyapi.com" to "apibfzy.com",
        // 中途我曾误改到站点域名 bfzy.tv（那是网页，不是采集接口），一并纠正
        "bfzy.tv" to "apibfzy.com",
        "www.bfzy.tv" to "apibfzy.com",
        // 2026-11-23：樱花动漫后缀 .cc → .xyz（站点首页公告）
        "yinhuadm.cc" to "yinhuadm.xyz",
        "www.yinhuadm.cc" to "www.yinhuadm.xyz",
    )

    /**
     * 把旧域名换成新域名；没命中就原样返回。
     *
     * 用字符串替换而不是解析 URI：这些地址里的路径本身可能带 `://` 以外的特殊字符，
     * 解析再拼回去容易丢东西。只换 host 段，其余一律不动。
     */
    fun migrate(apiUrl: String): String {
        if (apiUrl.isBlank()) return apiUrl
        var out = apiUrl
        HOST_MAP.forEach { (old, new) ->
            // 只替换 host 部分：http(s)://old 或 http(s)://old/
            out = out.replace("://$old", "://$new")
        }
        if (out != apiUrl) {
            DebugLog.log("点播源", "域名已迁移：$apiUrl → $out")
        }
        return out
    }
}
