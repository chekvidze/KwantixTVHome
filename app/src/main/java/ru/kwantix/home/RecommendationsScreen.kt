package ru.kwantix.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * «Рекомендации»: для каждого приложения — иконка и название, ниже горизонтальный ряд
 * карточек: рекомендации Watch Next / Preview (Wink, YouTube, VK Video и др.),
 * TIF-каналы приложений и каналы встроенного IPTV-плеера.
 */
@Composable
fun RecommendationsScreen(
    refreshKey: Int,
    tvListingsAccess: Boolean,
    onRequestTvListings: () -> Unit,
    onOpenChannel: (RecommendationChannel) -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    var refreshNonce by remember { mutableIntStateOf(0) }
    var groups by remember { mutableStateOf<List<RecommendationGroup>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadedOnce by remember { mutableStateOf(false) }
    var focusKey by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    val firstPrimaryFr = remember { FocusRequester() }
    val firstCardFr = remember { FocusRequester() }

    if (showSettings) {
        RecommendationsSettingsScreen(
            onClose = {
                showSettings = false
                focusKey = null
                refreshNonce++
            }
        )
        return
    }

    LaunchedEffect(refreshKey, refreshNonce) {
        if (!loadedOnce) loading = true
        val result = withContext(Dispatchers.IO) {
            runCatching { AppRepository.loadRecommendations(context) }.getOrDefault(emptyList())
        }
        groups = result
        loading = false
        loadedOnce = true
    }

    val hasGroups = groups.isNotEmpty()
    val totalChannels = groups.sumOf { it.channels.size }
    val totalRecommendations = groups.sumOf { group -> group.channels.count { it.recommended } }
    val totalPlainChannels = totalChannels - totalRecommendations
    val itemsSummary = buildString {
        if (totalRecommendations > 0) {
            append("$totalRecommendations ")
            append(pluralRu(totalRecommendations, "рекомендация", "рекомендации", "рекомендаций"))
        }
        if (totalRecommendations > 0 && totalPlainChannels > 0) append(" · ")
        if (totalPlainChannels > 0) {
            append("$totalPlainChannels ")
            append(pluralRu(totalPlainChannels, "канал", "канала", "каналов"))
        }
    }
    val subtitle = when {
        loading && !loadedOnce -> "Загрузка рекомендаций…"
        !hasGroups -> when {
            !tvListingsAccess -> "Рекомендации Wink, YouTube, VK Video и каналы встроенного IPTV"
            else -> "Рекомендации приложений и каналы встроенного IPTV"
        }
        !tvListingsAccess && groups.size == 1 && groups[0].channels.any { it.directUrl != null } ->
            "Доступ к ТВ-спискам не выдан · показаны каналы встроенного IPTV"
        else ->
            "${groups.size} ${pluralRu(groups.size, "приложение", "приложения", "приложений")} · $itemsSummary"
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 520.dp
        Column(Modifier.fillMaxSize()) {
            TopBar()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp, end = 30.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Рекомендации",
                        color = KwText,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.4).sp,
                        lineHeight = 31.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(12.dp))
                PillButton(
                    text = "Настроить",
                    onClick = {
                        focusKey = null
                        showSettings = true
                    },
                    primary = false,
                    compact = true,
                    onFocusState = { focused ->
                        if (focused) {
                            focusKey = "hdr:settings"
                        } else if (focusKey == "hdr:settings") {
                            focusKey = null
                        }
                    },
                    icon = { tint ->
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = tint
                        )
                    }
                )
                Spacer(Modifier.width(8.dp))
                PillButton(
                    text = "Обновить",
                    onClick = { refreshNonce++ },
                    primary = false,
                    compact = true,
                    onFocusState = { focused ->
                        if (focused) {
                            focusKey = "hdr:refresh"
                        } else if (focusKey == "hdr:refresh") {
                            focusKey = null
                        }
                    },
                    icon = { tint ->
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = tint
                        )
                    }
                )
            }
            when {
                loading && !loadedOnce -> RecommendationsLoading()
                groups.isEmpty() -> RecommendationsEmpty(
                    tvListingsAccess = tvListingsAccess,
                    onRequestTvListings = onRequestTvListings,
                    onRefresh = { refreshNonce++ },
                    onFocusState = { key, focused ->
                        if (focused) {
                            focusKey = key
                        } else if (focusKey == key) {
                            focusKey = null
                        }
                    },
                    focusRequester = firstPrimaryFr
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 32.dp,
                        end = 24.dp,
                        top = if (compact) 2.dp else 6.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp)
                ) {
                    itemsIndexed(
                        items = groups,
                        key = { _, group -> group.packageName }
                    ) { index, group ->
                        RecommendationGroupBlock(
                            group = group,
                            firstCardFocusRequester = if (index == 0) firstCardFr else null,
                            onOpenChannel = onOpenChannel,
                            onCardFocus = { key, focused ->
                                if (focused) {
                                    focusKey = key
                                } else if (focusKey == key) {
                                    focusKey = null
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(loadedOnce, hasGroups, groups) {
        if (!loadedOnce) return@LaunchedEffect
        val target = if (hasGroups) firstCardFr else firstPrimaryFr
        requestFocusWhenReady(
            view = view,
            requester = target,
            isFocused = { focusKey != null },
            initialDelayMs = 60L,
            retryDelayMs = 110L,
            timeoutMs = 2_400L
        )
    }
}

/** Настройки «Рекомендаций»: какие каналы показывать, а какие скрыть. */
@Composable
private fun RecommendationsSettingsScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    var allGroups by remember { mutableStateOf<List<RecommendationGroup>>(emptyList()) }
    var hiddenKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }
    var loadedOnce by remember { mutableStateOf(false) }
    var focusKey by remember { mutableStateOf<String?>(null) }
    val firstRowFr = remember { FocusRequester() }
    val closeFr = remember { FocusRequester() }

    BackHandler(enabled = true) { onClose() }

    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) {
            val groups = runCatching {
                AppRepository.loadRecommendations(context, includeHidden = true)
            }.getOrDefault(emptyList())
            val hidden = runCatching {
                AppRepository.recommendationHiddenKeys(context)
            }.getOrDefault(emptySet())
            groups to hidden
        }
        allGroups = result.first
        hiddenKeys = result.second
        loading = false
        loadedOnce = true
    }

    val totalChannels = allGroups.sumOf { it.channels.size }
    val visibleCount = allGroups.sumOf { group ->
        group.channels.count { it.key !in hiddenKeys }
    }
    val subtitle = when {
        loading && !loadedOnce -> "Загрузка рекомендаций…"
        totalChannels == 0 -> "Нет доступных рекомендаций и каналов"
        else -> "Показываются $visibleCount из $totalChannels · скрыто ${totalChannels - visibleCount}"
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 520.dp
        Column(Modifier.fillMaxSize()) {
            TopBar()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp, end = 30.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Настройки рекомендаций",
                        color = KwText,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.4).sp,
                        lineHeight = 31.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(12.dp))
                PillButton(
                    text = "Показать все",
                    onClick = {
                        hiddenKeys = emptySet()
                        AppRepository.clearRecommendationHidden(context)
                    },
                    primary = false,
                    compact = true,
                    onFocusState = { focused ->
                        if (focused) {
                            focusKey = "set:all"
                        } else if (focusKey == "set:all") {
                            focusKey = null
                        }
                    }
                )
                Spacer(Modifier.width(8.dp))
                PillButton(
                    text = "Готово",
                    onClick = onClose,
                    compact = true,
                    focusRequester = closeFr,
                    onFocusState = { focused ->
                        if (focused) {
                            focusKey = "set:done"
                        } else if (focusKey == "set:done") {
                            focusKey = null
                        }
                    }
                )
            }
            when {
                loading && !loadedOnce -> RecommendationsLoading()
                allGroups.isEmpty() -> Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Нет доступных рекомендаций и каналов",
                        color = KwTextDim,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 32.dp,
                        end = 24.dp,
                        top = if (compact) 2.dp else 6.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)
                ) {
                    allGroups.forEachIndexed { groupIndex, group ->
                        item(key = "settings-group:${group.packageName}") {
                            RecommendationSettingGroupHeader(group = group)
                        }
                        itemsIndexed(
                            items = group.channels,
                            key = { _, channel -> channel.key }
                        ) { channelIndex, channel ->
                            val rowKey = "set-row:${channel.key}"
                            RecommendationSettingRow(
                                channel = channel,
                                visible = channel.key !in hiddenKeys,
                                focusRequester = if (groupIndex == 0 && channelIndex == 0) firstRowFr else null,
                                onFocusChanged = { focused ->
                                    if (focused) {
                                        focusKey = rowKey
                                    } else if (focusKey == rowKey) {
                                        focusKey = null
                                    }
                                },
                                onClick = {
                                    val hide = channel.key !in hiddenKeys
                                    hiddenKeys = if (hide) {
                                        hiddenKeys + channel.key
                                    } else {
                                        hiddenKeys - channel.key
                                    }
                                    AppRepository.setRecommendationHidden(context, channel.key, hide)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(loadedOnce, allGroups) {
        if (!loadedOnce) return@LaunchedEffect
        val target = if (allGroups.any { it.channels.isNotEmpty() }) firstRowFr else closeFr
        requestFocusWhenReady(
            view = view,
            requester = target,
            isFocused = { focusKey != null },
            initialDelayMs = 60L,
            retryDelayMs = 110L,
            timeoutMs = 2_400L
        )
    }
}

@Composable
private fun RecommendationSettingGroupHeader(group: RecommendationGroup) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 2.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(KwSurface)
                .border(1.dp, kwHairline(0.10f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (group.icon != null) {
                Image(
                    bitmap = group.icon,
                    contentDescription = group.label,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(3.dp),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text(
                    text = group.label.trim().take(1).uppercase().ifBlank { "ТВ" },
                    color = KwText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = group.label,
            color = KwText,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = groupCountText(group),
            color = KwTextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun RecommendationSettingRow(
    channel: RecommendationChannel,
    visible: Boolean,
    onClick: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    focusRequester: FocusRequester? = null
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.012f else 1f,
        animationSpec = tween(120),
        label = "recommendationSettingScale"
    )
    val image = rememberPoster(channel.logoUri ?: channel.imageUri)
    val shape = RoundedCornerShape(14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

    Row(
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
            .clip(shape)
            .background(if (focused) KwSurfaceHi else KwSurface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KwText else kwHairline(0.07f),
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(kwHairline(0.06f)),
            contentAlignment = Alignment.Center
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = channel.name,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(3.dp),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text(
                    text = channel.name.trim().take(1).uppercase().ifBlank { "ТВ" },
                    color = KwText.copy(alpha = 0.86f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = channel.name,
                color = KwText,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val sub = channel.subtitle?.takeIf { it.isNotBlank() }
            if (sub != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = sub,
                    color = if (focused) KwText.copy(alpha = 0.72f) else KwTextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(
                    if (visible) {
                        KwGreen.copy(alpha = if (focused) 0.26f else 0.15f)
                    } else {
                        kwHairline(if (focused) 0.20f else 0.08f)
                    }
                )
                .border(
                    1.dp,
                    if (visible) KwGreen.copy(alpha = 0.45f) else kwHairline(0.14f),
                    RoundedCornerShape(50)
                )
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (visible) KwGreen else KwTextMuted)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (visible) "Показывать" else "Скрыто",
                color = when {
                    focused -> KwText
                    visible -> KwGreen
                    else -> KwTextDim
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

/** Подпись у группы: «2 рекомендации», «13 каналов» или «2 рекомендации · 13 каналов». */
private fun groupCountText(group: RecommendationGroup): String {
    val recommendations = group.channels.count { it.recommended }
    val channels = group.channels.size - recommendations
    return buildString {
        if (recommendations > 0) {
            append("$recommendations ")
            append(pluralRu(recommendations, "рекомендация", "рекомендации", "рекомендаций"))
        }
        if (recommendations > 0 && channels > 0) append(" · ")
        if (channels > 0) {
            append("$channels ")
            append(pluralRu(channels, "канал", "канала", "каналов"))
        }
    }
}

@Composable
private fun RecommendationsLoading() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 120.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "Загружаем рекомендации…",
            color = KwTextDim,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ColumnScope.RecommendationsEmpty(
    tvListingsAccess: Boolean,
    onRequestTvListings: () -> Unit,
    onRefresh: () -> Unit,
    onFocusState: (String, Boolean) -> Unit,
    focusRequester: FocusRequester
) {
    Box(
        Modifier
            .fillMaxWidth()
            .weight(1f)
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(bottom = 28.dp)
        ) {
            Box(
                Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.08f), RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center
            ) {
                TvGlyph(modifier = Modifier.size(34.dp), tint = KwTextDim)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Пока нет рекомендаций",
                color = KwText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (!tvListingsAccess) {
                    "Разрешите доступ к ТВ-спискам, чтобы здесь появились рекомендации Wink, YouTube, VK Video и других приложений, а также каналы встроенного IPTV."
                } else {
                    "Рекомендации появятся, когда Wink, YouTube, VK Video или другие приложения добавят фильмы и передачи в «Досмотреть» (Watch Next), а каналы — в ТВ-списки или встроенный IPTV-плеер."
                },
                color = KwTextDim,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(540.dp)
            )
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!tvListingsAccess) {
                    PillButton(
                        text = "Разрешить доступ",
                        onClick = onRequestTvListings,
                        focusRequester = focusRequester,
                        onFocusState = { focused -> onFocusState("btn:primary", focused) }
                    )
                    PillButton(
                        text = "Обновить",
                        onClick = onRefresh,
                        primary = false,
                        onFocusState = { focused -> onFocusState("btn:refresh", focused) }
                    )
                } else {
                    PillButton(
                        text = "Обновить",
                        onClick = onRefresh,
                        focusRequester = focusRequester,
                        onFocusState = { focused -> onFocusState("btn:primary", focused) }
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendationGroupBlock(
    group: RecommendationGroup,
    firstCardFocusRequester: FocusRequester?,
    onOpenChannel: (RecommendationChannel) -> Unit,
    onCardFocus: (String, Boolean) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (group.icon != null) {
                    Image(
                        bitmap = group.icon,
                        contentDescription = group.label,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text(
                        text = group.label.trim().take(1).uppercase().ifBlank { "ТВ" },
                        color = KwText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Black
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = group.label,
                color = KwText,
                fontSize = 21.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = groupCountText(group),
                color = KwTextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
        Spacer(Modifier.height(10.dp))
        val posterCards = group.usesPosterCards()
        val cardSpacing = if (posterCards) 12.dp else 14.dp
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(cardSpacing)
        ) {
            itemsIndexed(
                items = group.channels,
                key = { _, channel -> channel.key }
            ) { index, channel ->
                RecommendationCard(
                    channel = channel,
                    posterStyle = posterCards,
                    onClick = { onOpenChannel(channel) },
                    onFocusChanged = { focused -> onCardFocus(channel.key, focused) },
                    focusRequester = if (index == 0) firstCardFocusRequester else null
                )
            }
        }
    }
}

/** Wink публикует вертикальные плакаты (2:3), а не широкие баннеры 16:9. */
internal fun RecommendationGroup.usesPosterCards(): Boolean {
    if (packageName.contains("wink", ignoreCase = true)) return true
    if (packageName.contains("rt.video", ignoreCase = true)) return true
    if (label.trim().startsWith("Wink", ignoreCase = true)) return true
    if (label.contains("винк", ignoreCase = true)) return true
    return channels.any { it.packageName.contains("wink", ignoreCase = true) }
}

@Composable
internal fun RecommendationCard(
    channel: RecommendationChannel,
    posterStyle: Boolean = false,
    appLabel: String? = null,
    onClick: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    focusRequester: FocusRequester? = null
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = tween(140),
        label = "recommendationCardScale"
    )
    val image = rememberPoster(channel.imageUri)
    val logo = rememberPoster(channel.logoUri)
    val shape = RoundedCornerShape(if (posterStyle) 12.dp else 14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

    Column(
        Modifier
            .width(if (posterStyle) 116.dp else 172.dp)
            .then(frModifier)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged(it.isFocused)
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .kwClickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(if (posterStyle) 2f / 3f else 16f / 9f)
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF313136), Color(0xFF17171A))
                    )
                )
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) Color.White else Color.White.copy(alpha = 0.08f),
                    shape = shape
                )
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = channel.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.04f),
                                    Color.Black.copy(alpha = if (posterStyle) 0.24f else 0.44f)
                                )
                            )
                        )
                )
            }
            if (logo != null) {
                Image(
                    bitmap = logo,
                    contentDescription = channel.name,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxSize(if (image != null) 0.48f else 0.62f)
                        .padding(2.dp),
                    contentScale = ContentScale.Fit
                )
            } else if (image == null) {
                Text(
                    text = channel.name.trim().take(1).uppercase().ifBlank { "ТВ" },
                    color = Color.White.copy(alpha = 0.86f),
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
            // Бейдж приложения нужен на главной, где карточки разных сервисов в одном ряду.
            if (!appLabel.isNullOrBlank()) {
                Text(
                    text = appLabel,
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.64f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(if (posterStyle) 6.dp else 8.dp))
        Text(
            text = channel.name,
            color = KwText,
            fontSize = if (posterStyle) 12.5.sp else 13.sp,
            lineHeight = if (posterStyle) 15.sp else 16.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = if (posterStyle) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
        )
        val subtitle = channel.subtitle?.takeIf { it.isNotBlank() }
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = if (focused) KwTextDim else KwTextMuted,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
            )
        }
    }
}
