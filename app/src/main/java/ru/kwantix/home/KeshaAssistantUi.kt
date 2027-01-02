package ru.kwantix.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Кнопка «Кеша» рядом со строкой поиска. */
@Composable
fun KeshaAssistantButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .height(44.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(if (focused) KwText else KwSurface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KwText else kwHairline(0.10f),
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "✦",
            color = if (focused) KwOnLight else kwViolet(),
            fontSize = 17.sp,
            fontWeight = FontWeight.Black
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = "Кеша",
            color = if (focused) KwOnLight else KwText,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

private fun kwViolet(): Color = Color(0xFFA78BFA)

/**
 * Меню НейроПомощника «Кеша» в стиле ИИ-ассистента на ТВ:
 * чат, голосовой ввод при наличии микрофона и экранная клавиатура внизу справа.
 */
@Composable
fun KeshaAssistantOverlay(onClose: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val appContext = context.applicationContext ?: context
    val scope = rememberCoroutineScope()

    var settings by remember { mutableStateOf(KeshaStore.load(appContext)) }
    var messages by remember { mutableStateOf(listOf(KeshaChatMessage("assistant", settings.greeting))) }
    var input by remember { mutableStateOf("") }
    var ru by remember { mutableStateOf(true) }
    var showKeyboard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var voiceNote by remember { mutableStateOf<String?>(null) }
    var showPluginDialog by remember { mutableStateOf(false) }
    var pendingQuery by remember { mutableStateOf<String?>(null) }
    var resendOnInstall by remember { mutableStateOf(false) }
    var listenTrigger by remember { mutableIntStateOf(0) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    val pluginState by KeshaPlugin.state.collectAsState()
    val canVoice = remember {
        val hasMic = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        hasMic && runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }
    val listState = rememberLazyListState()
    val inputFr = remember { FocusRequester() }
    val voiceFr = remember { FocusRequester() }
    val keyboardFr = remember { FocusRequester() }
    val closeFr = remember { FocusRequester() }

    val submitQuery: (String, Boolean) -> Unit = { raw, appendUser ->
        val query = raw.trim()
        if (query.isNotEmpty() && !busy) {
            val current = KeshaStore.load(appContext)
            settings = current
            val prior = messages
            if (appendUser) messages = messages + KeshaChatMessage("user", query)
            input = ""
            showKeyboard = false
            voiceNote = null
            if (!current.configured) {
                messages = messages + KeshaChatMessage(
                    "assistant",
                    "Кеша ещё не настроен. Откройте «Настройки» → «НейроПомощник „Кеша“» и отсканируйте QR-код, чтобы указать провайдера, API-ключ и модель.",
                    error = true
                )
            } else if (KeshaAssistant.looksLikeTvControl(query) && !current.pluginInstalled) {
                pendingQuery = query
                messages = messages + KeshaChatMessage(
                    "assistant",
                    "Для управления телевизором нужен плагин «$KESHA_PLUGIN_NAME». Установить его?",
                    needsPlugin = true
                )
            } else {
                busy = true
                scope.launch {
                    val reply = withContext(Dispatchers.IO) {
                        KeshaAssistant.ask(current, prior, query)
                    }
                    busy = false
                    val action = reply.action
                    if (action != null) {
                        if (!KeshaStore.load(appContext).pluginInstalled) {
                            pendingQuery = query
                            messages = messages + KeshaChatMessage(
                                "assistant",
                                "Для управления телевизором нужен плагин «$KESHA_PLUGIN_NAME». Установить его?",
                                needsPlugin = true
                            )
                        } else {
                            val result = withContext(Dispatchers.IO) {
                                KeshaTvControl.execute(appContext, action)
                            }
                            messages = messages + KeshaChatMessage("assistant", result)
                        }
                    } else {
                        messages = messages + KeshaChatMessage("assistant", reply.text, reply.error)
                    }
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            listenTrigger++
        } else {
            voiceNote = "Нет разрешения на микрофон — напишите запрос."
        }
    }

    fun startVoice() {
        if (listening) {
            recognizer?.stopListening()
            listening = false
            return
        }
        if (!canVoice) {
            voiceNote = "Микрофон недоступен — напишите запрос."
            return
        }
        val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            listenTrigger++
        }
    }

    LaunchedEffect(listenTrigger) {
        if (listenTrigger == 0) return@LaunchedEffect
        listening = true
        voiceNote = "Слушаю… Скажите запрос"
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    listening = false
                    voiceNote = "Не расслышал. Напишите запрос."
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        voiceNote = "Вы сказали: $text"
                        submitQuery(text, true)
                    } else {
                        voiceNote = "Не расслышал. Напишите запрос."
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            sr.startListening(intent)
        } catch (e: Throwable) {
            listening = false
            voiceNote = "Микрофон недоступен: ${e.message ?: "ошибка"}. Напишите запрос."
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = if (canVoice) voiceFr else inputFr, delayMs = 90L)
    }

    LaunchedEffect(canVoice) {
        if (canVoice && voiceNote == null) {
            voiceNote = "Скажите запрос — нажмите «Сказать голосом» или напишите текстом."
        }
    }

    LaunchedEffect(showKeyboard) {
        if (showKeyboard) {
            requestFocusNow(view = view, requester = keyboardFr, delayMs = 100L)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val fresh = withContext(Dispatchers.IO) { KeshaStore.load(appContext) }
            if (fresh != settings) settings = fresh
            delay(2000L)
        }
    }

    LaunchedEffect(messages.size, busy) {
        if (messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.size - 1) }
        }
    }

    LaunchedEffect(pluginState, resendOnInstall) {
        if (pluginState is KeshaPluginState.Installed && resendOnInstall) {
            resendOnInstall = false
            showPluginDialog = false
            settings = KeshaStore.load(appContext)
            val q = pendingQuery
            pendingQuery = null
            if (!q.isNullOrBlank()) {
                messages = messages + KeshaChatMessage("assistant", "Плагин установлен. Повторяю запрос…")
                submitQuery(q, false)
            }
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.58f))
                .padding(20.dp)
        ) {
            val keyboardWidth = if (showKeyboard) (maxWidth * 0.46f).coerceIn(420.dp, 640.dp) else 0.dp
            val panelWidth = if (showKeyboard) {
                (maxWidth - keyboardWidth - 18.dp).coerceIn(360.dp, 620.dp)
            } else {
                (maxWidth * 0.52f).coerceIn(420.dp, 620.dp)
            }

            Column(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(panelWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwPanel)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF7C5CFF))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "✦ ${settings.displayName}",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    StatusChip(
                        text = when {
                            !settings.configured -> "Не настроен"
                            busy -> "Думает…"
                            listening -> "Слушаю…"
                            else -> "На связи"
                        },
                        color = when {
                            !settings.configured -> KwGold
                            busy || listening -> KwGold
                            else -> KwGreen
                        }
                    )
                    Spacer(Modifier.weight(1f))
                    PillButton(
                        text = "Закрыть",
                        onClick = onClose,
                        primary = false,
                        compact = true,
                        focusRequester = closeFr
                    )
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages) { msg ->
                        KeshaMessageBubble(
                            message = msg,
                            onInstallPlugin = {
                                pendingQuery = pendingQuery ?: lastUserQuery(messages)
                                resendOnInstall = true
                                KeshaPlugin.reset()
                                showPluginDialog = true
                            }
                        )
                    }
                    if (busy) {
                        item {
                            Text(
                                text = "${settings.displayName} думает…",
                                color = KwTextDim,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
                val note = voiceNote
                if (!note.isNullOrBlank()) {
                    Text(
                        text = note,
                        color = if (note.startsWith("Вы сказали")) KwGreen else KwTextDim,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp)
                    )
                }
                if (canVoice) {
                    Spacer(Modifier.height(8.dp))
                    PillButton(
                        text = if (listening) "Слушаю…" else "🎤 Сказать голосом",
                        onClick = { startVoice() },
                        compact = true,
                        focusRequester = if (showKeyboard) null else voiceFr
                    )
                }
                if (!settings.configured) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Настройте Кешу в «Настройках» → «НейроПомощник „Кеша“» через QR-код на телефоне.",
                        color = KwGold,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(8.dp))
                KeshaTextInputRow(
                    placeholder = "Написать запрос…",
                    onClick = { showKeyboard = true },
                    focusRequester = if (showKeyboard) null else inputFr,
                    focused = showKeyboard
                )
            }

            if (showKeyboard) {
                Column(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .width(keyboardWidth)
                        .clip(RoundedCornerShape(22.dp))
                        .background(KwPanel)
                        .border(1.dp, kwHairline(0.10f), RoundedCornerShape(22.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "Запрос для ${settings.displayName}",
                        color = KwTextDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier.padding(start = 6.dp, bottom = 4.dp)
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(KwBg)
                            .border(1.dp, kwHairline(0.12f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = input.ifEmpty { "Введите запрос…" },
                            color = if (input.isEmpty()) KwTextMuted else KwText,
                            fontSize = 15.sp,
                            fontWeight = if (input.isEmpty()) FontWeight.Normal else FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    TvKeyboardPanel(
                        query = input,
                        onQueryChange = { input = it.take(400) },
                        ru = ru,
                        onToggleLanguage = { ru = !ru },
                        firstKeyFocusRequester = keyboardFr,
                        onContentFocused = {},
                        maxLength = 400
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PillButton(
                            text = "Скрыть",
                            onClick = { showKeyboard = false },
                            primary = false,
                            compact = true
                        )
                        PillButton(
                            text = "Отправить",
                            onClick = { submitQuery(input, true) },
                            compact = true
                        )
                    }
                }
            }
        }
    }

    if (showPluginDialog) {
        KeshaPluginDialog(
            state = pluginState,
            onInstall = { KeshaPlugin.install(appContext) },
            onRetry = { KeshaPlugin.install(appContext) },
            onDismiss = {
                showPluginDialog = false
                if (pluginState !is KeshaPluginState.Downloading && pluginState !is KeshaPluginState.Installing) {
                    resendOnInstall = false
                }
            }
        )
    }
}

private fun lastUserQuery(messages: List<KeshaChatMessage>): String? =
    messages.lastOrNull { it.role == "user" }?.text

@Composable
private fun KeshaMessageBubble(
    message: KeshaChatMessage,
    onInstallPlugin: () -> Unit
) {
    val isUser = message.role == "user"
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Box(
            Modifier
                .fillMaxWidth(if (isUser) 0.82f else 0.94f)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    when {
                        isUser -> KwAccent.copy(alpha = 0.22f)
                        message.error -> KwRed.copy(alpha = 0.14f)
                        else -> KwSurface
                    }
                )
                .border(
                    1.dp,
                    when {
                        isUser -> kwHairline(0.10f)
                        message.error -> KwRed.copy(alpha = 0.35f)
                        else -> kwHairline(0.07f)
                    },
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 13.dp, vertical = 10.dp)
        ) {
            Text(
                text = message.text,
                color = if (message.error) KwRed else KwText,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium
            )
        }
        if (message.needsPlugin) {
            Spacer(Modifier.height(8.dp))
            PillButton(
                text = "Установить плагин",
                onClick = onInstallPlugin,
                compact = true
            )
        }
    }
}

@Composable
private fun KeshaTextInputRow(
    placeholder: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
    focused: Boolean
) {
    var hasFocus by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val fr = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .then(fr)
            .onFocusChanged { hasFocus = it.isFocused }
            .clip(shape)
            .background(KwSurface)
            .border(
                width = if (hasFocus || focused) 2.dp else 1.dp,
                color = if (hasFocus || focused) KwText else kwHairline(0.10f),
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "⌨",
            color = KwAccentLight,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = placeholder,
            color = KwTextDim,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
