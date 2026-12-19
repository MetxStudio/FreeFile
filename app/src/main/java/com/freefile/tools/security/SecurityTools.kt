package com.freefile.tools.security

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.BusyRow
import com.freefile.tools.kit.EmptyHint
import com.freefile.tools.kit.OptionRow
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ResultPanel
import com.freefile.tools.kit.SectionCard
import com.freefile.tools.kit.StatusBanner
import com.freefile.tools.kit.ToolButton
import com.freefile.tools.kit.ToolHint
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolPage
import com.freefile.tools.kit.ToolSmallButton
import com.freefile.tools.kit.ToolTextField
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

// =====================================================================================
// F12 字符串转换工具箱
// =====================================================================================

private val STRING_MODES = listOf(
    "Base64 编码", "Base64 解码", "URL 编码", "URL 解码", "Hex 编码", "Hex 解码",
    "Unicode 转义", "Unicode 还原", "HTML 转义", "HTML 还原",
    "MD5", "SHA-1", "SHA-256", "时间戳→日期", "日期→时间戳", "UUID"
)

@Composable
fun StringToolScreen(session: ToolSession) {
    var mode by remember { mutableStateOf(STRING_MODES.first()) }
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }

    fun run() {
        output = when (mode) {
            "Base64 编码" -> StringToolkit.base64Encode(input)
            "Base64 解码" -> StringToolkit.base64Decode(input)
            "URL 编码" -> StringToolkit.urlEncode(input)
            "URL 解码" -> StringToolkit.urlDecode(input)
            "Hex 编码" -> StringToolkit.hexEncode(input)
            "Hex 解码" -> StringToolkit.hexDecode(input)
            "Unicode 转义" -> StringToolkit.unicodeEscape(input)
            "Unicode 还原" -> StringToolkit.unicodeUnescape(input)
            "HTML 转义" -> StringToolkit.htmlEncode(input)
            "HTML 还原" -> StringToolkit.htmlDecode(input)
            "MD5" -> StringToolkit.hash("MD5", input)
            "SHA-1" -> StringToolkit.hash("SHA-1", input)
            "SHA-256" -> StringToolkit.hash("SHA-256", input)
            "时间戳→日期" -> runCatching {
                val millis = input.trim().toLong().let { if (it < 100000000000L) it * 1000 else it }
                StringToolkit.timestampToDate(millis)
            }.getOrElse { "解析失败：请输入秒或毫秒时间戳" }
            "日期→时间戳" -> StringToolkit.dateToTimestamp(input)
            "UUID" -> StringToolkit.uuid()
            else -> ""
        }
    }

    ToolPage(title = "字符串转换工具箱", onBack = { session.back() }) {
        ToolHint("Base64 / URL / Hex / Unicode / HTML 实体 / 哈希 / 时间戳 / UUID 常用转换，全部本地计算。")
        SectionCard(title = "转换方式") {
            OptionRow("方式", STRING_MODES, mode) { mode = it }
        }
        SectionCard(title = "输入") {
            ToolTextField(input, { input = it }, "待处理文本", singleLine = false, minLines = 4)
            ToolButton("转换", onClick = { run() },
                enabled = input.isNotEmpty() || mode == "UUID")
        }
        if (output.isNotEmpty()) {
            SectionCard(title = "结果") {
                ResultPanel(output, onCopy = { session.toast("已复制") })
            }
        }
    }
}

// =====================================================================================
// F93 二维码 / 条码
// =====================================================================================

@Composable
fun QrToolScreen(session: ToolSession) {
    var mode by remember { mutableStateOf("文本") }
    var format by remember { mutableStateOf("QR_CODE") }
    var text by remember { mutableStateOf("") }
    var ssid by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var vcardName by remember { mutableStateOf("") }
    var vcardPhone by remember { mutableStateOf("") }
    var size by remember { mutableStateOf("512") }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var decodePath by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var decodeResult by remember { mutableStateOf("") }
    var savePath by remember { mutableStateOf("/sdcard/qrcode.png") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun payload(): String = when (mode) {
        "WiFi" -> "WIFI:T:WPA;S:$ssid;P:$password;;"
        "名片" -> buildString {
            append("BEGIN:VCARD\nVERSION:3.0\n")
            append("FN:$vcardName\n")
            if (vcardPhone.isNotBlank()) append("TEL:$vcardPhone\n")
            append("END:VCARD")
        }
        "网址" -> if (text.startsWith("http")) text else "https://$text"
        else -> text
    }

    fun generate() {
        scope.launch {
            busy = true
            val content = payload()
            bitmap = withContext(Dispatchers.Default) {
                runCatching {
                    val dimension = size.toIntOrNull()?.coerceIn(128, 2048) ?: 512
                    val matrix = MultiFormatWriter().encode(
                        content,
                        runCatching { BarcodeFormat.valueOf(format) }.getOrDefault(BarcodeFormat.QR_CODE),
                        dimension,
                        dimension
                    )
                    val pixels = IntArray(matrix.width * matrix.height)
                    for (y in 0 until matrix.height) {
                        for (x in 0 until matrix.width) {
                            pixels[y * matrix.width + x] =
                                if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                        }
                    }
                    Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).apply {
                        setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
                    }
                }.getOrElse {
                    session.toast("生成失败：${it.message}")
                    null
                }
            }
            busy = false
        }
    }

    fun save() {
        val bmp = bitmap ?: return
        scope.launch {
            busy = true
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    ToolIo.writeAtomic(savePath, out.toByteArray())
                    true
                }.getOrDefault(false)
            }
            busy = false
            if (ok) {
                session.toast("已保存到 $savePath")
                com.freefile.operations.FileChangeBus.notify(savePath.substringBeforeLast('/'))
            } else {
                session.toast("保存失败")
            }
        }
    }

    fun decode() {
        scope.launch {
            busy = true
            decodeResult = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = ToolIo.readBytes(decodePath)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: error("无法解码图片")
                    val pixels = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    val source = RGBLuminanceSource(bmp.width, bmp.height, pixels)
                    val binary = BinaryBitmap(HybridBinarizer(source))
                    val hints = mapOf(DecodeHintType.TRY_HARDER to true)
                    val result = MultiFormatReader().apply { setHints(hints) }.decode(binary)
                    "${result.barcodeFormat}: ${result.text}"
                }.getOrElse { "识别失败：${it.message}" }
            }
            busy = false
        }
    }

    ToolPage(title = "二维码 / 条码", onBack = { session.back() }) {
        ToolHint("本地生成与识别二维码/条码：支持文本、网址、WiFi、名片；识别用 ZXing 解码图片。")
        SectionCard(title = "生成") {
            OptionRow("内容类型", listOf("文本", "网址", "WiFi", "名片"), mode) { mode = it }
            when (mode) {
                "WiFi" -> {
                    ToolTextField(ssid, { ssid = it }, "WiFi 名称 SSID")
                    ToolTextField(password, { password = it }, "密码")
                }
                "名片" -> {
                    ToolTextField(vcardName, { vcardName = it }, "姓名")
                    ToolTextField(vcardPhone, { vcardPhone = it }, "电话")
                }
                else -> ToolTextField(text, { text = it }, "内容", singleLine = false, minLines = 2)
            }
            OptionRow("码制", listOf("QR_CODE", "CODE_128", "EAN_13", "PDF_417"), format) { format = it }
            OptionRow("尺寸", listOf("256", "512", "1024"), size) { size = it }
            ToolButton("生成", onClick = { generate() }, enabled = !busy)
            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "二维码",
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
                )
                PathInputRow("保存到", savePath, { savePath = it }, mode = PickerMode.ANY)
                ToolSmallButton("保存 PNG", onClick = { save() })
            }
            if (busy) BusyRow("处理中…")
        }
        SectionCard(title = "识别图片") {
            PathInputRow("图片", decodePath, { decodePath = it }, mode = PickerMode.FILE)
            ToolButton("识别", onClick = { decode() }, enabled = !busy && decodePath.isNotBlank(), primary = false)
            if (decodeResult.isNotEmpty()) {
                StatusBanner(decodeResult, !decodeResult.startsWith("识别失败"))
            }
        }
    }
}

// =====================================================================================
// F94 密码箱（编码 / 古典密码 / 对称 / 哈希 / TOTP / JWT / PEM）
// =====================================================================================

private val CRYPTO_MODES = listOf(
    "Base64 编码", "Base64 解码", "URL 编码", "URL 解码",
    "凯撒加密", "凯撒解密", "ROT13", "Atbash", "维吉尼亚加密", "维吉尼亚解密",
    "AES-GCM 加密", "AES-GCM 解密", "HMAC-SHA256",
    "TOTP", "JWT 解析", "PEM 解析"
)

@Composable
fun CryptoBoxScreen(session: ToolSession) {
    var mode by remember { mutableStateOf(CRYPTO_MODES.first()) }
    var input by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var shift by remember { mutableStateOf("3") }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun run() {
        scope.launch {
            busy = true
            output = withContext(Dispatchers.Default) {
                runCatching {
                    when (mode) {
                        "Base64 编码" -> StringToolkit.base64Encode(input)
                        "Base64 解码" -> StringToolkit.base64Decode(input)
                        "URL 编码" -> StringToolkit.urlEncode(input)
                        "URL 解码" -> StringToolkit.urlDecode(input)
                        "凯撒加密" -> StringToolkit.caesar(input, shift.toIntOrNull() ?: 3)
                        "凯撒解密" -> StringToolkit.caesar(input, -(shift.toIntOrNull() ?: 3))
                        "ROT13" -> StringToolkit.rot13(input)
                        "Atbash" -> StringToolkit.atbash(input)
                        "维吉尼亚加密" -> StringToolkit.vigenere(input, key, decrypt = false)
                        "维吉尼亚解密" -> StringToolkit.vigenere(input, key, decrypt = true)
                        "AES-GCM 加密" -> StringToolkit.aesEncrypt(input, key)
                        "AES-GCM 解密" -> StringToolkit.aesDecrypt(input, key)
                        "HMAC-SHA256" -> StringToolkit.hmacSha256(key, input)
                        "TOTP" -> StringToolkit.totp(input)
                        "JWT 解析" -> StringToolkit.decodeJwt(input)
                        "PEM 解析" -> StringToolkit.inspectPem(input)
                        else -> ""
                    }
                }.getOrElse { "执行失败：${it.message}" }
            }
            busy = false
        }
    }

    ToolPage(title = "密码箱", onBack = { session.back() }) {
        ToolHint("离线文本加解密与编码工具：古典密码、AES-256-GCM、HMAC、TOTP、JWT/PEM 解析。所有计算在本机完成。")
        SectionCard(title = "算法") {
            OptionRow("方式", CRYPTO_MODES, mode) { mode = it }
        }
        SectionCard(title = "输入") {
            ToolTextField(input, { input = it }, "文本 / 密文 / 密钥字符串",
                singleLine = false, minLines = 4)
            when (mode) {
                "凯撒加密", "凯撒解密" -> ToolTextField(shift, { shift = it }, "位移量（1-25）")
                "维吉尼亚加密", "维吉尼亚解密", "AES-GCM 加密", "AES-GCM 解密",
                "HMAC-SHA256" -> ToolTextField(key, { key = it }, "密钥 / 密码")
                "TOTP" -> ToolTextField(key, { key = it }, "Base32 密钥（可留空则用上方输入）")
            }
            ToolButton("执行", onClick = { run() }, enabled = !busy)
            if (busy) BusyRow("计算中…")
        }
        if (output.isNotEmpty()) {
            SectionCard(title = "结果") {
                ResultPanel(output, onCopy = { session.toast("已复制") })
            }
        }
        SectionCard(title = "提示") {
            Text("• TOTP：把 Base32 密钥填到「Base32 密钥」或输入框，结果为当前 6 位验证码。",
                style = MaterialTheme.typography.bodySmall)
            Text("• AES-GCM：密文格式为 Base64(salt16 + nonce12 + 密文)，密码错误会解密失败。",
                style = MaterialTheme.typography.bodySmall)
            Text("• JWT：仅解析 header/payload，不校验签名。",
                style = MaterialTheme.typography.bodySmall)
        }
        if (output.isEmpty() && !busy) EmptyHint("选择算法并输入内容后点击执行")
    }
}

// =====================================================================================
// 注册表
// =====================================================================================

val securityTools: List<ToolDef> = listOf(
    ToolDef(
        id = "string_tool",
        name = "字符串转换工具箱",
        description = "Base64/URL/Hex/哈希/时间戳/UUID",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.Code
    ) { session -> StringToolScreen(session) },
    ToolDef(
        id = "qr_tool",
        name = "二维码 / 条码",
        description = "生成与识别二维码、条码",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.QrCode
    ) { session -> QrToolScreen(session) },
    ToolDef(
        id = "crypto_box",
        name = "密码箱",
        description = "AES/古典密码/TOTP/JWT/PEM",
        group = ToolGroup.BUILT_IN,
        icon = Icons.Rounded.Lock
    ) { session -> CryptoBoxScreen(session) }
)
