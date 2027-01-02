package ru.kwantix.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class SearchChannelHit(
    val channel: HomeChannel,
    val rank: Int,
    val index: Int
)

private fun normalizeSearch(value: String): String =
    value.lowercase(Locale.ROOT).replace('ё', 'е')

/**
 * Поиск по лаунчеру: установленные приложения, каналы IPTV и каталог RuStore.
 * Приложения из каталога открывают карточку в разделе «Магазин» с кнопкой установки.
 */
@Composable
fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    ranked: List<RankedApp>,
    channels: List<HomeChannel>,
    isChannelLocked: (HomeChannel) -> Boolean = { false },
    onLaunch: (AppItem) -> Unit,
    onOpenChannel: (HomeChannel) -> Unit,
    onOpenStoreApp: (StoreApp) -> Unit,
    onAppLongPress: (AppItem) -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    var ru by remember { mutableStateOf(true) }
    val firstKeyFr = remember { FocusRequester() }
    val rawQuery = query.trim()
    val q = normalizeSearch(rawQuery)

    val installedResults = remember(q, ranked) {
        if (q.isEmpty()) {
            ranked.map { it.app }.take(14)
        } else {
            val hits = ArrayList<Pair<AppItem, Boolean>>()
            ranked.forEach { item ->
                val label = normalizeSearch(item.app.label)
                val pkg = item.app.packageName.lowercase(Locale.ROOT)
                if (label.contains(q) || pkg.contains(q)) {
                    hits.add(item.app to label.startsWith(q))
                }
            }
            hits.withIndex()
                .sortedWith(compareBy({ !it.value.second }, { it.index }))
                .map { it.value.first }
                .take(16)
        }
    }

    val channelResults = remember(q, channels) {
        if (q.isEmpty()) {
            emptyList()
        } else {
            val hits = ArrayList<SearchChannelHit>()
            channels.forEachIndexed { index, channel ->
                val name = normalizeSearch(channel.name)
                val group = normalizeSearch(channel.group)
                val current = normalizeSearch(channel.currentTitle.orEmpty())
                val rank = when {
                    name.startsWith(q) -> 0
                    name.contains(q) -> 1
                    group.contains(q) -> 2
                    current.contains(q) -> 3
                    else -> -1
                }
                if (rank >= 0) hits.add(SearchChannelHit(channel, rank, index))
            }
            hits.sortedWith(compareBy({ it.rank }, { it.index }))
                .take(12)
                .map { it.channel }
        }
    }

    var catalogResults by remember { mutableStateOf<List<StoreApp>>(emptyList()) }
    var catalogLoading by remember { mutableStateOf(false) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var catalogRetry by remember { mutableIntStateOf(0) }

    LaunchedEffect(rawQuery, catalogRetry) {
        if (q.isEmpty()) {
            catalogResults = emptyList()
            catalogLoading = false
            catalogError = null
            return@LaunchedEffect
        }
        catalogResults = emptyList()
        catalogError = null
        catalogLoading = true
        delay(320)
        val result = withContext(Dispatchers.IO) {
            runCatching { RuStoreApi.search(context, rawQuery, pageSize = 24) }
        }
        catalogLoading = false
        result.onSuccess { list ->
            catalogResults = list
        }.onFailure {
            catalogResults = emptyList()
            catalogError = "Каталог RuStore недоступен"
        }
    }

    val totalHits = channelResults.size + installedResults.size + catalogResults.size
    val hasAnyHits = channelResults.isNotEmpty() ||
        installedResults.isNotEmpty() ||
        catalogResults.isNotEmpty()

    var showKesha by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val native = event.nativeKeyEvent
                    when (native.keyCode) {
                        android.view.KeyEvent.KEYCODE_DEL -> {
                            onQueryChange(query.dropLast(1))
                            true
                        }
                        android.view.KeyEvent.KEYCODE_FORWARD_DEL -> {
                            onQueryChange("")
                            true
                        }
                        else -> {
                            val code = native.unicodeChar
                            if (code != 0) {
                                val c = code.toChar()
                                if (c == ' ' || c.isLetterOrDigit()) {
                                    if (query.length < TV_KEYBOARD_MAX_QUERY) {
                                        onQueryChange(query + c.lowercase())
                                    }
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }
                    }
                }
        ) {
            TopBar()
            ScreenHeader(
                title = "Поиск",
                subtitle = "Каналы, приложения на устройстве и каталог RuStore"
            )

            Row(
                Modifier
                    .padding(horizontal = 32.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(KwSurface)
                        .border(
                            width = if (query.isNotEmpty()) 1.5.dp else 1.dp,
                            color = if (query.isNotEmpty()) KwAccent else kwHairline(0.08f),
                            shape = RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        tint = KwAccentLight,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = query.ifEmpty { "Введите канал, приложение или игру…" },
                        color = if (query.isEmpty()) KwTextMuted else KwText,
                        fontSize = 17.sp,
                        fontWeight = if (query.isEmpty()) FontWeight.Normal else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (query.isNotEmpty()) {
                        Text(
                            text = "${query.length}/$TV_KEYBOARD_MAX_QUERY",
                            color = KwTextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                KeshaAssistantButton(onClick = { showKesha = true })
            }
            Spacer(Modifier.height(8.dp))

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (q.isEmpty()) "ПОПУЛЯРНЫЕ" else "РЕЗУЛЬТАТЫ",
                color = KwTextDim,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = when {
                    q.isEmpty() -> if (installedResults.isNotEmpty()) "Стрелкой вверх — выбрать приложение" else ""
                    catalogLoading -> "Поиск…"
                    hasAnyHits -> "$totalHits ${pluralRu(totalHits, "совпадение", "совпадения", "совпадений")}" +
                        if (catalogLoading) " · ищем в RuStore…" else ""
                    else -> "Ничего не найдено"
                },
                color = KwTextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
        Spacer(Modifier.height(4.dp))

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (q.isEmpty()) {
                if (installedResults.isEmpty()) {
                    SearchEmptyState(
                        title = "На устройстве нет приложений",
                        message = "Установите приложения и вернитесь в поиск"
                    )
                } else {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        itemsIndexed(
                            items = installedResults,
                            key = { _, app -> app.packageName }
                        ) { _, app ->
                            SearchInstalledTile(
                                app = app,
                                onClick = { onLaunch(app) },
                                onLongClick = { onAppLongPress(app) },
                                onFocused = onContentFocused
                            )
                        }
                    }
                }
            } else if (!hasAnyHits && !catalogLoading && catalogError == null) {
                SearchEmptyState(
                    title = "Ничего не найдено",
                    message = "Попробуйте изменить запрос"
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp)
                ) {
                    if (channelResults.isNotEmpty()) {
                        item(key = "channels_header") {
                            SearchSectionHeader(
                                title = "КАНАЛЫ",
                                count = channelResults.size
                            )
                        }
                        item(key = "channels_row") {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(
                                    items = channelResults,
                                    key = { "ch_${it.id}_${it.url.hashCode()}" }
                                ) { channel ->
                                    SearchChannelTile(
                                        channel = channel,
                                        locked = isChannelLocked(channel),
                                        onClick = { onOpenChannel(channel) },
                                        onFocused = onContentFocused
                                    )
                                }
                            }
                        }
                        item(key = "channels_gap") { Spacer(Modifier.height(8.dp)) }
                    }

                    if (installedResults.isNotEmpty()) {
                        item(key = "apps_header") {
                            SearchSectionHeader(
                                title = "ПРИЛОЖЕНИЯ НА УСТРОЙСТВЕ",
                                count = installedResults.size
                            )
                        }
                        item(key = "apps_row") {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                itemsIndexed(
                                    items = installedResults,
                                    key = { _, app -> "inst_${app.packageName}" }
                                ) { _, app ->
                                    SearchInstalledTile(
                                        app = app,
                                        onClick = { onLaunch(app) },
                                        onLongClick = { onAppLongPress(app) },
                                        onFocused = onContentFocused
                                    )
                                }
                            }
                        }
                        item(key = "apps_gap") { Spacer(Modifier.height(8.dp)) }
                    }

                    item(key = "catalog_header") {
                        SearchSectionHeader(
                            title = "КАТАЛОГ RUSTORE",
                            count = catalogResults.size,
                            status = when {
                                catalogLoading -> "Ищем…"
                                catalogError != null -> "Недоступен"
                                else -> null
                            }
                        )
                    }
                    when {
                        catalogLoading -> item(key = "catalog_loading") {
                            Text(
                                text = "Ищем в каталоге RuStore…",
                                color = KwTextDim,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp)
                            )
                        }
                        catalogError != null -> item(key = "catalog_error") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 32.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = catalogError ?: "Каталог RuStore недоступен",
                                    color = KwTextDim,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(10.dp))
                                PillButton(
                                    text = "Повторить",
                                    onClick = { catalogRetry++ },
                                    primary = false,
                                    compact = true
                                )
                            }
                        }
                        catalogResults.isNotEmpty() -> item(key = "catalog_row") {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(
                                    items = catalogResults,
                                    key = { "store_${it.packageName}" }
                                ) { app ->
                                    SearchStoreTile(
                                        app = app,
                                        onClick = { onOpenStoreApp(app) },
                                        onFocused = onContentFocused
                                    )
                                }
                            }
                        }
                        else -> item(key = "catalog_empty") {
                            Text(
                                text = "В каталоге RuStore ничего не найдено",
                                color = KwTextMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        TvKeyboardPanel(
            query = query,
            onQueryChange = onQueryChange,
            ru = ru,
            onToggleLanguage = { ru = !ru },
            firstKeyFocusRequester = firstKeyFr,
            onContentFocused = onContentFocused
        )
        Spacer(Modifier.height(8.dp))
        }

        if (showKesha) {
            KeshaAssistantOverlay(onClose = { showKesha = false })
        }
    }

    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = firstKeyFr, delayMs = 50L)
    }
}

@Composable
private fun SearchSectionHeader(
    title: String,
    count: Int,
    status: String? = null
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 32.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = KwTextDim,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.6.sp,
            maxLines = 1
        )
        Spacer(Modifier.weight(1f))
        val right = status ?: if (count > 0) count.toString() else null
        if (right != null) {
            Text(
                text = right,
                color = KwTextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SearchEmptyState(title: String, message: String) {
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                color = KwText,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = message,
                color = KwTextDim,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun SearchTile(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    poster: @Composable BoxScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = tween(130),
        label = "searchCardScale"
    )
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused?.invoke()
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
                }
                .clip(shape)
                .background(KwSurface),
            contentAlignment = Alignment.Center
        ) {
            poster()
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
        Spacer(Modifier.height(4.dp))
        Text(
            text = title,
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = 12.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                color = KwTextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
            )
        }
    }
}

@Composable
private fun SearchInstalledTile(
    app: AppItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onFocused: () -> Unit
) {
    SearchTile(
        title = app.label,
        subtitle = null,
        onClick = onClick,
        onLongClick = onLongClick,
        onFocused = onFocused,
        modifier = Modifier.width(136.dp)
    ) {
        if (app.banner != null) {
            Image(
                bitmap = app.banner,
                contentDescription = app.label,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else if (app.icon != null) {
            Image(
                bitmap = app.icon,
                contentDescription = app.label,
                modifier = Modifier
                    .fillMaxHeight(0.60f)
                    .aspectRatio(1f),
                contentScale = ContentScale.Fit
            )
        } else {
            Text(
                text = app.label.trim().take(1).uppercase().ifBlank { "?" },
                color = KwText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

@Composable
private fun SearchChannelTile(
    channel: HomeChannel,
    locked: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit
) {
    val logo = rememberPoster(channel.logo)
    SearchTile(
        title = channel.name,
        subtitle = channel.group.takeIf { it.isNotBlank() },
        onClick = onClick,
        onFocused = onFocused,
        modifier = Modifier.width(142.dp)
    ) {
        if (logo != null) {
            Image(
                bitmap = logo,
                contentDescription = channel.name,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentScale = ContentScale.Fit
            )
        } else {
            TvGlyph(
                modifier = Modifier.size(30.dp),
                tint = KwText.copy(alpha = 0.62f)
            )
        }
        if (locked) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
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
    }
}

@Composable
private fun SearchStoreTile(
    app: StoreApp,
    onClick: () -> Unit,
    onFocused: () -> Unit
) {
    val icon = rememberPoster(app.iconUrl)
    val rating = app.rating
    val subtitle = if (rating != null) {
        "★ ${String.format(Locale.US, "%.1f", rating)} · RuStore"
    } else {
        "RuStore"
    }
    SearchTile(
        title = app.name,
        subtitle = subtitle,
        onClick = onClick,
        onFocused = onFocused,
        modifier = Modifier.width(132.dp)
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = app.name,
                modifier = Modifier
                    .fillMaxHeight(0.62f)
                    .aspectRatio(1f),
                contentScale = ContentScale.Fit
            )
        } else {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(KwSurfaceHi),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = app.name.trim().take(1).uppercase().ifBlank { "?" },
                    color = KwText.copy(alpha = 0.86f),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
    }
}
