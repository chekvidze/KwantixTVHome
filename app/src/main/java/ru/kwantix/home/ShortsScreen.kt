package ru.kwantix.home

import android.graphics.Outline
import android.view.KeyEvent as AndroidKeyEvent
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

private const val SHORTS_MAX_PAGE = 80
private const val SHORTS_RT_PAGES_PER_BATCH = 2
private const val SHORTS_PRELOAD_DISTANCE = 5
private const val SHORTS_SOURCE_RETRY_MS = 60_000L
private const val SHORTS_AUTOLOAD_COOLDOWN_MS = 2_500L
private const val SHORTS_TICK_MS = 4_000L
private const val SHORTS_FILTER_POLL_MS = 1_500L
private const val SHORTS_FILTER_MAX_PAGE = 12
private const val SHORTS_FILTER_TAGS_PER_BATCH = 3
private const val SHORTS_FILTER_BATCH_CANDIDATES = 8
private const val SHORTS_FILTER_SINGLE_LIMIT = 8
private const val SHORTS_FILTER_MULTI_LIMIT = 4

// Подписки: один клип подписанного канала на каждые N обычных клипов ленты.
private const val SHORTS_BOOST_REC_PER_CLIP = 2
private const val SHORTS_BOOST_MAX_PAGE = 8
private const val SHORTS_BOOST_REFILL_BELOW = 3

/** Результат загрузки пачки страниц ленты RuTube. */
private class RtBatchOutcome(
    val items: List<RecommendedShort>,
    val nextPage: Int,
    val done: Boolean
)

/** Курсор поиска шортсов по одному хештегу. */
private class ShortsTagCursor(val tag: String) {
    var nextPage: Int = 1
    var pending: Boolean = false
    var done: Boolean = false
    var failAt: Long = 0L
}

/** Курсор шортсов канала, на который подписан пользователь. */
private class ShortsSubCursor(val channelId: Long) {
    var nextPage: Int = 1
    var done: Boolean = false
    var failAt: Long = 0L
}

/**
 * Смешивает свежие клипы ленты с клипами подписанных каналов:
 * один клип подписки на каждые [SHORTS_BOOST_REC_PER_CLIP] обычных.
 * Возвращает только уникальные (по [seen]) элементы.
 */
private fun mixWithBoosted(
    fresh: List<RecommendedShort>,
    queue: ArrayDeque<RecommendedShort>,
    queuedIds: MutableSet<String>,
    seen: HashSet<String>
): List<RecommendedShort> {
    if (fresh.isEmpty() && queue.isEmpty()) return emptyList()
    val out = ArrayList<RecommendedShort>()
    var recInRow = 0
    var idx = 0
    fun takeBoosted() {
        while (queue.isNotEmpty()) {
            val b = queue.removeFirst()
            queuedIds.remove(b.id)
            if (seen.add(b.id)) {
                out.add(b)
                return
            }
        }
    }
    while (idx < fresh.size || queue.isNotEmpty()) {
        if (idx < fresh.size) {
            val r = fresh[idx++]
            if (!seen.add(r.id)) continue
            out.add(r)
            recInRow++
            if (recInRow >= SHORTS_BOOST_REC_PER_CLIP && queue.isNotEmpty()) {
                takeBoosted()
                recInRow = 0
            }
        } else {
            takeBoosted()
            recInRow = 0
        }
    }
    return out
}

/** Подходит ли шортс под выбранные хештеги (по названию и описанию). */
private fun shortMatchesHashtags(item: RecommendedShort, tags: Collection<String>): Boolean {
    if (tags.isEmpty()) return true
    val text = "${item.title} ${item.description}"
    if (text.isBlank()) return false
    val lower = text.lowercase(Locale.ROOT)
    val hashTags = ArrayList<String>()
    for (m in Regex("""#[\p{L}\p{N}_]+""").findAll(text)) {
        val n = ShortsFilterStore.normalize(m.value) ?: continue
        if (n !in hashTags) hashTags.add(n)
    }
    for (tag in tags) {
        if (tag in hashTags) return true
        if (lower.contains(tag)) {
            val re = Regex(
                """(?<![\p{L}\p{N}_])${Regex.escape(tag)}(?![\p{L}\p{N}_])"""
            )
            if (re.containsMatchIn(lower)) return true
        }
    }
    return false
}

private fun fetchRutubeBatch(startPage: Int, pages: Int): RtBatchOutcome {
    val items = ArrayList<RecommendedShort>()
    var page = startPage
    var done = startPage > SHORTS_MAX_PAGE
    var okPages = 0
    while (okPages < pages && page <= SHORTS_MAX_PAGE) {
        val res = try {
            FavouriteRepository.fetchRutubeRecommendedShorts(page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (okPages == 0) throw e
            break
        }
        items.addAll(res.items)
        okPages++
        page++
        if (!res.hasMore) {
            done = true
            break
        }
    }
    if (page > SHORTS_MAX_PAGE) done = true
    return RtBatchOutcome(items, page, done)
}

private fun shortsErrorMessage(e: Throwable): String = when (e) {
    is CancellationException -> throw e
    is FavouriteHttpException -> when (e.code) {
        403 -> "доступ ограничен (HTTP 403)"
        404 -> "сервис не найден (HTTP 404)"
        429 -> "слишком много запросов (HTTP 429)"
        in 500..599 -> "сервис временно недоступен (HTTP ${e.code})"
        else -> "ошибка HTTP ${e.code}"
    }
    is SocketTimeoutException -> "сервер не отвечает"
    is UnknownHostException -> "нет связи с интернетом"
    is JSONException -> "неожиданный ответ сервера"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "ошибка загрузки"
}

/**
 * Раздел «Шортсы»: только RuTube. Без фильтра — лента рекомендаций, с выбранными
 * хештегами — поиск шортсов по ним (Настройки → «Фильтр шортсов по хештегу»).
 * Слева — крупный кадр 9:16 в контуре темы с зацикленным воспроизведением,
 * справа — название, описание и ниже аватар с названием канала.
 */
@Composable
fun ShortsScreen(
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scopeContext = context.applicationContext ?: context
    val playback = remember { Playback(context, muted = false) }
    KeepScreenOn()

    var entries by remember { mutableStateOf<List<RecommendedShort>>(emptyList()) }
    var selectedKey by remember { mutableStateOf<String?>(null) }

    var loading by remember { mutableStateOf(false) }
    var loadedOnce by remember { mutableStateOf(false) }
    var feedError by remember { mutableStateOf<String?>(null) }
    var rtErrorAt by remember { mutableStateOf(0L) }
    var rtDone by remember { mutableStateOf(false) }

    // null — фильтр ещё не прочитан из хранилища.
    var filterTags by remember { mutableStateOf<List<String>?>(null) }
    var subscriptions by remember { mutableStateOf<List<ShortsChannel>>(emptyList()) }
    var subscribeFocused by remember { mutableStateOf(false) }

    val rtPageRef = remember { intArrayOf(1) }
    val seenRef = remember { HashSet<String>() }
    val tagCursorsRef = remember { LinkedHashMap<String, ShortsTagCursor>() }
    val rotateIndexRef = remember { intArrayOf(0) }
    val subCursorsRef = remember { LinkedHashMap<Long, ShortsSubCursor>() }
    val subRotateRef = remember { intArrayOf(0) }
    val boostQueueRef = remember { ArrayDeque<RecommendedShort>() }
    val boostQueuedRef = remember { HashSet<String>() }

    var batchRequest by remember { mutableIntStateOf(0) }
    var resetOnNext by remember { mutableStateOf(true) }
    var lastAutoLoadAt by remember { mutableStateOf(0L) }
    var tick by remember { mutableIntStateOf(0) }

    var resolving by remember { mutableStateOf(false) }
    var streamError by remember { mutableStateOf<String?>(null) }
    var playError by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(false) }
    var hasFrame by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var attemptTick by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var videoAspect by remember { mutableStateOf(0f) }

    val rootFr = remember { FocusRequester() }
    val refreshFr = remember { FocusRequester() }
    val subscribeFr = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    // Следим за фильтром хештегов из настроек/сайта и перезапускаем ленту при его смене.
    // Подписки загружаем один раз перед первой загрузкой ленты.
    LaunchedEffect(Unit) {
        var first = true
        while (true) {
            val fresh = withContext(Dispatchers.IO) {
                ShortsFilterStore.load(scopeContext)
            }
            if (first) {
                subscriptions = withContext(Dispatchers.IO) {
                    ShortsSubscriptionStore.load(scopeContext)
                }
                first = false
            }
            if (fresh != filterTags) {
                filterTags = fresh
                resetOnNext = true
                batchRequest++
            }
            delay(SHORTS_FILTER_POLL_MS)
        }
    }

    // Загружаем очередную пачку: без фильтра — рекомендации RuTube,
    // с фильтром — поиск шортсов по выбранным хештегам.
    LaunchedEffect(batchRequest) {
        val req = batchRequest
        val filter = filterTags ?: return@LaunchedEffect
        val reset = resetOnNext
        resetOnNext = false
        if (reset) {
            entries = emptyList()
            seenRef.clear()
            selectedKey = null
            rtPageRef[0] = 1
            rtDone = false
            rtErrorAt = 0L
            feedError = null
            tagCursorsRef.clear()
            rotateIndexRef[0] = 0
            subCursorsRef.clear()
            subRotateRef[0] = 0
            boostQueueRef.clear()
            boostQueuedRef.clear()
            loadedOnce = false
            lastAutoLoadAt = 0L
        }
        loading = true

        fun pruneSubscriptions() {
            val subs = subscriptions
            val ids = subs.map { it.id }.toSet()
            subCursorsRef.keys.retainAll(ids)
            if (boostQueueRef.any { it.authorId !in ids } ||
                boostQueuedRef.size != boostQueueRef.size
            ) {
                val kept = boostQueueRef.filter { it.authorId in ids }
                boostQueueRef.clear()
                boostQueuedRef.clear()
                for (it in kept) {
                    boostQueueRef.addLast(it)
                    boostQueuedRef.add(it.id)
                }
            }
        }

        fun pickSubCursor(now: Long): ShortsSubCursor? {
            val subs = subscriptions
            if (subs.isEmpty() || boostQueueRef.size >= SHORTS_BOOST_REFILL_BELOW) return null
            val start = subRotateRef[0].coerceIn(0, subs.size - 1)
            for (off in subs.indices) {
                val ch = subs[(start + off) % subs.size]
                val c = subCursorsRef.getOrPut(ch.id) { ShortsSubCursor(ch.id) }
                val ok = !c.done && c.nextPage <= SHORTS_BOOST_MAX_PAGE &&
                    !(c.failAt > 0L && now - c.failAt < SHORTS_SOURCE_RETRY_MS)
                if (!ok) continue
                subRotateRef[0] = (start + off + 1) % subs.size
                return c
            }
            return null
        }

        fun enqueueBoost(
            page: ShortsFeedPage,
            cursor: ShortsSubCursor,
            pageAtStart: Int,
            matchTags: Collection<String>? = null
        ) {
            cursor.nextPage = pageAtStart + 1
            cursor.done = !page.hasMore || cursor.nextPage > SHORTS_BOOST_MAX_PAGE
            cursor.failAt = 0L
            for (it in page.items) {
                if (seenRef.contains(it.id)) continue
                if (matchTags != null && !shortMatchesHashtags(it, matchTags)) continue
                if (!boostQueuedRef.add(it.id)) continue
                boostQueueRef.addLast(it)
            }
        }

        try {
            if (filter.isEmpty()) {
                pruneSubscriptions()
                val now = System.currentTimeMillis()
                val hasItems = entries.isNotEmpty()
                val canRt = !rtDone && rtPageRef[0] <= SHORTS_MAX_PAGE &&
                    (!hasItems || rtErrorAt == 0L || now - rtErrorAt >= SHORTS_SOURCE_RETRY_MS)
                val subCursor = pickSubCursor(now)
                if (!canRt && subCursor == null) {
                    val added = mixWithBoosted(
                        emptyList(), boostQueueRef, boostQueuedRef, seenRef
                    )
                    if (added.isNotEmpty()) entries = entries + added
                    return@LaunchedEffect
                }
                val rtStart = rtPageRef[0]
                val subPageAtStart = subCursor?.nextPage ?: 1
                val batched = coroutineScope {
                    val rtJob = if (canRt) async(Dispatchers.IO) {
                        val res: Result<RtBatchOutcome> = try {
                            Result.success(
                                fetchRutubeBatch(rtStart, SHORTS_RT_PAGES_PER_BATCH)
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        res
                    } else null
                    val subJob = subCursor?.let { c ->
                        async(Dispatchers.IO) {
                            val res: Result<ShortsFeedPage> = try {
                                Result.success(
                                    FavouriteRepository.fetchRutubeChannelShorts(
                                        c.channelId, subPageAtStart
                                    )
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure(e)
                            }
                            res
                        }
                    }
                    rtJob?.await() to subJob?.await()
                }
                if (req != batchRequest) return@LaunchedEffect
                val nowAfter = System.currentTimeMillis()
                var freshRt: List<RecommendedShort> = emptyList()
                batched.first?.fold(
                    onSuccess = { out ->
                        rtPageRef[0] = out.nextPage
                        rtDone = out.done
                        rtErrorAt = 0L
                        feedError = null
                        freshRt = out.items
                    },
                    onFailure = { e ->
                        feedError = shortsErrorMessage(e)
                        rtErrorAt = nowAfter
                    }
                )
                val subRes = batched.second
                if (subCursor != null && subRes != null) {
                    subRes.fold(
                        onSuccess = { pageRes ->
                            enqueueBoost(pageRes, subCursor, subPageAtStart)
                        },
                        onFailure = { _ ->
                            subCursor.failAt = nowAfter
                        }
                    )
                }
                val added = mixWithBoosted(
                    freshRt, boostQueueRef, boostQueuedRef, seenRef
                )
                if (added.isNotEmpty()) entries = entries + added
            } else {
                pruneSubscriptions()
                val now = System.currentTimeMillis()
                val filterSet = filter.toSet()
                tagCursorsRef.keys.retainAll(filterSet)
                for (tag in filter) {
                    if (!tagCursorsRef.containsKey(tag)) tagCursorsRef[tag] = ShortsTagCursor(tag)
                }
                fun available(c: ShortsTagCursor): Boolean =
                    !c.done && !c.pending && c.nextPage <= SHORTS_FILTER_MAX_PAGE &&
                        !(c.failAt > 0L && now - c.failAt < SHORTS_SOURCE_RETRY_MS)
                val chosen = ArrayList<ShortsTagCursor>(SHORTS_FILTER_TAGS_PER_BATCH)
                val startIdx = rotateIndexRef[0].coerceIn(0, filter.size - 1)
                for (offset in filter.indices) {
                    val c = tagCursorsRef[filter[(startIdx + offset) % filter.size]] ?: continue
                    if (!available(c)) continue
                    chosen.add(c)
                    if (chosen.size >= SHORTS_FILTER_TAGS_PER_BATCH) break
                }
                if (chosen.isNotEmpty()) {
                    val lastIdx = filter.indexOf(chosen.last().tag)
                    rotateIndexRef[0] = if (lastIdx >= 0) (lastIdx + 1) % filter.size else 0
                }
                val subCursor = pickSubCursor(now)
                if (chosen.isEmpty() && subCursor == null) {
                    if (boostQueueRef.isNotEmpty()) {
                        val added = mixWithBoosted(
                            emptyList(), boostQueueRef, boostQueuedRef, seenRef
                        )
                        if (added.isNotEmpty()) entries = entries + added
                    }
                    return@LaunchedEffect
                }
                val limit = if (chosen.size <= 1) {
                    SHORTS_FILTER_SINGLE_LIMIT
                } else {
                    SHORTS_FILTER_MULTI_LIMIT
                }
                chosen.forEach { it.pending = true }
                val subPageAtStart = subCursor?.nextPage ?: 1
                val batched: Pair<
                    List<Pair<ShortsTagCursor, Result<ShortsFeedPage>>>,
                    Result<ShortsFeedPage>?
                    > = try {
                    coroutineScope {
                        val tagJobs = chosen.map { c ->
                            async(Dispatchers.IO) {
                                val page = c.nextPage
                                val res: Result<ShortsFeedPage> = try {
                                    Result.success(
                                        FavouriteRepository.searchRutubeShorts(c.tag, page, limit)
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                                c to res
                            }
                        }
                        val subJob = subCursor?.let { c ->
                            async(Dispatchers.IO) {
                                val res: Result<ShortsFeedPage> = try {
                                    Result.success(
                                        FavouriteRepository.fetchRutubeChannelShorts(
                                            c.channelId, subPageAtStart
                                        )
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                                res
                            }
                        }
                        tagJobs.awaitAll() to subJob?.await()
                    }
                } catch (e: CancellationException) {
                    chosen.forEach { it.pending = false }
                    throw e
                }
                chosen.forEach { it.pending = false }
                if (req != batchRequest) return@LaunchedEffect
                val nowAfter = System.currentTimeMillis()
                val results = batched.first
                val subRes = batched.second
                if (subCursor != null && subRes != null) {
                    subRes.fold(
                        onSuccess = { pageRes ->
                            enqueueBoost(pageRes, subCursor, subPageAtStart, filterSet)
                        },
                        onFailure = { _ ->
                            subCursor.failAt = nowAfter
                        }
                    )
                }
                var anySuccess = false
                var lastError: Throwable? = null
                val perTag = ArrayList<List<RecommendedShort>>(results.size)
                for ((cursor, res) in results) {
                    res.fold(
                        onSuccess = { pageRes ->
                            anySuccess = true
                            cursor.nextPage = cursor.nextPage + 1
                            cursor.done = !pageRes.hasMore ||
                                cursor.nextPage > SHORTS_FILTER_MAX_PAGE
                            cursor.failAt = 0L
                            perTag.add(pageRes.items)
                        },
                        onFailure = { e ->
                            cursor.failAt = nowAfter
                            lastError = e
                            perTag.add(emptyList())
                        }
                    )
                }
                if (results.isNotEmpty()) {
                    feedError = if (!anySuccess) {
                        lastError?.let { shortsErrorMessage(it) } ?: "ошибка загрузки"
                    } else {
                        null
                    }
                }
                // Кандидаты: по кругу из результатов каждого тега, без повторов.
                val candidates = ArrayList<RecommendedShort>(SHORTS_FILTER_BATCH_CANDIDATES)
                val candidateIds = HashSet<String>()
                val positions = IntArray(perTag.size)
                var progressed = true
                while (candidates.size < SHORTS_FILTER_BATCH_CANDIDATES && progressed) {
                    progressed = false
                    for (i in perTag.indices) {
                        if (candidates.size >= SHORTS_FILTER_BATCH_CANDIDATES) break
                        val list = perTag[i]
                        while (positions[i] < list.size) {
                            val item = list[positions[i]++]
                            if (seenRef.contains(item.id) || !candidateIds.add(item.id)) continue
                            candidates.add(item)
                            progressed = true
                            break
                        }
                    }
                }
                // Догружаем автора, обложку и длительность; при ошибке — исходные данные.
                var enriched: List<RecommendedShort> = emptyList()
                if (candidates.isNotEmpty()) {
                    val res = try {
                        coroutineScope {
                            candidates.map { raw ->
                                async(Dispatchers.IO) {
                                    val details = try {
                                        FavouriteRepository.fetchRutubeShortDetails(raw.id)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (details == null) {
                                        raw.copy(authorName = raw.authorName.ifBlank { "RuTube" })
                                    } else {
                                        details.copy(
                                            title = details.title.ifBlank { raw.title },
                                            description = details.description.ifBlank { raw.description }
                                        )
                                    }
                                }
                            }.awaitAll()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    }
                    if (req != batchRequest) return@LaunchedEffect
                    enriched = res
                }
                val added = mixWithBoosted(
                    enriched, boostQueueRef, boostQueuedRef, seenRef
                )
                if (added.isNotEmpty()) entries = entries + added
            }
        } finally {
            if (req == batchRequest) {
                loading = false
                loadedOnce = true
            }
        }
    }

    val currentIndex = entries.indexOfFirst { it.key == selectedKey }.let { idx ->
        when {
            idx >= 0 -> idx
            entries.isNotEmpty() -> 0
            else -> -1
        }
    }
    val current = if (currentIndex >= 0) entries[currentIndex] else null
    val currentKey = current?.key
    val currentAuthorId = current?.authorId ?: 0L
    val canSubscribe = currentAuthorId > 0L
    val currentSubscribed = canSubscribe && subscriptions.any { it.id == currentAuthorId }
    val poster = rememberPoster(current?.thumbnail)

    val errorVisible = streamError != null || playError
    val loadingEmpty = entries.isEmpty() && (!loadedOnce || loading)

    // Небольшой тик помогает автодогрузке повторять попытку, если источник
    // временно не ответил или страница вернула только повторы.
    LaunchedEffect(Unit) {
        while (true) {
            delay(SHORTS_TICK_MS)
            tick++
        }
    }

    // Догружаем следующую пачку, когда пользователь подходит к концу ленты.
    LaunchedEffect(currentIndex, entries.size, loading, loadedOnce, tick, filterTags) {
        if (resetOnNext) return@LaunchedEffect
        if (!loadedOnce || loading || entries.isEmpty()) return@LaunchedEffect
        if (currentIndex < entries.size - SHORTS_PRELOAD_DISTANCE) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastAutoLoadAt < SHORTS_AUTOLOAD_COOLDOWN_MS) return@LaunchedEffect
        val filter = filterTags ?: return@LaunchedEffect
        val canSubMore = subscriptions.any { ch ->
            val c = subCursorsRef[ch.id]
            c == null || (!c.done && c.nextPage <= SHORTS_BOOST_MAX_PAGE &&
                !(c.failAt > 0L && now - c.failAt < SHORTS_SOURCE_RETRY_MS))
        }
        val canLoadMore = if (filter.isEmpty()) {
            val canRt = !rtDone && rtPageRef[0] <= SHORTS_MAX_PAGE &&
                (rtErrorAt == 0L || now - rtErrorAt >= SHORTS_SOURCE_RETRY_MS)
            canRt || canSubMore
        } else {
            val canTag = filter.any { tag ->
                val c = tagCursorsRef[tag] ?: return@any true
                !c.done && !c.pending && c.nextPage <= SHORTS_FILTER_MAX_PAGE &&
                    !(c.failAt > 0L && now - c.failAt < SHORTS_SOURCE_RETRY_MS)
            }
            canTag || canSubMore
        }
        if (!canLoadMore) return@LaunchedEffect
        lastAutoLoadAt = now
        batchRequest++
    }

    fun switchClip(forward: Boolean) {
        if (entries.isEmpty()) return
        val idx = if (currentIndex >= 0) currentIndex else 0
        val nextIdx = (idx + (if (forward) 1 else -1) + entries.size) % entries.size
        selectedKey = entries[nextIdx].key
        if (subscribeFocused) {
            subscribeFocused = false
            scope.launch {
                requestFocusNow(view = view, requester = rootFr, delayMs = 30L)
            }
        }
        onContentFocused()
    }

    fun retryPlayback() {
        playError = false
        errorText = null
        streamError = null
        resolving = true
        buffering = true
        attemptTick++
    }

    fun togglePause() {
        val p = playback.player
        p.playWhenReady = !p.playWhenReady
    }

    fun toggleSubscription(entry: RecommendedShort) {
        val authorId = entry.authorId
        if (authorId <= 0L) return
        val channel = ShortsChannel(
            id = authorId,
            name = entry.authorName.ifBlank { "Канал" },
            avatar = entry.authorAvatar
        )
        val wasSubscribed = subscriptions.any { it.id == authorId }
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                ShortsSubscriptionStore.toggle(scopeContext, channel)
            }
            subscriptions = saved
            val nowSubscribed = saved.any { it.id == authorId }
            if (!wasSubscribed && nowSubscribed && loadedOnce && !loading && !resetOnNext) {
                batchRequest++
            }
        }
    }

    // Фокус: видео при наличии роликов, «Обновить» в пустом разделе.
    LaunchedEffect(loadedOnce, entries.isNotEmpty(), loading) {
        if (!loadedOnce) return@LaunchedEffect
        if (entries.isEmpty()) subscribeFocused = false
        when {
            entries.isNotEmpty() -> if (!subscribeFocused) {
                requestFocusNow(view = view, requester = rootFr, delayMs = 80L)
            }
            loading -> requestFocusNow(view = view, requester = rootFr, delayMs = 80L)
            else -> requestFocusNow(view = view, requester = refreshFr, delayMs = 120L)
        }
    }

    DisposableEffect(playback) {
        playback.player.repeatMode = Player.REPEAT_MODE_ONE
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    playError = false
                }
                if (state == Player.STATE_ENDED) {
                    // Запасной повтор, если поток не зациклился на уровне плеера.
                    val p = playback.player
                    if (p.playbackState == Player.STATE_ENDED) {
                        p.seekTo(0L)
                        p.play()
                    }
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

    // Получаем ссылку на поток при открытии ролика, смене и повторе.
    LaunchedEffect(currentKey, attemptTick) {
        val entry = current
        if (entry == null) {
            playback.stop()
            resolving = false
            buffering = false
            hasFrame = false
            streamError = null
            playError = false
            errorText = null
            paused = false
            positionMs = 0L
            durationMs = 0L
            videoAspect = 0f
            return@LaunchedEffect
        }
        resolving = true
        streamError = null
        playError = false
        errorText = null
        buffering = true
        hasFrame = false
        paused = false
        positionMs = 0L
        videoAspect = 0f
        playback.stop()
        durationMs = entry.durationSec.toLong() * 1000L
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val info = FavouriteRepository.resolveStream(entry.id)
                HomeChannel(
                    id = 0,
                    name = entry.title,
                    url = info.url,
                    referer = info.referer,
                    userAgent = Playback.BROWSER_UA
                )
            }
        }
        resolving = false
        result.fold(
            onSuccess = { channel -> playback.play(channel) },
            onFailure = { e ->
                buffering = false
                streamError = shortsErrorMessage(e)
            }
        )
    }

    // Позиция и длительность для полосы прогресса под видео.
    LaunchedEffect(Unit) {
        while (true) {
            val p = playback.player
            positionMs = p.currentPosition.coerceAtLeast(0L)
            val d = p.duration
            if (d > 0L && d != C.TIME_UNSET) durationMs = d
            delay(300L)
        }
    }

    val barDuration = if (durationMs > 0L) {
        durationMs
    } else {
        current?.durationSec?.toLong()?.times(1000L) ?: 0L
    }
    val progress = if (barDuration > 0L) {
        (positionMs.toFloat() / barDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val bgBrush = Brush.linearGradient(
        listOf(
            lerp(KwBg, KwAccent, 0.20f),
            KwBg,
            lerp(KwBgTop, KwAccent, 0.08f)
        )
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(bgBrush)
            .focusRequester(rootFr)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                // CH+ / CH- и Page Up/Down листают ролики всегда.
                when (code) {
                    AndroidKeyEvent.KEYCODE_CHANNEL_UP,
                    AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                        switchClip(false)
                        return@onPreviewKeyEvent true
                    }
                    AndroidKeyEvent.KEYCODE_CHANNEL_DOWN,
                    AndroidKeyEvent.KEYCODE_PAGE_DOWN -> {
                        switchClip(true)
                        return@onPreviewKeyEvent true
                    }
                }
                if (entries.isEmpty()) return@onPreviewKeyEvent false
                if (subscribeFocused) {
                    return@onPreviewKeyEvent when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                            switchClip(false)
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                            switchClip(true)
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                            subscribeFocused = false
                            scope.launch {
                                requestFocusNow(view = view, requester = rootFr, delayMs = 0L)
                            }
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> true
                        // OK/Enter обрабатывает сама кнопка «Подписаться».
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                        AndroidKeyEvent.KEYCODE_SPACE -> false
                        AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            if (!resolving) {
                                if (errorVisible) retryPlayback() else togglePause()
                            }
                            true
                        }
                        AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                            if (!errorVisible && !resolving) playback.player.play()
                            true
                        }
                        AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                            if (!errorVisible && !resolving) playback.player.pause()
                            true
                        }
                        else -> false
                    }
                }
                return@onPreviewKeyEvent when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        switchClip(false)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        switchClip(true)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        // Вправо — фокус на кнопку «Подписаться».
                        if (canSubscribe) {
                            scope.launch {
                                requestFocusNow(view = view, requester = subscribeFr, delayMs = 0L)
                            }
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                    AndroidKeyEvent.KEYCODE_SPACE,
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (!resolving) {
                            if (errorVisible) retryPlayback() else togglePause()
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (!errorVisible && !resolving) playback.player.play()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        if (!errorVisible && !resolving) playback.player.pause()
                        true
                    }
                    else -> false
                }
            }
    ) {
        when {
            loadingEmpty -> ShortsLoadingState(
                text = if (filterTags.isNullOrEmpty()) {
                    "Загружаем рекомендации…"
                } else {
                    "Загружаем шортсы по хештегам…"
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 30.dp)
            )
            entries.isEmpty() -> {
                val filter = filterTags.orEmpty()
                val errorLine = feedError?.let { "RuTube: $it" }
                val heading: String
                val description: String
                if (filter.isNotEmpty()) {
                    val shown = filter.take(4).joinToString(" ") { "#$it" }
                    val rest = filter.size - minOf(4, filter.size)
                    val tagsLine = if (rest > 0) "$shown и ещё $rest" else shown
                    heading = "По выбранным хештегам пока ничего нет"
                    description = "RuTube не нашёл шортсов по фильтру: $tagsLine. " +
                        "Измените список в Настройках → «Фильтр шортсов по хештегу» " +
                        "или нажмите «Обновить»."
                } else {
                    val failed = feedError != null
                    heading = if (failed) {
                        "Не удалось загрузить рекомендации"
                    } else {
                        "Рекомендации пока пусты"
                    }
                    description = if (failed) {
                        "Не удалось получить видео из рекомендаций RuTube. " +
                            "Проверьте подключение к интернету и нажмите «Обновить»."
                    } else {
                        "Здесь появляются вертикальные видео из рекомендаций RuTube. " +
                            "Нажмите «Обновить», чтобы попробовать ещё раз."
                    }
                }
                ShortsEmptyState(
                    heading = heading,
                    description = description,
                    errorLine = errorLine,
                    refreshRequester = refreshFr,
                    onRefreshFocus = { focused ->
                        if (focused) onContentFocused()
                    },
                    onRefreshClick = {
                        if (!loading) {
                            resetOnNext = true
                            batchRequest++
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 30.dp)
                )
            }
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val narrow = maxWidth < 600.dp
                if (narrow) {
                    Column(Modifier.fillMaxSize()) {
                        ShortsVideoPane(
                            poster = poster,
                            hasFrame = hasFrame,
                            resolving = resolving,
                            buffering = buffering,
                            paused = paused,
                            errorVisible = errorVisible,
                            errorTitle = if (streamError != null) "Не удалось включить видео" else "Ошибка воспроизведения",
                            errorDetail = streamError ?: errorText ?: "Попробуйте ещё раз",
                            progress = progress,
                            videoAspect = videoAspect,
                            playback = playback,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 40.dp, bottom = 4.dp),
                            alignment = Alignment.Center
                        )
                        ShortsInfoPanel(
                            entry = current ?: entries[0],
                            compact = true,
                            subscribed = currentSubscribed,
                            canSubscribe = canSubscribe,
                            subscribeRequester = subscribeFr,
                            onSubscribeToggle = { toggleSubscription(current ?: entries[0]) },
                            onSubscribeFocus = { focused ->
                                subscribeFocused = focused
                                if (focused) onContentFocused()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 14.dp)
                        )
                    }
                } else {
                    Row(Modifier.fillMaxSize()) {
                        ShortsVideoPane(
                            poster = poster,
                            hasFrame = hasFrame,
                            resolving = resolving,
                            buffering = buffering,
                            paused = paused,
                            errorVisible = errorVisible,
                            errorTitle = if (streamError != null) "Не удалось включить видео" else "Ошибка воспроизведения",
                            errorDetail = streamError ?: errorText ?: "Попробуйте ещё раз",
                            progress = progress,
                            videoAspect = videoAspect,
                            playback = playback,
                            modifier = Modifier
                                .weight(0.62f)
                                .fillMaxHeight()
                                .padding(start = 36.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                            alignment = Alignment.CenterEnd
                        )
                        ShortsInfoPanel(
                            entry = current ?: entries[0],
                            compact = false,
                            subscribed = currentSubscribed,
                            canSubscribe = canSubscribe,
                            subscribeRequester = subscribeFr,
                            onSubscribeToggle = { toggleSubscription(current ?: entries[0]) },
                            onSubscribeFocus = { focused ->
                                subscribeFocused = focused
                                if (focused) onContentFocused()
                            },
                            modifier = Modifier
                                .weight(0.38f)
                                .fillMaxHeight()
                                .padding(start = 20.dp, end = 28.dp)
                        )
                    }
                }
            }
        }
        TopBar(Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun ShortsLoadingState(
    text: String = "Загружаем рекомендации…",
    modifier: Modifier = Modifier
) {
    Column(
        modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(color = KwAccent, strokeWidth = 3.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            text = text,
            color = KwTextDim,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    }
}

@Composable
private fun ShortsEmptyState(
    heading: String,
    description: String,
    errorLine: String?,
    refreshRequester: FocusRequester,
    onRefreshFocus: (Boolean) -> Unit,
    onRefreshClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier.padding(horizontal = 36.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 640.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = heading,
                color = KwText,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = description,
                color = KwTextDim,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )
            if (!errorLine.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = errorLine,
                    color = KwRed,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(20.dp))
            PillButton(
                text = "Обновить",
                onClick = onRefreshClick,
                focusRequester = refreshRequester,
                onFocusState = onRefreshFocus,
                icon = { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun ShortsInfoPanel(
    entry: RecommendedShort,
    compact: Boolean,
    subscribed: Boolean,
    canSubscribe: Boolean,
    subscribeRequester: FocusRequester,
    onSubscribeToggle: () -> Unit,
    onSubscribeFocus: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = entry.title,
            color = Color.White,
            fontSize = if (compact) 18.sp else 22.sp,
            lineHeight = if (compact) 22.sp else 27.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = if (compact) 2 else 3,
            overflow = TextOverflow.Ellipsis
        )
        if (entry.description.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = entry.description,
                color = KwTextDim,
                fontSize = if (compact) 13.sp else 14.sp,
                lineHeight = if (compact) 17.sp else 20.sp,
                fontWeight = FontWeight.Normal,
                maxLines = if (compact) 3 else 6,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FavAvatar(
                uri = entry.authorAvatar,
                name = entry.authorName,
                size = if (compact) 36.dp else 44.dp
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = entry.authorName,
                color = Color.White,
                fontSize = if (compact) 15.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (canSubscribe) {
            Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
            PillButton(
                text = if (subscribed) "✓ Вы подписаны" else "Подписаться",
                onClick = onSubscribeToggle,
                primary = !subscribed,
                compact = compact,
                focusRequester = subscribeRequester,
                onFocusState = onSubscribeFocus
            )
        }
    }
}

@Composable
private fun ShortsVideoPane(
    poster: ImageBitmap?,
    hasFrame: Boolean,
    resolving: Boolean,
    buffering: Boolean,
    paused: Boolean,
    errorVisible: Boolean,
    errorTitle: String,
    errorDetail: String,
    progress: Float,
    videoAspect: Float,
    playback: Playback,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center
) {
    BoxWithConstraints(modifier, contentAlignment = alignment) {
        val frameHeight = minOf(maxHeight, maxWidth * 16f / 9f)
        val frameWidth = frameHeight * 9f / 16f
        val shape = RoundedCornerShape(18.dp)
        Box(
            Modifier
                .size(frameWidth, frameHeight)
                .clip(shape)
                .background(Color.Black)
        ) {
            BoxWithConstraints(Modifier.matchParentSize()) {
                val aspect = if (videoAspect > 0f) videoAspect.coerceIn(0.2f, 3f) else 9f / 16f
                val boxAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 9f / 16f
                val videoModifier = if (aspect < boxAspect) {
                    Modifier.fillMaxHeight().aspectRatio(aspect)
                } else {
                    Modifier.fillMaxWidth().aspectRatio(aspect)
                }
                AndroidView(
                    modifier = videoModifier.align(Alignment.Center),
                    factory = { c ->
                        TextureView(c).apply {
                            clipToOutline = true
                            outlineProvider = object : ViewOutlineProvider() {
                                override fun getOutline(view: View, outline: Outline) {
                                    val r = 18f * c.resources.displayMetrics.density
                                    outline.setRoundRect(0, 0, view.width, view.height, r)
                                }
                            }
                            playback.player.setVideoTextureView(this)
                        }
                    },
                    onRelease = { tv ->
                        runCatching { playback.player.clearVideoTextureView(tv) }
                    }
                )
            }

            // Обложка поверх чёрного кадра, пока не пришёл первый кадр потока.
            if (!hasFrame && !errorVisible && poster != null) {
                Image(
                    bitmap = poster,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                    alpha = 0.96f
                )
            }

            if (resolving || (buffering && !errorVisible)) {
                Box(
                    Modifier
                        .matchParentSize()
                        .background(if (hasFrame) Color.Transparent else Color.Black.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = KwAccent,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            if (paused && hasFrame && !errorVisible && !resolving) {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Pause,
                            contentDescription = "Пауза",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }

            if (errorVisible) {
                Column(
                    Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = 0.80f))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = errorTitle,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = errorDetail,
                        color = KwTextDim,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "OK — повторить",
                        color = KwTextDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (!errorVisible && hasFrame) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.20f))
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .background(KwAccent)
                    )
                }
            }

            // Контур в цвете выбранной темы поверх кадра.
            Box(
                Modifier
                    .matchParentSize()
                    .border(2.dp, KwAccent.copy(alpha = 0.9f), shape)
            )
        }
    }
}
