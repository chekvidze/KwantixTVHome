package ru.kwantix.home

import android.view.KeyEvent as AndroidKeyEvent
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Цвета плеера берутся из активной темы (Theme.kt), чтобы плеер выглядел
// в одном стиле с лаунчером. Фокусная рамка остаётся контрастной поверх видео.

private enum class PlayerOverlay { None, Panel, Guide, Channels }

private const val PLAYER_ALL = "__all__"
private const val PLAYER_OTHER = "__other__"

private fun playerMinLeft(stop: Long, now: Long): Int =
    (((stop - now).coerceAtLeast(0L) + 59_999L) / 60_000L).toInt()

private fun playerLeftText(stop: Long, now: Long): String {
    val m = playerMinLeft(stop, now)
    return if (m >= 60) "ещё ${m / 60} ч ${m % 60} мин" else "ещё $m мин"
}

/**
 * Полноэкранный встроенный IPTV-плеер лаунчера:
 * чистый эфир на весь экран, ОК открывает нижнюю панель канала
 * («Телепрограмма», «Телеканалы», настройки и справка).
 * ◀ ▶ — переключение каналов (когда панель скрыта), Назад — шаг назад/выход.
 */
@Composable
fun FullscreenPlayer(
    channel: HomeChannel,
    channels: List<HomeChannel>,
    isChannelLocked: (HomeChannel) -> Boolean = { false },
    onSwitchChannel: (HomeChannel) -> Unit,
    onOpenChannelSettings: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val playback = remember { Playback(context, muted = false) }
    KeepScreenOn()
    var buffering by remember { mutableStateOf(true) }
    var playError by remember { mutableStateOf(false) }
    var hasFrame by remember { mutableStateOf(false) }
    var overlay by remember { mutableStateOf(PlayerOverlay.None) }
    var showBanner by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var infoTick by remember { mutableStateOf(0) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var guidePrograms by remember { mutableStateOf<Map<String, List<IptvProgram>>>(emptyMap()) }
    var epgChecked by remember { mutableStateOf(false) }
    var epgSyncing by remember { mutableStateOf(false) }
    val rootFr = remember { FocusRequester() }
    val guideBtnFr = remember { FocusRequester() }

    DisposableEffect(playback) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) playError = false
                if (state == Player.STATE_ENDED) playback.restart()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                buffering = false
                if (!playback.retry(error)) playError = true
            }

            override fun onRenderedFirstFrame() {
                hasFrame = true
                buffering = false
            }
        }
        playback.onFatalError = {
            buffering = false
            playError = true
        }
        playback.player.addListener(listener)
        onDispose {
            playback.onFatalError = null
            try {
                playback.player.removeListener(listener)
            } catch (_: Exception) {
            }
            playback.release()
        }
    }

    BackHandler(enabled = true) {
        when {
            showInfo -> {
                showInfo = false
                infoTick++
            }
            overlay == PlayerOverlay.Guide -> overlay = PlayerOverlay.Panel
            overlay == PlayerOverlay.Panel || overlay == PlayerOverlay.Channels -> overlay = PlayerOverlay.None
            else -> onClose()
        }
    }

    LaunchedEffect(channel.epgKey) {
        hasFrame = false
        playError = false
        buffering = true
        overlay = PlayerOverlay.None
        playback.play(channel)
    }

    // Плашка с номером и названием канала на несколько секунд после переключения.
    LaunchedEffect(channel.epgKey) {
        showBanner = true
        delay(2_500)
        showBanner = false
    }

    // Телепрограмма для гида и панели канала: подхватываем кеш, как только он
    // появится (в т.ч. если загрузка EPG ещё идёт при открытии плеера), и обновляем его.
    LaunchedEffect(Unit) {
        var lastSyncTry = 0L
        while (true) {
            val programs = withContext(Dispatchers.IO) {
                runCatching { IptvRepository.loadEpg(context)?.programs }.getOrNull().orEmpty()
            }
            guidePrograms = programs
            epgChecked = true
            val syncingNow = IptvRepository.isSyncing()
            epgSyncing = syncingNow
            if (programs.isEmpty()) {
                val nowMs = System.currentTimeMillis()
                if (!syncingNow && nowMs - lastSyncTry >= 60_000L) {
                    lastSyncTry = nowMs
                    epgSyncing = true
                    withContext(Dispatchers.IO) {
                        runCatching { IptvRepository.sync(context, force = false) }
                    }
                    epgSyncing = IptvRepository.isSyncing()
                    continue
                }
                delay(3_000L)
            } else {
                delay(30_000L)
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    // Фокус: видео — на корне плеера, панель канала — на «Телепрограмме».
    LaunchedEffect(overlay, infoTick) {
        when (overlay) {
            PlayerOverlay.None -> requestFocusNow(view = view, requester = rootFr, delayMs = 60L)
            PlayerOverlay.Panel -> requestFocusNow(view = view, requester = guideBtnFr, delayMs = 80L)
            else -> {}
        }
    }

    fun switchChannel(forward: Boolean) {
        if (channels.isEmpty()) return
        val index = channels.indexOfFirst { it.epgKey == channel.epgKey }.let { if (it < 0) 0 else it }
        val nextIndex = if (forward) {
            (index + 1) % channels.size
        } else {
            (index - 1 + channels.size) % channels.size
        }
        val next = channels[nextIndex]
        if (next.epgKey != channel.epgKey) onSwitchChannel(next)
    }

    val index = channels.indexOfFirst { it.epgKey == channel.epgKey }
    val liveProgram = guidePrograms[channel.epgKey]?.firstOrNull { now >= it.start && now < it.stop }
    val programTitle = liveProgram?.title?.takeIf { it.isNotBlank() }
        ?: channel.currentTitle?.takeIf { it.isNotBlank() }
    val programDesc = liveProgram?.desc?.takeIf { it.isNotBlank() }
        ?: channel.currentDesc?.takeIf { it.isNotBlank() }
    val programStart = liveProgram?.start ?: channel.currentStart
    val programEnd = liveProgram?.stop ?: channel.currentEnd
    val programRating = liveProgram?.rating

    // Таймер сна в режиме «до конца передачи»: как только известен конец текущей
    // передачи, фиксируем дедлайн (уже установленный дедлайн не перезаписываем).
    LaunchedEffect(programEnd, liveProgram?.stop) {
        if (SleepTimerStore.awaitingProgramEnd(context) && programEnd > System.currentTimeMillis()) {
            SleepTimerStore.setDeadline(context, programEnd, true)
        }
    }
    val sleepUntilEnd = SleepTimerStore.isUntilProgramEnd(context)
    val sleepDeadline = SleepTimerStore.deadline(context)
    val sleepActive = sleepDeadline > now || sleepUntilEnd
    val sleepRemaining = sleepDeadline - now

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFr)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                // CH+ / CH- и Page Up/Down переключают канал всегда.
                when (code) {
                    AndroidKeyEvent.KEYCODE_CHANNEL_UP,
                    AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                        switchChannel(false)
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_CHANNEL_DOWN,
                    AndroidKeyEvent.KEYCODE_PAGE_DOWN -> {
                        switchChannel(true)
                        return@onPreviewKeyEvent true
                    }
                }
                if (overlay != PlayerOverlay.None) return@onPreviewKeyEvent false
                when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        switchChannel(false)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        switchChannel(true)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (playError) {
                            playError = false
                            buffering = true
                            hasFrame = false
                            playback.restart()
                        } else {
                            overlay = PlayerOverlay.Panel
                        }
                        true
                    }
                    else -> false
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                // TextureView не поддерживает фон (setBackgroundColor бросает
                // UnsupportedOperationException) — чёрный фон даёт родительский Box.
                TextureView(c).apply {
                    playback.player.setVideoTextureView(this)
                }
            },
            onRelease = { view ->
                runCatching { playback.player.clearVideoTextureView(view) }
            }
        )

        // Логотип канала, пока не пришёл первый кадр.
        if (!hasFrame && !playError) {
            ChannelLogoBadge(
                channel = channel,
                size = 96.dp,
                corner = 22.dp,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        if (buffering && !playError) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 150.dp)
                    .size(34.dp),
                color = KwAccent,
                strokeWidth = 3.dp
            )
        }

        if (playError) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ChannelLogoBadge(channel = channel, size = 84.dp, corner = 20.dp)
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Нет сигнала",
                    color = KwText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                val errorDetail = playback.lastErrorText
                if (!errorDetail.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = errorDetail,
                        color = KwTextDim,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "OK — повторить · Назад — выйти",
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Плашка с каналом после переключения (верхний левый угол).
        if (showBanner && overlay == PlayerOverlay.None && !playError) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(32.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(KwPanel.copy(alpha = 0.86f))
                    .border(1.dp, KwBorder.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ChannelLogoBadge(channel = channel, size = 40.dp, corner = 9.dp, logoPadding = 4.dp, letterSize = 18)
                Spacer(Modifier.width(12.dp))
                val label = if (index >= 0) "${index + 1}. ${channel.name}" else channel.name
                Text(
                    text = label,
                    color = KwText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 520.dp)
                )
            }
        }

        if (sleepActive) {
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(32.dp)
                    .clip(RoundedCornerShape(50))
                    .background(KwPanel.copy(alpha = 0.86f))
                    .border(1.dp, KwBorder.copy(alpha = 0.75f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = null,
                    tint = KwAccent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = when {
                        sleepUntilEnd && sleepDeadline <= now -> "Сон: до конца передачи"
                        sleepRemaining > 0L -> "Сон через ${SleepTimerStore.formatRemaining(sleepRemaining)}"
                        else -> "Таймер сна"
                    },
                    color = KwText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        if (overlay == PlayerOverlay.Panel) {
            PlayerChannelPanel(
                channel = channel,
                programTitle = programTitle,
                programRating = programRating,
                programStart = programStart,
                programEnd = programEnd,
                programLoading = !epgChecked || (epgSyncing && programTitle == null),
                now = now,
                guideFocus = guideBtnFr,
                sleepActive = sleepActive,
                onGuide = { overlay = PlayerOverlay.Guide },
                onChannels = { overlay = PlayerOverlay.Channels },
                onTimer = { showSleepDialog = true },
                onSettings = onOpenChannelSettings,
                onInfo = { showInfo = true }
            )
        }

        if (overlay == PlayerOverlay.Guide) {
            val guideList = guidePrograms[channel.epgKey].orEmpty().ifEmpty {
                val title = channel.currentTitle?.takeIf { it.isNotBlank() }
                if (title != null && channel.currentEnd > channel.currentStart && channel.currentStart > 0L) {
                    listOf(
                        IptvProgram(
                            start = channel.currentStart,
                            stop = channel.currentEnd,
                            title = title,
                            desc = channel.currentDesc
                        )
                    )
                } else {
                    emptyList()
                }
            }
            PlayerGuide(
                channel = channel,
                programs = guideList,
                now = now,
                loading = !epgChecked || (epgSyncing && guidePrograms.isEmpty())
            )
        }

        if (overlay == PlayerOverlay.Channels) {
            PlayerChannelsOverlay(
                current = channel,
                channels = channels,
                programs = guidePrograms,
                now = now,
                isChannelLocked = isChannelLocked,
                onPick = { picked ->
                    overlay = PlayerOverlay.None
                    if (picked.epgKey != channel.epgKey) onSwitchChannel(picked)
                }
            )
        }
    }

    if (showInfo) {
        val fullDesc = programDesc
        val descText = if (fullDesc != null && fullDesc.length > 260) {
            fullDesc.take(260).trimEnd() + "…"
        } else {
            fullDesc
        }
        val infoMessage = buildString {
            if (programTitle != null) append("Сейчас: ").append(programTitle).append("\n")
            if (descText != null) append(descText).append("\n\n")
            append("OK — меню канала. ◀ ▶ — переключение каналов. Назад — выход в лаунчер. В меню: «Телепрограмма», «Телеканалы», настройки каналов и эта справка.")
        }
        KwDialog(
            title = channel.name,
            message = infoMessage,
            primaryText = "Понятно",
            onPrimary = {
                showInfo = false
                infoTick++
            },
            onDismiss = {
                showInfo = false
                infoTick++
            }
        )
    }

    if (showSleepDialog) {
        val nowMs = System.currentTimeMillis()
        val active = SleepTimerStore.hasActive(context, nowMs)
        val actions = ArrayList<DialogAction>()
        SleepTimerStore.DURATIONS_MIN.forEach { minutes ->
            actions.add(
                DialogAction(label = SleepTimerStore.durationLabel(minutes)) {
                    SleepTimerStore.setMinutes(context, minutes)
                    showSleepDialog = false
                }
            )
        }
        actions.add(
            DialogAction(label = "До конца передачи") {
                val end = programEnd
                if (end > System.currentTimeMillis()) {
                    SleepTimerStore.setDeadline(context, end, true)
                } else {
                    SleepTimerStore.setUntilProgramEnd(context)
                }
                showSleepDialog = false
            }
        )
        if (active) {
            actions.add(
                DialogAction(label = "Выключить таймер") {
                    SleepTimerStore.clear(context)
                    showSleepDialog = false
                }
            )
        }
        actions.add(DialogAction(label = "Отмена") { showSleepDialog = false })
        KwActionDialog(
            title = "Таймер сна",
            subtitle = "Плеер закроется и лаунчер вернётся на главную",
            actions = actions,
            onDismiss = { showSleepDialog = false }
        )
    }
}

// ---------- панель канала ----------

@Composable
private fun PlayerChannelPanel(
    channel: HomeChannel,
    programTitle: String?,
    programRating: String?,
    programStart: Long,
    programEnd: Long,
    programLoading: Boolean,
    now: Long,
    guideFocus: FocusRequester,
    sleepActive: Boolean,
    onGuide: () -> Unit,
    onChannels: () -> Unit,
    onTimer: () -> Unit,
    onSettings: () -> Unit,
    onInfo: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(KwBg.copy(alpha = 0.72f), Color.Transparent, KwBg.copy(alpha = 0.96f))
                )
            )
    ) {
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 48.dp, end = 48.dp, bottom = 40.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogoBadge(channel = channel, size = 36.dp, corner = 8.dp, logoPadding = 4.dp, letterSize = 16)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = channel.name,
                    color = KwText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = programTitle ?: if (programLoading) "Загрузка телепрограммы…" else "Нет данных о передаче",
                color = KwText,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 900.dp)
            )
            if (programStart > 0L && programEnd > programStart) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${formatClock(programStart)} – ${formatClock(programEnd)}" +
                        (programRating?.let { " • $it" } ?: ""),
                    color = KwTextDim,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(10.dp))
                PlayerProgress(programStart, programEnd, now, Modifier.width(360.dp))
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PlayerPillButton(
                    text = "Телепрограмма",
                    icon = Icons.Rounded.FormatListBulleted,
                    primary = true,
                    requester = guideFocus,
                    onClick = onGuide
                )
                Spacer(Modifier.width(12.dp))
                PlayerPillButton(
                    text = "Телеканалы",
                    icon = Icons.Rounded.GridView,
                    primary = false,
                    onClick = onChannels
                )
                Spacer(Modifier.width(18.dp))
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(KwRed)
                )
                Spacer(Modifier.width(6.dp))
                Text("В эфире", color = KwText, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                Box {
                    PlayerRoundIcon(Icons.Rounded.Timer, onTimer)
                    if (sleepActive) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(KwGreen)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                PlayerRoundIcon(Icons.Rounded.Settings, onSettings)
                Spacer(Modifier.width(12.dp))
                PlayerRoundIcon(Icons.Rounded.Info, onInfo)
            }
        }
    }
}

// ---------- телепрограмма (EPG) ----------

@Composable
private fun PlayerGuide(
    channel: HomeChannel,
    programs: List<IptvProgram>,
    now: Long,
    loading: Boolean
) {
    val curIdx = programs.indexOfFirst { now >= it.start && now < it.stop }
    val focusIdx = remember(programs, channel.epgKey) { if (curIdx >= 0) curIdx else 0 }
    val state = rememberLazyListState()
    val req = remember { FocusRequester() }
    val guideView = LocalView.current
    LaunchedEffect(programs, channel.epgKey) {
        if (programs.isNotEmpty()) {
            state.scrollToItem((focusIdx - 1).coerceAtLeast(0))
            requestFocusNow(view = guideView, requester = req, delayMs = 120L)
        }
    }
    Box(Modifier.fillMaxSize().background(KwBg.copy(alpha = 0.95f))) {
        Column(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 48.dp)
                .width(230.dp)
        ) {
            ChannelLogoBadge(channel = channel, size = 96.dp, corner = 20.dp, logoPadding = 12.dp, letterSize = 38)
            Spacer(Modifier.height(12.dp))
            Text(
                text = channel.name,
                color = KwText,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = formatClock(now),
            color = KwTextDim,
            fontSize = 16.sp,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(24.dp)
        )
        if (programs.isEmpty()) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (loading) "Загрузка телепрограммы…" else "Телепрограмма для этого канала не найдена",
                    color = if (loading) KwText else KwTextMuted,
                    fontSize = 18.sp
                )
                if (!loading) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Проверьте ссылку EPG в настройках каналов",
                        color = KwTextMuted,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            LazyColumn(
                state = state,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    // Колонка канала слева занимает 48 + 230 dp; оставляем между
                    // ней и телепрограммой зазор, чтобы длинное название канала
                    // не заезжало под время передач.
                    .padding(start = 300.dp, end = 48.dp)
                    .fillMaxHeight(),
                contentPadding = PaddingValues(vertical = 40.dp)
            ) {
                itemsIndexed(programs, key = { i, p -> "$i:${p.start}" }) { i, p ->
                    val on = i == curIdx
                    val past = p.stop <= now
                    PlayerFx(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp),
                        requester = if (i == focusIdx) req else null,
                        onClick = {}
                    ) { focused ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(
                                    when {
                                        on -> KwAccent.copy(alpha = 0.18f)
                                        focused -> KwSurfaceHi.copy(alpha = 0.9f)
                                        else -> Color.Transparent
                                    }
                                )
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.width(120.dp)) {
                                Text(
                                    text = formatClock(p.start),
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (on) KwAccent else if (past) KwTextMuted else KwText
                                )
                                if (on) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(KwRed)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            "Идёт сейчас",
                                            color = KwAccent,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = p.title,
                                    fontSize = 17.sp,
                                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (past) KwTextMuted else KwText
                                )
                                p.rating?.let {
                                    Text(
                                        text = it,
                                        fontSize = 12.sp,
                                        color = if (on) KwTextDim else KwTextMuted
                                    )
                                }
                                if (on) {
                                    Spacer(Modifier.height(6.dp))
                                    PlayerProgress(p.start, p.stop, now, Modifier.fillMaxWidth())
                                    Text(
                                        text = "ещё ${playerMinLeft(p.stop, now)} мин",
                                        color = KwTextDim,
                                        fontSize = 11.sp,
                                        modifier = Modifier.align(Alignment.End)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- список телеканалов ----------

private class PlayerCategory(val key: String, val title: String, val icon: ImageVector)

@Composable
private fun PlayerChannelsOverlay(
    current: HomeChannel,
    channels: List<HomeChannel>,
    programs: Map<String, List<IptvProgram>>,
    now: Long,
    isChannelLocked: (HomeChannel) -> Boolean,
    onPick: (HomeChannel) -> Unit
) {
    val categories = remember(channels) {
        buildList {
            add(PlayerCategory(PLAYER_ALL, "Все каналы", Icons.Rounded.Apps))
            channels.map { it.group }.filter { it.isNotBlank() }.distinct().forEach {
                add(PlayerCategory(it, it, Icons.Rounded.Tv))
            }
            if (channels.any { it.group.isBlank() }) add(PlayerCategory(PLAYER_OTHER, "Другие", Icons.Rounded.Category))
        }
    }
    var selectedKey by remember { mutableStateOf(PLAYER_ALL) }
    val catState = rememberLazyListState()
    var expanded by remember { mutableStateOf(true) }
    val catWidth = if (expanded) 236.dp else 76.dp
    val catReq = remember { FocusRequester() }
    val shown = when (selectedKey) {
        PLAYER_ALL -> channels
        PLAYER_OTHER -> channels.filter { it.group.isBlank() }
        else -> channels.filter { it.group == selectedKey }
    }
    val title = categories.firstOrNull { it.key == selectedKey }?.title ?: "Все каналы"
    val overlayView = LocalView.current

    LaunchedEffect(Unit) {
        requestFocusNow(view = overlayView, requester = catReq, delayMs = 140L)
    }

    Row(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.62f)
                .background(
                    Brush.horizontalGradient(
                        listOf(KwPanel.copy(alpha = 0.97f), KwBg.copy(alpha = 0.90f))
                    )
                )
        ) {
            LazyColumn(
                Modifier
                    .width(catWidth)
                    .fillMaxHeight()
                    .onFocusChanged { if (it.hasFocus) expanded = true },
                state = catState,
                contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(categories, key = { it.key }) { c ->
                    val selected = selectedKey == c.key
                    PlayerCategoryRow(
                        category = c,
                        selected = selected,
                        requester = if (selected) catReq else null,
                        expanded = expanded,
                        onSelect = { selectedKey = c.key }
                    )
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onFocusChanged { if (it.hasFocus) expanded = false }
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .padding(start = 12.dp, end = 20.dp, top = 20.dp)
                ) {
                    Text(title, color = KwText, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                }
                if (shown.isEmpty()) {
                    Text(
                        text = "Каналы не найдены",
                        color = KwTextMuted,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(start = 12.dp, end = 20.dp)
                    )
                } else {
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(start = 12.dp, end = 20.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(shown, key = { i, ch -> "$i:${ch.epgKey}" }) { _, ch ->
                            PlayerChannelCard(
                                ch = ch,
                                programs = programs,
                                now = now,
                                playing = ch.epgKey == current.epgKey,
                                locked = isChannelLocked(ch),
                                onClick = { onPick(ch) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerCategoryRow(
    category: PlayerCategory,
    selected: Boolean,
    requester: FocusRequester?,
    expanded: Boolean,
    onSelect: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged { if (it.isFocused) onSelect() }
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) KwAccent else Color.Transparent)
            .kwClickable(onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = category.icon,
            contentDescription = null,
            tint = if (selected) KwOnLight else KwTextMuted,
            modifier = Modifier.size(20.dp)
        )
        if (expanded) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = category.title,
                color = if (selected) KwOnLight else KwTextDim,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PlayerChannelCard(
    ch: HomeChannel,
    programs: Map<String, List<IptvProgram>>,
    now: Long,
    playing: Boolean,
    locked: Boolean,
    onClick: () -> Unit
) {
    val p = programs[ch.epgKey]?.firstOrNull { now >= it.start && now < it.stop }
    val title = p?.title?.takeIf { it.isNotBlank() } ?: ch.currentTitle?.takeIf { it.isNotBlank() }
    val start = p?.start ?: ch.currentStart
    val end = p?.stop ?: ch.currentEnd
    PlayerFx(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp),
        shape = RoundedCornerShape(12.dp),
        onClick = onClick
    ) { focused ->
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (focused) KwSurfaceHi.copy(alpha = 0.96f) else KwSurface.copy(alpha = 0.86f))
                .border(
                    width = if (playing && !focused) 2.dp else 0.dp,
                    color = if (playing && !focused) KwAccent else Color.Transparent,
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChannelLogoBadge(channel = ch, size = 44.dp, corner = 10.dp, logoPadding = 4.dp, letterSize = 20)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                if (start > 0L && end > start) {
                    Text(
                        text = "${formatClock(start)} - ${formatClock(end)}  ${playerLeftText(end, now)}",
                        color = KwTextDim,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = title ?: ch.name,
                    color = KwText,
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = listOfNotNull(ch.name, p?.rating).joinToString(" · "),
                    color = KwTextMuted,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (locked) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Заблокирован",
                    tint = KwGold,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

// ---------- кирпичики плеера (цвета и фокус — из активной темы) ----------

@Composable
internal fun PlayerFx(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(50),
    requester: FocusRequester? = null,
    focusColor: Color? = null,
    onClick: () -> Unit,
    content: @Composable BoxScope.(Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val born = remember { System.currentTimeMillis() }
    val ring = focusColor ?: KwAccentLight
    Box(
        modifier
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            // Не даём тому же нажатию ОК, что открыло панель, сразу нажать кнопку в ней.
            .kwClickable(onClick = { if (System.currentTimeMillis() - born > 600) onClick() })
            .border(if (focused) 3.dp else 0.dp, if (focused) ring else Color.Transparent, shape)
    ) { content(this, focused) }
}

@Composable
internal fun PlayerPillButton(
    text: String,
    icon: ImageVector,
    primary: Boolean,
    requester: FocusRequester? = null,
    onClick: () -> Unit
) {
    PlayerFx(
        requester = requester,
        focusColor = if (primary) KwOnLight else null,
        onClick = onClick
    ) {
        val contentColor = if (primary) KwOnLight else KwText
        Row(
            Modifier
                .background(
                    if (primary) {
                        Brush.horizontalGradient(listOf(KwAccentLight, KwAccent))
                    } else {
                        SolidColor(KwSurfaceHi.copy(alpha = 0.88f))
                    }
                )
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, color = contentColor, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
internal fun PlayerRoundIcon(icon: ImageVector, onClick: () -> Unit) {
    PlayerFx(Modifier.size(46.dp), CircleShape, onClick = onClick) { focused ->
        Box(
            Modifier
                .fillMaxSize()
                .background(if (focused) KwAccent else KwSurfaceHi.copy(alpha = 0.88f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = if (focused) KwOnLight else KwText)
        }
    }
}

@Composable
internal fun PlayerProgress(start: Long, end: Long, now: Long, modifier: Modifier = Modifier) {
    val len = (end - start).toFloat()
    val f = if (len <= 0f) 0f else ((now - start).toFloat() / len).coerceIn(0f, 1f)
    Box(
        modifier
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(KwAccent.copy(alpha = 0.24f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(f)
                .fillMaxHeight()
                .background(KwAccent)
        )
    }
}

/** Квадратная иконка канала: светлый квадрат с логотипом из плейлиста/телепрограммы или буквой. */
@Composable
fun ChannelLogoBadge(
    channel: HomeChannel,
    modifier: Modifier = Modifier,
    size: Dp = 92.dp,
    corner: Dp = 18.dp,
    logoPadding: Dp = 9.dp,
    letterSize: Int = 24,
    light: Boolean = true
) {
    val logo = rememberPoster(channel.logo)
    val shape = RoundedCornerShape(corner)
    val bg = if (light) KwText else KwSurfaceHi
    val fg = if (light) KwOnLight else KwText
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bg)
            .border(1.dp, KwAccent.copy(alpha = if (light) 0.28f else 0.4f), shape),
        contentAlignment = Alignment.Center
    ) {
        if (logo != null) {
            Image(
                bitmap = logo,
                contentDescription = channel.name,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(logoPadding),
                contentScale = ContentScale.Fit
            )
        } else {
            Text(
                text = channel.name.trim().take(1).uppercase().ifBlank { "Т" },
                color = fg,
                fontSize = letterSize.sp,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}
