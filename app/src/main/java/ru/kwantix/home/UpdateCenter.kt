package ru.kwantix.home

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Проверка и установка обновлений лаунчера из GitHub Releases. */
object UpdateManager {
    private const val API_LATEST =
        "https://api.github.com/repos/chekvidze/KwantixTVHome/releases/latest"
    private const val PREFS = "kwantix_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val AUTO_CHECK_INTERVAL_MS = 12 * 3600_000L

    const val ACTION_INSTALL_RESULT = "ru.kwantix.home.UPDATE_INSTALL_RESULT"
    const val EXTRA_VERSION = "ru.kwantix.home.extra.UPDATE_VERSION"

    data class UpdateInfo(
        val version: String,
        val tagName: String,
        val notes: String,
        val apkUrl: String,
        val apkSizeBytes: Long,
        val pageUrl: String
    )

    sealed interface UpdateState {
        data object Idle : UpdateState
        data object Checking : UpdateState
        data class UpToDate(val version: String) : UpdateState
        data class Available(val info: UpdateInfo) : UpdateState
        data class Downloading(val info: UpdateInfo, val progress: Int) : UpdateState
        data class Installing(val info: UpdateInfo, val message: String) : UpdateState
        data class PermissionNeeded(val info: UpdateInfo) : UpdateState
        data class Installed(val info: UpdateInfo) : UpdateState
        data class Failed(
            val message: String,
            val detail: String? = null,
            val info: UpdateInfo? = null
        ) : UpdateState
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null
    private var downloaded: File? = null

    private fun isBusy(s: UpdateState): Boolean =
        s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Installing

    fun shouldAutoCheck(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    fun isNewer(remote: String, current: String): Boolean {
        fun parts(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V").substringBefore('-')
                .split('.').map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(remote)
        val b = parts(current)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun check(context: Context, silent: Boolean = false) {
        val app = context.applicationContext ?: context
        if (job?.isActive == true) return
        _state.value = UpdateState.Checking
        job = scope.launch {
            try {
                val info = fetchLatest()
                try {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                } catch (_: Throwable) {
                }
                if (isNewer(info.version, BuildConfig.VERSION_NAME)) {
                    _state.value = UpdateState.Available(info)
                } else {
                    _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                }
            } catch (e: Throwable) {
                val message = when {
                    e.message?.contains("HTTP 403") == true ->
                        "GitHub временно ограничил проверку обновлений"
                    e.message?.contains("HTTP") == true -> "Сервер обновлений вернул ошибку"
                    else -> "Не удалось проверить обновления"
                }
                _state.value = if (silent) UpdateState.Idle else UpdateState.Failed(
                    message = message,
                    detail = e.message?.takeIf { it.isNotBlank() }
                )
            }
        }
    }

    private fun fetchLatest(): UpdateInfo {
        val conn = (URL(API_LATEST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "KwantixTVHome/${BuildConfig.VERSION_NAME}")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
                throw IllegalStateException("Последний релиз ещё не опубликован")
            }
            val tag = root.optString("tag_name").trim().ifEmpty { "v?" }
            val version = tag.removePrefix("v").removePrefix("V").trim().ifEmpty { "?" }
            val notes = root.optString("body", "").trim()
            val pageUrl = root.optString("html_url", "")
            val assets = root.optJSONArray("assets")
            var apkUrl = ""
            var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "")
                        apkSize = asset.optLong("size", 0L)
                        if (apkUrl.isNotBlank()) break
                    }
                }
            }
            if (apkUrl.isBlank()) throw IllegalStateException("В релизе нет APK-файла")
            return UpdateInfo(
                version = version,
                tagName = tag,
                notes = notes.take(6000),
                apkUrl = apkUrl,
                apkSizeBytes = apkSize,
                pageUrl = pageUrl
            )
        } finally {
            conn.disconnect()
        }
    }

    fun downloadAndInstall(context: Context, info: UpdateInfo) {
        val app = context.applicationContext ?: context
        if (job?.isActive == true) return
        _state.value = UpdateState.Downloading(info, 0)
        job = scope.launch {
            try {
                val file = download(app, info)
                downloaded = file
                installFile(app, info, file)
            } catch (e: Throwable) {
                _state.value = UpdateState.Failed(
                    "Не удалось скачать обновление",
                    e.message?.takeIf { it.isNotBlank() },
                    info
                )
            }
        }
    }

    /** Повтор установки: использует уже скачанный APK, если он есть. */
    fun retryInstall(context: Context, info: UpdateInfo) {
        val app = context.applicationContext ?: context
        if (job?.isActive == true) return
        val cached = downloaded?.takeIf { it.exists() && it.length() > 0L }
        if (cached == null) {
            downloadAndInstall(app, info)
            return
        }
        _state.value = UpdateState.Installing(info, "Устанавливаем обновление…")
        job = scope.launch {
            try {
                installFile(app, info, cached)
            } catch (e: Throwable) {
                _state.value = UpdateState.Failed(
                    "Не удалось установить обновление",
                    e.message?.takeIf { it.isNotBlank() },
                    info
                )
            }
        }
    }

    private fun download(context: Context, info: UpdateInfo): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        val target = File(dir, "KwantixTVHome-${info.version}.apk")
        val tmp = File(dir, target.name + ".part")
        val conn = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "KwantixTVHome/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "*/*")
        }
        try {
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0L) {
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                _state.value = UpdateState.Downloading(info, pct)
                            }
                        } else {
                            val pct = ((done / (1024 * 1024)) % 100).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                _state.value = UpdateState.Downloading(info, pct)
                            }
                        }
                    }
                    out.flush()
                }
            }
            if (done <= 0L) throw IllegalStateException("Сервер вернул пустой файл")
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("Не удалось сохранить APK")
            }
            _state.value = UpdateState.Downloading(info, 100)
            return target
        } catch (e: Throwable) {
            runCatching { tmp.delete() }
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun installFile(context: Context, info: UpdateInfo, apk: File) {
        _state.value = UpdateState.Installing(info, "Устанавливаем обновление…")
        // Сначала пробуем локальный ADB, если он уже проверен и доступен.
        if (isAdbEnabled(context) && AdbInstaller.authorized.value == true) {
            val result = AdbInstaller.install(context, listOf(apk)) { msg ->
                _state.value = UpdateState.Installing(info, msg)
            }
            when (result) {
                is AdbInstallResult.Installed -> {
                    _state.value = UpdateState.Installed(info)
                    cleanup(context)
                    return
                }
                is AdbInstallResult.AuthPending -> {
                    _state.value = UpdateState.Failed(
                        "Подтвердите доступ к ADB на ТВ",
                        "Подтвердите запрос отладки на экране ТВ и повторите установку.",
                        info
                    )
                    return
                }
                is AdbInstallResult.Failed -> {
                    _state.value = UpdateState.Failed(result.message, result.detail, info)
                    return
                }
                is AdbInstallResult.Unavailable -> {
                    // ADB не сработал — пробуем обычную установку через PackageInstaller.
                }
            }
        }
        if (!StoreInstaller.canInstall(context)) {
            _state.value = UpdateState.PermissionNeeded(info)
            return
        }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setAppPackageName(context.packageName)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            setSize(apk.length())
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                FileInputStream(apk).use { input ->
                    session.openWrite("base.apk", 0L, apk.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        session.fsync(out)
                    }
                }
                session.commit(buildPendingIntent(context, info).intentSender)
            }
        } catch (e: Throwable) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    private fun buildPendingIntent(context: Context, info: UpdateInfo): PendingIntent {
        val intent = Intent(context, UpdateInstallReceiver::class.java).apply {
            action = ACTION_INSTALL_RESULT
            putExtra(EXTRA_VERSION, info.version)
        }
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        return PendingIntent.getBroadcast(context, 0x55504441, intent, flags)
    }

    internal fun onPendingUserAction(version: String?) {
        val current = _state.value
        val info = when (current) {
            is UpdateState.Installing -> current.info
            is UpdateState.Downloading -> current.info
            is UpdateState.Failed -> current.info
            is UpdateState.PermissionNeeded -> current.info
            else -> null
        } ?: infoFromVersion(version) ?: return
        _state.value = UpdateState.Installing(info, "Подтвердите установку в системном окне…")
    }

    internal fun onResult(
        context: Context,
        version: String?,
        status: Int,
        rawMessage: String?
    ) {
        val current = _state.value
        val info = when (current) {
            is UpdateState.Installing -> current.info
            is UpdateState.Downloading -> current.info
            is UpdateState.Failed -> current.info
            is UpdateState.PermissionNeeded -> current.info
            is UpdateState.Available -> current.info
            else -> null
        } ?: infoFromVersion(version)
        if (status == PackageInstaller.STATUS_SUCCESS) {
            if (info != null) _state.value = UpdateState.Installed(info)
            else _state.value = UpdateState.Idle
            cleanup(context)
        } else {
            _state.value = UpdateState.Failed(
                failureMessage(status),
                rawMessage?.takeIf { it.isNotBlank() },
                info
            )
        }
    }

    private fun infoFromVersion(version: String?): UpdateInfo? {
        val v = version?.trim().orEmpty()
        if (v.isEmpty()) return null
        return UpdateInfo(v, "v$v", "", "", 0L, "")
    }

    private fun cleanup(context: Context) {
        downloaded = null
        runCatching { File(context.cacheDir, "update").deleteRecursively() }
    }

    private fun failureMessage(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "Установка отменена"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Установка заблокирована системой"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "Конфликт с установленной версией"
        PackageInstaller.STATUS_FAILURE_INVALID -> "APK повреждён или не подходит"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Недостаточно места на устройстве"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Обновление несовместимо с устройством"
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> "Время установки истекло"
        else -> "Не удалось установить обновление"
    }

    fun sizeText(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes >= 1024 * 1024 -> "%.2f МБ".format(bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "%.0f КБ".format(bytes / 1024.0)
        else -> "$bytes Б"
    }

    fun resetTransient() {
        val s = _state.value
        if (s is UpdateState.Failed || s is UpdateState.Installed || s is UpdateState.UpToDate) {
            _state.value = UpdateState.Idle
        }
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateManager.ACTION_INSTALL_RESULT) return
        val version = intent.getStringExtra(UpdateManager.EXTRA_VERSION)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            UpdateManager.onPendingUserAction(version)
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
                    UpdateManager.onResult(
                        context, version, PackageInstaller.STATUS_FAILURE,
                        "Не удалось открыть системное окно подтверждения"
                    )
                }
            } else {
                UpdateManager.onResult(
                    context, version, PackageInstaller.STATUS_FAILURE,
                    "Система не передала окно подтверждения"
                )
            }
        } else {
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            UpdateManager.onResult(context, version, status, message)
        }
    }
}

/** Диалог проверки/установки обновления с описанием релиза и прогрессом. */
@Composable
fun UpdateStatusDialog(
    state: UpdateManager.UpdateState,
    onCheck: () -> Unit,
    onInstall: (UpdateManager.UpdateInfo) -> Unit,
    onRetry: (UpdateManager.UpdateInfo) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val firstFr = remember { FocusRequester() }
        val view = LocalView.current
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            requestFocusNow(view = view, requester = firstFr, delayMs = 60L)
        }
        val info: UpdateManager.UpdateInfo? = when (state) {
            is UpdateManager.UpdateState.Available -> state.info
            is UpdateManager.UpdateState.Downloading -> state.info
            is UpdateManager.UpdateState.Installing -> state.info
            is UpdateManager.UpdateState.PermissionNeeded -> state.info
            is UpdateManager.UpdateState.Installed -> state.info
            is UpdateManager.UpdateState.Failed -> state.info
            else -> null
        }
        val title = when (state) {
            is UpdateManager.UpdateState.Checking -> "Проверка обновлений…"
            is UpdateManager.UpdateState.UpToDate -> "Всё актуально"
            is UpdateManager.UpdateState.Available -> "Доступно обновление ${state.info.version}"
            is UpdateManager.UpdateState.Downloading -> "Загрузка обновления…"
            is UpdateManager.UpdateState.Installing -> "Установка обновления…"
            is UpdateManager.UpdateState.PermissionNeeded -> "Нужно разрешение"
            is UpdateManager.UpdateState.Installed -> "Обновление установлено"
            is UpdateManager.UpdateState.Failed -> "Не получилось"
            UpdateManager.UpdateState.Idle -> "Обновления"
        }
        val subtitle = when (state) {
            is UpdateManager.UpdateState.Checking -> "Спрашиваем GitHub Releases"
            is UpdateManager.UpdateState.UpToDate -> "Установлена последняя версия ${state.version}"
            is UpdateManager.UpdateState.Available -> buildString {
                append("Сейчас ${BuildConfig.VERSION_NAME}")
                UpdateManager.sizeText(state.info.apkSizeBytes).takeIf { it.isNotEmpty() }?.let {
                    append(" · APK $it")
                }
            }
            is UpdateManager.UpdateState.Downloading -> "${state.progress}% · ${state.info.version}"
            is UpdateManager.UpdateState.Installing -> state.message
            is UpdateManager.UpdateState.PermissionNeeded -> "Разрешите лаунчеру устанавливать обновления"
            is UpdateManager.UpdateState.Installed -> "Версия ${state.info.version}. Перезапустите лаунчер, если он не сделал это сам."
            is UpdateManager.UpdateState.Failed -> state.message
            UpdateManager.UpdateState.Idle -> ""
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
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = title,
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val downloading = state as? UpdateManager.UpdateState.Downloading
                if (downloading != null) {
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(kwHairline(0.12f))
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth((downloading.progress / 100f).coerceIn(0f, 1f))
                                .height(6.dp)
                                .background(KwAccent)
                        )
                    }
                }
                val notes = info?.notes?.trim().orEmpty()
                if (notes.isNotEmpty() && state !is UpdateManager.UpdateState.Installing) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Что нового",
                        color = KwTextDim,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = notes,
                        color = KwText,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 190.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
                val detail = (state as? UpdateManager.UpdateState.Failed)?.detail
                if (!detail.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = detail,
                        color = KwTextMuted,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when (state) {
                        is UpdateManager.UpdateState.Available -> {
                            PillButton(
                                text = "Позже",
                                onClick = onDismiss,
                                primary = false,
                                compact = true
                            )
                            PillButton(
                                text = "Обновить",
                                onClick = { onInstall(state.info) },
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                        is UpdateManager.UpdateState.Checking,
                        is UpdateManager.UpdateState.Downloading,
                        is UpdateManager.UpdateState.Installing -> {
                            PillButton(
                                text = "Скрыть",
                                onClick = onDismiss,
                                primary = false,
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                        is UpdateManager.UpdateState.PermissionNeeded -> {
                            PillButton(
                                text = "Закрыть",
                                onClick = onDismiss,
                                primary = false,
                                compact = true
                            )
                            if (StoreInstaller.canInstall(context)) {
                                PillButton(
                                    text = "Установить",
                                    onClick = { onRetry(state.info) },
                                    compact = true,
                                    focusRequester = firstFr
                                )
                            } else {
                                PillButton(
                                    text = "Разрешить",
                                    onClick = { StoreInstaller.openPermissionSettings(context) },
                                    compact = true,
                                    focusRequester = firstFr
                                )
                            }
                        }
                        is UpdateManager.UpdateState.Failed -> {
                            PillButton(
                                text = "Закрыть",
                                onClick = onDismiss,
                                primary = false,
                                compact = true
                            )
                            if (state.info != null) {
                                PillButton(
                                    text = "Повторить",
                                    onClick = { onRetry(state.info) },
                                    compact = true,
                                    focusRequester = firstFr
                                )
                            } else {
                                PillButton(
                                    text = "Проверить снова",
                                    onClick = onCheck,
                                    compact = true,
                                    focusRequester = firstFr
                                )
                            }
                        }
                        else -> {
                            PillButton(
                                text = if (state is UpdateManager.UpdateState.UpToDate) "Закрыть" else "Понятно",
                                onClick = onDismiss,
                                primary = true,
                                compact = true,
                                focusRequester = firstFr
                            )
                        }
                    }
                }
            }
        }
    }
}
