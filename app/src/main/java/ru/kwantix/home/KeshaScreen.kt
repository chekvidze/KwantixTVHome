package ru.kwantix.home

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Настройки Кеши в разделе «Настройки»: QR-код на локальный сайт и статус плагина. */
@Composable
fun KeshaManagerScreen(
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val appContext = context.applicationContext ?: context

    var settings by remember { mutableStateOf(KeshaStore.load(appContext)) }
    var localIp by remember { mutableStateOf<String?>(null) }
    var serverRunning by remember { mutableStateOf(FavouriteServer.isRunning) }
    var serverError by remember { mutableStateOf(FavouriteServer.lastError) }
    var showPluginDialog by remember { mutableStateOf(false) }
    val pluginState by KeshaPlugin.state.collectAsState()
    val doneFr = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        while (true) {
            val freshSettings = withContext(Dispatchers.IO) { KeshaStore.load(appContext) }
            val ip = withContext(Dispatchers.IO) { favouriteLocalIp(appContext) }
            if (freshSettings != settings) settings = freshSettings
            if (ip != localIp) localIp = ip
            val running = FavouriteServer.isRunning
            if (running != serverRunning) serverRunning = running
            val err = FavouriteServer.lastError
            if (err != serverError) serverError = err
            delay(1500L)
        }
    }

    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = doneFr, delayMs = 120L)
    }

    val qrUrl = localIp?.let { "http://$it:$FAVOURITE_PORT/$KESHA_PAGE" }
    val qrBitmap by produceState<Bitmap?>(initialValue = null, qrUrl) {
        value = if (qrUrl != null) {
            withContext(Dispatchers.IO) { generateFavouriteQr(qrUrl) }
        } else {
            null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 520.dp
        Column(Modifier.fillMaxSize()) {
            TopBar()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp, end = 30.dp, bottom = if (compact) 6.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "НейроПомощник «${settings.displayName}»",
                        color = KwText,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.4).sp,
                        lineHeight = 30.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Настройка API, модели и промта по QR-коду · плагин управления ТВ",
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                PillButton(
                    text = "Готово",
                    onClick = onClose,
                    compact = true,
                    focusRequester = doneFr
                )
            }
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(start = 30.dp, end = 30.dp, bottom = if (compact) 12.dp else 20.dp),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 20.dp)
            ) {
                FavQrPanel(
                    compact = compact,
                    qrUrl = qrUrl,
                    qrBitmap = qrBitmap,
                    localIp = localIp,
                    serverRunning = serverRunning,
                    serverError = serverError,
                    qrDescription = "QR-код настройки Кеши",
                    steps = "1. Наведите камеру телефона на QR-код.\n" +
                        "2. Укажите провайдера, API-ключ и модель из списка.\n" +
                        "3. Настройте имя и промт — Кеша сразу подхватит изменения.",
                    modifier = Modifier
                        .width(if (compact) 248.dp else 280.dp)
                        .fillMaxHeight()
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    KeshaStatusCard(settings)
                    KeshaPluginCard(
                        settings = settings,
                        state = pluginState,
                        onInstall = {
                            KeshaPlugin.reset()
                            showPluginDialog = true
                            KeshaPlugin.install(appContext)
                        }
                    )
                }
            }
        }
    }

    if (showPluginDialog) {
        KeshaPluginDialog(
            state = pluginState,
            onInstall = { KeshaPlugin.install(appContext) },
            onRetry = { KeshaPlugin.install(appContext) },
            onDismiss = { showPluginDialog = false }
        )
    }
}

@Composable
private fun KeshaStatusCard(settings: KeshaSettings) {
    val provider = KeshaStore.provider(settings)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(KwPanel)
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(20.dp))
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "НАСТРОЙКА КЕШИ",
                color = KwTextDim,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp,
                modifier = Modifier.weight(1f)
            )
            StatusChip(
                text = if (settings.configured) "Готов" else "Не настроен",
                color = if (settings.configured) KwGreen else KwGold
            )
        }
        Spacer(Modifier.height(12.dp))
        KeshaInfoLine(
            label = "Провайдер и модель",
            value = "${provider?.title ?: settings.providerId} · ${settings.model}"
        )
        KeshaInfoLine(
            label = "API-ключ",
            value = if (settings.apiKey.isNotBlank()) "Сохранён" else "Не указан"
        )
        KeshaInfoLine(
            label = "Обращение",
            value = buildString {
                append(settings.displayName)
                append(" → ")
                if (settings.userName.isBlank()) append("пользователь") else append(settings.userName)
                append(" (")
                append(if (settings.addressForm == "вы") "на «вы»" else "на «ты»")
                append(")")
            }
        )
        KeshaInfoLine(
            label = "Промт",
            value = settings.customPrompt.trim().ifBlank { "Стандартный" },
            maxLines = 3
        )
    }
}

@Composable
private fun KeshaInfoLine(label: String, value: String, maxLines: Int = 2) {
    Column(Modifier.padding(bottom = 9.dp)) {
        Text(
            text = label,
            color = KwTextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            color = KwText,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun KeshaPluginCard(
    settings: KeshaSettings,
    state: KeshaPluginState,
    onInstall: () -> Unit
) {
    val installed = settings.pluginInstalled
    val busy = state is KeshaPluginState.Downloading || state is KeshaPluginState.Installing
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(KwPanel)
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(20.dp))
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "ПЛАГИН «$KESHA_PLUGIN_NAME»",
                color = KwTextDim,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            StatusChip(
                text = when {
                    busy -> "Установка…"
                    installed -> "Установлен"
                    else -> "Не установлен"
                },
                color = if (installed) KwGreen else KwGold
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Нужен, чтобы Кеша управлял телевизором: открывал приложения, менял громкость и нажимал кнопки. На деле скачивает Alpine Linux и запрашивает разрешение на подключение ADB.",
            color = KwTextDim,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium
        )
        val note = when (state) {
            is KeshaPluginState.Downloading -> "${state.message} ${state.progress}%"
            is KeshaPluginState.Installing -> state.message
            is KeshaPluginState.Installed -> state.note
            is KeshaPluginState.Failed -> state.message
            KeshaPluginState.Idle -> null
        }
        if (!note.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = note,
                color = if (state is KeshaPluginState.Failed) KwRed else KwText,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Spacer(Modifier.height(12.dp))
        PillButton(
            text = when {
                busy -> "Устанавливаем…"
                installed -> "Проверить / переустановить"
                else -> "Установить плагин"
            },
            onClick = onInstall,
            compact = true,
            primary = !installed
        )
    }
}

/** Диалог установки плагина в стиле окна обновления лаунчера. */
@Composable
fun KeshaPluginDialog(
    state: KeshaPluginState,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val firstFr = remember { FocusRequester() }
        val view = LocalView.current
        LaunchedEffect(Unit) {
            requestFocusNow(view = view, requester = firstFr, delayMs = 60L)
        }
        val title = when (state) {
            is KeshaPluginState.Idle -> "Плагин «$KESHA_PLUGIN_NAME»"
            is KeshaPluginState.Downloading -> "Загрузка плагина…"
            is KeshaPluginState.Installing -> "Установка плагина…"
            is KeshaPluginState.Installed -> "Плагин установлен"
            is KeshaPluginState.Failed -> "Не получилось установить"
        }
        val subtitle = when (state) {
            is KeshaPluginState.Idle -> "Alpine Linux и разрешение на подключение ADB"
            is KeshaPluginState.Downloading -> "${state.progress}% · Alpine Linux"
            is KeshaPluginState.Installing -> state.message
            is KeshaPluginState.Installed -> state.note ?: "Управление телевизором готово"
            is KeshaPluginState.Failed -> state.message
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.72f))
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = title,
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val downloading = state as? KeshaPluginState.Downloading
                if (downloading != null) {
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(kwHairline(0.12f))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth((downloading.progress / 100f).coerceIn(0f, 1f))
                                .height(6.dp)
                                .background(KwAccent)
                        )
                    }
                } else if (state is KeshaPluginState.Installing) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "Проверяем разрешение ADB… При первом подключении подтвердите запрос «Разрешить отладку?» на экране ТВ.",
                        color = KwTextDim,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Плагин «$KESHA_PLUGIN_NAME» скачивает Alpine Linux и подключается к ADB на этом телевизоре. Без разрешения ADB Кеша сможет открывать приложения, менять громкость и ссылки, но не сможет нажимать системные кнопки.",
                    color = KwText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 150.dp)
                        .verticalScroll(rememberScrollState())
                )
                val detail = (state as? KeshaPluginState.Failed)?.detail
                if (!detail.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = detail,
                        color = KwTextMuted,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when (state) {
                        is KeshaPluginState.Idle -> {
                            PillButton(
                                text = "Позже",
                                onClick = onDismiss,
                                primary = false,
                                compact = true
                            )
                            PillButton(
                                text = "Установить",
                                onClick = onInstall,
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                        is KeshaPluginState.Downloading,
                        is KeshaPluginState.Installing -> {
                            PillButton(
                                text = "Скрыть",
                                onClick = onDismiss,
                                primary = false,
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                        is KeshaPluginState.Installed -> {
                            PillButton(
                                text = "Готово",
                                onClick = onDismiss,
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                        is KeshaPluginState.Failed -> {
                            PillButton(
                                text = "Закрыть",
                                onClick = onDismiss,
                                primary = false,
                                compact = true
                            )
                            PillButton(
                                text = "Повторить",
                                onClick = onRetry,
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                    }
                }
            }
        }
    }
}
