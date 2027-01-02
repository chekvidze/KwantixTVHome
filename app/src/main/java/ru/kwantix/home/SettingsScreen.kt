package ru.kwantix.home

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    usageAccess: Boolean,
    defaultLauncher: Boolean,
    watchNextAllowed: Boolean,
    appCount: Int,
    hiddenApps: List<AppItem>,
    channels: ChannelsInfo,
    parentalEnabled: Boolean,
    parentalHasPin: Boolean,
    parentalRevision: Int = 0,
    homePrefs: HomePrefs = HomePrefs(),
    blockedApps: List<AppItem> = emptyList(),
    onParentalChanged: () -> Unit,
    onOpenChannelSettings: () -> Unit,
    onOpenAdbSettings: () -> Unit,
    onOpenFavouriteSettings: () -> Unit,
    onOpenShortsFilterSettings: () -> Unit,
    onOpenKeshaSettings: () -> Unit = {},
    onOpenHomeLayoutSettings: () -> Unit = {},
    onOpenUpdates: () -> Unit = {},
    onBackupExport: () -> Unit = {},
    onBackupRestore: () -> Unit = {},
    onOpenUsageSettings: () -> Unit,
    onOpenHomeSettings: () -> Unit,
    onRequestWatchNextPermission: () -> Unit,
    onResetStats: () -> Unit,
    onUnhideApp: (AppItem) -> Unit,
    onWeatherCityChanged: () -> Unit = {},
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val firstFr = remember { FocusRequester() }
    var showResetDialog by remember { mutableStateOf(false) }
    var showHiddenDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showWeatherDialog by remember { mutableStateOf(false) }
    var showParentalMenu by remember { mutableStateOf(false) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showBackupMenu by remember { mutableStateOf(false) }
    var showBlockedApps by remember { mutableStateOf(false) }
    var showWatchLimitDialog by remember { mutableStateOf(false) }
    var pendingAfterPin by remember { mutableStateOf<(() -> Unit)?>(null) }
    var sleepStatus by remember { mutableStateOf(sleepStatusText(context)) }
    var pinFlow by remember { mutableStateOf<ParentalPinStage?>(null) }
    var newPin by remember { mutableStateOf("") }
    var favCount by remember { mutableStateOf(0) }
    var shortsFilterCount by remember { mutableStateOf(0) }
    var keshaSettings by remember { mutableStateOf(KeshaStore.load(context)) }
    var weatherCity by remember { mutableStateOf(WeatherStore.city(context)) }
    var weatherSummary by remember { mutableStateOf(WeatherStore.loadCached(context, weatherCity)) }
    val updateState by UpdateManager.state.collectAsState()
    val settingsPinOn = remember(parentalRevision, parentalEnabled) {
        parentalEnabled && ParentalControl.isSettingsPinEnabled(context)
    }
    val blockedAppSet = remember(parentalRevision) { ParentalControl.blockedApps(context) }
    val watchLimit = remember(parentalRevision) { ParentalControl.watchLimitMinutes(context) }

    fun requireCurrentPin(action: () -> Unit) {
        pendingAfterPin = action
        pinFlow = ParentalPinStage.CurrentForAction
    }

    val applyWatchLimit: (Int) -> Unit = { minutes ->
        val change = {
            ParentalControl.setWatchLimitMinutes(context, minutes)
            onParentalChanged()
            Toast.makeText(
                context,
                if (minutes > 0) {
                    "Лимит просмотра: ${SleepTimerStore.durationLabel(minutes)} в день"
                } else {
                    "Лимит просмотра выключен"
                },
                Toast.LENGTH_SHORT
            ).show()
        }
        if (ParentalControl.isEnabled(context)) {
            requireCurrentPin(change)
        } else {
            change()
        }
    }

    LaunchedEffect(weatherCity) {
        val cached = WeatherStore.loadCached(context, weatherCity)
        if (cached != null) {
            weatherSummary = cached
        } else {
            weatherSummary = withContext(Dispatchers.IO) { WeatherStore.fetchWeather(context, weatherCity) }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val counts = withContext(Dispatchers.IO) {
                FavouriteStore.loadChannels(context).size to ShortsFilterStore.load(context).size
            }
            if (counts.first != favCount) favCount = counts.first
            if (counts.second != shortsFilterCount) shortsFilterCount = counts.second
            val freshKesha = withContext(Dispatchers.IO) { KeshaStore.load(context) }
            if (freshKesha != keshaSettings) keshaSettings = freshKesha
            val freshSleep = sleepStatusText(context)
            if (freshSleep != sleepStatus) sleepStatus = freshSleep
            delay(1500L)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(
            title = "Настройки",
            subtitle = "Kwantix TV Home · версия ${BuildConfig.VERSION_NAME}"
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp)
        ) {
            SettingRow(
                title = "Тема оформления",
                description = "Цветовая схема лаунчера: фон, боковое меню, карточки и акценты",
                status = KwThemeManager.current.title,
                statusColor = KwAccent,
                actionLabel = "Выбрать",
                onClick = { showThemeDialog = true },
                focusRequester = firstFr,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Погода на главной",
                description = "Иконка и температура рядом с часами; город и источник Gismeteo",
                status = weatherSummary?.let { "${weatherCity.name} · ${formatTemp(it.tempC)}" }
                    ?: weatherCity.name,
                statusColor = KwAccent,
                actionLabel = "Выбрать",
                onClick = { showWeatherDialog = true },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Главный экран",
                description = "Какие разделы показывать на главной: рекомендации, приложения, погода, часы и заставка",
                status = if (homePrefs.hiddenCount == 0) "Все разделы" else "Скрыто: ${homePrefs.hiddenCount}",
                statusColor = if (homePrefs.hiddenCount == 0) KwGreen else KwGold,
                actionLabel = "Настроить",
                onClick = onOpenHomeLayoutSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Таймер сна",
                description = "Выключить плеер и вернуться на главную через заданное время или после окончания передачи",
                status = sleepStatus,
                statusColor = if (sleepStatus == "Выключен") KwGold else KwGreen,
                actionLabel = "Настроить",
                onClick = { showSleepDialog = true },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Каналы и телепрограмма",
                description = "Встроенный IPTV-плеер: плейлисты M3U, телепрограмма (EPG) и каналы",
                status = when {
                    channels.playlists.isEmpty() -> "Плейлист не добавлен"
                    channels.channels.isNotEmpty() ->
                        "${channels.channels.size} ${pluralRu(channels.channels.size, "канал", "канала", "каналов")}"
                    channels.loading || channels.syncing -> "Загрузка…"
                    else -> "Нет каналов"
                },
                statusColor = if (channels.channels.isNotEmpty()) KwGreen else KwGold,
                actionLabel = "Открыть",
                onClick = onOpenChannelSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            val adbEnabled = isAdbEnabled(context)
            val adbAuthorized by AdbInstaller.authorized.collectAsState()
            val installAllowed = StoreInstaller.canInstall(context)
            val adbReady = adbEnabled && adbAuthorized == true
            SettingRow(
                title = "Подключение по ADB",
                description = "Установка приложений из Магазина через консоль ADB на ТВ — без системного окна подтверждения",
                status = when {
                    adbReady -> "ADB готов"
                    adbEnabled -> "ADB включён"
                    installAllowed -> "Разрешение выдано"
                    else -> "ADB выключен"
                },
                statusColor = if (adbReady || installAllowed) KwGreen else KwGold,
                actionLabel = "Открыть",
                onClick = onOpenAdbSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Любимое",
                description = "Каналы авторов RuTube для раздела «Любимое»: QR-код для выбора с телефона и список выбранных каналов",
                status = if (favCount > 0) "Выбрано $favCount из $FAVOURITE_MAX_CHANNELS" else "Каналы не выбраны",
                statusColor = if (favCount > 0) KwGreen else KwGold,
                actionLabel = "Открыть",
                onClick = onOpenFavouriteSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Фильтр шортсов по хештегу",
                description = "Лента «Шортсы» из RuTube по выбранным хештегам: ввод пультом или выбор с телефона по QR-коду",
                status = if (shortsFilterCount > 0) "Выбрано: $shortsFilterCount" else "Без фильтра",
                statusColor = if (shortsFilterCount > 0) KwGreen else KwGold,
                actionLabel = "Настроить",
                onClick = onOpenShortsFilterSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "НейроПомощник «${keshaSettings.displayName}»",
                description = "ИИ-ассистент в «Поиске»: настройка API и промта по QR-коду, плагин управления ТВ и кнопка «Кеша» рядом со строкой поиска",
                status = when {
                    !keshaSettings.configured -> "Не настроен"
                    keshaSettings.pluginInstalled -> "Готов · плагин ТВ"
                    else -> "Настроен"
                },
                statusColor = if (keshaSettings.configured) KwGreen else KwGold,
                actionLabel = "Открыть",
                onClick = onOpenKeshaSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Родительский контроль",
                description = "PIN для каналов 18+, заблокированных приложений и настроек, а также дневной лимит просмотра",
                status = when {
                    !parentalHasPin -> "PIN не задан"
                    parentalEnabled -> "Включён"
                    else -> "Выключен"
                },
                statusColor = if (parentalEnabled) KwGreen else KwGold,
                actionLabel = "Настроить",
                onClick = { showParentalMenu = true },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Статистика использования",
                description = "Считать самые используемые приложения",
                status = if (usageAccess) "Разрешена" else "Не разрешена",
                statusColor = if (usageAccess) KwGreen else KwGold,
                actionLabel = "Открыть настройки",
                onClick = onOpenUsageSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Досмотреть (Watch Next)",
                description = "Показывать на главном фильмы и сериалы, которые можно досмотреть в приложениях",
                status = if (watchNextAllowed) "Разрешено" else "Нет доступа",
                statusColor = if (watchNextAllowed) KwGreen else KwGold,
                actionLabel = "Разрешить",
                onClick = onRequestWatchNextPermission,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Лаунчер по умолчанию",
                description = "Кнопка «Домой» будет открывать Kwantix TV Home",
                status = if (defaultLauncher) "Выбран" else "Не выбран",
                statusColor = if (defaultLauncher) KwGreen else KwGold,
                actionLabel = "Выбрать",
                onClick = onOpenHomeSettings,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Скрытые приложения",
                description = "Приложения, скрытые долгим нажатием. Здесь их можно вернуть на главный экран",
                status = if (hiddenApps.isEmpty()) "Нет" else "Скрыто: ${hiddenApps.size}",
                statusColor = if (hiddenApps.isEmpty()) KwGreen else KwGold,
                actionLabel = "Показать",
                onClick = { showHiddenDialog = true },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Резервная копия",
                description = "Сохранить или восстановить настройки, плейлисты IPTV и баннеры в JSON-файл",
                status = null,
                statusColor = KwGold,
                actionLabel = "Открыть",
                onClick = { showBackupMenu = true },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Проверка обновлений",
                description = "Найти новую версию на GitHub Releases и установить APK прямо с телевизора",
                status = updateStatusLabel(updateState),
                statusColor = when (updateState) {
                    is UpdateManager.UpdateState.Available,
                    is UpdateManager.UpdateState.Downloading,
                    is UpdateManager.UpdateState.Installing,
                    is UpdateManager.UpdateState.PermissionNeeded,
                    is UpdateManager.UpdateState.Installed -> KwGreen
                    is UpdateManager.UpdateState.Failed -> KwGold
                    else -> KwTextDim
                },
                actionLabel = when (updateState) {
                    is UpdateManager.UpdateState.Checking -> "Проверка…"
                    is UpdateManager.UpdateState.Downloading -> "Загрузка…"
                    is UpdateManager.UpdateState.Installing -> "Установка…"
                    else -> "Проверить"
                },
                onClick = onOpenUpdates,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            SettingRow(
                title = "Сбросить счётчики запусков",
                description = "Очистить локальную историю запусков внутри лаунчера",
                status = null,
                statusColor = KwGold,
                actionLabel = "Сбросить",
                onClick = { showResetDialog = true },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(12.dp))
            InfoCard(
                appCount = appCount,
                usageAccess = usageAccess,
                hiddenCount = hiddenApps.size
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = firstFr, delayMs = 50L)
    }

    if (showParentalMenu) {
        val actions = ArrayList<DialogAction>()
        if (!parentalHasPin) {
            actions.add(
                DialogAction(label = "Задать PIN-код") {
                    showParentalMenu = false
                    newPin = ""
                    pinFlow = ParentalPinStage.Create
                }
            )
        } else {
            actions.add(
                DialogAction(
                    label = if (parentalEnabled) "Выключить контроль" else "Включить контроль"
                ) {
                    showParentalMenu = false
                    if (parentalEnabled) {
                        pinFlow = ParentalPinStage.CurrentForDisable
                    } else {
                        ParentalControl.setEnabled(context, true)
                        onParentalChanged()
                        Toast.makeText(
                            context,
                            "Родительский контроль включён",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
            actions.add(
                DialogAction(label = "Сменить PIN-код") {
                    showParentalMenu = false
                    pinFlow = ParentalPinStage.CurrentForChange
                }
            )
            actions.add(
                DialogAction(label = "Снять все ручные блокировки") {
                    showParentalMenu = false
                    ParentalControl.clearManualLocks(context)
                    onParentalChanged()
                    Toast.makeText(
                        context,
                        "Ручные блокировки каналов сняты",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
        if (parentalHasPin) {
            actions.add(
                DialogAction(label = "Заблокированные приложения") {
                    showParentalMenu = false
                    showBlockedApps = true
                }
            )
            actions.add(
                DialogAction(
                    label = if (settingsPinOn) "Выключить PIN для настроек" else "Включить PIN для настроек"
                ) {
                    showParentalMenu = false
                    val target = !settingsPinOn
                    val change = {
                        ParentalControl.setSettingsPinEnabled(context, target)
                        onParentalChanged()
                        Toast.makeText(
                            context,
                            if (target) "Настройки будут требовать PIN" else "PIN для настроек выключен",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    if (ParentalControl.isEnabled(context)) {
                        requireCurrentPin(change)
                    } else {
                        change()
                    }
                }
            )
            actions.add(
                DialogAction(
                    label = if (watchLimit > 0) {
                        "Дневной лимит: ${SleepTimerStore.durationLabel(watchLimit)}"
                    } else {
                        "Дневной лимит просмотра"
                    }
                ) {
                    showParentalMenu = false
                    showWatchLimitDialog = true
                }
            )
        }
        actions.add(
            DialogAction(label = "Отмена") { showParentalMenu = false }
        )
        KwActionDialog(
            title = "Родительский контроль",
            subtitle = when {
                !parentalHasPin -> "Задайте 4-значный PIN-код"
                parentalEnabled -> "Включён · каналы 18+, приложения, настройки и лимит времени"
                else -> "Выключен · блокировки не действуют"
            },
            actions = actions,
            onDismiss = { showParentalMenu = false }
        )
    }

    when (pinFlow) {
        ParentalPinStage.Create -> ParentalPinDialog(
            title = "Новый PIN-код",
            subtitle = "Придумайте 4-значный PIN для родительского контроля",
            validate = { pin -> pin.length == ParentalControl.PIN_LENGTH },
            onSuccess = { pin ->
                newPin = pin
                pinFlow = ParentalPinStage.Confirm
            },
            onDismiss = { pinFlow = null },
            errorMessage = "PIN должен состоять из 4 цифр"
        )
        ParentalPinStage.Confirm -> ParentalPinDialog(
            title = "Повторите PIN-код",
            subtitle = "Введите новый PIN ещё раз, чтобы подтвердить",
            validate = { pin -> pin == newPin },
            onSuccess = {
                val ok = ParentalControl.setPin(context, newPin)
                if (ok) {
                    ParentalControl.setEnabled(context, true)
                    onParentalChanged()
                    Toast.makeText(
                        context,
                        "PIN сохранён · контроль включён",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                newPin = ""
                pinFlow = null
            },
            onDismiss = {
                newPin = ""
                pinFlow = null
            },
            errorMessage = "PIN-коды не совпали"
        )
        ParentalPinStage.CurrentForChange -> ParentalPinDialog(
            title = "Текущий PIN-код",
            subtitle = "Введите действующий PIN, чтобы сменить его",
            validate = { pin -> ParentalControl.verifyPin(context, pin) },
            onSuccess = {
                newPin = ""
                pinFlow = ParentalPinStage.Create
            },
            onDismiss = { pinFlow = null }
        )
        ParentalPinStage.CurrentForDisable -> ParentalPinDialog(
            title = "Выключить контроль",
            subtitle = "Введите действующий PIN, чтобы выключить родительский контроль",
            validate = { pin -> ParentalControl.verifyPin(context, pin) },
            onSuccess = {
                ParentalControl.setEnabled(context, false)
                onParentalChanged()
                pinFlow = null
                Toast.makeText(
                    context,
                    "Родительский контроль выключен",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { pinFlow = null }
        )
        ParentalPinStage.CurrentForAction -> ParentalPinDialog(
            title = "Текущий PIN-код",
            subtitle = "Введите действующий PIN, чтобы изменить настройку",
            validate = { pin -> ParentalControl.verifyPin(context, pin) },
            onSuccess = {
                pinFlow = null
                val action = pendingAfterPin
                pendingAfterPin = null
                action?.invoke()
            },
            onDismiss = {
                pinFlow = null
                pendingAfterPin = null
            }
        )
        null -> Unit
    }

    if (showSleepDialog) {
        val now = System.currentTimeMillis()
        val active = SleepTimerStore.hasActive(context, now)
        val actions = ArrayList<DialogAction>()
        SleepTimerStore.DURATIONS_MIN.forEach { minutes ->
            actions.add(
                DialogAction(label = SleepTimerStore.durationLabel(minutes)) {
                    SleepTimerStore.setMinutes(context, minutes)
                    showSleepDialog = false
                    sleepStatus = sleepStatusText(context)
                    Toast.makeText(
                        context,
                        "Таймер сна: ${SleepTimerStore.durationLabel(minutes)}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
        actions.add(
            DialogAction(label = "До конца передачи") {
                SleepTimerStore.setUntilProgramEnd(context)
                showSleepDialog = false
                sleepStatus = sleepStatusText(context)
                Toast.makeText(
                    context,
                    "Таймер сна сработает в конце текущей передачи",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
        if (active) {
            actions.add(
                DialogAction(label = "Выключить таймер") {
                    SleepTimerStore.clear(context)
                    showSleepDialog = false
                    sleepStatus = sleepStatusText(context)
                }
            )
        }
        actions.add(DialogAction(label = "Отмена") { showSleepDialog = false })
        KwActionDialog(
            title = "Таймер сна",
            subtitle = "Плеер закроется и лаунчер вернётся на главную",
            actions = actions,
            onDismiss = { showSleepDialog = false }
        )
    }

    if (showBackupMenu) {
        KwActionDialog(
            title = "Резервная копия",
            subtitle = "Настройки, плейлисты IPTV и баннеры сохраняются в JSON-файл через файловый менеджер",
            actions = listOf(
                DialogAction(label = "Сохранить копию") {
                    showBackupMenu = false
                    onBackupExport()
                },
                DialogAction(label = "Восстановить из файла") {
                    showBackupMenu = false
                    onBackupRestore()
                },
                DialogAction(label = "Отмена") { showBackupMenu = false }
            ),
            onDismiss = { showBackupMenu = false }
        )
    }

    if (showWatchLimitDialog) {
        val limits = listOf(0, 30, 60, 120, 180)
        val actions = ArrayList<DialogAction>()
        limits.forEach { minutes ->
            val label = if (minutes == 0) {
                "Выключен"
            } else {
                "${SleepTimerStore.durationLabel(minutes)} в день" +
                    if (minutes == watchLimit) " · выбран" else ""
            }
            actions.add(
                DialogAction(label = label) {
                    showWatchLimitDialog = false
                    applyWatchLimit(minutes)
                }
            )
        }
        actions.add(DialogAction(label = "Отмена") { showWatchLimitDialog = false })
        KwActionDialog(
            title = "Дневной лимит просмотра",
            subtitle = "IPTV, «Любимое» и «Шортсы» перестанут открываться после исчерпания лимита",
            actions = actions,
            onDismiss = { showWatchLimitDialog = false }
        )
    }

    if (showBlockedApps && pinFlow == null) {
        BlockedAppsDialog(
            apps = blockedApps,
            blockedPackages = blockedAppSet,
            onToggle = { app, blocked ->
                val change = {
                    ParentalControl.setAppBlocked(context, app.packageName, blocked)
                    onParentalChanged()
                }
                if (ParentalControl.isEnabled(context)) {
                    requireCurrentPin(change)
                } else {
                    change()
                }
            },
            onDismiss = { showBlockedApps = false }
        )
    }

    if (showThemeDialog) {
        ThemePickerDialog(
            current = KwThemeManager.current,
            onSelect = { option ->
                KwThemeManager.select(context, option)
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showWeatherDialog) {
        WeatherCityDialog(
            current = weatherCity,
            onSelect = { city ->
                weatherCity = city
                WeatherStore.saveCity(context, city)
                weatherSummary = null
                showWeatherDialog = false
                onWeatherCityChanged()
            },
            onDismiss = { showWeatherDialog = false }
        )
    }

    if (showResetDialog) {
        KwDialog(
            title = "Сбросить счётчики?",
            message = "Локальная история запусков внутри лаунчера будет очищена. Статистика Android, если доступ к ней разрешён, останется прежней.",
            primaryText = "Сбросить",
            onPrimary = {
                showResetDialog = false
                onResetStats()
            },
            secondaryText = "Отмена",
            onSecondary = { showResetDialog = false },
            onDismiss = { showResetDialog = false }
        )
    }

    if (showHiddenDialog) {
        HiddenAppsDialog(
            hiddenApps = hiddenApps,
            onUnhide = onUnhideApp,
            onDismiss = { showHiddenDialog = false }
        )
    }
}

private fun sleepStatusText(context: Context): String {
    val now = System.currentTimeMillis()
    if (SleepTimerStore.isUntilProgramEnd(context)) {
        return if (SleepTimerStore.deadline(context) > now) {
            "До конца передачи · ${SleepTimerStore.formatRemaining(SleepTimerStore.remainingMs(context, now))}"
        } else {
            "До конца передачи"
        }
    }
    val deadline = SleepTimerStore.deadline(context)
    return if (deadline > now) {
        "Осталось ${SleepTimerStore.formatRemaining(SleepTimerStore.remainingMs(context, now))}"
    } else {
        "Выключен"
    }
}

private fun updateStatusLabel(state: UpdateManager.UpdateState): String? = when (state) {
    UpdateManager.UpdateState.Idle -> null
    UpdateManager.UpdateState.Checking -> "Проверка…"
    is UpdateManager.UpdateState.UpToDate -> "Актуально"
    is UpdateManager.UpdateState.Available -> "Доступна ${state.info.version}"
    is UpdateManager.UpdateState.Downloading -> "Загрузка ${state.progress}%"
    is UpdateManager.UpdateState.Installing -> "Установка…"
    is UpdateManager.UpdateState.PermissionNeeded -> "Нужно разрешение"
    is UpdateManager.UpdateState.Installed -> "Установлено"
    is UpdateManager.UpdateState.Failed -> "Ошибка"
}

private enum class ParentalPinStage { Create, Confirm, CurrentForChange, CurrentForDisable, CurrentForAction }

@Composable
private fun SettingRow(
    title: String,
    description: String,
    status: String?,
    statusColor: Color,
    actionLabel: String,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.012f else 1f,
        animationSpec = tween(140),
        label = "settingScale"
    )
    val shape = RoundedCornerShape(18.dp)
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
                if (it.isFocused) onFocused?.invoke()
            }
            .clip(shape)
            .background(if (focused) KwSurfaceHi else KwSurface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KwText else kwHairline(0.07f),
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = KwText,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = description,
                color = KwTextDim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (status != null) {
                StatusChip(text = status, color = statusColor)
                Spacer(Modifier.height(8.dp))
            }
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (focused) KwText else kwHairline(0.12f))
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = actionLabel,
                    color = if (focused) KwOnLight else KwText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun InfoCard(
    appCount: Int,
    usageAccess: Boolean,
    hiddenCount: Int
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (KwIsLight) KwSurface else Color.White.copy(alpha = 0.035f))
            .border(1.dp, if (KwIsLight) KwBorder.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.06f), RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 15.dp)
    ) {
        Text(
            text = "О ПРИЛОЖЕНИИ",
            color = KwTextDim,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.6.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Kwantix TV Home ${BuildConfig.VERSION_NAME}",
                color = KwText,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Android TV лаунчер",
                color = KwTextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Создатель: Чеквидзец, Deepseek 4.1 Flash",
            color = KwTextDim,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "Приложений на устройстве: $appCount · скрыто: $hiddenCount",
            color = KwTextDim,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "Каналы: встроенный IPTV-плеер (M3U + EPG)",
            color = KwTextDim,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "Статистика: " + if (usageAccess) "Android + запуски лаунчера" else "только запуски лаунчера",
            color = KwTextDim,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HiddenAppsDialog(
    hiddenApps: List<AppItem>,
    onUnhide: (AppItem) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val focusTarget = remember { FocusRequester() }
        val dialogView = LocalView.current
        LaunchedEffect(hiddenApps.size) {
            requestFocusNow(view = dialogView, requester = focusTarget, delayMs = 60L)
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.72f))
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = "Скрытые приложения",
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (hiddenApps.isEmpty()) {
                        "Все приложения на месте"
                    } else {
                        "Нажмите «Вернуть», чтобы снова показать приложение в лаунчере"
                    },
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(14.dp))
                if (hiddenApps.isEmpty()) {
                    Text(
                        text = "Скрытых приложений нет.",
                        color = KwTextDim,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 14.dp)
                    )
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        hiddenApps.forEachIndexed { index, app ->
                            HiddenAppRow(
                                app = app,
                                onUnhide = { onUnhide(app) },
                                focusRequester = if (index == 0) focusTarget else null
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillButton(
                        text = "Закрыть",
                        onClick = onDismiss,
                        primary = hiddenApps.isEmpty(),
                        focusRequester = if (hiddenApps.isEmpty()) focusTarget else null
                    )
                }
            }
        }
    }
}

@Composable
private fun HiddenAppRow(
    app: AppItem,
    onUnhide: () -> Unit,
    focusRequester: FocusRequester?
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (KwIsLight) KwSurfaceHi.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.05f))
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(KwSurfaceHi),
            contentAlignment = Alignment.Center
        ) {
            if (app.icon != null) {
                Image(
                    bitmap = app.icon,
                    contentDescription = app.label,
                    modifier = Modifier.fillMaxSize(0.8f),
                    contentScale = ContentScale.Fit
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = app.label,
            color = KwText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        PillButton(
            text = "Вернуть",
            onClick = onUnhide,
            compact = true,
            focusRequester = focusRequester
        )
    }
}

/** Диалог выбора темы: сетка готовых тем с мини-превью палитры. */
@Composable
private fun ThemePickerDialog(
    current: KwThemeOption,
    onSelect: (KwThemeOption) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogView = LocalView.current
        val firstFr = remember { FocusRequester() }
        val firstIndex = remember(current) {
            KwThemeOption.entries.indexOf(current).coerceAtLeast(0)
        }
        LaunchedEffect(Unit) {
            requestFocusNow(view = dialogView, requester = firstFr, delayMs = 60L)
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.72f))
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(26.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = "Тема оформления",
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Сейчас: ${current.title} · выберите готовую тему пультом",
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(14.dp))
                val options = KwThemeOption.entries
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.chunked(2).forEachIndexed { rowIndex, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEachIndexed { colIndex, option ->
                                val index = rowIndex * 2 + colIndex
                                ThemeTile(
                                    option = option,
                                    selected = option == current,
                                    focusRequester = if (index == firstIndex) firstFr else null,
                                    onClick = { onSelect(option) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (row.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillButton(
                        text = "Закрыть",
                        onClick = onDismiss,
                        primary = false,
                        compact = true
                    )
                }
            }
        }
    }
}

@Composable
private fun ThemeTile(
    option: KwThemeOption,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = tween(120),
        label = "themeTileScale"
    )
    val p = option.palette
    val shape = RoundedCornerShape(14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Column(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(p.bg)
            .border(
                width = if (focused) 2.dp else if (selected) 1.5.dp else 1.dp,
                color = when {
                    focused -> KwText
                    selected -> KwAccent
                    else -> kwHairline(0.10f)
                },
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(46.dp, 26.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(p.bg)
                    .border(1.dp, p.border, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(p.surfaceHi))
                    Box(Modifier.size(7.dp).clip(CircleShape).background(p.accent))
                    Box(Modifier.size(7.dp).clip(CircleShape).background(p.gold))
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = option.title,
                    color = p.text,
                    fontSize = 13.sp,
                    fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (selected) "выбрана" else if (p.isLight) "светлая" else "тёмная",
                    color = if (selected) p.accent else p.textDim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}
