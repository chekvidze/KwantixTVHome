package ru.kwantix.home

import android.app.Activity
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
import androidx.compose.runtime.collectAsState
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
    var showKeshaManager by remember { mutableStateOf(false) }
    var storeDetailRequest by remember { mutableStateOf<StoreApp?>(null) }
    var storeDetailFromSearch by remember { mutableStateOf(false) }
    var forceSyncRequested by remember { mutableStateOf(false) }
    var reorderStartPkg by remember { mutableStateOf<String?>(null) }
    var channelMenu by remember { mutableStateOf<HomeChannel?>(null) }
    var pinDialog by remember { mutableStateOf<PinDialogRequest?>(null) }
    var parentalUnlockedAt by remember { mutableStateOf(0L) }
    var parentalVersion by remember { mutableStateOf(0) }
    var settingsUnlockedAt by remember { mutableStateOf(0L) }
    var homePrefs by remember { mutableStateOf(HomePrefsStore.load(context)) }
    var showHomePrefs by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var autoUpdatePrompted by remember { mutableStateOf(false) }
    var silentCheckActive by remember { mutableStateOf(false) }
    var showLimitReachedDialog by remember { mutableStateOf(false) }
    var appResumed by remember { mutableStateOf(true) }
    var uninstallTarget by remember { mutableStateOf<AppItem?>(null) }
    val updateState by UpdateManager.state.collectAsState()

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

    val guardBlockedApp: (String?, String, () -> Unit) -> Unit = { packageName, label, action ->
        if (!packageName.isNullOrBlank() && ParentalControl.isAppBlocked(context, packageName)) {
            pinDialog = PinDialogRequest(
                title = "Родительский контроль",
                subtitle = "«$label» защищено PIN-кодом. Введите PIN, чтобы открыть.",
                action = action
            )
        } else {
            action()
        }
    }

    val launchApp: (AppItem) -> Unit = { app ->
        guardBlockedApp(app.packageName, app.label) {
            if (!AppRepository.launchApp(context, app)) {
                Toast.makeText(
                    context,
                    "Не удалось открыть «${app.label}»",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val launchWatchNext: (WatchNextItem) -> Unit = { item ->
        guardBlockedApp(item.packageName, item.appLabel) {
            if (!AppRepository.launchWatchNext(context, item)) {
                Toast.makeText(
                    context,
                    "Не удалось открыть «${item.title}»",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val launchFeatured: (FeaturedItem) -> Unit = { item ->
        val pkg = item.packageName ?: item.app?.packageName
        val label = item.app?.label ?: item.title
        guardBlockedApp(pkg, label) {
            if (!AppRepository.launchFeatured(context, item)) {
                Toast.makeText(
                    context,
                    "Не удалось открыть «${item.title}»",
                    Toast.LENGTH_SHORT
                ).show()
            }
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

    val uninstallLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val target = uninstallTarget
        uninstallTarget = null
        refreshTick++
        if (result.resultCode == Activity.RESULT_OK && target != null) {
            Toast.makeText(
                context,
                "«${target.label}» удалено",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val launchSystemUninstall: (AppItem) -> Unit = { app ->
        uninstallTarget = app
        val uninstall = Intent(
            Intent.ACTION_UNINSTALL_PACKAGE,
            Uri.fromParts("package", app.packageName, null)
        ).putExtra(Intent.EXTRA_RETURN_RESULT, true)
        val launched = try {
            uninstallLauncher.launch(uninstall)
            true
        } catch (_: Exception) {
            false
        }
        if (!launched) {
            val deleted = try {
                uninstallLauncher.launch(
                    Intent(
                        Intent.ACTION_DELETE,
                        Uri.fromParts("package", app.packageName, null)
                    )
                )
                true
            } catch (_: Exception) {
                false
            }
            if (!deleted) {
                val details = try {
                    uninstallLauncher.launch(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", app.packageName, null)
                        )
                    )
                    true
                } catch (_: Exception) {
                    false
                }
                if (!details) {
                    uninstallTarget = null
                    Toast.makeText(
                        context,
                        "Не удалось открыть удаление «${app.label}»",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    val requestUninstall: (AppItem) -> Unit = { app ->
        if (isAdbEnabled(context) && AdbInstaller.authorized.value == true) {
            Toast.makeText(
                context,
                "Удаляю «${app.label}» через ADB…",
                Toast.LENGTH_SHORT
            ).show()
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    AdbInstaller.uninstall(context, app.packageName)
                }
                when (result) {
                    is AdbUninstallResult.Uninstalled -> {
                        refreshTick++
                        Toast.makeText(
                            context,
                            "«${app.label}» удалено",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is AdbUninstallResult.Failed -> {
                        Toast.makeText(
                            context,
                            "${result.message} · открою системное удаление",
                            Toast.LENGTH_LONG
                        ).show()
                        launchSystemUninstall(app)
                    }
                    is AdbUninstallResult.Unavailable,
                    is AdbUninstallResult.AuthPending -> launchSystemUninstall(app)
                }
            }
        } else {
            launchSystemUninstall(app)
        }
    }

    val backupCreateLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    BackupManager.export(context, uri)
                }
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val backupOpenLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pendingRestoreUri = uri
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                lastActivityAt = SystemClock.uptimeMillis()
                appResumed = true
                refreshTick++
            } else if (event == Lifecycle.Event.ON_STOP) {
                // Уход из лаунчера завершает сессию разблокировки каналов и настроек.
                parentalUnlockedAt = 0L
                settingsUnlockedAt = 0L
                appResumed = false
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
            settingsUnlockedAt = 0L
            showHomePrefs = false
            pendingRestoreUri = null
            showUpdateDialog = false
            showLimitReachedDialog = false
            showScreensaver = false
            uninstallTarget = null
            refreshTick++
        }
    }

    // Автопроверка обновлений при старте (не чаще раза в 12 часов).
    LaunchedEffect(Unit) {
        if (UpdateManager.shouldAutoCheck(context)) {
            silentCheckActive = true
            UpdateManager.check(context, silent = true)
        }
    }

    LaunchedEffect(updateState) {
        val s = updateState
        if (silentCheckActive) {
            if (s is UpdateManager.UpdateState.Available) {
                silentCheckActive = false
                if (!autoUpdatePrompted) {
                    autoUpdatePrompted = true
                    showUpdateDialog = true
                }
            } else if (s is UpdateManager.UpdateState.UpToDate ||
                s is UpdateManager.UpdateState.Failed ||
                s is UpdateManager.UpdateState.Idle
            ) {
                silentCheckActive = false
            }
        }
    }

    // Таймер сна: по истечении выключаем плееры, выходим на главную и показываем заставку.
    // Режим «до конца передачи» получит дедлайн в плеере, когда тот узнает конец передачи.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            val now = System.currentTimeMillis()
            if (SleepTimerStore.isExpired(context, now)) {
                SleepTimerStore.clear(context)
                playingChannel = null
                favPlaying = null
                appMenu = null
                channelMenu = null
                showPlaylists = false
                showAdbSettings = false
                showFavouriteManager = false
                showShortsFilter = false
                showHomePrefs = false
                screenName = Screen.Home.name
                lastActivityAt = SystemClock.uptimeMillis()
                showScreensaver = true
            }
        }
    }

    // Дневной лимит просмотра: считаем секунды в IPTV, «Любимом» и «Шортсах»,
    // раз в 5 секунд сбрасываем накопленное в SharedPreferences.
    LaunchedEffect(Unit) {
        var pendingMs = 0L
        var sinceFlush = 0L
        while (true) {
            delay(1_000L)
            val watching = appResumed &&
                (playingChannel != null || favPlaying != null || screenName == Screen.Shorts.name)
            val limitMin = ParentalControl.watchLimitMinutes(context)
            if (!watching || !ParentalControl.isEnabled(context) || limitMin <= 0) {
                if (pendingMs > 0L) {
                    ParentalControl.addWatchMs(context, pendingMs)
                    pendingMs = 0L
                    sinceFlush = 0L
                }
                continue
            }
            if (ParentalControl.isLimitBypassedToday(context)) {
                if (pendingMs > 0L) {
                    ParentalControl.addWatchMs(context, pendingMs)
                    pendingMs = 0L
                    sinceFlush = 0L
                }
                continue
            }
            pendingMs += 1_000L
            sinceFlush += 1_000L
            if (sinceFlush >= 5_000L) {
                ParentalControl.addWatchMs(context, pendingMs)
                pendingMs = 0L
                sinceFlush = 0L
            }
            val used = ParentalControl.watchUsedMs(context) + pendingMs
            if (used >= limitMin * 60_000L) {
                if (pendingMs > 0L) {
                    ParentalControl.addWatchMs(context, pendingMs)
                    pendingMs = 0L
                    sinceFlush = 0L
                }
                playingChannel = null
                favPlaying = null
                if (screenName == Screen.Shorts.name) screenName = Screen.Home.name
                showLimitReachedDialog = true
            }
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
        homePrefs.showScreensaver &&
        playingChannel == null && favPlaying == null &&
        appMenu == null && channelMenu == null && renameTarget == null &&
        pinDialog == null && bannerTarget == null &&
        !showUsageDialog && !sidebarFocused &&
        !showPlaylists && !showAdbSettings && !showFavouriteManager && !showShortsFilter && !showKeshaManager &&
        !showHomePrefs && !showUpdateDialog && pendingRestoreUri == null &&
        !showLimitReachedDialog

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
        if (showHomePrefs) {
            showHomePrefs = false
        } else if (showKeshaManager) {
            showKeshaManager = false
        } else if (showShortsFilter) {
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
        if (ParentalControl.watchLimitReached(context)) {
            showLimitReachedDialog = true
        } else if (ParentalControl.isRestricted(context, channel) &&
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
        } else if (ParentalControl.watchLimitReached(context)) {
            showLimitReachedDialog = true
        } else {
            guardBlockedApp(channel.packageName, channel.name) {
                if (!AppRepository.openRecommendationChannel(context, channel)) {
                    Toast.makeText(
                        context,
                        "Не удалось открыть «${channel.name}»",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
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

    val blockedAppsForDialog: List<AppItem> = remember(data.ranked, data.hiddenApps) {
        (data.ranked.map { it.app } + data.hiddenApps)
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    val showSettingsScreen: (Boolean) -> Unit = { openPlaylists ->
        appMenu = null
        channelMenu = null
        reorderStartPkg = null
        storeDetailRequest = null
        storeDetailFromSearch = false
        showPlaylists = openPlaylists
        showAdbSettings = false
        showFavouriteManager = false
        showShortsFilter = false
        showKeshaManager = false
        showHomePrefs = false
        screenName = Screen.Settings.name
    }

    val requestOpenSettings: (Boolean) -> Unit = { openPlaylists ->
        val settingsPinRequired = ParentalControl.isEnabled(context) &&
            ParentalControl.isSettingsPinEnabled(context) &&
            settingsUnlockedAt == 0L
        if (settingsPinRequired) {
            pinDialog = PinDialogRequest(
                title = "Настройки защищены",
                subtitle = "Введите PIN родительского контроля, чтобы открыть настройки",
                action = {
                    settingsUnlockedAt = System.currentTimeMillis()
                    showSettingsScreen(openPlaylists)
                }
            )
        } else {
            showSettingsScreen(openPlaylists)
        }
    }

    val openHomeLayoutSettings: () -> Unit = {
        showHomePrefs = true
    }

    val requestBackupExport: () -> Unit = {
        try {
            backupCreateLauncher.launch(BackupManager.suggestedFileName())
        } catch (_: Exception) {
            Toast.makeText(
                context,
                "Не найден файловый менеджер для сохранения копии",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val requestBackupRestore: () -> Unit = {
        try {
            backupOpenLauncher.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            Toast.makeText(
                context,
                "Не найден файловый менеджер для выбора копии",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val openUpdatesFromSettings: () -> Unit = {
        showUpdateDialog = true
        val s = UpdateManager.state.value
        if (s is UpdateManager.UpdateState.Idle ||
            s is UpdateManager.UpdateState.UpToDate ||
            s is UpdateManager.UpdateState.Failed ||
            s is UpdateManager.UpdateState.Installed
        ) {
            UpdateManager.resetTransient()
            UpdateManager.check(context)
        }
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
            if (showHomePrefs) {
                HomePrefsScreen(
                    prefs = homePrefs,
                    onPrefsChange = { updated ->
                        homePrefs = updated
                        HomePrefsStore.save(context, updated)
                    },
                    onClose = { showHomePrefs = false },
                    onContentFocused = {}
                )
            } else when (screen) {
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
                        homePrefs = homePrefs,
                        homeOrder = data.homeOrder,
                        reorderStartPkg = reorderStartPkg,
                        onReorderStartConsumed = { reorderStartPkg = null },
                        onSaveOrder = saveHomeOrder,
                        onLaunchFeatured = launchFeatured,
                        onOpenRecommendation = openRecommendation,
                        onLaunch = launchApp,
                        onAppLongPress = { appMenu = it },
                        onOpenApps = { screenName = Screen.Apps.name },
                        onOpenLayoutSettings = openHomeLayoutSettings,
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
                        onOpenVideo = { request ->
                            if (ParentalControl.watchLimitReached(context)) {
                                showLimitReachedDialog = true
                            } else {
                                favPlaying = request
                            }
                        },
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
                        showKeshaManager -> KeshaManagerScreen(
                            onClose = { showKeshaManager = false },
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
                            parentalRevision = parentalVersion,
                            homePrefs = homePrefs,
                            blockedApps = blockedAppsForDialog,
                            onParentalChanged = {
                                parentalVersion++
                                parentalUnlockedAt = 0L
                            },
                            onOpenChannelSettings = { showPlaylists = true },
                            onOpenAdbSettings = { showAdbSettings = true },
                            onOpenFavouriteSettings = { showFavouriteManager = true },
                            onOpenShortsFilterSettings = { showShortsFilter = true },
                            onOpenKeshaSettings = { showKeshaManager = true },
                            onOpenHomeLayoutSettings = openHomeLayoutSettings,
                            onOpenUpdates = openUpdatesFromSettings,
                            onBackupExport = requestBackupExport,
                            onBackupRestore = requestBackupRestore,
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
                storeDetailRequest = null
                storeDetailFromSearch = false
                showHomePrefs = false
                if (next == Screen.Settings) {
                    requestOpenSettings(false)
                } else if (next == Screen.Shorts && ParentalControl.watchLimitReached(context)) {
                    showLimitReachedDialog = true
                } else {
                    showPlaylists = false
                    showAdbSettings = false
                    showFavouriteManager = false
                    showShortsFilter = false
                    showKeshaManager = false
                    screenName = next.name
                }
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
        val blockedRaw = app.packageName in ParentalControl.blockedApps(context)
        val actions = ArrayList<DialogAction>()
        actions.add(
            DialogAction(label = "Открыть") {
                appMenu = null
                launchApp(app)
            }
        )
        actions.add(
            DialogAction(
                label = if (blockedRaw) "Разблокировать приложение" else "Заблокировать приложение"
            ) {
                appMenu = null
                val target = !blockedRaw
                val applyBlock = {
                    ParentalControl.setAppBlocked(context, app.packageName, target)
                    parentalVersion++
                    Toast.makeText(
                        context,
                        when {
                            target && ParentalControl.isEnabled(context) ->
                                "«${app.label}» заблокировано · для запуска нужен PIN"
                            target ->
                                "«${app.label}» в списке блокировки · включите контроль в Настройках"
                            else -> "«${app.label}» разблокировано"
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
                if (ParentalControl.isEnabled(context)) {
                    pinDialog = PinDialogRequest(
                        title = "Родительский контроль",
                        subtitle = if (target) {
                            "Введите PIN, чтобы заблокировать «${app.label}»"
                        } else {
                            "Введите PIN, чтобы разблокировать «${app.label}»"
                        },
                        action = applyBlock
                    )
                } else {
                    applyBlock()
                }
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
                requestUninstall(app)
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

    pendingRestoreUri?.let { uri ->
        KwDialog(
            title = "Восстановить копию?",
            message = "Текущие настройки, плейлисты и баннеры будут заменены данными из выбранного файла. После восстановления лаунчер перечитает настройки и сбросит кэши.",
            primaryText = "Восстановить",
            onPrimary = {
                pendingRestoreUri = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        BackupManager.restore(context, uri)
                    }
                    if (result.ok) {
                        KwThemeManager.load(context)
                        AppRepository.invalidateCachesAfterRestore()
                        IptvRepository.clearCaches(context)
                        homePrefs = HomePrefsStore.load(context)
                        weatherCityVersion++
                        parentalVersion++
                        parentalUnlockedAt = 0L
                        settingsUnlockedAt = 0L
                        refreshTick++
                    }
                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                }
            },
            secondaryText = "Отмена",
            onSecondary = { pendingRestoreUri = null },
            onDismiss = { pendingRestoreUri = null }
        )
    }

    if (showLimitReachedDialog) {
        val limitMinutes = ParentalControl.watchLimitMinutes(context)
        KwDialog(
            title = "Дневной лимит просмотра исчерпан",
            message = "На сегодня лимит ${SleepTimerStore.durationLabel(limitMinutes)} закончился. Введите PIN родительского контроля, чтобы разрешить просмотр до конца дня.",
            primaryText = "Ввести PIN",
            onPrimary = {
                showLimitReachedDialog = false
                pinDialog = PinDialogRequest(
                    title = "Родительский контроль",
                    subtitle = "Введите PIN, чтобы снять лимит просмотра на сегодня",
                    action = {
                        ParentalControl.bypassWatchLimitToday(context)
                        parentalVersion++
                        Toast.makeText(
                            context,
                            "Лимит просмотра снят на сегодня",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            },
            secondaryText = "Закрыть",
            onSecondary = { showLimitReachedDialog = false },
            onDismiss = { showLimitReachedDialog = false }
        )
    }

    if (showUpdateDialog) {
        UpdateStatusDialog(
            state = updateState,
            onCheck = {
                UpdateManager.resetTransient()
                UpdateManager.check(context)
            },
            onInstall = { info -> UpdateManager.downloadAndInstall(context, info) },
            onRetry = { info -> UpdateManager.retryInstall(context, info) },
            onDismiss = { showUpdateDialog = false }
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
                requestOpenSettings(true)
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
