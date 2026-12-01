package com.libretv.tv.data

/**
 * 把各方写法不一的封面地址归一成「能直接交给图片加载器」的 URL。
 *
 * 见过四种写法：
 *  - 正常绝对地址：`https://img9.doubanio.com/view/photo/m_ratio_poster/public/p1.jpg`
 *  - 协议相对：`//img9.doubanio.com/...`（部分采集站的库这么存）
 *  - 空值：`""`、`"null"`
 *  - **JSON 片段**：`{"large":"https://...","normal":"https://..."}`
 *
 * 最后一种是真会上线的那种坏：org.json 的 `optString("pic")` 在 pic 是**对象**时
 * 不返回空，而是把整个对象 toString 成 JSON 文本丢回来。这个字符串一路传到 Coil，
 * 既不是 http 也不是 https，Coil 直接放弃 —— 不报错、不崩溃，只是那张卡片永远空着。
 * 豆瓣片单接口里电影给 `cover:{url}`、剧集/综艺/动画给 `pic:{large,normal}`，
 * 于是首页四排只有电影那排有图，另外三排全是灰块。
 *
 * 这里只做「能不能用」的判断，不做 http→https 之类的改写：采集站的图床
 * 有一大半没有证书，硬升级等于把人家的图全换成裂图。
 */
internal fun String.asPicUrl(): String {
    val s = trim()
    if (s.isEmpty() || s.equals("null", ignoreCase = true)) return ""
    if (s.startsWith("//")) return "https:$s"
    if (!s.startsWith("http://") && !s.startsWith("https://")) return ""
    return s
}
