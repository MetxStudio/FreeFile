package com.freefile.tools.device

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.freefile.tools.ToolGroup
import com.freefile.tools.host.ToolDef
import com.freefile.tools.host.ToolSession
import com.freefile.tools.kit.PathInputRow
import com.freefile.tools.kit.PickerMode
import com.freefile.tools.kit.ToolIo
import com.freefile.tools.kit.ToolWorkspace
import com.freefile.tools.kit.WorkChip
import com.freefile.tools.kit.WorkEmpty
import com.freefile.tools.kit.WorkIconButton
import com.freefile.tools.kit.WorkStatus
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// =====================================================================================
// F52 标尺/水平仪、F73 分贝计、F51 图片取色（应用内版）
// 三者均只依赖 Android 平台能力，无需新增 Gradle 依赖。
// =====================================================================================

// ------------------------------ F52 标尺 + 水平仪 ------------------------------

@Composable
fun RulerScreen(session: ToolSession) {
    var unit by remember { mutableStateOf("cm") }
    var calibration by remember { mutableStateOf(1f) }
    var tiltX by remember { mutableStateOf(0f) }
    var tiltY by remember { mutableStateOf(0f) }
    var sensorReady by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val pxPerCm = density.density * 160f / 2.54f * calibration
    val rulerWidthPx = (60f * pxPerCm).coerceAtMost(24000f)
    val rulerWidthDp = with(density) { rulerWidthPx.toDp() }
    DisposableEffect(Unit) {
        val manager = session.activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (manager == null || sensor == null) {
            sensorReady = false
            onDispose { }
        } else {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val x = event.values[0]
                    val y = event.values[1]
                    val z = event.values[2]
                    tiltX = (atan2(x.toDouble(), sqrt((y * y + z * z).toDouble())) * 180 / PI).toFloat()
                    tiltY = (atan2(y.toDouble(), sqrt((x * x + z * z).toDouble())) * 180 / PI).toFloat()
                    sensorReady = true
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
            onDispose { manager.unregisterListener(listener) }
        }
    }

    // 1dp ≈ 1/160 英寸；1cm ≈ 62.99dp。校准系数用于按实体尺微调。
    val scroll = rememberScrollState()
    val labelColor = MaterialTheme.colorScheme.onSurface
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary

    ToolWorkspace(
        title = "标尺 / 水平仪",
        onBack = { session.back() },
        toolbar = {
            WorkChip("厘米", { unit = "cm" }, selected = unit == "cm")
            WorkChip("英寸", { unit = "in" }, selected = unit == "in")
            WorkChip("校准 -", { calibration = (calibration - 0.01f).coerceAtLeast(0.7f) })
            WorkChip("校准 +", { calibration = (calibration + 0.01f).coerceAtMost(1.3f) })
            WorkChip("重置", { calibration = 1f })
        },
        status = {
            WorkStatus("比例 ${(calibration * 100).roundToInt()}%", emphasis = true)
            WorkStatus("倾角 X ${String.format(Locale.US, "%.1f", tiltX)}°  Y ${String.format(Locale.US, "%.1f", tiltY)}°")
            if (!sensorReady) WorkStatus("当前设备无加速度计，水平仪不可用", emphasis = true)
        }
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("横向标尺（可左右拖动测量更长物体）", style = MaterialTheme.typography.labelMedium)
            Box(
                Modifier.fillMaxWidth().height(150.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                    .horizontalScroll(scroll)
            ) {
                androidx.compose.foundation.Canvas(
                    Modifier.width(rulerWidthDp).height(150.dp)
                ) {
                    val cmPx = pxPerCm
                    val mmPx = cmPx / 10f
                    val baseY = size.height - 24.dp.toPx()
                    val textPaint = Paint().apply {
                        color = labelColor.toArgb()
                        textSize = 11.dp.toPx()
                        isAntiAlias = true
                    }
                    val ticks = (size.width / mmPx).toInt()
                    for (i in 0..ticks) {
                        val x = i * mmPx
                        val isCm = i % 10 == 0
                        val isHalf = i % 5 == 0
                        val length = when {
                            isCm -> 46.dp.toPx()
                            isHalf -> 30.dp.toPx()
                            else -> 18.dp.toPx()
                        }
                        drawLine(
                            color = if (isCm) accent else tickColor,
                            start = Offset(x, baseY),
                            end = Offset(x, baseY - length),
                            strokeWidth = if (isCm) 2f else 1f
                        )
                        if (isCm) {
                            val value = i / 10
                            val label = if (unit == "cm") "$value" else {
                                String.format(Locale.US, "%.1f", value / 2.54f)
                            }
                            drawContext.canvas.nativeCanvas.drawText(label, x + 2.dp.toPx(), baseY - 50.dp.toPx(), textPaint)
                        }
                    }
                    drawLine(
                        color = tickColor,
                        start = Offset(0f, baseY),
                        end = Offset(size.width, baseY),
                        strokeWidth = 1f
                    )
                }
            }

            Text("水平仪（平放设备，气泡居中表示水平）", style = MaterialTheme.typography.labelMedium)
            Box(
                Modifier.fillMaxWidth().height(240.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.foundation.Canvas(Modifier.size(200.dp)) {
                    val radius = size.minDimension / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(color = tickColor, radius = radius, center = center, style = Stroke(width = 2f))
                    drawCircle(color = tickColor, radius = radius * 0.5f, center = center, style = Stroke(width = 1f))
                    drawLine(
                        color = tickColor,
                        start = Offset(center.x - radius, center.y),
                        end = Offset(center.x + radius, center.y),
                        strokeWidth = 1f
                    )
                    drawLine(
                        color = tickColor,
                        start = Offset(center.x, center.y - radius),
                        end = Offset(center.x, center.y + radius),
                        strokeWidth = 1f
                    )
                    // 倾角 ±20° 映射到半径，超出则贴边显示方向。
                    val maxAngle = 20f
                    val dx = (tiltX / maxAngle).coerceIn(-1f, 1f) * radius * 0.9f
                    val dy = (tiltY / maxAngle).coerceIn(-1f, 1f) * radius * 0.9f
                    val bubble = Offset(center.x + dx, center.y + dy)
                    val level = abs(tiltX) < 1f && abs(tiltY) < 1f
                    drawCircle(
                        color = if (level) Color(0xFF2E7D32) else accent,
                        radius = 14.dp.toPx(),
                        center = bubble
                    )
                }
            }
            Text(
                "提示：不同设备 DPI 声明可能不准确，请用实体尺对照“校准 +/-”微调；本工具不做毫米级精度承诺。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ------------------------------ F73 分贝计 ------------------------------

@Composable
fun DecibelScreen(session: ToolSession) {
    var running by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf(0f) }
    var peak by remember { mutableStateOf(0f) }
    var calibration by remember { mutableStateOf(100f) }
    var error by remember { mutableStateOf("") }
    val history = remember { mutableStateListOf<Float>() }
    val context = LocalContext.current
    val accent = MaterialTheme.colorScheme.primary

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            running = true
        } else {
            session.toast("未授予麦克风权限，无法采集环境噪声")
        }
    }

    fun start() {
        error = ""
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) running = true else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    val liveCalibration by rememberUpdatedState(calibration)

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val sampleRate = 44100
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            error = "设备不支持录音采样"
            running = false
            return@LaunchedEffect
        }
        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer * 2
            )
        }.getOrNull()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            error = "麦克风初始化失败，可能被其他应用占用"
            running = false
            record?.release()
            return@LaunchedEffect
        }
        record.startRecording()
        try {
            withContext(Dispatchers.Default) {
                val buffer = ShortArray(2048)
                while (running) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read <= 0) continue
                    var sum = 0.0
                    for (i in 0 until read) {
                        val value = buffer[i] / 32768.0
                        sum += value * value
                    }
                    val rms = sqrt(sum / read)
                    val dbfs = if (rms > 0.0) 20.0 * log10(rms) else -96.0
                    val spl = (dbfs + liveCalibration).coerceIn(0.0, 130.0).toFloat()
                    withContext(Dispatchers.Main) {
                        current = spl
                        peak = max(peak, spl)
                        history.add(spl)
                        while (history.size > 300) history.removeAt(0)
                    }
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            running = false
        }
    }

    ToolWorkspace(
        title = "分贝计",
        onBack = { session.back() },
        toolbar = {
            WorkChip(
                if (running) "停止" else "开始测量",
                { if (running) running = false else start() },
                selected = running
            )
            WorkChip("校准 -5", { calibration = (calibration - 5f).coerceAtLeast(60f) })
            WorkChip("校准 +5", { calibration = (calibration + 5f).coerceAtMost(130f) })
            WorkChip("清零", {
                peak = 0f
                current = 0f
                history.clear()
            })
        },
        status = {
            WorkStatus(String.format(Locale.US, "当前 %.1f dB", current), emphasis = true)
            WorkStatus(String.format(Locale.US, "峰值 %.1f dB", peak))
            WorkStatus("偏移 ${calibration.roundToInt()} dB")
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
        }
    ) {
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                String.format(Locale.US, "%.1f", current),
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Bold,
                color = if (current > 85f) MaterialTheme.colorScheme.error else accent
            )
            Text("dB SPL（近似值）", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("峰值", style = MaterialTheme.typography.labelSmall)
                    Text(
                        String.format(Locale.US, "%.1f", peak),
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("采样点", style = MaterialTheme.typography.labelSmall)
                    Text("${history.size}", style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                }
            }
            androidx.compose.foundation.Canvas(
                Modifier.fillMaxWidth().height(180.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
            ) {
                // 30 dB 到 120 dB 映射到画布高度
                val minDb = 30f
                val maxDb = 120f
                val stepX = size.width / 300f
                val path = Path()
                history.forEachIndexed { index, value ->
                    val x = index * stepX
                    val normalized = ((value - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
                    val y = size.height * (1f - normalized)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                if (history.isNotEmpty()) {
                    drawPath(path, color = accent, style = Stroke(width = 2f))
                }
                val gridPaint = Paint().apply {
                    color = 0x33000000
                    strokeWidth = 1f
                }
                for (db in intArrayOf(30, 60, 90, 120)) {
                    val y = size.height * (1f - (db - minDb) / (maxDb - minDb))
                    drawContext.canvas.nativeCanvas.drawLine(0f, y, size.width, y, gridPaint)
                }
            }
            Text(
                "近似测量：手机麦克风未做声学校准，绝对值仅供参考，横向比较更可靠。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ------------------------------ F51 图片取色 ------------------------------

private fun decodeSampled(bytes: ByteArray, maxSide: Int = 2048): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = sample
    })
}

private fun colorHex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

@Composable
fun ColorPickerScreen(session: ToolSession) {
    var path by remember { mutableStateOf(session.files.firstOrNull() ?: "") }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<Int?>(null) }
    var pickedPoint by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var showOpenDialog by remember { mutableStateOf(false) }
    val recent = remember { mutableStateListOf<Int>() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun open() {
        if (busy) return
        if (path.isBlank()) {
            session.toast("请先选择图片")
            return
        }
        scope.launch {
            busy = true
            error = ""
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    decodeSampled(ToolIo.readBytes(path, ToolIo.MAX_FULL_READ.toInt()))
                        ?: error("无法解码该图片")
                }
            }
            result.onSuccess {
                bitmap = it
                picked = null
                pickedPoint = null
            }.onFailure {
                bitmap = null
                error = it.message ?: "读取图片失败"
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        if (path.isNotBlank()) open()
    }

    val hsv = remember(picked) {
        picked?.let {
            val values = FloatArray(3)
            android.graphics.Color.colorToHSV(it, values)
            values
        }
    }

    ToolWorkspace(
        title = "图片取色",
        onBack = { session.back() },
        actions = {
            WorkIconButton(Icons.Rounded.FolderOpen, "选择图片", { showOpenDialog = true }, enabled = !busy)
        },
        toolbar = {
            WorkChip(
                "复制 HEX",
                {
                    picked?.let {
                        clipboard.setText(AnnotatedString(colorHex(it)))
                        session.toast("已复制 ${colorHex(it)}")
                    }
                },
                icon = Icons.Rounded.ContentCopy,
                enabled = picked != null
            )
            WorkChip(
                "复制 RGB",
                {
                    picked?.let {
                        val r = (it shr 16) and 0xFF
                        val g = (it shr 8) and 0xFF
                        val b = it and 0xFF
                        clipboard.setText(AnnotatedString("$r, $g, $b"))
                        session.toast("已复制 RGB")
                    }
                },
                enabled = picked != null
            )
            if (busy) WorkStatus("加载图片…", emphasis = true)
        },
        status = {
            WorkStatus(ToolIo.fileName(path).ifEmpty { "未选择图片" }, emphasis = true)
            picked?.let { color ->
                WorkStatus(colorHex(color), emphasis = true)
                WorkStatus("RGB ${(color shr 16) and 0xFF}, ${(color shr 8) and 0xFF}, ${color and 0xFF}")
                hsv?.let {
                    WorkStatus(
                        "HSL ${(it[0]).roundToInt()}°, ${(it[1] * 100).roundToInt()}%, ${(it[2] * 100).roundToInt()}%"
                    )
                }
                pickedPoint?.let { (x, y) -> WorkStatus("坐标 $x, $y") }
            }
            if (error.isNotEmpty()) WorkStatus(error, emphasis = true)
        }
    ) {
        when {
            bitmap != null -> Box(Modifier.fillMaxSize()) {
                val image = bitmap!!
                Box(
                    Modifier.fillMaxSize()
                        .onSizeChanged { viewSize = it }
                        .pointerInput(image, viewSize) {
                            detectTapGestures { offset ->
                                if (viewSize.width <= 0 || viewSize.height <= 0) return@detectTapGestures
                                val scale = min(
                                    viewSize.width.toFloat() / image.width,
                                    viewSize.height.toFloat() / image.height
                                )
                                val drawWidth = image.width * scale
                                val drawHeight = image.height * scale
                                val left = (viewSize.width - drawWidth) / 2f
                                val top = (viewSize.height - drawHeight) / 2f
                                val x = ((offset.x - left) / scale).toInt()
                                val y = ((offset.y - top) / scale).toInt()
                                if (x in 0 until image.width && y in 0 until image.height) {
                                    val color = image.getPixel(x, y)
                                    picked = color
                                    pickedPoint = x to y
                                    recent.remove(color)
                                    recent.add(0, color)
                                    while (recent.size > 10) recent.removeAt(recent.size - 1)
                                }
                            }
                        }
                ) {
                    Image(
                        bitmap = image.asImageBitmap(),
                        contentDescription = "待取色图片",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                }
                if (recent.isNotEmpty()) {
                    Row(
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        recent.take(8).forEach { color ->
                            Box(
                                Modifier.size(20.dp)
                                    .background(Color(color), RoundedCornerShape(4.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
                                    .pointerInput(color) {
                                        detectTapGestures {
                                            picked = color
                                            clipboard.setText(AnnotatedString(colorHex(color)))
                                        }
                                    }
                            )
                        }
                    }
                }
            }
            busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("加载图片…", style = MaterialTheme.typography.bodyMedium)
            }
            error.isNotEmpty() -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("无法读取图片", style = MaterialTheme.typography.titleMedium)
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                WorkChip("重新选择", { showOpenDialog = true }, icon = Icons.Rounded.FolderOpen)
            }
            else -> WorkEmpty(
                icon = Icons.Rounded.Palette,
                title = "打开图片取色",
                hint = "点按图片任意位置读取像素颜色\n支持 HEX / RGB / HSL，并保留最近取色记录",
                actionText = "选择图片",
                onAction = { showOpenDialog = true }
            )
        }
    }

    if (showOpenDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showOpenDialog = false },
            title = { Text("选择图片") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PathInputRow("图片", path, { path = it }, mode = PickerMode.FILE)
                    Text(
                        "大图会先按最长边 2048px 采样预览，取色结果与采样后的像素一致。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    showOpenDialog = false
                    open()
                }) { Text("打开") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showOpenDialog = false }) { Text("取消") }
            }
        )
    }
}

// ------------------------------ 注册 ------------------------------

val deviceTools: List<ToolDef> = listOf(
    ToolDef(
        id = "decibel_meter",
        name = "分贝计",
        description = "麦克风采集环境噪声并绘制 30 秒曲线",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.GraphicEq
    ) { session -> DecibelScreen(session) },
    ToolDef(
        id = "ruler_level",
        name = "标尺 / 水平仪",
        description = "屏幕标尺与加速度计水平仪",
        group = ToolGroup.DEVICE,
        icon = Icons.Rounded.Straighten
    ) { session -> RulerScreen(session) },
    ToolDef(
        id = "image_color_picker",
        name = "图片取色",
        description = "点按图片读取 HEX / RGB / HSL",
        group = ToolGroup.EDITORS,
        icon = Icons.Rounded.Palette,
        acceptsFiles = { files -> files.size == 1 }
    ) { session -> ColorPickerScreen(session) }
)
