package com.libretv.tv.cast

import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.net.URL

/**
 * 设备描述 XML 的容错解析。
 *
 * 各大厂商的 description.xml 差异很大：命名空间前缀五花八门、URLBase 时有时无、
 * 控制地址有的是相对路径。这里不用严格的命名空间解析，只按标签名认，
 * 相对地址统一相对 LOCATION 补全。
 */
internal object UpnpXml {

    data class Service(
        val type: String,
        val controlUrl: String
    )

    data class Device(
        val friendlyName: String,
        val deviceType: String,
        val udn: String,
        val modelName: String,
        val services: List<Service>
    ) {
        fun control(serviceKeyword: String): String? = service(serviceKeyword)?.controlUrl

        fun service(serviceKeyword: String): Service? =
            services.firstOrNull { it.type.contains(serviceKeyword, true) }

        val isRenderer: Boolean
            get() = deviceType.contains("MediaRenderer", true) || control("AVTransport") != null
    }

    private class DeviceBuilder {
        var name = ""
        var type = ""
        var udn = ""
        var model = ""
        val services = ArrayList<Service>()
    }

    private class ServiceBuilder {
        var type = ""
        var control = ""
    }

    /**
     * @param xml 设备描述正文
     * @param location 描述文件自身的绝对地址，用来补全相对路径
     */
    fun parseDevices(xml: String, location: String): List<Device> {
        val out = ArrayList<Device>()
        val parser = android.util.Xml.newPullParser()
        // 不处理命名空间：只要标签名对得上就行，省得兼容各家前缀
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)), null)

        val stack = ArrayDeque<DeviceBuilder>()
        var service: ServiceBuilder? = null
        var urlBase: String? = null
        var field: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "device" -> stack.addLast(DeviceBuilder())
                        "service" -> service = ServiceBuilder()
                        "URLBase", "friendlyName", "modelName", "UDN", "deviceType",
                        "serviceType", "controlURL" -> field = parser.name
                    }
                }

                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when (field) {
                            "URLBase" -> urlBase = text
                            "friendlyName" -> stack.lastOrNull()?.name = text
                            "modelName" -> stack.lastOrNull()?.model = text
                            "UDN" -> stack.lastOrNull()?.udn = text
                            "deviceType" -> stack.lastOrNull()?.type = text
                            "serviceType" -> service?.type = text
                            "controlURL" -> service?.control = text
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "service" -> {
                            val s = service
                            if (s != null && s.type.isNotEmpty() && s.control.isNotEmpty()) {
                                stack.lastOrNull()?.services?.add(Service(s.type, s.control))
                            }
                            service = null
                        }

                        "device" -> {
                            val b = stack.removeLastOrNull()
                            if (b != null) out.add(Device(b.name, b.type, b.udn, b.model, b.services))
                        }
                    }
                    field = null
                }
            }
            event = parser.next()
        }

        val base = (urlBase?.takeIf { it.isNotBlank() } ?: location).trim()
        return out.map { d ->
            d.copy(services = d.services.map { s -> s.copy(controlUrl = absolute(base, s.controlUrl)) })
        }
    }

    /** 相对路径补全。已经是绝对地址的直接返回 */
    fun absolute(base: String, ref: String): String {
        if (ref.startsWith("http://", true) || ref.startsWith("https://", true)) return ref
        return try {
            URL(URL(base), ref).toString()
        } catch (e: Exception) {
            ref
        }
    }

    /** XML 文本转义。标题里出现 & < > " ' 的概率不低，漏一个整条 SOAP 就废 */
    fun escape(s: String): String = buildString(s.length + 16) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    /** 从 SOAP 响应里取某个标签的文本，取不到返回空串 */
    fun pick(xml: String, tag: String): String {
        val m = Regex("<$tag[^>]*>([\\s\\S]*?)</$tag>").find(xml) ?: return ""
        return m.groupValues[1].trim()
    }
}
