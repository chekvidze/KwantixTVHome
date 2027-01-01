package ru.kwantix.home

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    internal val homeResetTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLog.install(this)
        super.onCreate(savedInstanceState)
        KwThemeManager.load(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        FavouriteServer.start(applicationContext)
        setContent {
            KwantixTheme {
                KwantixHomeApp(homeResetTick = homeResetTick.intValue)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        homeResetTick.intValue++
    }

    override fun onDestroy() {
        FavouriteServer.stop()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        try {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (_: Exception) {
        }
    }
}

/** Время бездействия на главной, после которого включается заставка ожидания. */
private const val SCREENSAVER_IDLE_MS = 120_000L

private data class LoadSnapshot(
    val launcher: LauncherData,
    val channels: ChannelsInfo,
    val defaultLauncher: Boolean,
    val usagePrompted: Boolean,
    val tvListings: Boolean,
    val tvPrompted: Boolean
)

/** Отложенное действие, которое выполнится после успешного ввода PIN родительского контроля. */
private data class PinDialogRequest(
    val title: String,
    val subtitle: String,
    val action: () -> Unit
)

@Composable
fun KwantixHomeApp(homeResetTick: Int) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var screenName by rememberSaveable { mutableStateOf(Screen.Home.name) }
    val screen = remember(screenName) {
        Screen.entries.firstOrNull { it.name == screenName } ?: Screen.Home
    }
    var sidebarFocused by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var data by remember { mutableStateOf(LauncherData()) }
    var loaded by remember { mutableStateOf(false) }
    var channels by remember { mutableStateOf(ChannelsInfo()) }
    var defaultLauncher by remember { mutableStateOf(false) }
    var tvListingsAccess by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var showUsageDialog by remember { mutableStateOf(false) }
    var promptChecked by remember { mutableStateOf(false) }
    var appMenu by remember { mutableStateOf<AppItem?>(null) }
    var renameTarget by remember { mutableStateOf<AppItem?>(null) }
    var bannerTarget by remember { mutableStateOf<AppItem?>(null) }
    var playingChannel by remember { mutableStateOf<HomeChannel?>(null) }
    var favPlaying by remember { mutableStateOf<FavPlayRequest?>(null) }
    var favFocusTick by remember { mutableIntStateOf(0) }
    var showPlaylists by remember { mutableStateOf(false) }
    var showAdbSettings by remember { mutableStateOf(false) }
    var showFavouriteManager by remember { mutableStateOf(false) }
    var showShortsFilter by remember { mutableStateOf(false) }
    var storeDetailRequest by remember { mutableStateOf<StoreApp?>(null) }
    var storeDetailFromSearch by remember { mutableStateOf(false) }
    var forceSyncRequested by remember { mutableStateOf(false) }
    var reorderStartPkg by remember { mutableStateOf<String?>(null) }
    var channelMenu by remember { mutableStateOf<HomeChannel?>(null) }
    var pinDialog by remember { mutableStateOf<PinDialogRequest?>(null) }
    var parentalUnlockedAt by remember { mutableStateOf(0L) }
    var parentalVersion by remember { mutableStateOf(0) }

    // Splash-приветствие, заставка ожидания и погода на главной.
    var showSplash by remember { mutableStateOf(true) }
    var showScreensaver by remember { mutableStateOf(false) }
    var lastActivityAt by remember { mutableStateOf(SystemClock.uptimeMillis()) }
    var weatherCityVersion by remember { mutableIntStateOf(0) }
    var weather by remember { mutableStateOf<WeatherNow?>(null) }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshTick++
    }

    val tvListingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                context,
                "Без доступа к ТВ-спискам раздел «Досмотреть» недоступен",
                Toast.LENGTH_LONG
            ).show()
        }
        refreshTick++
    }

    val requestTvListings: () -> Unit = {
        try {
            tvListingsLauncher.launch(TV_LISTINGS_PERMISSION)
        } catch (_: Exception) {
            Toast.makeText(
                context,
                "Не удалось запросить доступ к ТВ-спискам",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val openUsageSettings: () -> Unit = {
        try {
            settingsLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        } catch (_: Exception) {
            try {
                settingsLauncher.launch(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    "Не удалось открыть настройки",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val openHomeSettings: () -> Unit = {
        var launched = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    settingsLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                    launched = true
                }
            } catch (_: Exception) {
                launched = false
            }
        }
        if (!launched) {
            try {
                settingsLauncher.launch(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (_: Exception) {
                try {
                    settingsLauncher.launch(Intent(Settings.ACTION_SETTINGS))
                    Toast.makeText(
                        context,
                        "Откройте настройки лаунчера по умолчанию",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                    Toast.makeText(
                        context,
                        "Не удалось открыть настройки",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    val openDeveloperSettings: () -> Unit = {
        val candidates = listOf(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        var launched = false
        for (intent in candidates) {
            if (launched) break
            try {
                settingsLauncher.launch(intent)
                launched = true
            } catch (_: Exception) {
            }
        }
        if (!launched) {
            Toast.makeText(
                context,
                "Не удалось открыть настройки разработчика",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val launchApp: (AppItem) -> Unit = { app ->
        if (!AppRepository.launchApp(context, app)) {
            Toast.makeText(
                context,
                "Не удалось открыть «${app.label}»",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val launchWatchNext: (WatchNextItem) -> Unit = { item ->
        if (!AppRepository.launchWatchNext(context, item)) {
            Toast.makeText(
                context,
                "Не удалось открыть «${item.title}»",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val launchFeatured: (FeaturedItem) -> Unit = { item ->
        if (!AppRepository.launchFeatured(context, item)) {
            Toast.makeText(
                context,
                "Не удалось открыть «${item.title}»",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Long-press → "Изменить баннер": pick an image with GetContent (or OpenDocument as a fallback).
    val applyBanner: (Uri?) -> Unit = { uri ->
        val target = bannerTarget
        bannerTarget = null
        if (uri != null && target != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    AppRepository.setCustomBanner(context, target.packageName, uri)
                }
                if (ok) {
                    refreshTick++
                    Toast.makeText(
                        context,
                        "Баннер обновлён: ${target.label}",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        context,
                        "Не удалось установить баннер",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }
    val bannerPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> applyBanner(uri) }
    val bannerDocPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> applyBanner(uri) }

    val requestBanner: (AppItem) -> Unit = { app ->
        bannerTarget = app
        var launched = false
        try {
            bannerPicker.launch("image/*")
            launched = true
        } catch (_: Exception) {
        }
        if (!launched) {
            try {
                bannerDocPicker.launch(arrayOf("image/*"))
                launched = true
            } catch (_: Exception) {
            }
        }
        if (!launched) {
            bannerTarget = null
            Toast.makeText(
                context,
                "Не найден файловый менеджер для выбора изображения",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                lastActivityAt = SystemClock.uptimeMillis()
                refreshTick++
            } else if (event == Lifecycle.Event.ON_STOP) {
                // Уход из лаунчера завершает сессию разблокировки каналов.
                parentalUnlockedAt = 0L
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(homeResetTick) {
        if (homeResetTick > 0) {
            lastActivityAt = SystemClock.uptimeMillis()
            showScreensaver = false
            screenName = Screen.Home.name
            query = ""
            appMenu = null
            playingChannel = null
            favPlaying = null
            favFocusTick = 0
            showPlaylists = false
            showAdbSettings = false
            showFavouriteManager = false
            showShortsFilter = false
            storeDetailRequest = null
            storeDetailFromSearch = false
            forceSyncRequested = false
            reorderStartPkg = null
            channelMenu = null
            pinDialog = null
            parentalUnlockedAt = 0L
            refreshTick++
        }
    }

    // Погода с Gismeteo: кэш сразу, затем обновление и повтор каждые 30 минут.
    LaunchedEffect(weatherCityVersion) {
        val city = WeatherStore.city(context)
        weather = WeatherStore.loadCached(context, city)
        while (true) {
            val fresh = WeatherStore.fetchWeather(context, city)
            if (fresh != null) {
                weather = fresh
            } else if (weather == null) {
                weather = WeatherStore.loadCached(context, city)
            }
            delay(WEATHER_REFRESH_MS)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val now = System.currentTimeMillis()
            val nextDay = Calendar.getInstance().apply {
                timeInMillis = now
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            delay((nextDay - now).coerceAtLeast(1_000L))
            refreshTick++
        }
    }

    // Пока открыт раздел «Каналы», часто обновляем телепрограмму и при необходимости
    // синхронизируем плейлист/ЭПГ, чтобы передача в окошке менялась сразу.
    LaunchedEffect(screen) {
        if (screen != Screen.Channels) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            var fresh = withContext(Dispatchers.IO) { AppRepository.loadChannelsInfo(context) }
            if (fresh.needsSync) {
                withContext(Dispatchers.IO) { IptvRepository.sync(context, force = false) }
                fresh = withContext(Dispatchers.IO) { AppRepository.loadChannelsInfo(context) }
            }
            if (fresh != channels) {
                channels = fresh
                playingChannel?.let { current ->
                    playingChannel = fresh.channels.firstOrNull { it.epgKey == current.epgKey } ?: current
                }
            }
        }
    }

    LaunchedEffect(refreshTick) {
        val snapshot = withContext(Dispatchers.IO) {
            LoadSnapshot(
                launcher = AppRepository.load(context),
                channels = AppRepository.loadChannelsInfo(context),
                defaultLauncher = AppRepository.isDefaultLauncher(context),
                usagePrompted = AppRepository.wasUsagePrompted(context),
                tvListings = AppRepository.hasTvListingsAccess(context),
                tvPrompted = AppRepository.wasTvListingsPrompted(context)
            )
        }
        data = snapshot.launcher
        channels = snapshot.channels
        defaultLauncher = snapshot.defaultLauncher
        tvListingsAccess = snapshot.tvListings
        loaded = true
        val needsUsageDialog = !snapshot.launcher.usageAccess && !snapshot.usagePrompted
        if (!promptChecked) {
            promptChecked = true
            if (needsUsageDialog) {
                showUsageDialog = true
            }
        }
        if (!snapshot.tvListings && !snapshot.tvPrompted && !needsUsageDialog) {
            AppRepository.markTvListingsPrompted(context)
            requestTvListings()
        }
        val manualSync = forceSyncRequested
        forceSyncRequested = false
        if (manualSync || snapshot.channels.needsSync) {
            channels = snapshot.channels.copy(syncing = true)
            withContext(Dispatchers.IO) {
                IptvRepository.sync(context, force = manualSync)
            }
            val synced = withContext(Dispatchers.IO) { AppRepository.loadChannelsInfo(context) }
            channels = synced
            playingChannel?.let { current ->
                playingChannel = synced.channels.firstOrNull { it.epgKey == current.epgKey } ?: current
            }
        }
    }

    val screensaverAllowed = screen == Screen.Home &&
        playingChannel == null && favPlaying == null &&
        appMenu == null && channelMenu == null && renameTarget == null &&
        pinDialog == null && bannerTarget == null &&
        !showUsageDialog && !sidebarFocused &&
        !showPlaylists && !showAdbSettings && !showFavouriteManager && !showShortsFilter

    LaunchedEffect(screen, showScreensaver, screensaverAllowed) {
        if (screen != Screen.Home || showScreensaver || !screensaverAllowed) return@LaunchedEffect
        while (true) {
            delay(1_000L)
            if (SystemClock.uptimeMillis() - lastActivityAt >= SCREENSAVER_IDLE_MS) {
                showScreensaver = true
                break
            }
        }
    }

    val focusManager = LocalFocusManager.current
    BackHandler(enabled = playingChannel == null && favPlaying == null) {
        if (showShortsFilter) {
            showShortsFilter = false
        } else if (showAdbSettings) {
            showAdbSettings = false
        } else if (showFavouriteManager) {
            showFavouriteManager = false
        } else if (showPlaylists) {
            showPlaylists = false
        } else if (sidebarFocused) {
            focusManager.moveFocus(FocusDirection.Right)
        } else if (screen != Screen.Home) {
            screenName = Screen.Home.name
            appMenu = null
        }
    }

    BackHandler(enabled = showScreensaver) {
        lastActivityAt = SystemClock.uptimeMillis()
        showScreensaver = false
    }

    val openChannel: (HomeChannel) -> Unit = { channel ->
        if (ParentalControl.isRestricted(context, channel) &&
            System.currentTimeMillis() - parentalUnlockedAt >= ParentalControl.UNLOCK_SESSION_MS
        ) {
            pinDialog = PinDialogRequest(
                title = "Родительский контроль",
                subtitle = "Канал «${channel.name}» защищён PIN-кодом. Введите PIN, чтобы открыть его.",
                action = { playingChannel = channel }
            )
        } else {
            playingChannel = channel
        }
    }

    val doOpenRecommendation: (RecommendationChannel) -> Unit = { channel ->
        val direct = channel.directUrl?.takeIf { it.isNotBlank() }
        if (direct != null) {
            val existing = channels.channels.firstOrNull {
                it.url == direct && it.name.equals(channel.name, ignoreCase = true)
            } ?: channels.channels.firstOrNull { it.url == direct }
            openChannel(
                existing ?: HomeChannel(
                    id = 0,
                    name = channel.name,
                    url = direct,
                    logo = channel.logoUri ?: channel.imageUri
                )
            )
        } else if (!AppRepository.openRecommendationChannel(context, channel)) {
            Toast.makeText(
                context,
                "Не удалось открыть «${channel.name}»",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val openRecommendation: (RecommendationChannel) -> Unit = { channel ->
        val probe = channels.channels.firstOrNull { ch ->
            (channel.directUrl != null && ch.url == channel.directUrl) ||
                (channel.name.isNotBlank() && ch.name == channel.name)
        } ?: HomeChannel(
            id = 0,
            name = channel.name,
            url = channel.directUrl ?: "recommendation:${channel.key}",
            logo = channel.logoUri ?: channel.imageUri,
            currentTitle = channel.subtitle
        )
        if (ParentalControl.isRestricted(context, probe) &&
            System.currentTimeMillis() - parentalUnlockedAt >= ParentalControl.UNLOCK_SESSION_MS
        ) {
            pinDialog = PinDialogRequest(
                title = "Родительский контроль",
                subtitle = "Канал «${channel.name}» защищён PIN-кодом. Введите PIN, чтобы открыть его.",
                action = { doOpenRecommendation(channel) }
            )
        } else {
            doOpenRecommendation(channel)
        }
    }

    val saveHomeOrder: (List<String>) -> Unit = { packages ->
        AppRepository.setHomeOrder(context, packages)
        data = data.copy(homeOrder = packages)
    }

    val isChannelLocked: (HomeChannel) -> Boolean = remember(parentalVersion) {
        { channel -> ParentalControl.isRestricted(context, channel) }
    }
    val parentalEnabled = remember(parentalVersion) { ParentalControl.isEnabled(context) }
    val parentalHasPin = remember(parentalVersion) { ParentalControl.hasPin(context) }

    Box(
        Modifier
            .fillMaxSize()
            .background(KwBg)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    lastActivityAt = SystemClock.uptimeMillis()
                    if (showScreensaver) {
                        showScreensaver = false
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        lastActivityAt = SystemClock.uptimeMillis()
                    }
                }
            }
    ) {
        AppBackground()
        // Контент занимает область справа от непрозрачной боковой панели (68dp в свёрнутом виде).
        Box(
            Modifier
                .fillMaxSize()
                .padding(start = 68.dp)
        ) {
            when (screen) {
                    Screen.Search -> SearchScreen(
                        query = query,
                        onQueryChange = { query = it },
                        ranked = data.ranked,
                        channels = channels.channels,
                        isChannelLocked = isChannelLocked,
                        onLaunch = launchApp,
                        onOpenChannel = openChannel,
                        onOpenStoreApp = { app ->
                            storeDetailRequest = app
                            storeDetailFromSearch = true
                            screenName = Screen.Store.name
                        },
                        onAppLongPress = { appMenu = it },
                        onContentFocused = {}
                    )
                    Screen.Home -> HomeScreen(
                        featured = data.featured,
                        recommendations = data.recommendations,
                        recent = data.recent,
                        loaded = loaded,
                        weather = weather,
                        homeOrder = data.homeOrder,
                        reorderStartPkg = reorderStartPkg,
                        onReorderStartConsumed = { reorderStartPkg = null },
                        onSaveOrder = saveHomeOrder,
                        onLaunchFeatured = launchFeatured,
                        onOpenRecommendation = openRecommendation,
                        onLaunch = launchApp,
                        onAppLongPress = { appMenu = it },
                        onOpenApps = { screenName = Screen.Apps.name },
                        onContentFocused = {}
                    )
                    Screen.Channels -> ChannelsScreen(
                        info = channels,
                        isChannelLocked = isChannelLocked,
                        onOpenChannel = openChannel,
                        onChannelLongPress = { channel -> channelMenu = channel },
                        onContentFocused = {}
                    )
                    Screen.Favourite -> FavouriteScreen(
                        onOpenVideo = { request -> favPlaying = request },
                        focusTick = favFocusTick,
                        onContentFocused = {}
                    )
                    Screen.Shorts -> ShortsScreen(
                        onContentFocused = {}
                    )
                    Screen.Recommendations -> RecommendationsScreen(
                        refreshKey = refreshTick,
                        tvListingsAccess = tvListingsAccess,
                        onRequestTvListings = requestTvListings,
                        onOpenChannel = openRecommendation
                    )
                    Screen.Store -> StoreScreen(
                        refreshKey = refreshTick,
                        onAppsChanged = { refreshTick++ },
                        initialDetail = storeDetailRequest,
                        onInitialDetailConsumed = { storeDetailRequest = null },
                        onDirectDetailBack = if (storeDetailFromSearch) {
                            {
                                storeDetailFromSearch = false
                                screenName = Screen.Search.name
                            }
                        } else {
                            null
                        }
                    )
                    Screen.Apps -> AppsScreen(
                        ranked = data.ranked,
                        usageAccess = data.usageAccess,
                        onLaunch = launchApp,
                        onAppLongPress = { appMenu = it },
                        onContentFocused = {}
                    )
                    Screen.Settings -> when {
                        showAdbSettings -> AdbScreen(
                            onOpenDeveloperSettings = openDeveloperSettings,
                            onClose = { showAdbSettings = false },
                            onContentFocused = {}
                        )
                        showPlaylists -> PlaylistManagerScreen(
                            info = channels,
                            refreshKey = refreshTick,
                            onClose = { showPlaylists = false },
                            onChanged = {
                                forceSyncRequested = true
                                refreshTick++
                            },
                            onContentFocused = {}
                        )
                        showFavouriteManager -> FavouriteManagerScreen(
                            onClose = { showFavouriteManager = false },
                            onContentFocused = {}
                        )
                        showShortsFilter -> ShortsFilterScreen(
                            onClose = { showShortsFilter = false },
                            onContentFocused = {}
                        )
                        else -> SettingsScreen(
                            usageAccess = data.usageAccess,
                            defaultLauncher = defaultLauncher,
                            watchNextAllowed = tvListingsAccess,
                            appCount = data.ranked.size + data.hiddenApps.size,
                            hiddenApps = data.hiddenApps,
                            channels = channels,
                            parentalEnabled = parentalEnabled,
                            parentalHasPin = parentalHasPin,
                            onParentalChanged = {
                                parentalVersion++
                                parentalUnlockedAt = 0L
                            },
                            onOpenChannelSettings = { showPlaylists = true },
                            onOpenAdbSettings = { showAdbSettings = true },
                            onOpenFavouriteSettings = { showFavouriteManager = true },
                            onOpenShortsFilterSettings = { showShortsFilter = true },
                            onOpenUsageSettings = openUsageSettings,
                            onOpenHomeSettings = openHomeSettings,
                            onRequestWatchNextPermission = requestTvListings,
                            onResetStats = {
                                AppRepository.resetLocalStats(context)
                                refreshTick++
                            },
                            onUnhideApp = { app ->
                                AppRepository.unhideApp(context, app.packageName)
                                refreshTick++
                                Toast.makeText(
                                    context,
                                    "«${app.label}» возвращено",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onWeatherCityChanged = { weatherCityVersion++ },
                            onContentFocused = {}
                        )
                    }
                }
        }
        Sidebar(
            expanded = sidebarFocused,
            current = screen,
            onSelect = { next ->
                appMenu = null
                channelMenu = null
                reorderStartPkg = null
                showPlaylists = false
                showAdbSettings = false
                showFavouriteManager = false
                showShortsFilter = false
                storeDetailRequest = null
                storeDetailFromSearch = false
                screenName = next.name
            },
            onFocusChanged = { sidebarFocused = it },
            modifier = Modifier.align(Alignment.TopStart)
        )

        if (showScreensaver) {
            ScreensaverOverlay(
                weather = weather,
                onDismiss = {
                    lastActivityAt = SystemClock.uptimeMillis()
                    showScreensaver = false
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        if (showSplash) {
            SplashOverlay(
                onFinished = {
                    showSplash = false
                    lastActivityAt = SystemClock.uptimeMillis()
                }
            )
        }
    }

    appMenu?.let { app ->
        val actions = ArrayList<DialogAction>()
        actions.add(
            DialogAction(label = "Открыть") {
                appMenu = null
                launchApp(app)
            }
        )
        val onHome = data.recent.any { entry ->
            entry.app?.app?.packageName == app.packageName
        }
        if (onHome) {
            actions.add(
                DialogAction(label = "Переставить на главной") {
                    appMenu = null
                    screenName = Screen.Home.name
                    reorderStartPkg = app.packageName
                }
            )
        }
        actions.add(
            DialogAction(label = "Переименовать") {
                val target = app
                appMenu = null
                renameTarget = target
            }
        )
        actions.add(
            DialogAction(label = "Изменить баннер") {
                appMenu = null
                requestBanner(app)
            }
        )
        if (app.hasCustomBanner) {
            actions.add(
                DialogAction(label = "Сбросить баннер") {
                    appMenu = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            AppRepository.clearCustomBanner(context, app.packageName)
                        }
                        refreshTick++
                        Toast.makeText(context, "Баннер сброшен", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
        actions.add(
            DialogAction(label = "Скрыть приложение", destructive = true) {
                appMenu = null
                AppRepository.hideApp(context, app.packageName)
                refreshTick++
                Toast.makeText(
                    context,
                    "«${app.label}» скрыто. Вернуть можно в Настройках",
                    Toast.LENGTH_LONG
                ).show()
            }
        )
        actions.add(
            DialogAction(label = "Удалить приложение", destructive = true) {
                appMenu = null
                try {
                    val uninstall = Intent(
                        Intent.ACTION_DELETE,
                        Uri.fromParts("package", app.packageName, null)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(uninstall)
                } catch (_: Exception) {
                    Toast.makeText(
                        context,
                        "Не удалось открыть удаление «${app.label}»",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
        actions.add(
            DialogAction(label = "Отмена") {
                appMenu = null
            }
        )
        KwActionDialog(
            title = app.label,
            subtitle = "Приложение · ${app.packageName}",
            actions = actions,
            onDismiss = { appMenu = null }
        )
    }

    channelMenu?.let { channel ->
        val manuallyLocked = ParentalControl.isManuallyLocked(context, channel)
        val actions = ArrayList<DialogAction>()
        actions.add(
            DialogAction(label = "Открыть канал") {
                channelMenu = null
                openChannel(channel)
            }
        )
        actions.add(
            DialogAction(
                label = if (manuallyLocked) "Снять ручную блокировку" else "Заблокировать канал",
                destructive = !manuallyLocked
            ) {
                channelMenu = null
                ParentalControl.setManuallyLocked(context, channel, !manuallyLocked)
                parentalVersion++
                val controlActive = ParentalControl.isEnabled(context)
                Toast.makeText(
                    context,
                    when {
                        manuallyLocked -> "Блокировка «${channel.name}» снята"
                        controlActive -> "«${channel.name}» заблокирован · для просмотра нужен PIN"
                        else -> "«${channel.name}» в списке блокировки · включите контроль в Настройках"
                    },
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
        actions.add(
            DialogAction(label = "Отмена") {
                channelMenu = null
            }
        )
        val subtitle = buildString {
            append("Канал")
            if (channel.group.isNotBlank()) append(" · ${channel.group}")
            if (ParentalControl.isAdultChannel(channel)) append(" · 18+")
        }
        KwActionDialog(
            title = channel.name,
            subtitle = subtitle,
            actions = actions,
            onDismiss = { channelMenu = null }
        )
    }

    pinDialog?.let { request ->
        ParentalPinDialog(
            title = request.title,
            subtitle = request.subtitle,
            validate = { pin -> ParentalControl.verifyPin(context, pin) },
            onSuccess = {
                parentalUnlockedAt = System.currentTimeMillis()
                pinDialog = null
                request.action()
            },
            onDismiss = { pinDialog = null }
        )
    }

    renameTarget?.let { app ->
        RenameAppDialog(
            app = app,
            onSave = { newLabel ->
                renameTarget = null
                scope.launch {
                    withContext(Dispatchers.IO) {
                        AppRepository.setCustomLabel(
                            context,
                            app.packageName,
                            if (newLabel == app.originalLabel) null else newLabel
                        )
                    }
                    refreshTick++
                    Toast.makeText(
                        context,
                        if (newLabel == app.originalLabel) {
                            "Возвращено имя «${app.originalLabel}»"
                        } else {
                            "Переименовано: «$newLabel»"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onDismiss = { renameTarget = null }
        )
    }

    if (showUsageDialog) {
        KwDialog(
            title = "Точная статистика приложений",
            message = "Разрешите доступ к статистике использования, чтобы лаунчер показывал самые используемые приложения. Без разрешения он считает только запуски из самого лаунчера.",
            primaryText = "Открыть настройки",
            onPrimary = {
                showUsageDialog = false
                AppRepository.markUsagePrompted(context)
                openUsageSettings()
            },
            secondaryText = "Позже",
            onSecondary = {
                showUsageDialog = false
                AppRepository.markUsagePrompted(context)
                scope.launch {
                    delay(300)
                    AppRepository.markTvListingsPrompted(context)
                    requestTvListings()
                }
            },
            onDismiss = {
                showUsageDialog = false
                AppRepository.markUsagePrompted(context)
                scope.launch {
                    delay(300)
                    AppRepository.markTvListingsPrompted(context)
                    requestTvListings()
                }
            }
        )
    }

    playingChannel?.let { current ->
        val list = channels.channels.let { all ->
            if (all.any { it.epgKey == current.epgKey }) all else listOf(current)
        }
        FullscreenPlayer(
            channel = current,
            channels = list,
            isChannelLocked = isChannelLocked,
            onSwitchChannel = openChannel,
            onOpenChannelSettings = {
                playingChannel = null
                screenName = Screen.Settings.name
                showAdbSettings = false
                showFavouriteManager = false
                showShortsFilter = false
                showPlaylists = true
            },
            onClose = { playingChannel = null }
        )
    }

    favPlaying?.let { request ->
        FavouritePlayer(
            request = request,
            onClose = {
                favPlaying = null
                favFocusTick++
            }
        )
    }
}
