package ru.kwantix.home

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

sealed interface KeshaPluginState {
    data object Idle : KeshaPluginState
    data class Downloading(val progress: Int, val message: String) : KeshaPluginState
    data class Installing(val message: String) : KeshaPluginState
    data class Installed(val note: String? = null) : KeshaPluginState
    data class Failed(val message: String, val detail: String? = null) : KeshaPluginState
}

/**
 * Плагин «НейроПомощник: Управление ТВ»: скачивает Alpine Linux (minirootfs aarch64)
 * и проверяет/запрашивает подключение ADB для команд управления телевизором.
 */
object KeshaPlugin {
    private const val ALPINE_URL =
        "https://dl-cdn.alpinelinux.org/alpine/v3.22/releases/aarch64/alpine-minirootfs-3.22.0-aarch64.tar.gz"
    private const val ALPINE_FILE = "alpine-minirootfs-3.22.0-aarch64.tar.gz"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<KeshaPluginState>(KeshaPluginState.Idle)
    val state = _state
    private var job: Job? = null

    fun alpineFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "kesha"), ALPINE_FILE)

    fun isAlpineDownloaded(context: Context): Boolean {
        val file = alpineFile(context)
        return file.isFile && file.length() > 1024L
    }

    fun isInstalling(): Boolean = job?.isActive == true

    fun install(context: Context) {
        val app = context.applicationContext ?: context
        if (job?.isActive == true) return
        _state.value = KeshaPluginState.Downloading(0, "Скачиваем Alpine Linux…")
        job = scope.launch {
            try {
                val target = alpineFile(app)
                if (!target.isFile || target.length() <= 1024L) {
                    downloadAlpine(target)
                }
                KeshaStore.setPluginInstalled(app, true)
                _state.value = KeshaPluginState.Installing("Проверяем разрешение ADB…")
                val note = checkAdb(app)
                _state.value = KeshaPluginState.Installed(note)
            } catch (e: Throwable) {
                _state.value = KeshaPluginState.Failed(
                    "Не удалось установить плагин",
                    e.message?.takeIf { it.isNotBlank() }
                )
            }
        }
    }

    fun reset() {
        if (job?.isActive == true) return
        _state.value = KeshaPluginState.Idle
    }

    private fun downloadAlpine(target: File) {
        val dir = target.parentFile ?: throw IllegalStateException("Нет папки для плагина")
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Не удалось создать папку плагина")
        val tmp = File(dir, target.name + ".part")
        val conn = (URL(ALPINE_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "KwantixTVHome/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "*/*")
        }
        try {
            conn.connect()
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Сервер Alpine вернул HTTP $code")
            val total = conn.contentLengthLong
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
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                            if (pct != lastPct) {
                                lastPct = pct
                                _state.value = KeshaPluginState.Downloading(pct, "Скачиваем Alpine Linux…")
                            }
                        }
                    }
                    out.flush()
                }
            }
            if (done <= 1024L) throw IllegalStateException("Сервер Alpine вернул пустой файл")
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("Не удалось сохранить Alpine Linux")
            }
            _state.value = KeshaPluginState.Downloading(100, "Alpine Linux загружен")
        } catch (e: Throwable) {
            runCatching { tmp.delete() }
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun checkAdb(context: Context): String {
        return try {
            if (!isAdbEnabled(context)) {
                return "Alpine Linux скачан. ADB выключен: включите «Отладку по сети» в настройках ТВ, чтобы управлять кнопками."
            }
            when (val result = AdbInstaller.probe(context)) {
                is AdbProbeResult.Authorized -> "Alpine Linux скачан, ADB подключён — управление ТВ готово."
                is AdbProbeResult.AuthPending ->
                    "Alpine Linux скачан. Подтвердите запрос «Разрешить отладку?» на экране ТВ."
                is AdbProbeResult.Unavailable ->
                    "Alpine Linux скачан. ADB не отвечает: включите «Отладку по сети» в настройках ТВ."
            }
        } catch (_: Throwable) {
            "Alpine Linux скачан. Не удалось проверить ADB."
        }
    }
}
