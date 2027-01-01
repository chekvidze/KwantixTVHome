package ru.kwantix.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val GUIDE_CHANNEL_COL_WIDTH = 190.dp
private const val GUIDE_DP_PER_MINUTE = 3f
private const val GUIDE_SLOT_MINUTES = 30

private fun guideProgramsFor(channel: HomeChannel, epg: IptvEpg?): List<IptvProgram> {
    val list = epg?.programs?.get(channel.epgKey).orEmpty()
    if (list.isNotEmpty()) return list
    val title = channel.currentTitle?.takeIf { it.isNotBlank() } ?: return emptyList()
    if (channel.currentStart > 0L && channel.currentEnd > channel.currentStart) {
        return listOf(
            IptvProgram(
                start = channel.currentStart,
                stop = channel.currentEnd,
                title = title,
                desc = channel.currentDesc
            )
        )
    }
    return emptyList()
}

/**
 * Полный ТВ-гид: сетка «каналы × передачи» по времени с фильтром категорий,
 * подсветкой текущей передачи и переходом на канал по нажатию OK.
 */
@Composable
fun TvGuideScreen(
    info: ChannelsInfo,
    isChannelLocked: (HomeChannel) -> Boolean = { false },
    onOpenChannel: (HomeChannel) -> Unit,
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    BackHandler(onBack = onClose)

    val index = remember(info.channels) { buildChannelIndex(info.channels) }
    val categories = index.categories
    var selectedCategory by remember { mutableStateOf(KEY_ALL_CATEGORY) }
    val categoryKeys = remember(categories) { categories.map { it.key }.toSet() }
    val effectiveCategory = if (selectedCategory in categoryKeys) selectedCategory else KEY_ALL_CATEGORY
    val channels = remember(index, effectiveCategory) {
        index.buckets[effectiveCategory] ?: emptyList()
    }
    var showCategories by remember { mutableStateOf(false) }
    var epg by remember { mutableStateOf<IptvEpg?>(null) }
    var epgChecked by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val firstFr = remember { FocusRequester() }
    var focusedChannelId by remember { mutableStateOf<Int?>(null) }
    var scrollNowTick by remember { mutableIntStateOf(0) }
    var focusTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    // Телепрограмма: сразу из кэша, при отсутствии — запускаем синхронизацию.
    LaunchedEffect(Unit) {
        var lastSyncTry = 0L
        while (true) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { IptvRepository.loadEpg(context) }.getOrNull()
            }
            if (loaded != null || epg == null) epg = loaded
            epgChecked = true
            if (loaded?.programs.isNullOrEmpty()) {
                val nowMs = System.currentTimeMillis()
                if (!IptvRepository.isSyncing() && nowMs - lastSyncTry >= 60_000L) {
                    lastSyncTry = nowMs
                    withContext(Dispatchers.IO) {
                        runCatching { IptvRepository.sync(context, force = false) }
                    }
                    continue
                }
                delay(3_000L)
            } else {
                delay(30_000L)
            }
        }
    }

    val slotMs = GUIDE_SLOT_MINUTES * 60_000L
    val windowStart = remember(now / slotMs) {
        ((now / slotMs) - 2) * slotMs
    }
    val windowEnd = windowStart + 4 * 60 * 60_000L

    // Прокрутка к текущему времени при открытии и по кнопке «Сейчас».
    LaunchedEffect(scrollNowTick, windowStart) {
        val density = context.resources.displayMetrics.density
        val targetMinutes = ((now - windowStart) / 60_000f - 100f).coerceAtLeast(0f)
        hScroll.scrollTo((targetMinutes * GUIDE_DP_PER_MINUTE * density).toInt())
    }

    LaunchedEffect(channels, focusTick) {
        if (channels.isEmpty()) return@LaunchedEffect
        focusedChannelId = null
        requestFocusWhenReady(
            view = view,
            requester = firstFr,
            isFocused = { focusedChannelId != null },
            initialDelayMs = 50L,
            retryDelayMs = 90L,
            timeoutMs = 1_800L
        )
    }

    Column(Modifier.fillMaxSize()) {
        TopBar()
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 30.dp, end = 30.dp, top = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Телегид",
                    color = KwText,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Spacer(Modifier.height(2.dp))
                val activeCategoryTitle = categories.firstOrNull { it.key == effectiveCategory }?.title ?: "Все"
                val subtitle = when {
                    info.channels.isEmpty() -> "Каналы не добавлены"
                    !epgChecked -> "Загрузка телепрограммы…"
                    epg?.programs.isNullOrEmpty() -> "$activeCategoryTitle · нет данных телепрограммы"
                    else -> "$activeCategoryTitle · ${channels.size} ${pluralRu(channels.size, "канал", "канала", "каналов")} · ${formatClock(now)}"
                }
                Text(
                    text = subtitle,
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (info.channels.isNotEmpty()) {
                PillButton(
                    text = "Категории",
                    onClick = { showCategories = true },
                    primary = false,
                    compact = true,
                    onFocused = onContentFocused
                )
                Spacer(Modifier.width(8.dp))
                PillButton(
                    text = "Сейчас",
                    onClick = { scrollNowTick++ },
                    primary = false,
                    compact = true,
                    onFocused = onContentFocused
                )
                Spacer(Modifier.width(8.dp))
            }
            PillButton(
                text = "Назад",
                onClick = onClose,
                primary = true,
                compact = true,
                onFocused = onContentFocused
            )
        }

        if (info.channels.isEmpty()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 30.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Каналы не добавлены",
                    color = KwText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Добавьте M3U-плейлист в разделе «Настройки» → «Каналы и телепрограмма»",
                    color = KwTextDim,
                    fontSize = 13.sp
                )
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(start = 22.dp, end = 22.dp)
            ) {
                // Шкала времени: шаг 30 минут.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(28.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Spacer(Modifier.width(GUIDE_CHANNEL_COL_WIDTH + 8.dp))
                    Row(
                        Modifier
                            .weight(1f)
                            .horizontalScroll(hScroll)
                    ) {
                        var tick = windowStart
                        while (tick < windowEnd) {
                            Box(
                                Modifier
                                    .width((GUIDE_SLOT_MINUTES * GUIDE_DP_PER_MINUTE).dp)
                                    .padding(start = 6.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = formatClock(tick),
                                    color = if (tick == now / slotMs * slotMs) KwAccent else KwTextDim,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                            tick += slotMs
                        }
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(channels, key = { it.id }) { channel ->
                        TvGuideRow(
                            channel = channel,
                            programs = guideProgramsFor(channel, epg),
                            windowStart = windowStart,
                            windowEnd = windowEnd,
                            now = now,
                            locked = isChannelLocked(channel),
                            hScroll = hScroll,
                            focusRequester = if (channel.id == channels.first().id) firstFr else null,
                            onFocusChanged = { focused ->
                                if (focused) {
                                    focusedChannelId = channel.id
                                    onContentFocused()
                                } else if (focusedChannelId == channel.id) {
                                    focusedChannelId = null
                                }
                            },
                            onClick = { onOpenChannel(channel) }
                        )
                    }
                }
            }
        }
    }

    if (showCategories) {
        ChannelCategoriesDialog(
            categories = categories,
            selectedKey = effectiveCategory,
            onSelect = { key ->
                selectedCategory = key
                focusTick++
            },
            onDismiss = { showCategories = false }
        )
    }
}

@Composable
private fun TvGuideRow(
    channel: HomeChannel,
    programs: List<IptvProgram>,
    windowStart: Long,
    windowEnd: Long,
    now: Long,
    locked: Boolean,
    hScroll: ScrollState,
    focusRequester: FocusRequester?,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .height(64.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        var focused by remember { mutableStateOf(false) }
        val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
        Row(
            Modifier
                .width(GUIDE_CHANNEL_COL_WIDTH)
                .height(64.dp)
                .then(frModifier)
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                }
                .clip(shape)
                .background(if (focused) KwSurfaceHi else KwSurface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) KwText else kwHairline(0.08f),
                    shape = shape
                )
                .kwClickable(onClick = onClick)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChannelLogoBadge(
                channel = channel,
                size = 38.dp,
                corner = 9.dp,
                logoPadding = 4.dp,
                letterSize = 16
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = channel.name,
                color = KwText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (locked) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Заблокирован",
                    tint = KwGold,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier
                .weight(1f)
                .height(64.dp)
                .horizontalScroll(hScroll),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val visible = remember(programs, windowStart, windowEnd) {
                programs.filter { it.stop > windowStart && it.start < windowEnd }.sortedBy { it.start }
            }
            if (visible.isEmpty()) {
                GuideEmptyCell(
                    width = ((windowEnd - windowStart) / 60_000f * GUIDE_DP_PER_MINUTE).dp,
                    loading = false
                )
            } else {
                var cursor = windowStart
                visible.forEach { program ->
                    val start = maxOf(program.start, windowStart)
                    val stop = minOf(program.stop, windowEnd)
                    if (start > cursor) {
                        val gapMinutes = (start - cursor) / 60_000f
                        Spacer(Modifier.width((gapMinutes * GUIDE_DP_PER_MINUTE).dp))
                        cursor = start
                    }
                    val minutes = (stop - start) / 60_000f
                    val width = (minutes * GUIDE_DP_PER_MINUTE).coerceAtLeast(28f).dp
                    GuideProgramCell(
                        program = program,
                        width = width,
                        live = now >= program.start && now < program.stop,
                        past = program.stop <= now,
                        onClick = onClick
                    )
                    cursor = maxOf(cursor, stop)
                }
                val tailMinutes = (windowEnd - cursor) / 60_000f
                if (tailMinutes > 0.5f) {
                    Spacer(Modifier.width((tailMinutes * GUIDE_DP_PER_MINUTE).dp))
                }
            }
        }
    }
}

@Composable
private fun GuideProgramCell(
    program: IptvProgram,
    width: Dp,
    live: Boolean,
    past: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier
            .width(width)
            .padding(end = 4.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .onFocusChanged { focused = it.isFocused }
                .clip(shape)
                .background(
                    when {
                        focused -> KwSurfaceHi
                        live -> KwAccent.copy(alpha = 0.20f)
                        past -> KwSurface.copy(alpha = 0.50f)
                        else -> KwSurface
                    }
                )
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = when {
                        focused -> KwText
                        live -> KwAccent
                        else -> kwHairline(0.07f)
                    },
                    shape = shape
                )
                .kwClickable(onClick = onClick)
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = program.title.ifBlank { "Без названия" },
                color = if (past && !focused) KwTextMuted else KwText,
                fontSize = 12.sp,
                lineHeight = 14.sp,
                fontWeight = if (live || focused) FontWeight.Bold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = buildString {
                    if (live) append("Сейчас · ")
                    append(formatClock(program.start))
                    program.rating?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                },
                color = if (live) KwAccent else KwTextDim,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GuideEmptyCell(width: Dp, loading: Boolean) {
    Box(
        Modifier
            .width(width)
            .height(60.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(kwHairline(0.04f))
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = if (loading) "Загрузка телепрограммы…" else "Нет данных о передачах",
            color = KwTextMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
