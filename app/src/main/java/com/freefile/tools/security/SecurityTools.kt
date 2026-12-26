package com.freefile.tools.security

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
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
    var showModes by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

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

    ToolWorkspace(
        title = "字符串转换",
        onBack = { session.back() },
        actions = {
            WorkIconButton(
                Icons.Rounded.PlayArrow, "转换", { run() },
                enabled = input.isNotEmpty() || mode == "UUID"
            )
            WorkIconButton(Icons.Rounded.ContentCopy, "复制结果", {
                if (output.isNotEmpty()) {
                    clipboard.setText(AnnotatedString(output))
                    session.toast("已复制")
                }
            }, enabled = output.isNotEmpty())
        },
        toolbar = {
            WorkChip(mode, { showModes = true }, icon = Icons.Rounded.Tune)
        },
        status = {
            WorkStatus(mode, emphasis = true)
            WorkStatus("输入 ${input.length} 字符")
            WorkStatus("结果 ${output.length} 字符")
        }
    ) {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth().height(150.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp
                ),
                placeholder = { Text("待处理文本", style = MaterialTheme.typography.bodySmall) }
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WorkChip("转换", { run() }, icon = Icons.Rounded.PlayArrow,
                    enabled = input.isNotEmpty() || mode == "UUID")
                WorkChip("结果→输入", {
                    if (output.isNotEmpty()) {
                        input = output
                        output = ""
                    }
                }, enabled = output.isNotEmpty())
                WorkChip("清空", { input = ""; output = "" })
            }
            HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
            if (output.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    WorkStatus("结果会显示在这里", emphasis = false)
                }
            } else {
                SelectionContainer(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    Text(
                        output,
                        modifier = Modifier.fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp
                        )
                    )
                }
            }
        }
    }

    if (showModes) {
        AlertDialog(
            onDismissRequest = { showModes = false },
            title = { Text("转换方式") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    items(STRING_MODES) { item ->
                        Text(
                            item,
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    mode = item
                                    showModes = false
                                }
                                .padding(vertical = 9.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (item == mode) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModes = false }) { Text("关闭") }
            }
        )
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

    var tab by remember { mutableStateOf("生成") }

    ToolWorkspace(
        title = "二维码 / 条码",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.PlayArrow, if (tab == "生成") "生成" else "识别", {
                if (tab == "生成") generate() else decode()
            }, enabled = !busy && (tab == "生成" || decodePath.isNotBlank()))
            WorkIconButton(Icons.Rounded.Save, "保存 PNG", { save() }, enabled = bitmap != null)
        },
        toolbar = {
            WorkChip("生成", { tab = "生成" }, selected = tab == "生成")
            WorkChip("识别", { tab = "识别" }, selected = tab == "识别")
            if (busy) WorkStatus("处理中…", emphasis = true)
        },
        status = {
            WorkStatus(tab, emphasis = true)
            if (tab == "生成") {
                WorkStatus(mode)
                WorkStatus(format)
                WorkStatus("${size}px")
                WorkStatus(if (bitmap != null) "已生成" else "待生成")
            } else {
                WorkStatus(ToolIo.fileName(decodePath).ifEmpty { "未选择图片" })
                WorkStatus(if (decodeResult.isNotEmpty()) "已识别" else "待识别")
            }
        }
    ) {
        if (tab == "生成") {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("文本", "网址", "WiFi", "名片").forEach { item ->
                        WorkChip(item, { mode = item }, selected = mode == item)
                    }
                }
                when (mode) {
                    "WiFi" -> {
                        CompactField(ssid, { ssid = it }, "WiFi 名称 SSID")
                        CompactField(password, { password = it }, "密码")
                    }
                    "名片" -> {
                        CompactField(vcardName, { vcardName = it }, "姓名")
                        CompactField(vcardPhone, { vcardPhone = it }, "电话")
                    }
                    else -> OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = LocalTextStyle.current.copy(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp
                        ),
                        placeholder = { Text("要编码的内容", style = MaterialTheme.typography.bodySmall) }
                    )
                }
                Text("码制", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("QR_CODE", "CODE_128", "EAN_13", "PDF_417").forEach { item ->
                        WorkChip(item, { format = item }, selected = format == item)
                    }
                }
                Text("尺寸", style = MaterialTheme.typography.labelSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("256", "512", "1024").forEach { item ->
                        WorkChip(item, { size = item }, selected = size == item)
                    }
                }
                ToolButton("生成二维码", onClick = { generate() }, enabled = !busy)
                bitmap?.let { bmp ->
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "二维码",
                            modifier = Modifier.heightIn(max = 280.dp)
                        )
                    }
                    PathInputRow("保存到", savePath, { savePath = it }, mode = PickerMode.ANY)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkChip("保存 PNG", { save() }, icon = Icons.Rounded.Save, enabled = !busy)
                        WorkChip("清除", { bitmap = null })
                    }
                }
                if (busy) WorkStatus("处理中…", emphasis = true)
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PathInputRow("图片", decodePath, { decodePath = it }, mode = PickerMode.FILE)
                Text(
                    "使用 ZXing 本地解码，支持二维码与常见一维条码。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ToolButton(
                    "识别图片",
                    onClick = { decode() },
                    enabled = !busy && decodePath.isNotBlank()
                )
                if (decodeResult.isNotEmpty()) {
                    StatusBanner(decodeResult, !decodeResult.startsWith("识别失败"))
                }
                if (busy) WorkStatus("识别中…", emphasis = true)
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
    var showModes by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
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

    ToolWorkspace(
        title = "密码箱",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.PlayArrow, "执行", { run() }, enabled = !busy && input.isNotEmpty())
            WorkIconButton(Icons.Rounded.Info, "说明", { showHelp = true })
        },
        toolbar = {
            WorkChip(mode, { showModes = true }, icon = Icons.Rounded.Tune)
            if (busy) WorkStatus("计算中…", emphasis = true)
        },
        status = {
            WorkStatus(mode, emphasis = true)
            WorkStatus("输入 ${input.length} 字符")
            WorkStatus("结果 ${output.length} 字符")
            WorkStatus("本地计算")
        }
    ) {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth().height(130.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp
                ),
                placeholder = { Text("文本 / 密文", style = MaterialTheme.typography.bodySmall) }
            )
            when (mode) {
                "凯撒加密", "凯撒解密" -> CompactField(shift, { shift = it }, "位移量（1-25）")
                "维吉尼亚加密", "维吉尼亚解密", "AES-GCM 加密", "AES-GCM 解密",
                "HMAC-SHA256" -> CompactField(key, { key = it }, "密钥 / 密码")
                "TOTP" -> CompactField(key, { key = it }, "Base32 密钥（可留空则用输入）")
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WorkChip("执行", { run() }, icon = Icons.Rounded.PlayArrow, enabled = !busy && input.isNotEmpty())
                WorkChip("复制结果", {
                    if (output.isNotEmpty()) {
                        clipboard.setText(AnnotatedString(output))
                        session.toast("已复制")
                    }
                }, enabled = output.isNotEmpty())
                WorkChip("结果→输入", {
                    if (output.isNotEmpty()) {
                        input = output
                        output = ""
                    }
                }, enabled = output.isNotEmpty())
                WorkChip("清空", { input = ""; output = "" })
            }
            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
            if (output.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    WorkStatus("选择算法并输入内容后点击执行", emphasis = false)
                }
            } else {
                SelectionContainer(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    Text(
                        output,
                        modifier = Modifier.fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(12.dp),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp
                        )
                    )
                }
            }
        }
    }

    if (showModes) {
        AlertDialog(
            onDismissRequest = { showModes = false },
            title = { Text("算法") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    items(CRYPTO_MODES) { item ->
                        Text(
                            item,
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    mode = item
                                    showModes = false
                                }
                                .padding(vertical = 9.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (item == mode) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showModes = false }) { Text("关闭") } }
        )
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("使用说明") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("• TOTP：把 Base32 密钥填到「Base32 密钥」或输入框，结果为当前 6 位验证码。",
                        style = MaterialTheme.typography.bodySmall)
                    Text("• AES-GCM：密文格式为 Base64(salt16 + nonce12 + 密文)，密码错误会解密失败。",
                        style = MaterialTheme.typography.bodySmall)
                    Text("• JWT：仅解析 header/payload，不校验签名。",
                        style = MaterialTheme.typography.bodySmall)
                    Text("• 所有计算在本机完成，不上传任何内容。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("知道了") } }
        )
    }
}

/** 紧凑单行输入（密钥/位移等附加参数）。 */
@Composable
private fun CompactField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        singleLine = true,
        textStyle = LocalTextStyle.current.copy(
            fontFamily = FontFamily.Monospace, fontSize = 12.sp
        ),
        label = { Text(label, style = MaterialTheme.typography.labelSmall) }
    )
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
