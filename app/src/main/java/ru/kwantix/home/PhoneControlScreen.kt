package ru.kwantix.home

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

private data class AdbState(
    val enabled: Boolean,
    val listening: Boolean,
    val port: Int,
    val ip: String?
)

private fun readAdbSettingEnabled(context: Context): Boolean {
    return try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) != 0
    } catch (_: Throwable) {
        false
    }
}

private fun systemProp(name: String): String? {
    return try {
        val clazz = Class.forName("android.os.SystemProperties")
        val get = clazz.getMethod("get", String::class.java)
        (get.invoke(null, name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }
}

private fun listeningTcpPorts(): Set<Int> {
    val ports = HashSet<Int>()
    for (path in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
        try {
            val lines = File(path).readLines()
            for (i in 1 until lines.size) {
                val parts = lines[i].trim().split(Regex("\\s+"))
                if (parts.size < 4) continue
                if (!parts[3].equals("0A", ignoreCase = true)) continue
                val local = parts[1]
                val colon = local.lastIndexOf(':')
                if (colon < 0) continue
                val port = local.substring(colon + 1).toIntOrNull(16) ?: continue
                if (port in 1..65535) ports.add(port)
            }
        } catch (_: Throwable) {
        }
    }
    return ports
}

private fun detectLocalIpv4(context: Context): String? {
    val candidates = ArrayList<Pair<String, String>>()
    fun addCandidate(iface: String, ip: String) {
        if (ip.isNotBlank() && candidates.none { it.second == ip }) {
            candidates.add(iface to ip)
        }
    }
    try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val lp = if (network != null) cm?.getLinkProperties(network) else null
        lp?.linkAddresses?.forEach { link ->
            val addr = link.address
            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                addCandidate(lp.interfaceName ?: "", addr.hostAddress ?: "")
            }
        }
    } catch (_: Throwable) {
    }
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        if (interfaces != null) {
            for (nif in Collections.list(interfaces)) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        addCandidate(nif.name ?: "", addr.hostAddress ?: "")
                    }
                }
            }
        }
    } catch (_: Throwable) {
    }
    fun score(pair: Pair<String, String>): Int {
        val name = pair.first.lowercase()
        return when {
            name.startsWith("wlan") -> 0
            name.startsWith("eth") -> 1
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") -> 2
            else -> 3
        }
    }
    return candidates.sortedBy { score(it) }.firstOrNull()?.second
}

private fun adbPropPort(): Int? =
    systemProp("service.adb.tcp.port")?.toIntOrNull()?.takeIf { it in 1..65535 }
        ?: systemProp("persist.adb.tcp.port")?.toIntOrNull()?.takeIf { it in 1..65535 }

/** ADB включён: либо это видно в настройках, либо уже открыт сетевой порт отладки. */
internal fun isAdbEnabled(context: Context): Boolean {
    if (readAdbSettingEnabled(context)) return true
    val listening = listeningTcpPorts()
    if (listening.contains(5555)) return true
    val propPort = adbPropPort() ?: return false
    return listening.contains(propPort)
}

private fun detectAdbState(context: Context): AdbState {
    val listening = listeningTcpPorts()
    val propPort = adbPropPort()
    val port = when {
        listening.contains(5555) -> 5555
        propPort != null && listening.contains(propPort) -> propPort
        propPort != null -> propPort
        listening.isNotEmpty() -> listening.firstOrNull { it != 5037 } ?: 5555
        else -> 5555
    }
    val ip = detectLocalIpv4(context)
    val isListening = listening.contains(port)
    val enabled = readAdbSettingEnabled(context) || isListening
    return AdbState(enabled = enabled, listening = isListening, port = port, ip = ip)
}

private fun generateQrBitmap(content: String, size: Int = 512): Bitmap? {
    return try {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size)
        val black = android.graphics.Color.BLACK
        val white = android.graphics.Color.WHITE
        for (y in 0 until size) {
            val row = y * size
            for (x in 0 until size) {
                pixels[row + x] = if (matrix[x, y]) black else white
            }
        }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    } catch (_: Throwable) {
        null
    }
}

@Composable
fun PhoneControlScreen(
    onOpenDeveloperSettings: () -> Unit,
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    var adb by remember { mutableStateOf(AdbState(false, false, 5555, null)) }
    var loaded by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    val primaryFr = remember { FocusRequester() }

    LaunchedEffect(refreshTrigger) {
        while (true) {
            adb = withContext(Dispatchers.IO) { detectAdbState(context.applicationContext) }
            loaded = true
            delay(2_000L)
        }
    }

    val qrContent = remember(adb.ip, adb.port) {
        adb.ip?.let { host ->
            val builder = StringBuilder("kwantix://connect?host=")
            builder.append(host)
            builder.append("&port=").append(adb.port)
            try {
                builder.append("&name=").append(java.net.URLEncoder.encode(Build.MODEL ?: "Kwantix TV", "UTF-8"))
            } catch (_: Throwable) {
                builder.append("&name=Kwantix%20TV")
            }
            builder.append("&v=1")
            builder.toString()
        }
    }
    val qrBitmap by produceState<Bitmap?>(initialValue = null, qrContent) {
        value = if (qrContent != null) {
            withContext(Dispatchers.IO) { generateQrBitmap(qrContent) }
        } else {
            null
        }
    }

    LaunchedEffect(loaded, adb.enabled) {
        if (!loaded) return@LaunchedEffect
        withFrameNanos { }
        delay(90L)
        runCatching { primaryFr.requestFocus() }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(
            title = "Подключение по ADB",
            subtitle = "Управление ТВ со смартфона · Kwantix Remote"
        )
        if (!loaded) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Проверяем ADB…", color = KwTextDim, fontSize = 14.sp)
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 30.dp)
            ) {
                if (!adb.enabled) {
                    AdbDisabledPanel(
                        primaryFr = primaryFr,
                        onOpenDeveloperSettings = onOpenDeveloperSettings,
                        onRetry = {
                            refreshTrigger++
                            onContentFocused()
                        }
                    )
                } else {
                    AdbEnabledPanel(
                        adb = adb,
                        qrBitmap = qrBitmap,
                        qrContent = qrContent,
                        primaryFr = primaryFr,
                        onRefresh = {
                            refreshTrigger++
                            onContentFocused()
                        },
                        onClose = onClose
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun AdbDisabledPanel(
    primaryFr: FocusRequester,
    onOpenDeveloperSettings: () -> Unit,
    onRetry: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(KwSurface)
            .border(1.dp, kwHairline(0.08f), RoundedCornerShape(22.dp))
            .padding(horizontal = 24.dp, vertical = 20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusChip(text = "ADB выключен", color = KwGold)
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Чтобы подключить Kwantix Remote, включите отладку ADB на телевизоре",
                color = KwTextDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Включите ADB",
            color = KwText,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(12.dp))
        InstructionStep(
            number = "1",
            text = "Откройте «Настройки» → «Для разработчиков». Если этого раздела нет, зайдите в «О телевизоре» → «Сборка» и нажмите на неё 7 раз."
        )
        InstructionStep(
            number = "2",
            text = "Включите «Отладка по USB» и «Отладка по сети» (ADB over network / Network debugging)."
        )
        InstructionStep(
            number = "3",
            text = "Вернитесь на этот экран и нажмите «Проверить снова» — появится QR-код для подключения Kwantix Remote."
        )
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PillButton(
                text = "Открыть настройки разработчика",
                onClick = onOpenDeveloperSettings,
                primary = true,
                focusRequester = primaryFr
            )
            Spacer(Modifier.width(12.dp))
            PillButton(
                text = "Проверить снова",
                onClick = onRetry,
                primary = false
            )
        }
    }
}

@Composable
private fun InstructionStep(number: String, text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            Modifier
                .size(24.dp)
                .clip(RoundedCornerShape(50))
                .background(kwHairline(0.10f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                color = KwText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            color = KwText.copy(alpha = 0.92f),
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun AdbEnabledPanel(
    adb: AdbState,
    qrBitmap: Bitmap?,
    qrContent: String?,
    primaryFr: FocusRequester,
    onRefresh: () -> Unit,
    onClose: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            Modifier
                .width(272.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(KwSurface)
                .border(1.dp, kwHairline(0.08f), RoundedCornerShape(24.dp))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(236.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White)
                    .padding(8.dp),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = qrBitmap
                if (qrContent != null && bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "QR-код для подключения Kwantix Remote",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text(
                        text = if (adb.ip == null) "Нет сети" else "Готовим QR…",
                        color = Color(0xFF111113),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            StatusChip(
                text = if (adb.listening) "ADB включён" else "ADB включён · порт не найден",
                color = if (adb.listening) KwGreen else KwGold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (adb.ip != null) "${adb.ip}:${adb.port}" else "Подключите ТВ к сети",
                color = KwTextDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Column(Modifier.weight(1f)) {
            Text(
                text = "Подключение по QR-коду",
                color = KwText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Для управления ТВ скачайте приложение Kwantix Remote",
                color = KwText,
                fontSize = 18.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "1. Установите Kwantix Remote на смартфон.\n" +
                    "2. В приложении откройте «Мой дом» → «Подключить ТВ по QR» и отсканируйте этот код.\n" +
                    "3. При первом подключении на экране ТВ появится запрос доступа — выберите «Разрешить».",
                color = KwText.copy(alpha = 0.92f),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Телефону не нужно подключаться к Wi‑Fi телевизора. Устройства должны быть в одной сети: например, включите точку доступа на телефоне и подключите к ней ТВ по Wi‑Fi.",
                color = KwTextDim,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            if (adb.ip == null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Сейчас у телевизора нет сети — подключите его к Wi‑Fi или Ethernet (можно к точке доступа смартфона), затем нажмите «Обновить».",
                    color = KwGold,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium
                )
            } else if (!adb.listening) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "ADB включён, но сетевой порт ${adb.port} не найден. В настройках разработчика включите «Отладка по сети» (ADB over network) и нажмите «Обновить».",
                    color = KwGold,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    text = "Обновить",
                    onClick = onRefresh,
                    primary = true,
                    focusRequester = primaryFr
                )
                Spacer(Modifier.width(12.dp))
                PillButton(
                    text = "Назад",
                    onClick = onClose,
                    primary = false
                )
            }
        }
    }
}
