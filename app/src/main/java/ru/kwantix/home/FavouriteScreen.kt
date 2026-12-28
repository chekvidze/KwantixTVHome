package ru.kwantix.home

import android.graphics.Bitmap
import android.widget.Toast
import android.view.KeyEvent as AndroidKeyEvent
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.zIndex
import androidx.media3.common.C
import androidx.media3.common.Player
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val FAV_VIDEO_CACHE_TTL_MS = 10 * 60 * 1000L

private data class FavVideosUi(
    val videos: List<FavVideo> = emptyList(),
    val savedAt: Long = 0L,
    val loading: Boolean = false,
    val error: String? = null
)

internal fun formatFavDuration(sec: Int): String {
    val total = sec.coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

internal fun formatFavClock(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

internal fun formatFavCount(n: Int): String {
    if (n <= 0) return "0"
    return n.toString().reversed().chunked(3).joinToString(" ").reversed()
}

internal fun generateFavouriteQr(content: String, size: Int = 512): Bitmap? {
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

/**
 * Раздел «Любимое»: пока каналы не выбраны — QR-код на локальный сайт,
 * после добавления первого канала — только лента выбранных авторов и их видео.
 */
@Composable
fun FavouriteScreen(
    onOpenVideo: (FavPlayRequest) -> Unit,
    focusTick: Int = 0,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scopeContext = context.applicationContext ?: context

    var channels by remember { mutableStateOf<List<FavChannel>>(emptyList()) }
    var states by remember { mutableStateOf<Map<Long, FavVideosUi>>(emptyMap()) }
    var localIp by remember { mutableStateOf<String?>(null) }
    var serverRunning by remember { mutableStateOf(FavouriteServer.isRunning) }
    var serverError by remember { mutableStateOf(FavouriteServer.lastError) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var forceRefresh by remember { mutableStateOf(false) }
    var focusedVideoKey by remember { mutableStateOf<String?>(null) }
    var initialFocusDone by remember { mutableStateOf(false) }
    var refreshFocused by remember { mutableStateOf(false) }
    var pendingFocus by remember { mutableStateOf(false) }
    var loadedOnce by remember { mutableStateOf(false) }
    val firstVideoFr = remember { FocusRequester() }
    val refreshFr = remember { FocusRequester() }

    // Периодически подхватываем изменения, сделанные на сайте с телефона, и готовый кеш видео.
    LaunchedEffect(Unit) {
        while (true) {
            val freshChannels = withContext(Dispatchers.IO) {
                FavouriteStore.loadChannels(scopeContext)
            }
            val freshCaches = withContext(Dispatchers.IO) {
                freshChannels.associate { ch -> ch.id to FavouriteStore.loadVideos(scopeContext, ch.id) }
            }
            if (freshChannels != channels) {
                if (channels.isEmpty() != freshChannels.isEmpty()) {
                    initialFocusDone = false
                    refreshFocused = false
                }
                channels = freshChannels
            }
            val ids = freshChannels.map { it.id }.toSet()
            val curStates = states
            var changed = false
            val next = curStates.toMutableMap()
            val staleKeys = next.keys.filter { it !in ids }
            if (staleKeys.isNotEmpty()) {
                for (k in staleKeys) next.remove(k)
                changed = true
            }
            for ((id, cache) in freshCaches) {
                if (cache == null) continue
                val cur = next[id]
                if (cur == null || cache.savedAt > cur.savedAt) {
                    next[id] = FavVideosUi(
                        videos = cache.videos,
                        savedAt = cache.savedAt,
                        loading = false,
                        error = null
                    )
                    changed = true
                }
            }
            if (changed) states = next
            val ip = withContext(Dispatchers.IO) { favouriteLocalIp(scopeContext) }
            if (ip != localIp) localIp = ip
            val running = FavouriteServer.isRunning
            if (running != serverRunning) serverRunning = running
            val err = FavouriteServer.lastError
            if (err != serverError) serverError = err
            if (!loadedOnce) loadedOnce = true
            delay(1500L)
        }
    }

    // Догружаем видео для новых каналов и по кнопке «Обновить» (не чаще раза в 10 минут).
    val channelIds = channels.map { it.id }
    LaunchedEffect(channelIds, refreshTick) {
        if (channels.isEmpty()) return@LaunchedEffect
        val force = forceRefresh
        if (force) forceRefresh = false
        val now = System.currentTimeMillis()
        val targets = channels.filter { ch ->
            val cur = states[ch.id]
            force || cur == null || cur.savedAt == 0L || now - cur.savedAt > FAV_VIDEO_CACHE_TTL_MS
        }
        if (targets.isEmpty()) return@LaunchedEffect
        val curStates = states
        val marked = curStates.toMutableMap()
        for (ch in targets) {
            val cur = marked[ch.id]
            marked[ch.id] = (cur ?: FavVideosUi()).copy(loading = true, error = null)
        }
        if (marked != curStates) states = marked
        coroutineScope {
            val sem = Semaphore(3)
            targets.map { ch ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val result = runCatching { FavouriteRepository.fetchVideos(ch) }
                        result.fold(
                            onSuccess = { page ->
                                val saved = FavouriteStore.saveVideos(scopeContext, ch.id, page.videos)
                                withContext(Dispatchers.Main) {
                                    if (ch.id in channelIds) {
                                        states = states.toMutableMap().also { map ->
                                            map[ch.id] = FavVideosUi(
                                                videos = saved.videos,
                                                savedAt = saved.savedAt,
                                                loading = false,
                                                error = null
                                            )
                                        }
                                    }
                                }
                            },
                            onFailure = { e ->
                                val msg = favouriteErrorMessage(e)
                                withContext(Dispatchers.Main) {
                                    if (ch.id in channelIds) {
                                        states = states.toMutableMap().also { map ->
                                            val cur = map[ch.id] ?: FavVideosUi()
                                            map[ch.id] = cur.copy(loading = false, error = msg)
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }.awaitAll()
        }
    }

    val firstVideoKey = remember(channels, states) {
        var key: String? = null
        for (ch in channels) {
            val list = states[ch.id]?.videos.orEmpty()
            // Сначала обычное видео, если его нет — первый клип.
            val first = list.firstOrNull { !it.isClip } ?: list.firstOrNull()
            if (first != null) {
                key = "${ch.id}:${first.id}"
                break
            }
        }
        key
    }

    // Фокус: в пустом разделе — на «Обновить», после появления каналов — на первое видео.
    LaunchedEffect(loadedOnce, channels.isEmpty(), firstVideoKey, pendingFocus) {
        if (!loadedOnce) return@LaunchedEffect
        if (channels.isEmpty()) {
            if (!initialFocusDone || pendingFocus) {
                requestFocusNow(view = view, requester = refreshFr, delayMs = 120L)
                initialFocusDone = true
                refreshFocused = true
                pendingFocus = false
            }
        } else if (firstVideoKey != null && (!initialFocusDone || refreshFocused || pendingFocus)) {
            val key = firstVideoKey
            val ok = requestFocusWhenReady(
                view = view,
                requester = firstVideoFr,
                isFocused = { focusedVideoKey == key },
                initialDelayMs = 80L,
                retryDelayMs = 80L,
                timeoutMs = 2_000L
            )
            if (ok) {
                initialFocusDone = true
                refreshFocused = false
                pendingFocus = false
            }
        }
    }

    // После закрытия плеера возвращаем фокус на первую карточку видео (или на «Обновить»).
    LaunchedEffect(focusTick) {
        if (focusTick > 0) pendingFocus = true
    }

    val qrUrl = localIp?.let { "http://$it:$FAVOURITE_PORT/$FAVOURITE_PAGE" }
    val qrBitmap by produceState<Bitmap?>(initialValue = null, qrUrl) {
        value = if (qrUrl != null) {
            withContext(Dispatchers.IO) { generateFavouriteQr(qrUrl) }
        } else {
            null
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(
            title = "Любимое",
            subtitle = if (channels.isEmpty()) {
                "Каналы RuTube с телефона по QR-коду"
            } else {
                "Каналы RuTube · выбрано ${channels.size} из $FAVOURITE_MAX_CHANNELS"
            }
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxHeight < 460.dp
            when {
                !loadedOnce -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = KwAccent, strokeWidth = 3.dp)
                }
                channels.isEmpty() -> Row(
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
                        refreshRequester = refreshFr,
                        onRefresh = {
                            forceRefresh = true
                            refreshTick++
                        },
                        onRefreshFocus = { focused ->
                            refreshFocused = focused
                            if (focused) onContentFocused()
                        },
                        modifier = Modifier
                            .width(if (compact) 248.dp else 268.dp)
                            .fillMaxHeight()
                    )
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(20.dp))
                            .background(KwPanel.copy(alpha = 0.55f))
                            .border(1.dp, kwHairline(0.06f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 30.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Пока ничего не выбрано",
                            color = KwText,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Отсканируйте QR-код телефоном и добавьте каналы RuTube на сайте — их видео появятся здесь. После первого канала QR-меню скроется, а открыть его снова можно в Настройках → «Любимое».",
                            color = KwTextDim,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 30.dp,
                        end = 30.dp,
                        bottom = if (compact) 12.dp else 20.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp)
                ) {
                    items(channels, key = { it.id }) { ch ->
                        FavChannelSection(
                            channel = ch,
                            state = states[ch.id],
                            firstVideoFr = firstVideoFr,
                            firstVideoKey = firstVideoKey,
                            onVideoFocused = { key, focused ->
                                if (focused) {
                                    focusedVideoKey = key
                                    onContentFocused()
                                } else if (focusedVideoKey == key) {
                                    focusedVideoKey = null
                                }
                            },
                            onVideoClick = { video ->
                                onOpenVideo(
                                    FavPlayRequest(
                                        video = video,
                                        channelId = ch.id,
                                        channelName = ch.name,
                                        channelAvatar = ch.avatar
                                    )
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Управление «Любимым» в Настройках: QR-код на сайт выбора каналов и список выбранных.
 * В самом разделе «Любимое» QR-меню показывается только пока не выбран ни один канал.
 */
@Composable
fun FavouriteManagerScreen(
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val scopeContext = context.applicationContext ?: context

    var channels by remember { mutableStateOf<List<FavChannel>>(emptyList()) }
    var loadedOnce by remember { mutableStateOf(false) }
    var localIp by remember { mutableStateOf<String?>(null) }
    var serverRunning by remember { mutableStateOf(FavouriteServer.isRunning) }
    var serverError by remember { mutableStateOf(FavouriteServer.lastError) }
    var removeTarget by remember { mutableStateOf<FavChannel?>(null) }
    var restoreFocusTick by remember { mutableIntStateOf(0) }
    val doneFr = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        while (true) {
            val fresh = withContext(Dispatchers.IO) {
                val chs = FavouriteStore.loadChannels(scopeContext)
                val ip = favouriteLocalIp(scopeContext)
                Triple(chs, ip, FavouriteServer.isRunning to FavouriteServer.lastError)
            }
            if (fresh.first != channels) channels = fresh.first
            if (fresh.second != localIp) localIp = fresh.second
            val running = fresh.third.first
            if (running != serverRunning) serverRunning = running
            val err = fresh.third.second
            if (err != serverError) serverError = err
            if (!loadedOnce) loadedOnce = true
            delay(1500L)
        }
    }

    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = doneFr, delayMs = 120L)
    }

    // После закрытия диалога «Убрать канал?» возвращаем фокус на кнопку «Готово».
    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            requestFocusNow(view = view, requester = doneFr, delayMs = 140L)
        }
    }

    val qrUrl = localIp?.let { "http://$it:$FAVOURITE_PORT/$FAVOURITE_PAGE" }
    val qrBitmap by produceState<Bitmap?>(initialValue = null, qrUrl) {
        value = if (qrUrl != null) {
            withContext(Dispatchers.IO) { generateFavouriteQr(qrUrl) }
        } else {
            null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 520.dp
        Column(
            Modifier
                .fillMaxSize()
                .onFocusChanged { if (it.hasFocus) onContentFocused() }
        ) {
            TopBar()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp, end = 30.dp, bottom = if (compact) 6.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Любимое",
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
                        text = "Каналы RuTube · QR-код для выбора с телефона · выбрано ${channels.size} из $FAVOURITE_MAX_CHANNELS",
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
                    modifier = Modifier
                        .width(if (compact) 248.dp else 280.dp)
                        .fillMaxHeight()
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    if (!loadedOnce) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = KwAccent, strokeWidth = 3.dp)
                        }
                    } else if (channels.isEmpty()) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(20.dp))
                                .background(KwPanel.copy(alpha = 0.55f))
                                .border(1.dp, kwHairline(0.06f), RoundedCornerShape(20.dp))
                                .padding(horizontal = 30.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Пока ничего не выбрано",
                                color = KwText,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Отсканируйте QR-код телефоном и добавьте каналы RuTube на сайте. После добавления первого канала QR-меню исчезнет из раздела «Любимое», а открыть его снова можно здесь.",
                                color = KwTextDim,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            Text(
                                text = "ВЫБРАННЫЕ КАНАЛЫ",
                                color = KwTextDim,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.6.sp,
                                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
                            )
                            LazyColumn(
                                Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(channels, key = { it.id }) { ch ->
                                    FavManagerChannelRow(
                                        channel = ch,
                                        onRemove = { removeTarget = ch }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    removeTarget?.let { target ->
        KwDialog(
            title = "Убрать канал?",
            message = "Канал «${target.name}» и его видео исчезнут из раздела «Любимое». Вернуть канал можно снова через сайт по QR-коду.",
            primaryText = "Убрать",
            onPrimary = {
                removeTarget = null
                restoreFocusTick++
                scope.launch {
                    val remaining = withContext(Dispatchers.IO) {
                        FavouriteStore.removeChannel(scopeContext, target.id)
                    }
                    channels = remaining
                    Toast.makeText(context, "Канал убран", Toast.LENGTH_SHORT).show()
                }
            },
            secondaryText = "Отмена",
            onSecondary = {
                removeTarget = null
                restoreFocusTick++
            },
            onDismiss = {
                removeTarget = null
                restoreFocusTick++
            }
        )
    }
}

@Composable
private fun FavManagerChannelRow(
    channel: FavChannel,
    onRemove: () -> Unit
) {
    val meta = buildString {
        if (channel.videoCount > 0) {
            append(formatFavCount(channel.videoCount)).append(" видео")
        }
        if (channel.subscribers > 0) {
            if (isNotEmpty()) append(" · ")
            append(formatFavCount(channel.subscribers)).append(' ')
            append(pluralRu(channel.subscribers, "подписчик", "подписчика", "подписчиков"))
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(KwSurface)
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FavAvatar(uri = channel.avatar, name = channel.name, size = 46.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = channel.name,
                color = KwText,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = meta,
                    color = KwTextDim,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        PillButton(
            text = "Убрать",
            onClick = onRemove,
            primary = false,
            compact = true,
            icon = { tint ->
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            }
        )
    }
}

@Composable
internal fun FavQrPanel(
    compact: Boolean,
    qrUrl: String?,
    qrBitmap: Bitmap?,
    localIp: String?,
    serverRunning: Boolean,
    serverError: String?,
    modifier: Modifier = Modifier,
    refreshRequester: FocusRequester? = null,
    onRefresh: (() -> Unit)? = null,
    onRefreshFocus: ((Boolean) -> Unit)? = null,
    qrDescription: String = "QR-код сайта «Любимое»",
    steps: String? = null
) {
    val qrSize = if (compact) 184.dp else 208.dp
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(KwPanel)
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(20.dp))
            .verticalScroll(rememberScrollState())
            .padding(if (compact) 12.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(qrSize)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White)
                .padding(8.dp),
            contentAlignment = Alignment.Center
        ) {
            if (qrUrl != null && qrBitmap != null) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = qrDescription,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text(
                    text = if (localIp == null) "Нет сети Wi‑Fi или Ethernet" else "Готовим QR…",
                    color = Color(0xFF111113),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = qrUrl ?: "Подключите ТВ к сети",
            color = KwTextDim,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(8.dp))
        StatusChip(
            text = when {
                !serverRunning -> "Сайт не запущен"
                localIp == null -> "Нет сети"
                else -> "Сайт запущен · порт $FAVOURITE_PORT"
            },
            color = when {
                !serverRunning || localIp == null -> KwGold
                else -> KwGreen
            }
        )
        if (!serverRunning) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = serverError ?: "Проверьте, не занят ли порт $FAVOURITE_PORT",
                color = KwGold,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = steps ?: if (compact) {
                "1. Наведите камеру на QR-код.\n" +
                    "2. Выберите каналы RuTube на сайте.\n" +
                    "3. Видео появятся в «Любимом»."
            } else {
                "1. Наведите камеру телефона на QR-код.\n" +
                    "2. На сайте найдите автора по нику или ссылке RuTube.\n" +
                    "3. Выберите до $FAVOURITE_MAX_CHANNELS каналов — их видео появятся в «Любимом»."
            },
            color = KwTextDim,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium
        )
        if (onRefresh != null) {
            Spacer(Modifier.height(12.dp))
            PillButton(
                text = "Обновить",
                onClick = onRefresh,
                primary = false,
                compact = true,
                focusRequester = refreshRequester,
                onFocusState = { focused -> onRefreshFocus?.invoke(focused) },
                icon = { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(17.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun FavChannelSection(
    channel: FavChannel,
    state: FavVideosUi?,
    firstVideoFr: FocusRequester,
    firstVideoKey: String?,
    onVideoFocused: (String, Boolean) -> Unit,
    onVideoClick: (FavVideo) -> Unit
) {
    val videos = state?.videos.orEmpty()
    val clips = videos.filter { it.isClip }
    val regular = videos.filterNot { it.isClip }
    val loading = state == null || state.loading
    val error = state?.error
    val meta = buildString {
        if (channel.videoCount > 0) {
            append(formatFavCount(channel.videoCount)).append(" видео")
        }
        if (channel.subscribers > 0) {
            if (isNotEmpty()) append(" · ")
            append(formatFavCount(channel.subscribers)).append(' ')
            append(pluralRu(channel.subscribers, "подписчик", "подписчика", "подписчиков"))
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FavAvatar(uri = channel.avatar, name = channel.name, size = 36.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = channel.name,
                    color = KwText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        color = KwTextDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (loading) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = KwAccent,
                    strokeWidth = 2.dp
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            videos.isNotEmpty() -> {
                if (regular.isNotEmpty()) {
                    if (clips.isNotEmpty()) {
                        FavRowLabel("ВИДЕО")
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(end = 6.dp)
                    ) {
                        items(regular, key = { it.id }) { video ->
                            val key = "${channel.id}:${video.id}"
                            FavVideoCard(
                                video = video,
                                focusRequester = if (key == firstVideoKey) firstVideoFr else null,
                                onFocusChanged = { focused -> onVideoFocused(key, focused) },
                                onClick = { onVideoClick(video) }
                            )
                        }
                    }
                }
                if (clips.isNotEmpty()) {
                    if (regular.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                    }
                    FavRowLabel("КЛИПЫ · ${clips.size}", accent = true)
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(end = 6.dp)
                    ) {
                        items(clips, key = { it.id }) { video ->
                            val key = "${channel.id}:${video.id}"
                            FavClipCard(
                                video = video,
                                focusRequester = if (key == firstVideoKey) firstVideoFr else null,
                                onFocusChanged = { focused -> onVideoFocused(key, focused) },
                                onClick = { onVideoClick(video) }
                            )
                        }
                    }
                }
                if (error != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Не удалось обновить: $error",
                        color = KwGold,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            loading -> {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(4) {
                        Box(
                            Modifier
                                .width(196.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(KwSurface)
                        )
                    }
                }
            }
            else -> {
                Text(
                    text = error?.let { "Не удалось загрузить видео: $it" } ?: "У автора пока нет видео",
                    color = if (error != null) KwGold else KwTextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun FavRowLabel(text: String, accent: Boolean = false) {
    Text(
        text = text,
        color = if (accent) KwAccent else KwTextDim,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp,
        modifier = Modifier.padding(start = 2.dp, bottom = 6.dp)
    )
}

@Composable
internal fun FavAvatar(uri: String?, name: String, size: Dp) {
    val image = rememberPoster(uri)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(KwSurfaceHi)
            .border(1.dp, kwHairline(0.12f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = name.trim().take(1).uppercase().ifBlank { "?" },
                color = KwText,
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

@Composable
private fun FavVideoCard(
    video: FavVideo,
    focusRequester: FocusRequester?,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = tween(130),
        label = "favVideoScale"
    )
    val thumb = rememberPoster(video.thumbnail)
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .width(204.dp)
            .zIndex(if (focused) 1f else 0f)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .kwClickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(KwSurface),
            contentAlignment = Alignment.Center
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = video.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Text(
                    text = "RuTube",
                    color = KwTextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (video.isLive) {
                Text(
                    text = "ЭФИР",
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(KwRed.copy(alpha = 0.92f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            } else if (video.durationSec > 0) {
                Text(
                    text = formatFavDuration(video.durationSec),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Box(
                Modifier
                    .matchParentSize()
                    .border(
                        width = if (focused) 2.dp else 1.dp,
                        color = if (focused) KwText else kwHairline(0.08f),
                        shape = shape
                    )
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = video.title,
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
    }
}



@Composable
private fun FavClipCard(
    video: FavVideo,
    focusRequester: FocusRequester?,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = tween(130),
        label = "favClipScale"
    )
    val thumb = rememberPoster(video.thumbnail)
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .width(108.dp)
            .zIndex(if (focused) 1f else 0f)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .kwClickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(9f / 16f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(KwSurface),
            contentAlignment = Alignment.Center
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = video.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Text(
                    text = "RuTube",
                    color = KwTextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (video.durationSec > 0) {
                Text(
                    text = formatFavDuration(video.durationSec),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Box(
                Modifier
                    .matchParentSize()
                    .border(
                        width = if (focused) 2.dp else 1.dp,
                        color = if (focused) KwText else kwHairline(0.08f),
                        shape = shape
                    )
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = video.title,
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
    }
}
