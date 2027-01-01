package ru.kwantix.home

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class FavPlayerOverlay { None, Panel, AuthorVideos, AllVideos }

private const val FAV_ALL_VIDEOS = "__all_videos__"
private const val FAV_ALL_CLIPS = "__all_clips__"

// Шаг перемотки по полосе длительности: короткое нажатие и удержание.
private const val FAV_SEEK_STEP_MS = 10_000L
private const val FAV_SEEK_HOLD_STEP_MS = 30_000L
private const val FAV_SEEK_HOLD_INTERVAL_MS = 130L

/** Видео с привязкой к выбранному каналу — для списков и переключения ◀ ▶. */
private data class FavVideoEntry(
    val channelId: Long,
    val channelName: String,
    val channelAvatar: String?,
    val video: FavVideo
)

private class FavVideoCategory(
    val key: String,
    val title: String,
    val avatar: String? = null,
    val icon: ImageVector? = null
)

/**
 * Полноэкранный плеер видео из «Любимого» в стиле ТВ-плеера каналов:
 * чистый кадр на весь экран, ОК открывает панель видео («Видео канала»,
 * «Все видео», пауза и справка), ◀ ▶ — переключение видео, Назад — выход.
 */
@Composable
fun FavouritePlayer(
    request: FavPlayRequest,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val appContext = context.applicationContext ?: context
    val playback = remember { Playback(context, muted = false) }
    KeepScreenOn()

    var current by remember { mutableStateOf(request) }
    var channels by remember { mutableStateOf<List<FavChannel>>(emptyList()) }
    var videosByChannel by remember { mutableStateOf<Map<Long, List<FavVideo>>>(emptyMap()) }

    var resolving by remember { mutableStateOf(true) }
    var streamError by remember { mutableStateOf<String?>(null) }
    var playError by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var hasFrame by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var attemptTick by remember { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf(FavPlayerOverlay.None) }
    var showBanner by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var infoTick by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var videoAspect by remember { mutableStateOf(0f) }
    val rootFr = remember { FocusRequester() }
    val authorVideosFr = remember { FocusRequester() }

    val preview = rememberPoster(current.video.thumbnail)
    val avatarUri = current.channelAvatar
        ?: channels.firstOrNull { it.id == current.channelId }?.avatar
    val errorVisible = streamError != null || playError || ended
    // Пропорции кадра: вертикальные клипы (9:16) показываем целиком по центру,
    // а не растягиваем на весь экран.
    val frameAspect = when {
        videoAspect > 0f -> videoAspect
        current.video.isClip -> 9f / 16f
        else -> 0f
    }
    val portraitFrame = frameAspect > 0f && frameAspect < 1f

    // Подхватываем выбранные каналы и закешированные списки видео из «Любимого».
    LaunchedEffect(Unit) {
        while (true) {
            val loaded = withContext(Dispatchers.IO) {
                val chs = FavouriteStore.loadChannels(appContext)
                chs to chs.associate { ch ->
                    ch.id to FavouriteStore.loadVideos(appContext, ch.id)?.videos.orEmpty()
                }
            }
            if (loaded.first != channels) channels = loaded.first
            if (loaded.second != videosByChannel) videosByChannel = loaded.second
            delay(1500L)
        }
    }

    val allEntries = remember(channels, videosByChannel, current) {
        val out = ArrayList<FavVideoEntry>()
        var hasCurrent = false
        for (ch in channels) {
            for (v in videosByChannel[ch.id].orEmpty()) {
                // Клипы в «Любимом» не показываем и в списках плеера.
                if (v.isClip) continue
                if (v.id == current.video.id) hasCurrent = true
                out.add(FavVideoEntry(ch.id, ch.name, ch.avatar, v))
            }
        }
        if (!hasCurrent) {
            out.add(
                0,
                FavVideoEntry(
                    channelId = current.channelId,
                    channelName = current.channelName,
                    channelAvatar = avatarUri,
                    video = current.video
                )
            )
        }
        out
    }
    val authorEntries = remember(allEntries, current.channelId) {
        allEntries.filter { it.channelId == current.channelId }
    }
    val currentIndex = allEntries.indexOfFirst {
        it.video.id == current.video.id && it.channelId == current.channelId
    }

    fun select(entry: FavVideoEntry) {
        overlay = FavPlayerOverlay.None
        if (entry.channelId == current.channelId && entry.video.id == current.video.id) return
        current = FavPlayRequest(
            video = entry.video,
            channelId = entry.channelId,
            channelName = entry.channelName,
            channelAvatar = entry.channelAvatar
        )
    }

    fun switchVideo(forward: Boolean) {
        if (allEntries.isEmpty()) return
        val idx = if (currentIndex >= 0) currentIndex else 0
        val nextIdx = (idx + (if (forward) 1 else -1) + allEntries.size) % allEntries.size
        val next = allEntries[nextIdx]
        if (next.channelId != current.channelId || next.video.id != current.video.id) select(next)
    }

    fun retryPlayback() {
        if (ended && streamError == null && !playError) {
            ended = false
            positionMs = 0L
            playback.player.seekTo(0L)
            playback.player.play()
        } else {
            ended = false
            playError = false
            errorText = null
            streamError = null
            resolving = true
            buffering = true
            attemptTick++
        }
    }

    fun togglePause() {
        val p = playback.player
        if (ended) {
            retryPlayback()
            return
        }
        p.playWhenReady = !p.playWhenReady
    }

    fun seekBy(deltaMs: Long) {
        val p = playback.player
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) return
        val cur = p.currentPosition.coerceAtLeast(0L)
        var target = (cur + deltaMs).coerceAtLeast(0L)
        val d = p.duration
        if (d > 0L && d != C.TIME_UNSET) target = target.coerceAtMost(d)
        p.seekTo(target)
        positionMs = target
    }

    DisposableEffect(playback) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    playError = false
                    ended = false
                }
                if (state == Player.STATE_ENDED) {
                    ended = true
                    buffering = false
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                paused = !isPlaying && playback.player.playbackState == Player.STATE_READY
            }

            override fun onPlayerError(error: PlaybackException) {
                buffering = false
                if (!playback.retry(error)) {
                    playError = true
                    errorText = playback.lastErrorText ?: "Не удалось воспроизвести видео"
                }
            }

            override fun onRenderedFirstFrame() {
                hasFrame = true
                buffering = false
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val w = videoSize.width
                val h = videoSize.height
                val ratio = videoSize.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f
                videoAspect = if (w > 0 && h > 0) (w * ratio) / h else 0f
            }
        }
        playback.onFatalError = {
            buffering = false
            playError = true
            errorText = playback.lastErrorText ?: "Не удалось воспроизвести видео"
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

    // При смене видео сбрасываем пропорции до прихода новых от плеера.
    LaunchedEffect(current.video.id) {
        videoAspect = 0f
    }

    // Получаем свежую подписанную ссылку на поток при открытии и при повторе.
    LaunchedEffect(current.video.id, attemptTick) {
        val req = current
        resolving = true
        streamError = null
        playError = false
        errorText = null
        ended = false
        buffering = true
        hasFrame = false
        positionMs = 0L
        durationMs = req.video.durationSec.toLong() * 1000L
        playback.stop()
        val result = withContext(Dispatchers.IO) {
            runCatching { FavouriteRepository.resolveStream(req.video.id) }
        }
        resolving = false
        result.fold(
            onSuccess = { info ->
                playback.play(
                    HomeChannel(
                        id = 0,
                        name = req.video.title,
                        url = info.url,
                        referer = info.referer,
                        userAgent = Playback.BROWSER_UA
                    )
                )
            },
            onFailure = { e ->
                streamError = favouriteErrorMessage(e)
            }
        )
    }

    // Позиция и длительность для панели видео.
    LaunchedEffect(Unit) {
        while (true) {
            val p = playback.player
            positionMs = p.currentPosition.coerceAtLeast(0L)
            val d = p.duration
            durationMs = if (d > 0L && d != C.TIME_UNSET) {
                d
            } else {
                current.video.durationSec.toLong() * 1000L
            }
            delay(400L)
        }
    }

    // Плашка с названием видео на несколько секунд после запуска/переключения.
    LaunchedEffect(current.video.id, resolving, errorVisible) {
        if (resolving || errorVisible) {
            showBanner = true
            return@LaunchedEffect
        }
        showBanner = true
        delay(2_500L)
        showBanner = false
    }

    // При ошибке или завершении закрываем панели, чтобы не перекрывать экран.
    LaunchedEffect(errorVisible, resolving) {
        if ((errorVisible || resolving) && overlay != FavPlayerOverlay.None) {
            overlay = FavPlayerOverlay.None
        }
    }

    // Фокус: на корне плеера или на первой кнопке панели видео.
    LaunchedEffect(overlay, infoTick) {
        when (overlay) {
            FavPlayerOverlay.None -> requestFocusNow(view = view, requester = rootFr, delayMs = 60L)
            FavPlayerOverlay.Panel -> requestFocusNow(view = view, requester = authorVideosFr, delayMs = 80L)
            else -> {}
        }
    }

    BackHandler(enabled = true) {
        when {
            showInfo -> {
                showInfo = false
                infoTick++
            }
            overlay == FavPlayerOverlay.AuthorVideos -> overlay = FavPlayerOverlay.Panel
            overlay == FavPlayerOverlay.Panel || overlay == FavPlayerOverlay.AllVideos ->
                overlay = FavPlayerOverlay.None
            else -> onClose()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFr)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                // CH+ / CH- и Page Up/Down переключают видео всегда.
                when (code) {
                    AndroidKeyEvent.KEYCODE_CHANNEL_UP,
                    AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                        if (!resolving) switchVideo(false)
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_CHANNEL_DOWN,
                    AndroidKeyEvent.KEYCODE_PAGE_DOWN -> {
                        if (!resolving) switchVideo(true)
                        return@onPreviewKeyEvent true
                    }
                }
                // Медиа-клавиши пульта: пауза и перемотка на 10 секунд.
                when (code) {
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (!errorVisible && !resolving) togglePause()
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (!errorVisible && !resolving) playback.player.play()
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        if (!errorVisible && !resolving) playback.player.pause()
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (!errorVisible && !resolving) seekBy(-10_000L)
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (!errorVisible && !resolving) seekBy(10_000L)
                        return@onPreviewKeyEvent true
                    }
                }
                if (overlay != FavPlayerOverlay.None) return@onPreviewKeyEvent false
                if (errorVisible) {
                    return@onPreviewKeyEvent when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            retryPlayback()
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                        AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                            switchVideo(false)
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                            switchVideo(true)
                            true
                        }
                        else -> false
                    }
                }
                if (resolving) {
                    return@onPreviewKeyEvent when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_UP,
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN,
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                        AndroidKeyEvent.KEYCODE_SPACE -> true
                        else -> false
                    }
                }
                when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        switchVideo(false)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        switchVideo(true)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        overlay = FavPlayerOverlay.Panel
                        true
                    }
                    AndroidKeyEvent.KEYCODE_SPACE -> {
                        togglePause()
                        true
                    }
                    else -> false
                }
            }
    ) {
        // Для вертикальных клипов — размытая обложка на фоне и чёткий кадр 9:16 по центру.
        if (portraitFrame) {
            if (preview != null) {
                Image(
                    bitmap = preview,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.22f
                            scaleY = 1.22f
                        }
                        .blur(34.dp),
                    contentScale = ContentScale.Crop,
                    alpha = 0.7f
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.46f))
            )
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val fittedModifier = if (frameAspect > 0f) {
                val boxAspect = if (maxHeight.value > 0f) {
                    maxWidth.value / maxHeight.value
                } else {
                    16f / 9f
                }
                if (frameAspect < boxAspect) {
                    Modifier.fillMaxHeight().aspectRatio(frameAspect)
                } else {
                    Modifier.fillMaxWidth().aspectRatio(frameAspect)
                }
            } else {
                Modifier.fillMaxSize()
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AndroidView(
                    modifier = fittedModifier,
                    factory = { c ->
                        TextureView(c).apply {
                            playback.player.setVideoTextureView(this)
                        }
                    },
                    onRelease = { tv ->
                        runCatching { playback.player.clearVideoTextureView(tv) }
                    }
                )

                // Превью-постер поверх чёрного экрана, пока не пришёл первый кадр.
                if (!hasFrame && !errorVisible && preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = null,
                        modifier = if (portraitFrame) fittedModifier else Modifier.fillMaxSize(),
                        contentScale = if (portraitFrame) ContentScale.Fit else ContentScale.Crop,
                        alpha = if (portraitFrame) 0.92f else 0.55f
                    )
                }
            }
        }

        if (resolving) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(color = KwAccent, strokeWidth = 3.dp)
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Получаем поток RuTube…",
                    color = KwText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        } else if (buffering && !errorVisible) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = KwAccent,
                strokeWidth = 3.dp
            )
        }

        if (errorVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                FavVideoThumb(
                    video = current.video,
                    modifier = Modifier
                        .width(200.dp)
                        .aspectRatio(16f / 9f),
                    shape = RoundedCornerShape(18.dp),
                    showBadge = false
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = when {
                        streamError != null -> "Не удалось включить видео"
                        playError -> "Ошибка воспроизведения"
                        else -> "Видео завершено"
                    },
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = streamError
                        ?: if (ended) current.video.title else (errorText ?: "Попробуйте ещё раз"),
                    color = KwTextDim,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (ended) {
                        "OK — смотреть снова · ◀ ▶ — другое видео · Назад — выйти"
                    } else {
                        "OK — повторить · ◀ ▶ — другое видео · Назад — выйти"
                    },
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Плашка с видео после запуска/переключения (верхний левый угол).
        if (showBanner && overlay == FavPlayerOverlay.None && !errorVisible && !resolving) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(32.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(KwPanel.copy(alpha = 0.86f))
                    .border(1.dp, KwBorder.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FavVideoThumb(
                    video = current.video,
                    modifier = Modifier
                        .width(96.dp)
                        .aspectRatio(16f / 9f),
                    shape = RoundedCornerShape(8.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.widthIn(max = 520.dp)) {
                    val label = if (currentIndex >= 0) {
                        "${currentIndex + 1}. ${current.video.title}"
                    } else {
                        current.video.title
                    }
                    Text(
                        text = label,
                        color = KwText,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val sub = buildString {
                        append(current.channelName)
                        if (current.video.isClip) append(" · клип")
                        if (current.video.isLive) {
                            append(" · прямой эфир")
                        } else if (current.video.durationSec > 0) {
                            append(" · ")
                            append(formatFavDuration(current.video.durationSec))
                        }
                    }
                    Text(
                        text = sub,
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (overlay == FavPlayerOverlay.Panel && !errorVisible && !resolving) {
            FavVideoPanel(
                current = current,
                avatarUri = avatarUri,
                positionMs = positionMs,
                durationMs = durationMs,
                paused = paused,
                firstButtonFocus = authorVideosFr,
                onAuthorVideos = { overlay = FavPlayerOverlay.AuthorVideos },
                onAllVideos = { overlay = FavPlayerOverlay.AllVideos },
                onSeekBy = { deltaMs -> seekBy(deltaMs) },
                onTogglePause = { togglePause() },
                onInfo = { showInfo = true }
            )
        }

        if (overlay == FavPlayerOverlay.AuthorVideos && !errorVisible) {
            FavAuthorVideosOverlay(
                channelName = current.channelName,
                avatarUri = avatarUri,
                videos = authorEntries,
                currentVideoId = current.video.id,
                onPick = { entry -> select(entry) }
            )
        }

        if (overlay == FavPlayerOverlay.AllVideos && !errorVisible) {
            FavAllVideosOverlay(
                entries = allEntries,
                channels = channels,
                current = current,
                onPick = { entry -> select(entry) }
            )
        }
    }

    if (showInfo) {
        val meta = when {
            current.video.isLive -> "Прямой эфир"
            current.video.isClip && durationMs > 0L ->
                "Клип RuTube · ${formatFavClock(durationMs)}"
            current.video.isClip && current.video.durationSec > 0 ->
                "Клип RuTube · ${formatFavDuration(current.video.durationSec)}"
            current.video.isClip -> "Клип RuTube"
            durationMs > 0L -> "Длительность: ${formatFavClock(durationMs)}"
            current.video.durationSec > 0 -> "Длительность: ${formatFavDuration(current.video.durationSec)}"
            else -> null
        }
        val infoMessage = buildString {
            append("Сейчас: ").append(current.video.title).append("\n")
            if (meta != null) append(meta).append("\n")
            append("\nOK — меню видео. ◀ ▶ — переключение видео. Назад — выход в лаунчер. В меню: «Видео канала», «Все видео», полоса длительности (нажмите ▲, чтобы выбрать её, ◀ ▶ — перемотка, удержание — быстрее), ±10 с, пауза и эта справка.")
        }
        KwDialog(
            title = current.channelName,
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
}

// ---------- панель видео ----------

@Composable
private fun FavVideoPanel(
    current: FavPlayRequest,
    avatarUri: String?,
    positionMs: Long,
    durationMs: Long,
    paused: Boolean,
    firstButtonFocus: FocusRequester,
    onAuthorVideos: () -> Unit,
    onAllVideos: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onTogglePause: () -> Unit,
    onInfo: () -> Unit
) {
    var seekFocused by remember { mutableStateOf(false) }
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
                FavAvatar(uri = avatarUri, name = current.channelName, size = 36.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = current.channelName,
                    color = KwText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = current.video.title,
                color = KwText,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 900.dp)
            )
            Spacer(Modifier.height(4.dp))
            val hasDuration = durationMs > 0L && !current.video.isLive
            val meta = when {
                current.video.isLive -> "Прямой эфир"
                hasDuration -> "${formatFavClock(positionMs)} – ${formatFavClock(durationMs)}"
                current.video.durationSec > 0 -> formatFavDuration(current.video.durationSec)
                else -> "Видео"
            }
            Text(
                text = meta,
                color = KwTextDim,
                fontSize = 14.sp
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FavSeekBar(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    seekable = hasDuration,
                    onSeekBy = onSeekBy,
                    onTogglePause = onTogglePause,
                    onFocusChanged = { seekFocused = it },
                    modifier = Modifier.width(360.dp)
                )
                if (seekFocused) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "◀ ▶ — перемотка · удержание — быстрее · OK — пауза",
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PlayerPillButton(
                    text = "Видео канала",
                    icon = Icons.Rounded.PlaylistPlay,
                    primary = true,
                    requester = firstButtonFocus,
                    onClick = onAuthorVideos
                )
                Spacer(Modifier.width(12.dp))
                PlayerPillButton(
                    text = "Все видео",
                    icon = Icons.Rounded.VideoLibrary,
                    primary = false,
                    onClick = onAllVideos
                )
                Spacer(Modifier.width(18.dp))
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(if (current.video.isLive) KwRed else KwAccentLight)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = when {
                        current.video.isLive -> "В эфире"
                        current.video.isClip -> "Клип"
                        else -> "Видео"
                    },
                    color = KwText,
                    fontSize = 13.sp
                )
                Spacer(Modifier.weight(1f))
                PlayerRoundIcon(Icons.Rounded.Replay10) { onSeekBy(-10_000L) }
                Spacer(Modifier.width(12.dp))
                PlayerRoundIcon(Icons.Rounded.Forward10) { onSeekBy(10_000L) }
                Spacer(Modifier.width(12.dp))
                PlayerRoundIcon(
                    icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    onClick = onTogglePause
                )
                Spacer(Modifier.width(12.dp))
                PlayerRoundIcon(Icons.Rounded.Info, onInfo)
            }
        }
    }
}

/**
 * Полоса длительности в панели видео. Доступна с пульта: ▲ переводит фокус
 * с кнопок на полосу, ◀ ▶ перематывают (короткое нажатие — ±10 с, удержание —
 * быстрее), OK ставит паузу или продолжает воспроизведение.
 */
@Composable
private fun FavSeekBar(
    positionMs: Long,
    durationMs: Long,
    seekable: Boolean,
    onSeekBy: (Long) -> Unit,
    onTogglePause: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    var lastHoldAt by remember { mutableLongStateOf(0L) }
    val fraction = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val active = focused && seekable
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) KwSurfaceHi.copy(alpha = 0.62f) else Color.Transparent)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .focusable(enabled = seekable)
            .onPreviewKeyEvent { event ->
                if (!seekable || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val native = event.nativeKeyEvent
                when (native.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val dir = if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT) -1L else 1L
                        if (native.repeatCount <= 0) {
                            lastHoldAt = SystemClock.uptimeMillis()
                            onSeekBy(dir * FAV_SEEK_STEP_MS)
                        } else {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastHoldAt >= FAV_SEEK_HOLD_INTERVAL_MS) {
                                lastHoldAt = now
                                onSeekBy(dir * FAV_SEEK_HOLD_STEP_MS)
                            }
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        onTogglePause()
                        true
                    }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
        ) {
            val knob = if (active) 18.dp else 0.dp
            val trackHeight = if (active) 8.dp else 4.dp
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .height(trackHeight)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (active) KwAccentLight.copy(alpha = 0.34f) else KwAccent.copy(alpha = 0.24f)
                    )
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .background(if (active) KwAccentLight else KwAccent)
                )
            }
            if (active) {
                Box(
                    Modifier
                        .offset(x = (maxWidth - knob) * fraction)
                        .size(knob)
                        .clip(CircleShape)
                        .background(KwAccentLight)
                        .border(2.dp, KwBg, CircleShape)
                )
            }
        }
    }
}

// ---------- видео автора (аналог телепрограммы) ----------

@Composable
private fun FavAuthorVideosOverlay(
    channelName: String,
    avatarUri: String?,
    videos: List<FavVideoEntry>,
    currentVideoId: String,
    onPick: (FavVideoEntry) -> Unit
) {
    val overlayView = LocalView.current
    val focusIdx = videos.indexOfFirst { it.video.id == currentVideoId }.let { if (it < 0) 0 else it }
    val state = rememberLazyListState()
    val req = remember { FocusRequester() }
    val clipCount = videos.count { it.video.isClip }
    val plainCount = videos.size - clipCount
    val countLabel = when {
        clipCount == 0 -> "${videos.size} видео"
        plainCount == 0 -> "$clipCount ${pluralRu(clipCount, "клип", "клипа", "клипов")}"
        else -> "$plainCount видео · $clipCount ${pluralRu(clipCount, "клип", "клипа", "клипов")}"
    }
    LaunchedEffect(videos, currentVideoId) {
        if (videos.isNotEmpty()) {
            state.scrollToItem((focusIdx - 1).coerceAtLeast(0))
            requestFocusNow(view = overlayView, requester = req, delayMs = 120L)
        }
    }
    Box(Modifier.fillMaxSize().background(KwBg.copy(alpha = 0.95f))) {
        // Автор и список — в одной строке: колонка автора фиксированной ширины,
        // список занимает остаток экрана и не перекрывает длинное название канала.
        Row(
            Modifier
                .fillMaxSize()
                .padding(start = 48.dp, end = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.width(230.dp)) {
                FavAvatar(uri = avatarUri, name = channelName, size = 96.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = channelName,
                    color = KwText,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = countLabel,
                    color = KwTextDim,
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.width(22.dp))
            if (videos.isEmpty()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "У автора пока нет видео",
                        color = KwTextMuted,
                        fontSize = 18.sp
                    )
                }
            } else {
                LazyColumn(
                    state = state,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = 40.dp)
                ) {
                    itemsIndexed(videos, key = { _, e -> "${e.channelId}:${e.video.id}" }) { i, e ->
                        FavAuthorVideoRow(
                            entry = e,
                            playing = e.video.id == currentVideoId,
                            requester = if (i == focusIdx) req else null,
                            onClick = { onPick(e) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FavAuthorVideoRow(
    entry: FavVideoEntry,
    playing: Boolean,
    requester: FocusRequester?,
    onClick: () -> Unit
) {
    PlayerFx(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        shape = RoundedCornerShape(8.dp),
        requester = requester,
        onClick = onClick
    ) { focused ->
        Row(
            Modifier
                .fillMaxWidth()
                .background(
                    when {
                        playing -> KwAccent.copy(alpha = 0.18f)
                        focused -> KwSurfaceHi.copy(alpha = 0.9f)
                        else -> Color.Transparent
                    }
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FavVideoThumb(
                video = entry.video,
                modifier = Modifier
                    .width(128.dp)
                    .height(72.dp),
                shape = RoundedCornerShape(8.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.video.title,
                    color = if (playing) KwAccent else KwText,
                    fontSize = 17.sp,
                    fontWeight = if (playing || focused) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (entry.video.isLive) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(KwRed)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Прямой эфир",
                            color = KwRed,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        if (entry.video.isClip) {
                            Text(
                                text = "КЛИП",
                                color = KwOnLight,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(KwAccent)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                            Spacer(Modifier.width(7.dp))
                        }
                        Text(
                            text = if (entry.video.durationSec > 0) {
                                formatFavDuration(entry.video.durationSec)
                            } else {
                                "Видео"
                            },
                            color = KwTextDim,
                            fontSize = 12.sp
                        )
                    }
                    if (playing) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Сейчас играет",
                            color = KwAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

// ---------- все видео (аналог списка телеканалов) ----------

@Composable
private fun FavAllVideosOverlay(
    entries: List<FavVideoEntry>,
    channels: List<FavChannel>,
    current: FavPlayRequest,
    onPick: (FavVideoEntry) -> Unit
) {
    val categories = remember(entries, channels) {
        buildList {
            add(FavVideoCategory(FAV_ALL_VIDEOS, "Все видео", icon = Icons.Rounded.Apps))
            if (entries.any { it.video.isClip }) {
                add(FavVideoCategory(FAV_ALL_CLIPS, "Клипы", icon = Icons.Rounded.PlayArrow))
            }
            val added = HashSet<Long>()
            for (ch in channels) {
                if (entries.any { it.channelId == ch.id }) {
                    add(FavVideoCategory("ch:${ch.id}", ch.name, avatar = ch.avatar))
                    added.add(ch.id)
                }
            }
            for (e in entries) {
                if (added.add(e.channelId)) {
                    add(FavVideoCategory("ch:${e.channelId}", e.channelName, avatar = e.channelAvatar))
                }
            }
        }
    }
    var selectedKey by remember { mutableStateOf(FAV_ALL_VIDEOS) }
    val catState = rememberLazyListState()
    var expanded by remember { mutableStateOf(true) }
    val catWidth = if (expanded) 236.dp else 76.dp
    val catReq = remember { FocusRequester() }
    val overlayView = LocalView.current
    val shown = remember(entries, selectedKey) {
        when (selectedKey) {
            FAV_ALL_VIDEOS -> entries
            FAV_ALL_CLIPS -> entries.filter { it.video.isClip }
            else -> entries.filter { "ch:${it.channelId}" == selectedKey }
        }
    }
    val title = categories.firstOrNull { it.key == selectedKey }?.title ?: "Все видео"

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
                    FavVideoCategoryRow(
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
                    Text(
                        text = title,
                        color = KwText,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (shown.isEmpty()) {
                    Text(
                        text = "Видео не найдены",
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
                        itemsIndexed(shown, key = { _, e -> "${e.channelId}:${e.video.id}" }) { _, e ->
                            FavVideoListRow(
                                entry = e,
                                playing = e.channelId == current.channelId && e.video.id == current.video.id,
                                onClick = { onPick(e) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavVideoCategoryRow(
    category: FavVideoCategory,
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
        val icon = category.icon
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) KwOnLight else KwTextMuted,
                modifier = Modifier.size(20.dp)
            )
        } else {
            FavAvatar(uri = category.avatar, name = category.title, size = 22.dp)
        }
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
private fun FavVideoListRow(
    entry: FavVideoEntry,
    playing: Boolean,
    onClick: () -> Unit
) {
    PlayerFx(
        modifier = Modifier
            .fillMaxWidth()
            .height(78.dp),
        shape = RoundedCornerShape(12.dp),
        onClick = onClick
    ) { focused ->
        Row(
            Modifier
                .fillMaxSize()
                .background(
                    if (focused) KwSurfaceHi.copy(alpha = 0.96f) else KwSurface.copy(alpha = 0.86f)
                )
                .border(
                    width = if (playing && !focused) 2.dp else 0.dp,
                    color = if (playing && !focused) KwAccent else Color.Transparent,
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FavVideoThumb(
                video = entry.video,
                modifier = Modifier
                    .width(108.dp)
                    .height(61.dp),
                shape = RoundedCornerShape(8.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(
                    text = entry.channelName,
                    color = KwTextDim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = entry.video.title,
                    color = KwText,
                    fontSize = 13.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        entry.video.isLive -> "Прямой эфир"
                        entry.video.isClip && entry.video.durationSec > 0 ->
                            "Клип · ${formatFavDuration(entry.video.durationSec)}"
                        entry.video.isClip -> "Клип"
                        entry.video.durationSec > 0 -> formatFavDuration(entry.video.durationSec)
                        else -> "Видео"
                    },
                    color = when {
                        entry.video.isLive -> KwRed
                        entry.video.isClip -> KwAccent
                        else -> KwTextMuted
                    },
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ---------- миниатюры видео ----------

@Composable
internal fun FavVideoThumb(
    video: FavVideo,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    showBadge: Boolean = true
) {
    val thumb = rememberPoster(video.thumbnail)
    Box(
        modifier
            .clip(shape)
            .background(KwSurface),
        contentAlignment = Alignment.Center
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = video.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = if (video.isClip) ContentScale.Fit else ContentScale.Crop
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = KwTextMuted,
                modifier = Modifier.size(22.dp)
            )
        }
        if (showBadge) {
            if (video.isLive) {
                Text(
                    text = "ЭФИР",
                    color = Color.White,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(KwRed.copy(alpha = 0.92f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            } else {
                if (video.isClip) {
                    Text(
                        text = "КЛИП",
                        color = KwOnLight,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(KwAccent)
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                if (video.durationSec > 0) {
                    Text(
                        text = formatFavDuration(video.durationSec),
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}
