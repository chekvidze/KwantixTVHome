package ru.kwantix.home

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun StoreScreen(
    refreshKey: Int,
    onAppsChanged: () -> Unit,
    initialDetail: StoreApp? = null,
    onInitialDetailConsumed: () -> Unit = {},
    onDirectDetailBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val view = LocalView.current
    val installState by StoreInstaller.state.collectAsState()

    var refreshNonce by remember { mutableIntStateOf(0) }
    var forceNext by remember { mutableStateOf(false) }
    var permissionDialogApp by remember { mutableStateOf<StoreApp?>(null) }
    var awaitingPermissionApp by remember { mutableStateOf<StoreApp?>(null) }
    // ADB включён, но подключиться не удалось (например, нет «Отладки по сети»):
    // тогда предлагаем обычное разрешение неизвестных источников.
    var adbUnavailable by remember { mutableStateOf(false) }
    val ruStoreInstalled = remember(refreshKey, refreshNonce) {
        RuStoreRepository.isRuStoreInstalled(context)
    }

    var feed by remember { mutableStateOf(RuStoreRepository.cachedFeed()) }
    var updates by remember { mutableStateOf(RuStoreRepository.cachedUpdates()) }
    var loading by remember {
        mutableStateOf(ruStoreInstalled && feed.isEmpty() && updates.isEmpty())
    }

    var detailApp by remember { mutableStateOf<StoreApp?>(initialDetail) }
    var detailFromSearch by remember { mutableStateOf(initialDetail != null) }
    var searchMode by remember { mutableStateOf(false) }
    var focusedMain by remember { mutableStateOf<String?>(null) }

    // Карточка приложения, открытая из общего поиска: показываем её и сообщаем,
    // что запрос обработан, чтобы при следующем входе в «Магазин» открывался каталог.
    LaunchedEffect(initialDetail) {
        if (initialDetail != null) {
            detailFromSearch = true
            detailApp = initialDetail
            onInitialDetailConsumed()
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var searchRu by remember { mutableStateOf(true) }
    var searchResults by remember { mutableStateOf<List<StoreApp>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }

    val firstCardFr = remember { FocusRequester() }
    val firstKeyFr = remember { FocusRequester() }

    val installed = remember(refreshKey, refreshNonce, detailApp == null) {
        RuStoreRepository.installedVersions(context)
    }
    val canInstall = remember(refreshKey, refreshNonce, installState?.stage, adbUnavailable) {
        StoreInstaller.canInstall(context) || (!adbUnavailable && isAdbEnabled(context))
    }

    // Возврат из настроек: если разрешение выдано, продолжаем отложенную установку.
    LaunchedEffect(refreshKey) {
        adbUnavailable = false
        val waiting = awaitingPermissionApp ?: return@LaunchedEffect
        awaitingPermissionApp = null
        if (StoreInstaller.canInstallOrAdb(context)) {
            if (StoreInstaller.state.value?.stage?.isActive() == true) {
                Toast.makeText(
                    context,
                    "Дождитесь завершения другой установки",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                StoreInstaller.start(context, waiting)
            }
        } else {
            Toast.makeText(
                context,
                "Разрешение не выдано: включите установку неизвестных приложений для Kwantix TV Home",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // После завершения установки обновляем список приложений лаунчера и проверку обновлений.
    var sawActive by remember { mutableStateOf(false) }
    LaunchedEffect(installState) {
        val st = installState ?: return@LaunchedEffect
        if (st.stage.isActive()) {
            sawActive = true
        } else if (sawActive) {
            sawActive = false
            if (st.stage == InstallStage.DONE) {
                adbUnavailable = false
                RuStoreRepository.invalidateUpdates()
                refreshNonce++
                onAppsChanged()
            } else if (st.stage == InstallStage.FAILED && st.message == ADB_UNAVAILABLE_MESSAGE) {
                adbUnavailable = true
            }
        }
    }

    // Лента каталога и проверка обновлений.
    LaunchedEffect(refreshKey, refreshNonce, ruStoreInstalled) {
        if (!ruStoreInstalled) {
            loading = false
            return@LaunchedEffect
        }
        val force = forceNext
        forceNext = false
        if (feed.isEmpty() && updates.isEmpty()) loading = true
        coroutineScope {
            val updatesJob = async {
                runCatching { RuStoreRepository.checkUpdates(context, force = force) }.getOrNull()
            }
            val feedJob = async {
                runCatching { RuStoreRepository.loadFeed(context, force = force) }.getOrNull()
            }
            val freshUpdates = updatesJob.await()
            val freshFeed = feedJob.await()
            if (freshUpdates != null) updates = freshUpdates
            if (freshFeed != null && freshFeed.isNotEmpty()) feed = freshFeed
            loading = false
        }
    }

    // Поиск по каталогу RuStore с задержкой на ввод.
    LaunchedEffect(searchMode, searchQuery, refreshNonce) {
        if (!searchMode) {
            searchLoading = false
            return@LaunchedEffect
        }
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            searchResults = emptyList()
            searchLoading = false
            searchError = null
            return@LaunchedEffect
        }
        delay(320)
        searchLoading = true
        searchError = null
        val result = withContext(Dispatchers.IO) {
            runCatching { RuStoreApi.search(context, q, pageSize = 30) }
        }
        searchLoading = false
        result.onSuccess { list ->
            searchResults = list
        }.onFailure {
            searchResults = emptyList()
            searchError = "Не удалось выполнить поиск в RuStore"
        }
    }

    // Возврат фокуса на карточки после выхода из поиска или карточки приложения.
    val mainReady = !loading
    LaunchedEffect(mainReady, detailApp, searchMode, feed.size, updates.size) {
        if (!mainReady || detailApp != null || searchMode) return@LaunchedEffect
        requestFocusWhenReady(
            view = view,
            requester = firstCardFr,
            isFocused = { focusedMain != null },
            initialDelayMs = 60L,
            retryDelayMs = 105L,
            timeoutMs = 2_400L
        )
    }

    LaunchedEffect(searchMode, detailApp) {
        if (searchMode && detailApp == null) {
            requestFocusNow(view = view, requester = firstKeyFr, delayMs = 80L)
        }
    }

    BackHandler(enabled = detailApp != null || searchMode) {
        if (detailApp != null) {
            detailApp = null
            focusedMain = null
            if (detailFromSearch) {
                detailFromSearch = false
                onDirectDetailBack?.invoke()
            }
        } else if (searchMode) {
            searchMode = false
            focusedMain = null
        }
    }

    val startInstall: (StoreApp) -> Unit = { app ->
        if (!canInstall) {
            awaitingPermissionApp = null
            permissionDialogApp = app
        } else if (StoreInstaller.state.value?.stage?.isActive() == true) {
            Toast.makeText(
                context,
                "Дождитесь завершения другой установки",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            StoreInstaller.start(context, app)
        }
    }

    val openStoreApp: (StoreApp) -> Unit = { app ->
        if (!RuStoreRepository.openApp(context, app.packageName)) {
            Toast.makeText(context, "Не удалось открыть «${app.name}»", Toast.LENGTH_SHORT).show()
        }
    }

    val openInRuStore: (StoreApp) -> Unit = { app ->
        if (!RuStoreRepository.openInRuStore(context, app.packageName)) {
            Toast.makeText(
                context,
                "Не удалось открыть RuStore",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val enterSearch: () -> Unit = {
        searchQuery = ""
        searchResults = emptyList()
        searchError = null
        searchLoading = false
        focusedMain = null
        searchMode = true
    }

    val requestRefresh: () -> Unit = {
        forceNext = true
        refreshNonce++
    }

    val onCardFocus: (String, Boolean) -> Unit = { key, focused ->
        if (focused) {
            focusedMain = key
        } else if (focusedMain == key) {
            focusedMain = null
        }
    }

    val typingModifier = if (searchMode && detailApp == null) {
        Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val native = event.nativeKeyEvent
            when (native.keyCode) {
                android.view.KeyEvent.KEYCODE_DEL -> {
                    searchQuery = searchQuery.dropLast(1)
                    true
                }
                android.view.KeyEvent.KEYCODE_FORWARD_DEL -> {
                    searchQuery = ""
                    true
                }
                else -> {
                    val code = native.unicodeChar
                    if (code != 0) {
                        val c = code.toChar()
                        if (c == ' ' || c.isLetterOrDigit()) {
                            if (searchQuery.length < TV_KEYBOARD_MAX_QUERY) {
                                searchQuery += c.lowercase()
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
    } else {
        Modifier
    }

    Column(Modifier.fillMaxSize().then(typingModifier)) {
        val detail = detailApp
        when {
            detail != null -> StoreDetailScreen(
                app = detail,
                installedCode = installed[detail.packageName],
                canInstall = canInstall,
                installState = installState,
                onInstall = startInstall,
                onOpenApp = openStoreApp,
                onOpenInRuStore = openInRuStore
            )

            searchMode -> StoreSearchContent(
                query = searchQuery,
                ru = searchRu,
                results = searchResults,
                loading = searchLoading,
                error = searchError,
                installed = installed,
                firstKeyFr = firstKeyFr,
                onQueryChange = { searchQuery = it },
                onToggleLanguage = { searchRu = !searchRu },
                onRetry = { searchError = null; refreshNonce++ },
                onOpenApp = { app ->
                    searchLoading = false
                    detailFromSearch = false
                    detailApp = app
                }
            )

            else -> StoreMainContent(
                ruStoreInstalled = ruStoreInstalled,
                loading = loading,
                feed = feed,
                updates = updates,
                installed = installed,
                firstCardFr = firstCardFr,
                onSearch = enterSearch,
                onRefresh = requestRefresh,
                onCardFocus = onCardFocus,
                onOpenApp = { app ->
                    focusedMain = null
                    detailFromSearch = false
                    detailApp = app
                }
            )
        }
    }

    permissionDialogApp?.let { app ->
        KwDialog(
            title = "Разрешить установку?",
            message = "Чтобы установить «${app.name}», разрешите Kwantix TV Home устанавливать неизвестные приложения — включите переключатель в настройках и вернитесь в лаунчер: установка продолжится автоматически. Если на ТВ включена «Отладка по сети» (ADB), разрешение не нужно: лаунчер установит приложение через ADB в Настройках → «Подключение по ADB».",
            primaryText = "Открыть настройки",
            onPrimary = {
                permissionDialogApp = null
                awaitingPermissionApp = app
                if (!StoreInstaller.openPermissionSettings(context)) {
                    awaitingPermissionApp = null
                    Toast.makeText(
                        context,
                        "Не удалось открыть настройки разрешений",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            secondaryText = "Отмена",
            onSecondary = {
                permissionDialogApp = null
                awaitingPermissionApp = null
            },
            onDismiss = { permissionDialogApp = null }
        )
    }
}

@Composable
private fun StoreMainContent(
    ruStoreInstalled: Boolean,
    loading: Boolean,
    feed: List<StoreFeed>,
    updates: List<StoreUpdate>,
    installed: Map<String, Long>,
    firstCardFr: FocusRequester,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
    onCardFocus: (String, Boolean) -> Unit,
    onOpenApp: (StoreApp) -> Unit
) {
    val emptyAndLoading = loading && feed.isEmpty() && updates.isEmpty()
    val subtitle = when {
        !ruStoreInstalled -> "Каталог RuStore"
        emptyAndLoading -> "Загрузка каталога RuStore…"
        updates.isNotEmpty() ->
            "Каталог RuStore · ${updates.size} ${pluralRu(updates.size, "обновление", "обновления", "обновлений")}"
        else -> "Каталог RuStore"
    }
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
                    text = "Магазин",
                    color = KwText,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.4).sp,
                    lineHeight = 31.sp,
                    maxLines = 1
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
                text = "Поиск",
                onClick = onSearch,
                primary = false,
                compact = true,
                icon = { tint ->
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = tint
                    )
                }
            )
            Spacer(Modifier.width(8.dp))
            PillButton(
                text = "Обновить",
                onClick = onRefresh,
                primary = false,
                compact = true,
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
            !ruStoreInstalled -> StoreEmptyState(
                title = "RuStore не установлен",
                message = "Магазин берёт приложения из каталога RuStore. Установите RuStore на ТВ и откройте раздел снова.",
                buttonText = "Проверить снова",
                onClick = onRefresh,
                focusRequester = firstCardFr
            )

            emptyAndLoading -> Box(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Загружаем каталог RuStore…",
                        color = KwText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Подборки приложений и проверка обновлений",
                        color = KwTextDim,
                        fontSize = 12.sp
                    )
                }
            }

            feed.isEmpty() && updates.isEmpty() -> StoreEmptyState(
                title = "Каталог недоступен",
                message = "Не удалось получить приложения из RuStore. Проверьте подключение к интернету и попробуйте снова.",
                buttonText = "Повторить",
                onClick = onRefresh,
                focusRequester = firstCardFr
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 2.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (updates.isNotEmpty()) {
                    item(key = "updates") {
                        StoreRowSection(
                            rowKey = "updates",
                            title = "ОБНОВЛЕНИЯ",
                            apps = updates.map { it.app },
                            installed = installed,
                            updateRow = true,
                            firstFocusRequester = firstCardFr,
                            onCardFocus = onCardFocus,
                            onOpenApp = onOpenApp
                        )
                    }
                }
                itemsIndexed(
                    items = feed,
                    key = { index, row -> "feed:$index:${row.title}" }
                ) { rowIndex, row ->
                    StoreRowSection(
                        rowKey = "feed:$rowIndex",
                        title = row.title,
                        apps = row.apps,
                        installed = installed,
                        updateRow = false,
                        firstFocusRequester = if (updates.isEmpty() && rowIndex == 0) firstCardFr else null,
                        onCardFocus = onCardFocus,
                        onOpenApp = onOpenApp
                    )
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.StoreEmptyState(
    title: String,
    message: String,
    buttonText: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester
) {
    Box(
        Modifier.fillMaxWidth().weight(1f),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 48.dp)
        ) {
            Text(
                text = title,
                color = KwText,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                color = KwTextDim,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(520.dp)
            )
            Spacer(Modifier.height(16.dp))
            PillButton(
                text = buttonText,
                onClick = onClick,
                focusRequester = focusRequester
            )
        }
    }
}

@Composable
private fun StoreRowSection(
    rowKey: String,
    title: String,
    apps: List<StoreApp>,
    installed: Map<String, Long>,
    updateRow: Boolean,
    firstFocusRequester: FocusRequester?,
    onCardFocus: (String, Boolean) -> Unit,
    onOpenApp: (StoreApp) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                color = KwTextDim,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.8.sp,
                maxLines = 1
            )
            if (updateRow) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${apps.size} ${pluralRu(apps.size, "обновление", "обновления", "обновлений")}",
                    color = KwTextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            itemsIndexed(apps) { index, app ->
                val instCode = installed[app.packageName]
                val hasUpdate = updateRow ||
                    (instCode != null && app.versionCode > instCode && app.versionCode > 0L)
                val cardKey = "$rowKey:$index"
                StoreCard(
                    app = app,
                    updateAvailable = hasUpdate,
                    installed = instCode != null,
                    focusRequester = if (index == 0) firstFocusRequester else null,
                    onFocusChanged = { focused -> onCardFocus(cardKey, focused) },
                    onClick = { onOpenApp(app) },
                    modifier = Modifier.width(120.dp)
                )
            }
        }
    }
}

@Composable
private fun StoreCard(
    app: StoreApp,
    updateAvailable: Boolean,
    installed: Boolean,
    focusRequester: FocusRequester?,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.055f else 1f,
        animationSpec = tween(130),
        label = "storeCardScale"
    )
    val shape = RoundedCornerShape(20.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

    Column(
        modifier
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
            .kwClickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(KwSurface)
        ) {
            StoreIconImage(
                url = app.iconUrl,
                name = app.name,
                letterSize = 26,
                modifier = Modifier.fillMaxSize()
            )
            if (updateAvailable) {
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF111113).copy(alpha = 0.86f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(KwGold)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "ОБНОВИТЬ",
                        color = Color.White,
                        fontSize = 7.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        maxLines = 1
                    )
                }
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
            text = app.name,
            color = if (focused) KwText else KwText.copy(alpha = 0.88f),
            fontSize = 12.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp)
        )
        val sub = when {
            updateAvailable -> "Есть обновление"
            app.rating != null -> {
                val rating = app.rating ?: 0.0
                val dl = app.downloadsText
                if (!dl.isNullOrBlank()) "★ ${formatStoreRating(rating)} · $dl"
                else "★ ${formatStoreRating(rating)}"
            }
            installed -> "Установлено"
            else -> ""
        }
        Text(
            text = sub.ifEmpty { " " },
            color = when {
                updateAvailable -> KwGold
                installed && app.rating == null -> KwGreen
                else -> KwTextMuted
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp)
        )
    }
}

@Composable
private fun StoreSearchContent(
    query: String,
    ru: Boolean,
    results: List<StoreApp>,
    loading: Boolean,
    error: String?,
    installed: Map<String, Long>,
    firstKeyFr: FocusRequester,
    onQueryChange: (String) -> Unit,
    onToggleLanguage: () -> Unit,
    onRetry: () -> Unit,
    onOpenApp: (StoreApp) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(title = "Магазин · Поиск", subtitle = "Приложения из каталога RuStore")
        StoreSearchField(query = query)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "РЕЗУЛЬТАТЫ",
                color = KwTextDim,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = when {
                    query.isBlank() -> ""
                    loading -> "Поиск…"
                    error != null -> ""
                    results.isEmpty() -> "Ничего не найдено"
                    else -> "${results.size} ${pluralRu(results.size, "совпадение", "совпадения", "совпадений")}"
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
            when {
                query.isBlank() -> Box(
                    Modifier.fillMaxSize().padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Введите название приложения или игру",
                        color = KwTextDim,
                        fontSize = 14.sp
                    )
                }

                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Ищем в RuStore…",
                        color = KwText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = error,
                            color = KwTextDim,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(12.dp))
                        PillButton(text = "Повторить", onClick = onRetry, compact = true)
                    }
                }

                results.isEmpty() -> Box(
                    Modifier.fillMaxSize().padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Ничего не найдено",
                            color = KwText,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Попробуйте изменить запрос",
                            color = KwTextDim,
                            fontSize = 12.sp
                        )
                    }
                }

                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 116.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 2.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    gridItemsIndexed(results) { _, app ->
                        val instCode = installed[app.packageName]
                        val hasUpdate = instCode != null && app.versionCode > instCode && app.versionCode > 0L
                        StoreCard(
                            app = app,
                            updateAvailable = hasUpdate,
                            installed = instCode != null,
                            focusRequester = null,
                            onFocusChanged = {},
                            onClick = { onOpenApp(app) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
        TvKeyboardPanel(
            query = query,
            onQueryChange = onQueryChange,
            ru = ru,
            onToggleLanguage = onToggleLanguage,
            firstKeyFocusRequester = firstKeyFr,
            onContentFocused = {}
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun StoreSearchField(query: String) {
    Row(
        Modifier
            .padding(horizontal = 32.dp)
            .fillMaxWidth()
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
            text = query.ifEmpty { "Введите название приложения…" },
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
}

@Composable
private fun StoreDetailScreen(
    app: StoreApp,
    installedCode: Long?,
    canInstall: Boolean,
    installState: StoreInstallState?,
    onInstall: (StoreApp) -> Unit,
    onOpenApp: (StoreApp) -> Unit,
    onOpenInRuStore: (StoreApp) -> Unit
) {
    val context = LocalContext.current
    val detailState = remember(app.packageName) {
        mutableStateOf(
            mergeStoreApp(app, RuStoreRepository.cachedDetails(context, app.packageName))
        )
    }
    LaunchedEffect(app.packageName) {
        val fetched = RuStoreRepository.details(context, app.packageName)
        if (fetched != null) detailState.value = mergeStoreApp(detailState.value, fetched)
    }
    val detail = detailState.value
    var viewerIndex by remember(detail.packageName) { mutableStateOf<Int?>(null) }

    val installed = installedCode != null
    val hasUpdate = installed && detail.versionCode > installedCode &&
        detail.versionCode > 0L &&
        (detail.minSdk <= 0 || detail.minSdk <= Build.VERSION.SDK_INT)
    val active = installState?.takeIf {
        it.packageName == detail.packageName && it.stage.isActive()
    }
    val failed = installState?.takeIf {
        it.packageName == detail.packageName && it.stage == InstallStage.FAILED
    }
    val detailView = LocalView.current
    val firstActionFr = remember { FocusRequester() }
    val detailScroll = remember(detail.packageName) { ScrollState(0) }
    val openAction = !installed || hasUpdate

    LaunchedEffect(detail.packageName, active == null) {
        requestFocusNow(view = detailView, requester = firstActionFr, delayMs = 80L)
        // Фокус на нижней кнопке не должен прокручивать карточку: при открытии
        // всегда показываем иконку и описание сверху.
        detailScroll.scrollTo(0)
        delay(120L)
        if (detailScroll.value != 0) detailScroll.scrollTo(0)
    }

    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(
            title = detail.name,
            subtitle = listOfNotNull(
                detail.company?.takeIf { it.isNotBlank() },
                detail.packageName.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(detailScroll)
                .padding(start = 32.dp, end = 32.dp, bottom = 24.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Box(
                    Modifier
                        .size(120.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(KwSurface)
                        .border(1.dp, kwHairline(0.10f), RoundedCornerShape(26.dp))
                ) {
                    StoreIconImage(
                        url = detail.iconUrl,
                        name = detail.name,
                        letterSize = 40,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (detail.rating != null) {
                            MetaChip("★ ${formatStoreRating(detail.rating)}", KwGold)
                        }
                        if (!detail.downloadsText.isNullOrBlank()) {
                            MetaChip(detail.downloadsText, KwTextDim)
                        }
                        val sizeText = formatStoreSize(detail.sizeBytes)
                        if (sizeText.isNotEmpty()) {
                            MetaChip(sizeText, KwTextDim)
                        }
                        if (!detail.versionName.isNullOrBlank()) {
                            MetaChip("v${detail.versionName}", KwTextDim)
                        }
                        if (!detail.age.isNullOrBlank()) {
                            MetaChip(detail.age, KwTextDim)
                        }
                        if (installed) {
                            MetaChip(
                                text = if (hasUpdate) "Установлено · есть обновление" else "Установлено",
                                color = if (hasUpdate) KwGold else KwGreen
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val description = detail.fullDescription?.takeIf { it.isNotBlank() }
                        ?: detail.shortDescription.takeIf { it.isNotBlank() }
                        ?: "Описание пока недоступно."
                    Text(
                        text = description,
                        color = KwTextDim,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis
                    )
                    val whatsNew = detail.whatsNew?.takeIf { it.isNotBlank() }
                    if (whatsNew != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "ЧТО НОВОГО",
                            color = KwTextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.6.sp
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = whatsNew,
                            color = KwTextDim,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            val screenshots = detail.screenshots
            if (screenshots.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "СКРИНШОТЫ",
                    color = KwTextMuted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp
                )
                Spacer(Modifier.height(8.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    itemsIndexed(screenshots) { index, url ->
                        StoreScreenshotCard(
                            url = url,
                            label = "${detail.name}: скриншот ${index + 1}",
                            onClick = { viewerIndex = index }
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (active != null) {
                val progress by animateFloatAsState(
                    targetValue = (active.progress.coerceIn(0, 100)) / 100f,
                    animationSpec = tween(220),
                    label = "storeInstallProgress"
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = active.message ?: "Установка…",
                        color = KwGold,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (active.stage == InstallStage.DOWNLOADING) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "${active.progress.coerceIn(0, 100)}%",
                            color = KwTextDim,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(KwSurfaceHi)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(KwGold)
                    )
                }
                Spacer(Modifier.height(14.dp))
            }

            if (failed != null) {
                Text(
                    text = failed.message ?: "Не удалось установить приложение",
                    color = KwRed,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!failed.detail.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = failed.detail,
                        color = KwTextMuted,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            if (!canInstall && active == null) {
                Text(
                    text = "Чтобы устанавливать приложения, разрешите установку из этого источника",
                    color = KwGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (active == null) {
                    val primaryText = when {
                        hasUpdate -> "Обновить"
                        installed -> "Открыть"
                        else -> "Установить"
                    }
                    PillButton(
                        text = primaryText,
                        onClick = {
                            if (openAction) onInstall(detail) else onOpenApp(detail)
                        },
                        focusRequester = firstActionFr,
                        icon = { tint ->
                            Icon(
                                if (openAction) Icons.Rounded.Download else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = tint
                            )
                        }
                    )
                }
                PillButton(
                    text = "В RuStore",
                    onClick = { onOpenInRuStore(detail) },
                    primary = false,
                    focusRequester = if (active != null) firstActionFr else null
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Назад — вернуться в Магазин",
                color = KwTextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }

    val viewerIdx = viewerIndex
    if (viewerIdx != null) {
        val shotUrl = detail.screenshots.getOrNull(viewerIdx).orEmpty()
        if (shotUrl.isNotEmpty()) {
            Dialog(
                onDismissRequest = { viewerIndex = null },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                val bitmap = rememberPoster(shotUrl)
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.94f))
                        .kwClickable(onClick = { viewerIndex = null })
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = "${detail.name}: скриншот ${viewerIdx + 1}",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Text(
                            text = "Загрузка…",
                            color = Color.White,
                            fontSize = 14.sp
                        )
                    }
                    Text(
                        text = "${viewerIdx + 1} / ${detail.screenshots.size} · Назад — закрыть",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun StoreScreenshotCard(
    url: String,
    label: String,
    onClick: () -> Unit
) {
    val bitmap = rememberPoster(url)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.035f else 1f,
        animationSpec = tween(130),
        label = "storeScreenshotScale"
    )
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .width(248.dp)
            .aspectRatio(16f / 9f)
            .zIndex(if (focused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(KwSurface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KwText else kwHairline(0.10f),
                shape = shape
            )
            .kwClickable(onClick = onClick)
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = label,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Загрузка…",
                    color = KwTextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun MetaChip(text: String, color: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.26f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun StoreIconImage(
    url: String?,
    name: String,
    letterSize: Int,
    modifier: Modifier = Modifier
) {
    val bitmap = rememberPoster(url)
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = name.trim().take(1).uppercase().ifBlank { "?" },
                color = KwText.copy(alpha = 0.82f),
                fontSize = letterSize.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

private fun formatStoreRating(rating: Double): String =
    String.format(Locale.US, "%.1f", rating)

private fun formatStoreSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.1f ГБ", mb / 1024.0)
    } else if (mb >= 10.0) {
        String.format(Locale.US, "%.0f МБ", mb)
    } else {
        String.format(Locale.US, "%.1f МБ", mb)
    }
}

private fun mergeStoreApp(base: StoreApp, extra: StoreApp?): StoreApp {
    if (extra == null) return base
    return base.copy(
        appId = if (extra.appId > 0L) extra.appId else base.appId,
        name = extra.name.takeIf { it.isNotBlank() } ?: base.name,
        shortDescription = extra.shortDescription.ifBlank { base.shortDescription },
        iconUrl = extra.iconUrl ?: base.iconUrl,
        versionCode = extra.versionCode.takeIf { it > 0L } ?: base.versionCode,
        versionName = extra.versionName ?: base.versionName,
        rating = extra.rating ?: base.rating,
        downloadsText = extra.downloadsText ?: base.downloadsText,
        sizeBytes = extra.sizeBytes.takeIf { it > 0L } ?: base.sizeBytes,
        company = extra.company ?: base.company,
        categories = extra.categories.ifEmpty { base.categories },
        fullDescription = extra.fullDescription ?: base.fullDescription,
        whatsNew = extra.whatsNew ?: base.whatsNew,
        appType = extra.appType ?: base.appType,
        age = extra.age ?: base.age,
        minSdk = extra.minSdk.takeIf { it > 0 } ?: base.minSdk,
        screenshots = extra.screenshots.ifEmpty { base.screenshots }
    )
}
