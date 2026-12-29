package ru.kwantix.home

import android.content.Context
import android.widget.Toast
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class AdbState(
    val enabled: Boolean,
    val listening: Boolean,
    val port: Int,
    val ip: String?,
    val canInstall: Boolean
)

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
    val ip = favouriteLocalIp(context)
    val isListening = listening.contains(port)
    val enabled = readAdbSettingEnabled(context) || isListening
    return AdbState(
        enabled = enabled,
        listening = isListening,
        port = port,
        ip = ip,
        canInstall = StoreInstaller.canInstall(context)
    )
}

@Composable
fun AdbScreen(
    onOpenDeveloperSettings: () -> Unit,
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    var adb by remember {
        mutableStateOf(AdbState(false, false, 5555, null, false))
    }
    var loaded by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var probeTrigger by remember { mutableIntStateOf(0) }
    var probeChecking by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<AdbProbeResult?>(null) }
    val primaryFr = remember { FocusRequester() }

    LaunchedEffect(refreshTrigger) {
        while (true) {
            adb = withContext(Dispatchers.IO) { detectAdbState(context.applicationContext) }
            loaded = true
            delay(2_000L)
        }
    }

    // Проверяем подключение к локальному ADB, когда экран открыт и ADB включён.
    // При первом подключении на ТВ появится системный запрос на подтверждение ключа.
    LaunchedEffect(probeTrigger, loaded, adb.enabled, adb.listening, adb.port) {
        if (!loaded || !adb.enabled) return@LaunchedEffect
        probeChecking = true
        probeResult = null
        val result = withContext(Dispatchers.IO) {
            AdbInstaller.probe(context.applicationContext)
        }
        probeResult = result
        probeChecking = false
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
            subtitle = "Установка приложений из Магазина через консоль ADB — без окна подтверждения"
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
                        },
                        onClose = onClose
                    )
                } else {
                    AdbEnabledPanel(
                        adb = adb,
                        probeChecking = probeChecking,
                        probeResult = probeResult,
                        primaryFr = primaryFr,
                        onRefresh = {
                            refreshTrigger++
                            if (!probeChecking) probeTrigger++
                            onContentFocused()
                        },
                        onOpenDeveloperSettings = onOpenDeveloperSettings,
                        onGrantManually = {
                            if (StoreInstaller.openPermissionSettings(context)) {
                                onContentFocused()
                            } else {
                                Toast.makeText(
                                    context,
                                    "Не удалось открыть настройки разрешений",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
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
    onRetry: () -> Unit,
    onClose: () -> Unit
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
                text = "Чтобы ставить приложения из Магазина через консоль ADB без окна подтверждения, включите отладку по сети на телевизоре",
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
            text = "Вернитесь на этот экран и нажмите «Проверить снова» — лаунчер подключится к ADB и попросит на ТВ подтвердить ключ отладки."
        )
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PillButton(
                text = "Открыть настройки разработчика",
                onClick = onOpenDeveloperSettings,
                primary = true,
                compact = true,
                focusRequester = primaryFr
            )
            Spacer(Modifier.width(10.dp))
            PillButton(
                text = "Проверить снова",
                onClick = onRetry,
                primary = false,
                compact = true
            )
            Spacer(Modifier.width(10.dp))
            PillButton(
                text = "Назад",
                onClick = onClose,
                primary = false,
                compact = true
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
    probeChecking: Boolean,
    probeResult: AdbProbeResult?,
    primaryFr: FocusRequester,
    onRefresh: () -> Unit,
    onOpenDeveloperSettings: () -> Unit,
    onGrantManually: () -> Unit,
    onClose: () -> Unit
) {
    val address = adb.ip?.let { "${it}:${adb.port}" }
    val connectCommand = if (adb.ip != null) {
        "adb connect ${adb.ip}:${adb.port}"
    } else {
        "adb connect <IP ТВ>:${adb.port}"
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(
            Modifier
                .width(250.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(KwSurface)
                .border(1.dp, kwHairline(0.08f), RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            StatusChip(
                text = if (adb.listening) "ADB включён" else "ADB включён · порт не найден",
                color = if (adb.listening) KwGreen else KwGold
            )
            if (probeChecking) {
                Spacer(Modifier.height(8.dp))
                StatusChip(text = "Проверяем ADB…", color = KwGold)
            } else when (probeResult) {
                is AdbProbeResult.Authorized -> {
                    Spacer(Modifier.height(8.dp))
                    StatusChip(text = "Установка через ADB готова", color = KwGreen)
                }
                is AdbProbeResult.AuthPending -> {
                    Spacer(Modifier.height(8.dp))
                    StatusChip(text = "Подтвердите ключ на ТВ", color = KwGold)
                }
                is AdbProbeResult.Unavailable -> {
                    Spacer(Modifier.height(8.dp))
                    StatusChip(text = "ADB не отвечает", color = KwGold)
                }
                null -> Unit
            }
            Spacer(Modifier.height(8.dp))
            StatusChip(
                text = if (adb.canInstall) "Разрешение выдано" else "Разрешение не выдано",
                color = if (adb.canInstall) KwGreen else KwGold
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Адрес ТВ",
                color = KwTextDim,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = address ?: "Нет сети",
                color = if (address != null) KwText else KwGold,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (address == null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Подключите ТВ к Wi‑Fi или Ethernet — тогда появится адрес для adb connect.",
                    color = KwTextDim,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
        }

        Column(Modifier.weight(1f)) {
            Text(
                text = "Установка через ADB",
                color = KwText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Лаунчер сам подключается к ADB на этом ТВ и ставит приложения из Магазина через консоль — без системного окна подтверждения Android. При первом подключении на экране ТВ появится запрос «Разрешить отладку?»: отметьте «Всегда разрешать с этого компьютера» и нажмите OK.",
                color = KwTextDim,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(8.dp))
            when {
                probeChecking -> AdbProbeNote(
                    text = "Подключаемся к ADB… Если на ТВ появился запрос отладки, подтвердите его.",
                    color = KwGold
                )
                probeResult is AdbProbeResult.Authorized -> AdbProbeNote(
                    text = "ADB готов: приложения из Магазина устанавливаются через консоль без окна подтверждения.",
                    color = KwGreen
                )
                probeResult is AdbProbeResult.AuthPending -> AdbProbeNote(
                    text = "Запрос на ТВ не подтверждён. Подтвердите отладку на экране ТВ и нажмите «Проверить снова».",
                    color = KwGold
                )
                probeResult is AdbProbeResult.Unavailable -> AdbProbeNote(
                    text = "ADB не отвечает. Проверьте, что в настройках разработчика включена «Отладка по сети» (ADB over network), и нажмите «Проверить снова».",
                    color = KwGold
                )
            }
            if (!adb.listening) {
                Spacer(Modifier.height(6.dp))
                AdbProbeNote(
                    text = "ADB включён, но сетевой порт ${adb.port} не найден. В настройках разработчика включите «Отладка по сети» (ADB over network) и нажмите «Проверить снова».",
                    color = KwGold
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Если ADB-установка недоступна, разрешение можно выдать вручную с телефона или компьютера в той же сети:",
                color = KwTextDim,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(8.dp))
            AdbCommandRow(
                number = "1",
                caption = "Подключение к ТВ",
                command = connectCommand
            )
            Spacer(Modifier.height(8.dp))
            AdbCommandRow(
                number = "2",
                caption = "Разрешение на установку из Магазина",
                command = "adb shell appops set ${BuildConfig.APPLICATION_ID} REQUEST_INSTALL_PACKAGES allow"
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "После второй команды нажмите «Проверить снова» — Магазин перестанет спрашивать разрешение в лаунчере. Без ADB на Android 12+ обновления приложений, установленных из Магазина, ставятся без системного окна; первая установка и приложения из других источников всё равно требуют подтверждения Android.",
                color = KwTextDim,
                fontSize = 11.5.sp,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    text = "Проверить снова",
                    onClick = onRefresh,
                    primary = true,
                    compact = true,
                    focusRequester = primaryFr
                )
                Spacer(Modifier.width(10.dp))
                PillButton(
                    text = "Назад",
                    onClick = onClose,
                    primary = false,
                    compact = true
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!adb.canInstall) {
                    PillButton(
                        text = "Разрешить вручную",
                        onClick = onGrantManually,
                        primary = false,
                        compact = true
                    )
                    Spacer(Modifier.width(10.dp))
                }
                PillButton(
                    text = "Настройки разработчика",
                    onClick = onOpenDeveloperSettings,
                    primary = false,
                    compact = true
                )
            }
        }
    }
}

@Composable
private fun AdbProbeNote(text: String, color: Color) {
    Text(
        text = text,
        color = color,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun AdbCommandRow(
    number: String,
    caption: String,
    command: String
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(kwHairline(0.06f))
            .border(1.dp, kwHairline(0.08f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(50))
                .background(kwHairline(0.10f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                color = KwText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = caption,
                color = KwTextDim,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = command,
                color = KwText,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
