package com.libretv.tv.push

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.libretv.tv.data.SourceManager

/** 二维码生成(纯 zxing core，不依赖 zxing-android) */
object QrUtil {
    fun make(text: String, sizePx: Int = 480): Bitmap? = try {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix[x, y]) AColor.BLACK else AColor.WHITE)
            }
        }
        bmp
    } catch (_: Throwable) {
        null
    }
}

/**
 * 推送页：显示二维码，手机扫码后用网页管理播放源、搜索并推送到电视。
 *
 * 服务是 App 级常驻（[PushServer.obtain]）：离开本页不关端口，手机端可以连续推送，
 * 二维码也不会失效。只有手机点「结束推送」、或者 App 退出、或者 30 分钟没人用才会关闭。
 */
@Composable
fun PushPanel(sourceManager: SourceManager, onBack: () -> Unit) {
    BackHandler { onBack() }

    // 已经起过就直接复用同一个实例，令牌和端口都不变，二维码每次都一样
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val server = remember { PushServer.obtain(ctx, sourceManager) }

    val url = server?.accessUrl.orEmpty()
    val qr = remember(url) { if (url.isEmpty()) null else QrUtil.make(url) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(24.dp)
        ) {
            Text(
                "手机扫码 · 推送",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "手机连同一个 WiFi，扫码后可以添加直播源/点播源，也能搜索影片直接推到电视上",
                color = Color(0xFF9AA8BD),
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))

            when {
                server == null -> {
                    Box(
                        Modifier.size(280.dp).clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1A2131)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "推送服务启动失败\n可能端口被占用，返回重试",
                            color = Color(0xFFF09595),
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                qr == null -> {
                    Text("正在生成二维码…", color = Color(0xFF9AA8BD), fontSize = 16.sp)
                }
                else -> {
                    Box(
                        Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White)
                            .padding(14.dp)
                    ) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = "推送地址二维码",
                            modifier = Modifier.size(260.dp)
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        url,
                        color = Color(0xFF60A5FA),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "手机和电视不在同一网段时，可以手动在浏览器里打开上面的地址",
                        color = Color(0xFF6B7280),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF1A2131))
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text(
                    "返回不会中断推送：手机端可以继续搜索和推片，二维码一直有效\n" +
                            "要彻底结束，点手机网页右上角「结束推送」（或 App 退出）",
                    color = Color(0xFF6B7280),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
