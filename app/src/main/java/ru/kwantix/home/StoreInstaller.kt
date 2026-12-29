package ru.kwantix.home

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal const val ADB_UNAVAILABLE_MESSAGE = "ADB недоступен"

enum class InstallStage { DOWNLOADING, EXTRACTING, CONFIRMING, INSTALLING, DONE, FAILED }

fun InstallStage.isActive(): Boolean =
    this == InstallStage.DOWNLOADING ||
        this == InstallStage.EXTRACTING ||
        this == InstallStage.CONFIRMING ||
        this == InstallStage.INSTALLING

data class StoreInstallState(
    val packageName: String,
    val appName: String,
    val stage: InstallStage,
    val progress: Int = 0,
    val message: String? = null,
    val detail: String? = null
)

/**
 * Скачивает архив приложения из RuStore, распаковывает APK и устанавливает их.
 * Если на ТВ включена «Отладка по сети», APK ставятся через локальный ADB (
 * [AdbInstaller]) — без системного окна подтверждения, в том числе на Android ниже 12.
 * Первое подключение к ADB требует один раз подтвердить ключ лаунчера на экране ТВ.
 * Если ADB недоступен, а разрешение на установку выдано, APK передаются в PackageInstaller:
 * обновления приложений, установленных из Магазина, на Android 12+ тогда тоже ставятся
 * без окна подтверждения. Результат приходит в [StoreInstallReceiver] и отражается в [state].
 */
object StoreInstaller {
    const val ACTION_INSTALL_RESULT = "ru.kwantix.home.STORE_INSTALL_RESULT"
    const val EXTRA_PACKAGE = "ru.kwantix.home.extra.STORE_PACKAGE"
    const val EXTRA_APP_NAME = "ru.kwantix.home.extra.STORE_APP_NAME"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<StoreInstallState?>(null)
    val state: StateFlow<StoreInstallState?> = _state.asStateFlow()
    private var job: Job? = null

    fun canInstall(context: Context): Boolean = try {
        context.packageManager.canRequestPackageInstalls()
    } catch (_: Exception) {
        false
    }

    /** Устанавливать можно через ADB (если включена отладка по сети) или с разрешением неизвестных источников. */
    fun canInstallOrAdb(context: Context): Boolean =
        canInstall(context) || isAdbEnabled(context)

    /** Открывает настройки разрешения установки; возвращает true, если экран настроек запущен. */
    fun openPermissionSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri),
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            Intent(Settings.ACTION_SECURITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try {
                context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun start(context: Context, app: StoreApp): Boolean {
        val appContext = context.applicationContext
        if (job?.isActive == true) return false
        val current = _state.value
        if (current != null && current.stage.isActive()) return false
        if (!canInstallOrAdb(appContext)) return false
        _state.value = StoreInstallState(
            packageName = app.packageName,
            appName = app.name,
            stage = InstallStage.DOWNLOADING,
            progress = 0,
            message = "Получаем ссылку…"
        )
        job = scope.launch {
            try {
                performInstall(appContext, app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = StoreInstallState(
                    packageName = app.packageName,
                    appName = app.name,
                    stage = InstallStage.FAILED,
                    progress = 0,
                    message = "Не удалось скачать или подготовить приложение",
                    detail = e.message?.takeIf { it.isNotBlank() }
                )
                cleanupCache(appContext)
            }
        }
        return true
    }

    private suspend fun performInstall(context: Context, app: StoreApp) {
        val url = RuStoreApi.downloadLink(context, app.appId, app.versionCode)
            ?: throw IllegalStateException("RuStore не вернул ссылку на скачивание")
        // Сначала чистим старый кэш, и только потом создаём каталог загрузки:
        // иначе cleanup удаляет папку store, и загрузка падает с ENOENT.
        cleanupCache(context)
        val storeDir = File(context.cacheDir, "store").apply { mkdirs() }
        val archive = File(storeDir, "${app.appId}-${app.versionCode}.bin")
        download(context, url, archive) { pct ->
            _state.value = StoreInstallState(
                packageName = app.packageName,
                appName = app.name,
                stage = InstallStage.DOWNLOADING,
                progress = pct,
                message = "Загрузка…"
            )
        }
        _state.value = StoreInstallState(
            packageName = app.packageName,
            appName = app.name,
            stage = InstallStage.EXTRACTING,
            progress = 100,
            message = "Подготовка пакета…"
        )
        val apksDir = File(storeDir, "${app.appId}-${app.versionCode}").apply { mkdirs() }
        val apks = extractApks(archive, apksDir, url)
        if (apks.isEmpty()) throw IllegalStateException("В архиве RuStore не найден APK")

        // Сначала пробуем установить через локальный ADB: shell-права позволяют ставить и
        // обновлять приложения без системного окна подтверждения на любой версии Android.
        _state.value = StoreInstallState(
            packageName = app.packageName,
            appName = app.name,
            stage = InstallStage.INSTALLING,
            progress = 100,
            message = "Устанавливаем через ADB…"
        )
        val adbResult = AdbInstaller.install(context, apks) { message ->
            _state.value = StoreInstallState(
                packageName = app.packageName,
                appName = app.name,
                stage = InstallStage.INSTALLING,
                progress = 100,
                message = message
            )
        }
        when (adbResult) {
            is AdbInstallResult.Installed -> {
                _state.value = StoreInstallState(
                    packageName = app.packageName,
                    appName = app.name,
                    stage = InstallStage.DONE,
                    progress = 100,
                    message = "Установлено"
                )
                RuStoreRepository.invalidateUpdates()
                cleanupCache(context)
                return
            }
            is AdbInstallResult.AuthPending -> {
                _state.value = StoreInstallState(
                    packageName = app.packageName,
                    appName = app.name,
                    stage = InstallStage.FAILED,
                    progress = 0,
                    message = "Подтвердите доступ к ADB на ТВ",
                    detail = "Подтвердите запрос отладки на экране ТВ («Всегда разрешать…» → OK) и повторите установку."
                )
                cleanupCache(context)
                return
            }
            is AdbInstallResult.Failed -> {
                _state.value = StoreInstallState(
                    packageName = app.packageName,
                    appName = app.name,
                    stage = InstallStage.FAILED,
                    progress = 0,
                    message = adbResult.message,
                    detail = adbResult.detail
                )
                cleanupCache(context)
                return
            }
            is AdbInstallResult.Unavailable -> {
                if (!canInstall(context)) {
                    _state.value = StoreInstallState(
                        packageName = app.packageName,
                        appName = app.name,
                        stage = InstallStage.FAILED,
                        progress = 0,
                        message = ADB_UNAVAILABLE_MESSAGE,
                        detail = "Включите «Отладка по сети» в настройках разработчика ТВ или разрешите установку из этого источника."
                    )
                    cleanupCache(context)
                    return
                }
                // ADB не сработал — ставим обычным способом через PackageInstaller.
            }
        }

        val total = apks.sumOf { it.length() }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setAppPackageName(app.packageName)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Обновления приложений, установленных из Магазина, ставятся без системного окна.
                // Android учитывает это только вместе с разрешением
                // UPDATE_PACKAGES_WITHOUT_USER_ACTION из манифеста; для первой установки
                // и приложений из других источников он всё равно вернёт STATUS_PENDING_USER_ACTION.
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            setSize(total)
        }
        val sessionId = installer.createSession(params)
        _state.value = StoreInstallState(
            packageName = app.packageName,
            appName = app.name,
            stage = InstallStage.CONFIRMING,
            progress = 100,
            message = "Устанавливаем…"
        )
        try {
            installer.openSession(sessionId).use { session ->
                apks.forEachIndexed { index, file ->
                    val entryName = if (apks.size == 1) "base.apk" else "split_$index.apk"
                    FileInputStream(file).use { input ->
                        session.openWrite(entryName, 0, file.length()).use { out ->
                            input.copyTo(out, 64 * 1024)
                            session.fsync(out)
                        }
                    }
                }
                session.commit(buildPendingIntent(context, app).intentSender)
            }
        } catch (e: Throwable) {
            try {
                installer.abandonSession(sessionId)
            } catch (_: Throwable) {
            }
            throw e
        }
    }

    private fun download(
        context: Context,
        url: String,
        target: File,
        onProgress: (Int) -> Unit
    ) {
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) RuStoreTls.configure(context, conn)
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", RuStoreApi.USER_AGENT)
        conn.setRequestProperty("Accept", "*/*")
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Сервер RuStore вернул ошибку $code")
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: 0L
            var downloaded = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        } else if (lastPct < 0) {
                            lastPct = 0
                            onProgress(0)
                        }
                    }
                    out.flush()
                }
            }
            if (downloaded <= 0L) throw IllegalStateException("RuStore вернул пустой файл")
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("Не удалось сохранить скачанный файл")
            }
        } catch (e: Throwable) {
            try {
                tmp.delete()
            } catch (_: Throwable) {
            }
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun extractApks(archive: File, outDir: File, url: String): List<File> {
        val path = url.substringBefore('?').lowercase()
        if (path.endsWith(".apk")) {
            val dst = File(outDir, "base.apk")
            archive.copyTo(dst, overwrite = true)
            return if (dst.length() > 0L) listOf(dst) else emptyList()
        }
        val result = ArrayList<File>()
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            var index = 0
            while (entry != null) {
                if (!entry.isDirectory && entry.name.lowercase().endsWith(".apk")) {
                    val dst = File(outDir, "apk_${index++}.apk")
                    FileOutputStream(dst).use { out -> zip.copyTo(out, 64 * 1024) }
                    if (dst.length() > 0L) result.add(dst) else dst.delete()
                    if (result.size >= 24) break
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return result
    }

    private fun buildPendingIntent(context: Context, app: StoreApp): PendingIntent {
        val intent = Intent(context, StoreInstallReceiver::class.java).apply {
            action = ACTION_INSTALL_RESULT
            putExtra(EXTRA_PACKAGE, app.packageName)
            putExtra(EXTRA_APP_NAME, app.name)
        }
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        return PendingIntent.getBroadcast(context, app.packageName.hashCode(), intent, flags)
    }

    internal fun onPendingUserAction(packageName: String, appName: String?) {
        val current = _state.value
        _state.value = StoreInstallState(
            packageName = packageName,
            appName = current?.appName ?: appName ?: packageName,
            stage = InstallStage.INSTALLING,
            progress = 100,
            message = "Устанавливаем…"
        )
    }

    internal fun onResult(
        context: Context,
        packageName: String,
        appName: String?,
        status: Int,
        rawMessage: String?
    ) {
        val current = _state.value
        val name = current?.appName ?: appName ?: packageName
        if (status == PackageInstaller.STATUS_SUCCESS) {
            _state.value = StoreInstallState(
                packageName = packageName,
                appName = name,
                stage = InstallStage.DONE,
                progress = 100,
                message = "Установлено"
            )
            RuStoreRepository.invalidateUpdates()
        } else {
            _state.value = StoreInstallState(
                packageName = packageName,
                appName = name,
                stage = InstallStage.FAILED,
                progress = 0,
                message = failureMessage(status),
                detail = rawMessage?.takeIf { it.isNotBlank() }
            )
        }
        cleanupCache(context)
    }

    private fun failureMessage(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Установка заблокирована системой"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "Установка отменена"
        PackageInstaller.STATUS_FAILURE_INVALID -> "Пакет повреждён или не подходит"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "Конфликт с установленной версией приложения"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Недостаточно места на устройстве"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Приложение несовместимо с этим устройством"
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> "Время установки истекло"
        else -> "Не удалось установить приложение"
    }

    private fun cleanupCache(context: Context) {
        try {
            File(context.cacheDir, "store").deleteRecursively()
        } catch (_: Throwable) {
        }
    }
}

class StoreInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != StoreInstaller.ACTION_INSTALL_RESULT) return
        val pkg = intent.getStringExtra(StoreInstaller.EXTRA_PACKAGE) ?: return
        val appName = intent.getStringExtra(StoreInstaller.EXTRA_APP_NAME)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            StoreInstaller.onPendingUserAction(pkg, appName)
            val confirm: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirm)
                } catch (_: Throwable) {
                    StoreInstaller.onResult(
                        context, pkg, appName, PackageInstaller.STATUS_FAILURE,
                        "Не удалось открыть системное окно подтверждения установки"
                    )
                }
            } else {
                StoreInstaller.onResult(
                    context, pkg, appName, PackageInstaller.STATUS_FAILURE,
                    "Система не передала окно подтверждения установки"
                )
            }
        } else {
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            StoreInstaller.onResult(context, pkg, appName, status, message)
        }
    }
}
