package ru.kwantix.home

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlinx.coroutines.delay

private const val CHANNELS_PREFS = "kwantix_channels_ui"
private const val KEY_SELECTED_CATEGORY = "selected_category"
internal const val KEY_ALL_CATEGORY = "__all__"
private const val OTHER_CATEGORY_TITLE = "Другие"
private val CARD_BADGE_SIZE = 40.dp
private val CARD_SHAPE = RoundedCornerShape(12.dp)
private val CARD_BG_BRUSH = Brush.verticalGradient(listOf(Color(0xFF232327), Color(0xFF171719)))
private val CARD_PREVIEW_BRUSH = Brush.linearGradient(listOf(Color(0xFF3A3A42), Color(0xFF1E1E24)))
private val CARD_PREVIEW_SCRIM = Brush.verticalGradient(
    listOf(
        Color.Black.copy(alpha = 0.22f),
        Color.Black.copy(alpha = 0.10f),
        Color(0xFF141416).copy(alpha = 0.72f)
    )
)
private val CARD_BADGE_BRUSH = Brush.verticalGradient(listOf(Color(0xFF3F3F47), Color(0xFF242428)))
private val CARD_META_COLOR = Color(0xFF9C9CA6)
private val PARENS_RE = Regex("""\([^)]*\)|（[^）]*）""")
private val SPACES_RE = Regex("\\s+")

internal data class ChannelCategory(
    val key: String,
    val title: String,
    val count: Int
)

internal data class ChannelIndex(
    val categories: List<ChannelCategory>,
    val buckets: Map<String, List<HomeChannel>>
)

/**
 * Название категории из group-title плейлиста: убираем эмодзи, пометки «(VPN)»
 * и лишние знаки, чтобы вкладки выглядели аккуратно («Wink (VPN 🇷🇺)» → «Wink»).
 */
internal fun cleanChannelGroup(raw: String): String {
    val withoutParens = PARENS_RE.replace(raw, " ")
    val sb = StringBuilder()
    var i = 0
    while (i < withoutParens.length) {
        val cp = withoutParens.codePointAt(i)
        val step = Character.charCount(cp)
        val keep = when {
            Character.isLetter(cp) -> true
            Character.isDigit(cp) -> true
            Character.isWhitespace(cp) -> true
            cp == '-'.code || cp == '_'.code || cp == '.'.code || cp == '+'.code ||
                cp == '&'.code || cp == '/'.code || cp == '\''.code || cp == '’'.code -> true
            else -> false
        }
        if (keep) sb.appendCodePoint(if (Character.isWhitespace(cp)) ' '.code else cp)
        i += step
    }
    val title = SPACES_RE.replace(sb.toString(), " ").trim {
        it == ' ' || it == '-' || it == '_' || it == '.' || it == '/' || it == '&' || it == '+'
    }
    return title.ifEmpty { OTHER_CATEGORY_TITLE }
}

internal fun channelCategoryKey(channel: HomeChannel): String =
    cleanChannelGroup(channel.group).lowercase(Locale.ROOT)

internal fun buildChannelIndex(channels: List<HomeChannel>): ChannelIndex {
    if (channels.isEmpty()) {
        return ChannelIndex(
            categories = listOf(ChannelCategory(KEY_ALL_CATEGORY, "Все", 0)),
            buckets = mapOf(KEY_ALL_CATEGORY to emptyList())
        )
    }
    val titles = LinkedHashMap<String, String>()
    val counts = HashMap<String, Int>()
    val buckets = HashMap<String, MutableList<HomeChannel>>()
    val all = ArrayList<HomeChannel>(channels.size)
    buckets[KEY_ALL_CATEGORY] = all
    for (channel in channels) {
        val title = cleanChannelGroup(channel.group)
        val key = title.lowercase(Locale.ROOT)
        titles.putIfAbsent(key, title)
        counts[key] = (counts[key] ?: 0) + 1
        buckets.getOrPut(key) { ArrayList() }.add(channel)
        all.add(channel)
    }
    val groups = counts.entries.map { (key, count) ->
        ChannelCategory(key = key, title = titles[key] ?: key, count = count)
    }.sortedWith(
        compareBy<ChannelCategory> { if (it.title == OTHER_CATEGORY_TITLE) 1 else 0 }
            .thenByDescending { it.count }
            .thenBy { it.title.lowercase(Locale.ROOT) }
    )
    val categories = listOf(ChannelCategory(KEY_ALL_CATEGORY, "Все", channels.size)) + groups
    return ChannelIndex(categories = categories, buckets = buckets)
}

private fun remainingChannelTime(ms: Long): String {
    val totalMinutes = ((ms.coerceAtLeast(0L) + 59_999L) / 60_000L).coerceAtLeast(1L).toInt()
    return if (totalMinutes >= 60) {
        val h = totalMinutes / 60
        val m = totalMinutes % 60
        if (m > 0) "Ещё $h ч $m мин" else "Ещё $h ч"
    } else {
        "Ещё $totalMinutes ${pluralRu(totalMinutes, "минута", "минуты", "минут")}"
    }
}

@Composable
fun ChannelsScreen(
    info: ChannelsInfo,
    isChannelLocked: (HomeChannel) -> Boolean = { false },
    onOpenChannel: (HomeChannel) -> Unit,
    onChannelLongPress: (HomeChannel) -> Unit = {},
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    var showGuide by remember { mutableStateOf(false) }
    if (showGuide) {
        TvGuideScreen(
            info = info,
            isChannelLocked = isChannelLocked,
            onOpenChannel = onOpenChannel,
            onClose = { showGuide = false },
            onContentFocused = onContentFocused
        )
        return
    }
    val prefs = remember(context) {
        context.getSharedPreferences(CHANNELS_PREFS, Context.MODE_PRIVATE)
    }
    val hasChannels = info.channels.isNotEmpty()
    val channelIndex = remember(info.channels) { buildChannelIndex(info.channels) }
    val categories = channelIndex.categories
    var selectedCategory by remember {
        mutableStateOf(prefs.getString(KEY_SELECTED_CATEGORY, KEY_ALL_CATEGORY) ?: KEY_ALL_CATEGORY)
    }
    val categoryKeys = remember(categories) { categories.map { it.key }.toSet() }
    val effectiveCategory = if (selectedCategory in categoryKeys) selectedCategory else KEY_ALL_CATEGORY
    val shownChannels = remember(channelIndex, effectiveCategory) {
        channelIndex.buckets[effectiveCategory] ?: emptyList()
    }
    val activeCategory = categories.firstOrNull { it.key == effectiveCategory } ?: categories.first()

    LaunchedEffect(categoryKeys, hasChannels) {
        if (hasChannels && selectedCategory !in categoryKeys) {
            selectedCategory = KEY_ALL_CATEGORY
            prefs.edit().putString(KEY_SELECTED_CATEGORY, KEY_ALL_CATEGORY).apply()
        }
    }

    val selectCategory: (String) -> Unit = { key ->
        if (key != selectedCategory) {
            selectedCategory = key
            prefs.edit().putString(KEY_SELECTED_CATEGORY, key).apply()
        }
    }

    var showCategoryDialog by remember { mutableStateOf(false) }
    var restoreFocusTick by remember { mutableStateOf(0) }
    var focusedCardId by remember { mutableStateOf<Int?>(null) }
    val firstCardFr = remember { FocusRequester() }
    val categoriesBtnFr = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val tabsState = rememberLazyListState()
    // Часы обновляем реже: карточки перерисовываются только в небольших дочерних
    // компонентах (время/прогресс), а не всей сеткой во время прокрутки.
    val nowState = produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            delay(30_000L)
            value = System.currentTimeMillis()
        }
    }

    // При смене категории возвращаем сетку в начало.
    LaunchedEffect(effectiveCategory) {
        if (hasChannels) {
            runCatching { gridState.scrollToItem(0) }
        }
    }

    // Показываем в ленте вкладок выбранную категорию (если она сохранена с прошлого запуска).
    LaunchedEffect(hasChannels) {
        if (!hasChannels) return@LaunchedEffect
        val index = categories.indexOfFirst { it.key == effectiveCategory }
        if (index > 0) {
            runCatching { tabsState.scrollToItem((index - 1).coerceAtLeast(0)) }
        }
    }

    // После закрытия списка категорий возвращаем фокус на кнопку его открытия.
    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            requestFocusNow(view = view, requester = categoriesBtnFr, delayMs = 90L)
        }
    }

    // Первичный фокус — на первую карточку канала (как и раньше в разделе «Каналы»).
    LaunchedEffect(hasChannels, info.activePlaylistId, info.source) {
        if (!hasChannels) return@LaunchedEffect
        requestFocusWhenReady(
            view = view,
            requester = firstCardFr,
            isFocused = { focusedCardId != null },
            initialDelayMs = 60L,
            retryDelayMs = 110L,
            timeoutMs = 2_400L
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 500.dp
        val columns = when {
            maxWidth >= 700.dp -> 4
            maxWidth >= 480.dp -> 3
            else -> 2
        }
        val gridSpacing = if (compact) 8.dp else 10.dp
        Column(Modifier.fillMaxSize()) {
            TopBar()
            if (hasChannels) {
                CategoriesRow(
                    categories = categories,
                    selectedKey = effectiveCategory,
                    tabsState = tabsState,
                    categoriesBtnFr = categoriesBtnFr,
                    onSelect = selectCategory,
                    onOpenDialog = { showCategoryDialog = true },
                    onOpenGuide = { showGuide = true },
                    onContentFocused = onContentFocused
                )
                CategoryInfoRow(
                    category = activeCategory,
                    shownCount = shownChannels.size,
                    statusText = channelStatusText(info),
                    compact = compact
                )
                if (shownChannels.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 30.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "В этой категории пока нет каналов",
                            color = KwTextDim,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 30.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                        verticalArrangement = Arrangement.spacedBy(gridSpacing)
                    ) {
                        items(
                            count = shownChannels.size,
                            key = { index -> shownChannels[index].id },
                            contentType = { "channel" }
                        ) { index ->
                            val channel = shownChannels[index]
                            val cardKey = channel.id
                            ChannelCard(
                                channel = channel,
                                position = index + 1,
                                nowState = nowState,
                                epgLoading = info.epgLoading,
                                categoryLabel = if (effectiveCategory == KEY_ALL_CATEGORY) {
                                    cleanChannelGroup(channel.group).takeIf { it != OTHER_CATEGORY_TITLE }
                                } else {
                                    null
                                },
                                locked = isChannelLocked(channel),
                                onClick = { onOpenChannel(channel) },
                                onLongClick = { onChannelLongPress(channel) },
                                onFocusChanged = { focused ->
                                    if (focused) {
                                        focusedCardId = cardKey
                                        onContentFocused()
                                    } else if (focusedCardId == cardKey) {
                                        focusedCardId = null
                                    }
                                },
                                focusRequester = if (index == 0) firstCardFr else null
                            )
                        }
                    }
                }
            } else {
                ScreenHeader(
                    title = "Каналы",
                    subtitle = "ТВ-каналы, прямой эфир и телепрограмма"
                )
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 30.dp)
                ) {
                    Spacer(Modifier.height(if (compact) 0.dp else 4.dp))
                    if (info.loading || info.syncing) {
                        ChannelSkeletonGrid(columns = columns, spacing = gridSpacing)
                    } else {
                        EmptyChannelsState(info = info, compact = compact)
                    }
                }
            }
        }
    }

    if (showCategoryDialog) {
        ChannelCategoriesDialog(
            categories = categories,
            selectedKey = effectiveCategory,
            onSelect = selectCategory,
            onDismiss = {
                showCategoryDialog = false
                restoreFocusTick++
            }
        )
    }
}

private fun channelStatusText(info: ChannelsInfo): String? = when {
    info.syncing || info.epgLoading -> "обновление…"
    info.epgUpdatedAt > 0L -> "телепрограмма ${formatClock(info.epgUpdatedAt)}"
    else -> null
}

@Composable
private fun CategoriesRow(
    categories: List<ChannelCategory>,
    selectedKey: String,
    tabsState: LazyListState,
    categoriesBtnFr: FocusRequester,
    onSelect: (String) -> Unit,
    onOpenDialog: () -> Unit,
    onOpenGuide: () -> Unit,
    onContentFocused: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 28.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(
            modifier = Modifier.weight(1f),
            state = tabsState,
            contentPadding = PaddingValues(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            for (category in categories) {
                item(key = category.key) {
                    CategoryTab(
                        category = category,
                        selected = category.key == selectedKey,
                        onFocused = {
                            onSelect(category.key)
                            onContentFocused()
                        },
                        onClick = { onSelect(category.key) }
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        PillButton(
            text = "Телегид",
            onClick = onOpenGuide,
            primary = false,
            compact = true,
            icon = { tint ->
                Icon(
                    imageVector = Icons.Rounded.DateRange,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            },
            onFocused = onContentFocused
        )
        Spacer(Modifier.width(8.dp))
        PillButton(
            text = "Категории",
            onClick = onOpenDialog,
            primary = false,
            compact = true,
            focusRequester = categoriesBtnFr,
            icon = { tint ->
                Icon(
                    imageVector = Icons.Rounded.GridView,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            },
            onFocused = onContentFocused
        )
    }
}

@Composable
private fun CategoryTab(
    category: ChannelCategory,
    selected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clip(shape)
            .background(
                when {
                    focused -> kwHairline(0.10f)
                    selected -> kwHairline(0.05f)
                    else -> Color.Transparent
                },
                shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = category.title,
            color = if (selected) KwText else KwTextDim.copy(alpha = 0.85f),
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier
                .width(18.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(50))
                .background(if (selected) KwText else Color.Transparent)
        )
    }
}

@Composable
private fun CategoryInfoRow(
    category: ChannelCategory,
    shownCount: Int,
    statusText: String?,
    compact: Boolean
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 30.dp, end = 34.dp, top = 3.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = category.title,
                color = KwText,
                fontSize = if (compact) 12.5.sp else 13.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "$shownCount ${pluralRu(shownCount, "канал", "канала", "каналов")}",
                color = KwTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
        if (!statusText.isNullOrBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = statusText,
                color = KwTextMuted,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun ChannelCard(
    channel: HomeChannel,
    position: Int,
    nowState: State<Long>,
    epgLoading: Boolean,
    categoryLabel: String?,
    locked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    focusRequester: FocusRequester? = null
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.035f else 1f,
        animationSpec = tween(140),
        label = "channelCardScale"
    )
    // Логотипы каналов декодируются в уменьшенном размере и с ограничением
    // параллельных загрузок, чтобы прокрутка большой сетки не подтормаживала.
    val logo = rememberChannelLogo(channel.logo)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    val showTitle = channel.currentTitle?.takeIf { it.isNotBlank() }

    Column(
        Modifier
            .fillMaxWidth()
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .clip(CARD_SHAPE)
            .background(CARD_BG_BRUSH)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color.White.copy(alpha = 0.08f),
                shape = CARD_SHAPE
            )
            .kwClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        // Превью-фон 16:9: логотип канала как приглушённая подложка, номер и круглый бейдж.
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(CARD_PREVIEW_BRUSH)
            ) {
                if (logo != null) {
                    Image(
                        bitmap = logo,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alpha = 0.42f
                    )
                } else {
                    Text(
                        text = channel.name.trim().take(1).uppercase().ifBlank { "Т" },
                        color = Color.White.copy(alpha = 0.08f),
                        fontSize = 72.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                Box(
                    Modifier
                        .matchParentSize()
                        .background(CARD_PREVIEW_SCRIM)
                )
            }

            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = position.toString(),
                    color = Color.White,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }

            if (locked) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .border(1.dp, KwGold.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 5.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Заблокирован",
                        tint = KwGold,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }

            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = CARD_BADGE_SIZE / 2f)
                    .size(CARD_BADGE_SIZE)
                    .clip(CircleShape)
                    .background(CARD_BADGE_BRUSH)
                    .border(
                        width = if (focused) 2.dp else 1.5.dp,
                        color = if (focused) Color.White else Color.White.copy(alpha = 0.82f),
                        shape = CircleShape
                    )
                    .padding(5.dp),
                contentAlignment = Alignment.Center
            ) {
                if (logo != null) {
                    Image(
                        bitmap = logo,
                        contentDescription = channel.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text(
                        text = channel.name.trim().take(1).uppercase().ifBlank { "Т" },
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1
                    )
                }
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 23.dp, bottom = 5.dp)
        ) {
            Text(
                text = channel.name,
                color = Color.White,
                fontSize = 12.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(1.dp))
            ChannelLiveMeta(
                channel = channel,
                nowState = nowState,
                categoryLabel = categoryLabel
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = showTitle ?: if (epgLoading) "Загрузка телепрограммы…" else "Без телепрограммы",
                color = if (showTitle != null) KwText.copy(alpha = 0.92f) else KwTextMuted,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = if (showTitle != null) FontWeight.Medium else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
            )
            Spacer(Modifier.height(4.dp))
            ChannelProgressBar(channel = channel, nowState = nowState)
        }
    }
}

@Composable
private fun ChannelLiveMeta(
    channel: HomeChannel,
    nowState: State<Long>,
    categoryLabel: String?
) {
    val now = nowState.value
    val live = channel.currentStart > 0L &&
        channel.currentEnd > channel.currentStart &&
        now >= channel.currentStart && now < channel.currentEnd
    val metaText = buildString {
        append(if (live) remainingChannelTime(channel.currentEnd - now) else "Прямой эфир")
        if (!categoryLabel.isNullOrBlank()) {
            append(" · ")
            append(categoryLabel)
        }
    }
    Text(
        text = metaText,
        color = CARD_META_COLOR,
        fontSize = 9.sp,
        lineHeight = 11.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ChannelProgressBar(
    channel: HomeChannel,
    nowState: State<Long>
) {
    val now = nowState.value
    val live = channel.currentStart > 0L &&
        channel.currentEnd > channel.currentStart &&
        now >= channel.currentStart && now < channel.currentEnd
    val progress = if (live) {
        ((now - channel.currentStart).toFloat() / (channel.currentEnd - channel.currentStart).toFloat())
            .coerceIn(0f, 1f)
    } else {
        0f
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.14f))
    ) {
        if (progress > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(progress)
                    .height(3.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.92f))
            )
        }
    }
}

@Composable
internal fun ChannelCategoriesDialog(
    categories: List<ChannelCategory>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val rows = remember(categories) { categories.chunked(2) }
    val selectedIndex = categories.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0)
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (selectedIndex / 2 - 1).coerceAtLeast(0)
    )
    val selectedFr = remember { FocusRequester() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogView = LocalView.current
        LaunchedEffect(Unit) {
            requestFocusNow(view = dialogView, requester = selectedFr, delayMs = 70L)
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.72f))
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(22.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Категории каналов",
                        color = KwText,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "${categories.size} ${pluralRu(categories.size, "раздел", "раздела", "разделов")}",
                        color = KwTextDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Выберите категорию — каналы сразу откроются в сетке",
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(14.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (rowIndex in rows.indices) {
                        val row = rows[rowIndex]
                        item(key = row.joinToString("|") { it.key }) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (category in row) {
                                    CategoryDialogItem(
                                        category = category,
                                        selected = category.key == selectedKey,
                                        onClick = {
                                            onSelect(category.key)
                                            onDismiss()
                                        },
                                        focusRequester = if (category.key == selectedKey) selectedFr else null,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (row.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryDialogItem(
    category: ChannelCategory,
    selected: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester?,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.02f else 1f,
        animationSpec = tween(120),
        label = "categoryItemScale"
    )
    val shape = RoundedCornerShape(12.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Row(
        modifier
            .height(42.dp)
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(
                when {
                    focused -> KwText
                    selected -> KwSurfaceHi
                    else -> kwHairline(0.05f)
                },
                shape
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> KwText
                    selected -> kwHairline(0.35f)
                    else -> kwHairline(0.07f)
                },
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = category.title,
            color = when {
                focused -> KwOnLight
                selected -> KwText
                else -> KwText
            },
            fontSize = 13.5.sp,
            fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = category.count.toString(),
            color = if (focused) KwOnLight.copy(alpha = 0.65f) else KwTextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun ChannelSkeletonGrid(columns: Int, spacing: Dp) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(spacing)
    ) {
        repeat(2) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing)
            ) {
                repeat(columns) {
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(KwSurface)
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .background(KwSurfaceHi.copy(alpha = 0.55f))
                        )
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(0.62f)
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(kwHairline(0.08f))
                            )
                            Spacer(Modifier.height(8.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth(0.85f)
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(kwHairline(0.06f))
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth(0.70f)
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(kwHairline(0.05f))
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyChannelsState(
    info: ChannelsInfo,
    compact: Boolean
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (compact) 126.dp else 154.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(KwSurface)
            .border(1.dp, kwHairline(0.08f), RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = if (compact) 12.dp else 16.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(if (compact) 46.dp else 54.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(kwHairline(0.08f)),
                contentAlignment = Alignment.Center
            ) {
                TvGlyph(
                    modifier = Modifier.size(if (compact) 26.dp else 30.dp),
                    tint = KwText.copy(alpha = 0.92f)
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                val title = when {
                    info.loading || info.syncing -> "Загружаем плейлист…"
                    info.playlists.isEmpty() -> "Плейлист не добавлен"
                    else -> "Каналы не загружены"
                }
                Text(
                    text = title,
                    color = KwText,
                    fontSize = if (compact) 16.sp else 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                val desc = when {
                    info.loading || info.syncing ->
                        "Скачиваем M3U-плейлист и телепрограмму. Обычно это занимает несколько секунд."
                    info.playlists.isEmpty() ->
                        "Откройте «Настройки» → «Каналы и телепрограмма» и добавьте M3U-плейлист по ссылке или из файла. Каналы, логотипы, телепрограмма и плеер уже внутри лаунчера."
                    !info.error.isNullOrBlank() -> info.error.orEmpty()
                    else -> "Проверьте ссылку плейлиста в разделе «Настройки» → «Каналы и телепрограмма»."
                }
                Text(
                    text = desc,
                    color = KwTextDim,
                    fontSize = 12.sp,
                    lineHeight = if (compact) 15.sp else 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
