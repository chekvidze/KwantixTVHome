package ru.kwantix.home

import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlinx.coroutines.delay

private const val MAX_RECENT = 16
private val HERO_RATING_REGEX = Regex("^\\d{1,2}[.,]\\d$")

/** Порядок плиток на главной: сохранённый порядок пакетов, новые приложения — в конце. */
private fun orderRecentApps(recent: List<RecentEntry>, homeOrder: List<String>): List<RankedApp> {
    val apps = recent.mapNotNull { it.app }
    if (homeOrder.isEmpty()) return apps
    val rank = HashMap<String, Int>(homeOrder.size * 2)
    homeOrder.forEachIndexed { index, pkg ->
        rank.putIfAbsent(pkg, index)
    }
    return apps.sortedBy { rank[it.app.packageName] ?: Int.MAX_VALUE }
}

private data class HomeRecommendationEntry(
    val channel: RecommendationChannel,
    val appLabel: String,
    val posterStyle: Boolean
)

/** Порядок сервисов на главной: RuTube, YouTube, Okko, Wink, затем остальные приложения. */
private fun buildHomeRecommendations(groups: List<RecommendationGroup>): List<HomeRecommendationEntry> {
    fun priority(group: RecommendationGroup): Int {
        val key = (group.packageName + " " + group.label).lowercase(Locale.ROOT)
        return when {
            key.contains("rutube") || key.contains("рутуб") -> 0
            key.contains("youtube") || key.contains("ютуб") -> 1
            key.contains("okko") || key.contains("окко") -> 2
            key.contains("wink") || key.contains("винк") || key.contains("rt.video") -> 3
            else -> 4
        }
    }
    fun isOwnIptv(group: RecommendationGroup): Boolean {
        val key = (group.packageName + " " + group.label).lowercase(Locale.ROOT)
        return key.contains("kwantix") || key.contains("iptv")
    }

    val out = ArrayList<HomeRecommendationEntry>(48)
    val sorted = groups
        .filter { it.channels.isNotEmpty() && !isOwnIptv(it) }
        .sortedBy { priority(it) }
    for (group in sorted) {
        if (out.size >= 48) break
        val poster = group.usesPosterCards()
        val recommended = group.channels.filter { it.recommended }
        val source = if (recommended.isNotEmpty()) recommended else group.channels
        val room = (48 - out.size).coerceAtLeast(0)
        source.take(minOf(room, 12)).forEach { channel ->
            out.add(
                HomeRecommendationEntry(
                    channel = channel,
                    appLabel = group.label,
                    posterStyle = poster
                )
            )
        }
    }
    return out
}

@Composable
fun HomeScreen(
    featured: FeaturedItem?,
    recommendations: List<RecommendationGroup>,
    recent: List<RecentEntry>,
    loaded: Boolean,
    weather: WeatherNow? = null,
    homePrefs: HomePrefs = HomePrefs(),
    homeOrder: List<String> = emptyList(),
    reorderStartPkg: String? = null,
    onReorderStartConsumed: () -> Unit = {},
    onSaveOrder: (List<String>) -> Unit = {},
    onLaunchFeatured: (FeaturedItem) -> Unit,
    onOpenRecommendation: (RecommendationChannel) -> Unit,
    onLaunch: (AppItem) -> Unit,
    onAppLongPress: (AppItem) -> Unit,
    onOpenApps: () -> Unit,
    onOpenLayoutSettings: () -> Unit = {},
    onContentFocused: () -> Unit
) {
    val heroButtonFr = remember { FocusRequester() }
    val firstRecentFr = remember { FocusRequester() }
    val reorderFocusFr = remember { FocusRequester() }
    val view = LocalView.current
    val orderedRecentApps = remember(recent, homeOrder) { orderRecentApps(recent, homeOrder) }
    var reorderMode by remember { mutableStateOf(false) }
    var reorderTargetPkg by remember { mutableStateOf<String?>(null) }
    var reorderPkgs by remember { mutableStateOf<List<String>>(emptyList()) }
    val homeApps = remember(orderedRecentApps, reorderMode, reorderPkgs) {
        if (!reorderMode) {
            orderedRecentApps
        } else {
            val byPkg = orderedRecentApps.associateBy { it.app.packageName }
            reorderPkgs.mapNotNull { byPkg[it] } +
                orderedRecentApps.filter { it.app.packageName !in reorderPkgs }
        }
    }

    val finishReorder: () -> Unit = {
        if (reorderMode) {
            reorderMode = false
            reorderTargetPkg = null
            reorderPkgs = emptyList()
        }
    }
    val moveReorderTarget: (Int) -> Unit = { delta ->
        val pkg = reorderTargetPkg
        if (pkg != null) {
            val list = reorderPkgs.toMutableList()
            val from = list.indexOf(pkg)
            val to = from + delta
            if (from >= 0 && to in list.indices) {
                val tmp = list[from]
                list[from] = list[to]
                list[to] = tmp
                reorderPkgs = list
                onSaveOrder(list)
            }
        }
    }

    LaunchedEffect(reorderStartPkg) {
        val pkg = reorderStartPkg ?: return@LaunchedEffect
        val pkgs = orderedRecentApps.map { it.app.packageName }
        if (homePrefs.showApps && pkg in pkgs) {
            reorderPkgs = pkgs
            reorderTargetPkg = pkg
            reorderMode = true
        }
        onReorderStartConsumed()
    }

    LaunchedEffect(homePrefs.showApps) {
        if (!homePrefs.showApps) finishReorder()
    }

    LaunchedEffect(reorderMode, reorderTargetPkg) {
        if (reorderMode && reorderTargetPkg != null) {
            requestFocusNow(view, reorderFocusFr, 40L)
        }
    }

    BackHandler(enabled = reorderMode) {
        finishReorder()
    }
    val recEntries = remember(recommendations) { buildHomeRecommendations(recommendations) }
    val heroEntries = remember(recEntries) {
        val withImage = recEntries.filter { !it.channel.imageUri.isNullOrBlank() }
        if (withImage.isNotEmpty()) withImage else recEntries
    }
    val initialHeroIndex = remember(heroEntries) {
        heroEntries.indexOfFirst { it.channel.recommended }.let { if (it >= 0) it else 0 }
    }
    var heroIndex by remember(heroEntries) { mutableStateOf(initialHeroIndex) }
    val safeHeroIndex = if (heroEntries.isEmpty()) 0 else heroIndex.coerceIn(0, heroEntries.size - 1)
    val heroEntry = heroEntries.getOrNull(safeHeroIndex)
    val heroItem = remember(heroEntry, featured) {
        heroEntry?.let { entry ->
            val channel = entry.channel
            val subtitle = channel.subtitle?.trim().orEmpty()
            val isWatchNext = channel.watchNext != null
            val meta = if (isWatchNext && subtitle.isNotEmpty()) {
                "${entry.appLabel} · $subtitle"
            } else {
                entry.appLabel
            }
            val description = if (isWatchNext) {
                "Продолжите просмотр в приложении «${entry.appLabel}» с того места, где остановились."
            } else {
                subtitle.ifEmpty { "Рекомендация из приложения «${entry.appLabel}»." }
            }
            FeaturedItem(
                kind = FeaturedKind.App,
                title = channel.name,
                description = description,
                meta = meta,
                badge = "РЕКОМЕНДАЦИЯ",
                posterUri = channel.imageUri,
                actionLabel = "Смотреть",
                packageName = channel.packageName.ifBlank { null }
            )
        } ?: featured
    }
    val heroRecommendation = heroEntry?.channel
    var focusedTargetKey by remember { mutableStateOf<String?>(null) }
    var lastHeroStepAt by remember { mutableStateOf(0L) }
    val stepHero: (Int) -> Unit = { delta ->
        val count = heroEntries.size
        if (count > 1) {
            val current = heroIndex.coerceIn(0, count - 1)
            heroIndex = (current + delta + count) % count
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) {
                    return@onPreviewKeyEvent false
                }
                if (reorderMode) {
                    when (event.nativeKeyEvent.keyCode) {
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                            moveReorderTarget(-1)
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                            moveReorderTarget(1)
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_NUMPAD_ENTER,
                        AndroidKeyEvent.KEYCODE_BACK -> {
                            finishReorder()
                            true
                        }
                        AndroidKeyEvent.KEYCODE_DPAD_UP,
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> true
                        else -> false
                    }
                } else if (focusedTargetKey == "hero" && heroEntries.size > 1) {
                    when (event.nativeKeyEvent.keyCode) {
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val nowMs = System.currentTimeMillis()
                            if (event.nativeKeyEvent.repeatCount == 0 ||
                                nowMs - lastHeroStepAt >= 320L
                            ) {
                                lastHeroStepAt = nowMs
                                stepHero(
                                    if (event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                                )
                            }
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            }
    ) {
        val compact = maxHeight < 520.dp
        val edge = if (compact) 24.dp else 30.dp
        val showHeroSection = homePrefs.showHero && heroItem != null
        val showAppsSection = homePrefs.showApps && recent.isNotEmpty()
        val showClockSection = homePrefs.showClock || (homePrefs.showWeather && weather != null)
        when {
            !loaded -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Загружаем приложения…", color = KwTextDim, fontSize = 15.sp)
                }
            }
            !homePrefs.hasVisibleContent -> HomeHiddenView(onOpenLayoutSettings = onOpenLayoutSettings)
            !showHeroSection && !showAppsSection && !showClockSection -> EmptyAppsView()
            else -> {
                // Живой фон: медленный градиент с цветовыми пятнами, приглушённый под карточками.
                LivingBackground(Modifier.fillMaxSize())

                if (showHeroSection) {
                    // Full-bleed artwork, like streaming TV launchers: poster fills the content area.
                    HomeBackdrop(heroItem, compact)

                    // Readability scrims: fade the artwork into the theme background on the left and bottom.
                    val scrim = if (KwIsLight) KwBg else Color.Black
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    0.00f to scrim.copy(alpha = 0.96f),
                                    0.26f to scrim.copy(alpha = 0.90f),
                                    0.46f to scrim.copy(alpha = 0.64f),
                                    0.66f to scrim.copy(alpha = 0.20f),
                                    0.86f to scrim.copy(alpha = 0.12f),
                                    1.00f to scrim.copy(alpha = 0.48f)
                                )
                            )
                    )
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.00f to scrim.copy(alpha = 0.34f),
                                    0.18f to scrim.copy(alpha = 0.08f),
                                    0.48f to scrim.copy(alpha = 0.10f),
                                    0.72f to scrim.copy(alpha = 0.66f),
                                    0.87f to scrim.copy(alpha = 0.94f),
                                    1.00f to scrim.copy(alpha = 1.00f)
                                )
                            )
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = if (compact) 8.dp else 12.dp,
                        bottom = 22.dp
                    )
                ) {
                    if (showHeroSection) {
                        item(key = "hero") {
                            HomeHero(
                                item = heroItem,
                                compact = compact,
                                pageCount = heroEntries.size,
                                pageIndex = safeHeroIndex,
                                buttonFocusRequester = heroButtonFr,
                                onAction = {
                                    if (heroRecommendation != null) {
                                        onOpenRecommendation(heroRecommendation)
                                    } else {
                                        onLaunchFeatured(heroItem)
                                    }
                                },
                                onLongClick = heroItem.app?.let { app -> { onAppLongPress(app) } },
                                onFocused = onContentFocused,
                                onFocusState = { focused ->
                                    if (focused) {
                                        focusedTargetKey = "hero"
                                    } else if (focusedTargetKey == "hero") {
                                        focusedTargetKey = null
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = edge,
                                        end = edge,
                                        top = if (compact) 6.dp else 10.dp,
                                        bottom = if (compact) 18.dp else 26.dp
                                    )
                            )
                        }
                    }

                    if (showAppsSection) {
                        item(key = "recent") {
                            Column(Modifier.fillMaxWidth()) {
                                Spacer(Modifier.height(if (compact) 16.dp else 22.dp))
                                Text(
                                    text = if (reorderMode) "Приложения · перестановка" else "Приложения",
                                    color = KwText,
                                    fontSize = if (compact) 18.sp else 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.2).sp,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = edge)
                                )
                                Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
                                HomePostersRow(
                                    apps = homeApps.take(MAX_RECENT),
                                    compact = compact,
                                    edge = edge,
                                    firstFocusRequester = if (!showHeroSection && !reorderMode) {
                                        firstRecentFr
                                    } else {
                                        null
                                    },
                                    reordering = reorderMode,
                                    reorderTargetPkg = reorderTargetPkg,
                                    reorderFocusRequester = reorderFocusFr,
                                    onLaunch = onLaunch,
                                    onLongPress = onAppLongPress,
                                    onOpenApps = onOpenApps,
                                    onFocused = onContentFocused,
                                    onTargetFocusState = { focused ->
                                        if (focused) {
                                            focusedTargetKey = "recent0"
                                        } else if (focusedTargetKey == "recent0") {
                                            focusedTargetKey = null
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                if (showClockSection) {
                    HomeClock(
                        weather = if (homePrefs.showWeather) weather else null,
                        showClock = homePrefs.showClock,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(
                                top = if (compact) 14.dp else 22.dp,
                                end = if (compact) 24.dp else 32.dp
                            )
                    )
                }

                LaunchedEffect(loaded, showHeroSection, showAppsSection, heroItem?.title, homeApps.size) {
                    if (!loaded || reorderMode) return@LaunchedEffect
                    val key = when {
                        showHeroSection -> "hero"
                        showAppsSection && homeApps.isNotEmpty() -> "recent0"
                        else -> return@LaunchedEffect
                    }
                    val target = if (key == "hero") heroButtonFr else firstRecentFr
                    // Холодный старт: окно получает фокус не сразу, поэтому ждём готовность
                    // и повторяем запрос только пока первый элемент реально не получит фокус.
                    requestFocusWhenReady(
                        view = view,
                        requester = target,
                        isFocused = { focusedTargetKey == key },
                        initialDelayMs = 50L,
                        retryDelayMs = 90L,
                        timeoutMs = 2_400L
                    )
                }

                if (reorderMode) {
                    Row(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = if (compact) 10.dp else 18.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.80f))
                            .border(1.dp, KwGold.copy(alpha = 0.55f), RoundedCornerShape(50))
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Перестановка плиток · ◀ ▶ — переместить · OK — готово",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/** Стеклянная пилюля часов и погоды в правом верхнем углу главной. */
@Composable
private fun HomeClock(weather: WeatherNow?, showClock: Boolean = true, modifier: Modifier = Modifier) {
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            val wait = 30_000L - (value % 30_000L) + 50L
            delay(wait.coerceAtLeast(250L))
        }
    }
    val shape = RoundedCornerShape(50)
    val isLight = KwIsLight
    Row(
        modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    if (isLight) {
                        listOf(
                            Color.White.copy(alpha = 0.80f),
                            Color(0xFFE7ECF4).copy(alpha = 0.64f)
                        )
                    } else {
                        listOf(
                            Color.White.copy(alpha = 0.13f),
                            Color.White.copy(alpha = 0.05f)
                        )
                    }
                )
            )
            .border(1.dp, kwHairline(0.20f), shape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (weather != null) {
            WeatherGlyph(
                icon = weather.icon,
                description = weather.description,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = formatTemp(weather.tempC),
                color = KwText,
                fontSize = 14.sp,
                fontWeight = FontWeight.Black,
                maxLines = 1
            )
            if (showClock) {
                Spacer(Modifier.width(9.dp))
                Box(
                    Modifier
                        .width(1.dp)
                        .height(14.dp)
                        .background(kwHairline(0.24f))
                )
                Spacer(Modifier.width(9.dp))
            }
        }
        if (showClock) {
            Text(
                text = formatClock(now),
                color = KwText.copy(alpha = 0.95f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun HomeBackdrop(featured: FeaturedItem?, compact: Boolean) {
    val poster = rememberPoster(featured?.posterUri)
    val appBanner = featured?.app?.banner
    val appIcon = featured?.app?.icon
    val transition = rememberInfiniteTransition(label = "heroKenBurns")
    val zoom by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 26_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "heroZoom"
    )
    val artAlpha = if (KwIsLight) 0.72f else 0.88f

    Box(Modifier.fillMaxSize()) {
        when {
            poster != null -> Image(
                bitmap = poster,
                contentDescription = featured?.title,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        alpha = artAlpha
                    },
                contentScale = ContentScale.Crop
            )
            appBanner != null -> Image(
                bitmap = appBanner,
                contentDescription = featured?.title,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        alpha = artAlpha
                    },
                contentScale = ContentScale.Crop
            )
            appIcon != null -> Image(
                bitmap = appIcon,
                contentDescription = featured?.title,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = if (compact) 48.dp else 96.dp)
                    .fillMaxHeight(if (compact) 0.58f else 0.62f)
                    .aspectRatio(1f)
                    .graphicsLayer { alpha = artAlpha },
                contentScale = ContentScale.Fit
            )
        }
    }
}

@Composable
private fun HomeHero(
    item: FeaturedItem,
    compact: Boolean,
    pageCount: Int,
    pageIndex: Int,
    buttonFocusRequester: FocusRequester,
    onAction: () -> Unit,
    onLongClick: (() -> Unit)?,
    onFocused: () -> Unit,
    onFocusState: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val description = item.description?.takeIf { it.isNotBlank() } ?: when (item.kind) {
        FeaturedKind.Channels -> "Смотрите прямо сейчас во встроенном IPTV-плеере."
        FeaturedKind.WatchNext -> "Продолжите просмотр с того места, где остановились."
        FeaturedKind.App -> ""
    }

    Column(modifier, horizontalAlignment = Alignment.Start) {
        if (!item.badge.isNullOrBlank()) {
            Text(
                text = item.badge!!.uppercase(),
                color = KwText.copy(alpha = 0.72f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.8.sp,
                maxLines = 1
            )
            Spacer(Modifier.height(if (compact) 4.dp else 5.dp))
        }
        Text(
            text = item.title,
            color = KwText,
            fontSize = if (compact) 36.sp else 44.sp,
            lineHeight = if (compact) 38.sp else 46.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.8).sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 470.dp)
        )
        val meta = item.meta?.trim().orEmpty()
        if (meta.isNotEmpty()) {
            Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
            HeroMetaLine(meta = meta, compact = compact)
        }
        if (description.isNotBlank()) {
            Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
            Text(
                text = description,
                color = KwText.copy(alpha = 0.94f),
                fontSize = if (compact) 13.sp else 14.5.sp,
                lineHeight = if (compact) 17.sp else 19.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 420.dp)
            )
        }
        Spacer(Modifier.height(if (compact) 24.dp else 42.dp))
        Box(Modifier.fillMaxWidth()) {
            PillButton(
                text = item.actionLabel,
                onClick = onAction,
                onLongClick = onLongClick,
                compact = compact,
                focusRequester = buttonFocusRequester,
                onFocused = onFocused,
                onFocusState = onFocusState
            )
            if (pageCount > 1) {
                HeroPageDots(
                    count = pageCount,
                    index = pageIndex,
                    compact = compact,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = if (compact) 12.dp else 300.dp)
                )
            }
        }
    }
}

/** Точки-индикаторы рекомендаций на главной; длинный список показывается окном вокруг активной. */
@Composable
private fun HeroPageDots(
    count: Int,
    index: Int,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    if (count <= 1) return
    val maxVisible = 7
    val visible = minOf(count, maxVisible)
    val start = (index - visible / 2).coerceIn(0, count - visible)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp)
    ) {
        for (i in start until start + visible) {
            val active = i == index
            Box(
                Modifier
                    .width(if (active) 16.dp else 4.dp)
                    .height(if (active) 5.dp else 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (active) KwText else KwText.copy(alpha = 0.42f))
            )
        }
    }
}

/** Meta line: a leading numeric rating (e.g. 8.2) is green, the rest is light. */
@Composable
private fun HeroMetaLine(meta: String, compact: Boolean) {
    val parts = meta.split("·").map { it.trim() }.filter { it.isNotEmpty() }
    val first = parts.firstOrNull()
    val ratingFirst = first != null && HERO_RATING_REGEX.matches(first)
    val annotated = buildAnnotatedString {
        if (ratingFirst && first != null) {
            withStyle(SpanStyle(color = KwRating, fontWeight = FontWeight.Bold)) {
                append(first)
            }
            parts.drop(1).forEach { part ->
                withStyle(SpanStyle(color = KwText.copy(alpha = 0.88f))) {
                    append(" · $part")
                }
            }
        } else {
            withStyle(SpanStyle(color = KwText.copy(alpha = 0.88f))) {
                append(parts.joinToString(" · "))
            }
        }
    }
    Text(
        text = annotated,
        fontSize = if (compact) 12.sp else 13.sp,
        lineHeight = if (compact) 15.sp else 17.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 560.dp)
    )
}

@Composable
private fun HomePostersRow(
    apps: List<RankedApp>,
    compact: Boolean,
    edge: Dp,
    firstFocusRequester: FocusRequester?,
    reordering: Boolean,
    reorderTargetPkg: String?,
    reorderFocusRequester: FocusRequester?,
    onLaunch: (AppItem) -> Unit,
    onLongPress: (AppItem) -> Unit,
    onOpenApps: () -> Unit,
    onFocused: () -> Unit,
    onTargetFocusState: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val posterWidth = if (compact) 132.dp else 144.dp
    LazyRow(
        modifier = modifier.padding(vertical = 4.dp),
        contentPadding = PaddingValues(horizontal = edge),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp)
    ) {
        itemsIndexed(
            items = apps,
            key = { _, item -> "a_${item.app.packageName}" }
        ) { index, rankedApp ->
            val isReorderTarget = reordering && rankedApp.app.packageName == reorderTargetPkg
            HomePosterCard(
                title = rankedApp.app.label,
                posterUri = null,
                app = rankedApp.app,
                width = posterWidth,
                compact = compact,
                focusRequester = when {
                    isReorderTarget -> reorderFocusRequester
                    index == 0 -> firstFocusRequester
                    else -> null
                },
                onFocused = onFocused,
                onFocusState = if (index == 0) onTargetFocusState else null,
                onClick = { onLaunch(rankedApp.app) },
                onLongClick = if (reordering) null else { { onLongPress(rankedApp.app) } },
                reorderTarget = isReorderTarget,
                dimmed = reordering && !isReorderTarget
            )
        }
        item(key = "__all_apps__") {
            AllAppsPosterCard(
                width = posterWidth,
                compact = compact,
                onClick = onOpenApps,
                onFocused = onFocused
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomePosterCard(
    title: String,
    posterUri: String?,
    app: AppItem?,
    width: Dp,
    compact: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onFocusState: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    progress: Float? = null,
    reorderTarget: Boolean = false,
    dimmed: Boolean = false
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused || reorderTarget) 1.06f else 1f,
        animationSpec = tween(140),
        label = "homePosterScale"
    )
    val shape = RoundedCornerShape(if (compact) 9.dp else 10.dp)
    val poster = rememberPoster(posterUri)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

    Column(
        modifier = Modifier
            .width(width)
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusState?.invoke(it.isFocused)
                if (it.isFocused) onFocused()
            }
            .kwClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = if (dimmed) 0.58f else 1f
                }
                .clip(shape)
                .background(KwSurface)
                .border(
                    width = when {
                        reorderTarget -> 3.dp
                        focused -> 2.dp
                        else -> 1.dp
                    },
                    color = when {
                        reorderTarget -> KwGold
                        focused -> KwText
                        else -> kwHairline(0.08f)
                    },
                    shape = shape
                ),
            contentAlignment = Alignment.Center
        ) {
            val banner = app?.banner
            val icon = app?.icon
            when {
                poster != null -> Image(
                    bitmap = poster,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                banner != null -> Image(
                    bitmap = banner,
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                icon != null -> Image(
                    bitmap = icon,
                    contentDescription = title,
                    modifier = Modifier.fillMaxHeight(0.62f).aspectRatio(1f),
                    contentScale = ContentScale.Fit
                )
                else -> Text(
                    text = title.trim().take(1).uppercase().ifBlank { "ТВ" },
                    color = KwText,
                    fontSize = if (compact) 24.sp else 28.sp,
                    fontWeight = FontWeight.Black
                )
            }
            progress?.let { value ->
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.45f))
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(value.coerceIn(0f, 1f))
                            .fillMaxSize()
                            .background(Color.White)
                    )
                }
            }
        }
        Spacer(Modifier.height(if (compact) 4.dp else 5.dp))
        Text(
            text = title,
            color = if (focused || reorderTarget) KwText else KwText.copy(alpha = 0.86f),
            fontSize = if (compact) 11.5.sp else 12.5.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
    }
}

@Composable
private fun AllAppsPosterCard(
    width: Dp,
    compact: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(140),
        label = "homeAllAppsScale"
    )
    val shape = RoundedCornerShape(if (compact) 9.dp else 10.dp)

    Column(
        modifier = Modifier
            .width(width)
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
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
                .background(KwSurface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) KwText else kwHairline(0.08f),
                    shape = shape
                ),
            contentAlignment = Alignment.Center
        ) {
            AppsGlyph(
                modifier = Modifier.size(if (compact) 28.dp else 34.dp),
                tint = KwText.copy(alpha = 0.92f)
            )
        }
        Spacer(Modifier.height(if (compact) 4.dp else 5.dp))
        Text(
            text = "Все приложения",
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = if (compact) 11.5.sp else 12.5.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
    }
}

@Composable
private fun HomeHiddenView(onOpenLayoutSettings: () -> Unit) {
    val view = LocalView.current
    val actionFr = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = actionFr, delayMs = 80L)
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(KwBg),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Все разделы главной скрыты",
                color = KwText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Включите нужные блоки в настройках главного экрана",
                color = KwTextDim,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(16.dp))
            PillButton(
                text = "Настроить главную",
                onClick = onOpenLayoutSettings,
                focusRequester = actionFr
            )
        }
    }
}

@Composable
private fun EmptyAppsView() {
    Box(
        Modifier
            .fillMaxSize()
            .background(KwBg),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AppsGlyph(Modifier.size(52.dp), tint = KwTextDim)
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Приложения не найдены",
                color = KwText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Установите приложения — они появятся на этом экране",
                color = KwTextDim,
                fontSize = 13.sp
            )
        }
    }
}
