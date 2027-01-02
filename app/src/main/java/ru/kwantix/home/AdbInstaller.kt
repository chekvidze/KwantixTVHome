package ru.kwantix.home

import android.content.Context
import android.provider.Settings
import dadb.AdbAuthException
import dadb.AdbConnectException
import dadb.AdbException
import dadb.AdbKeyPair
import dadb.AdbTimeoutException
import dadb.Dadb
import dadb.SyncResult
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Итог проверки локального ADB на экране «Подключение по ADB». */
sealed interface AdbProbeResult {
    /** ADB отвечает, ключ лаунчера принят: установка пойдёт через консоль ТВ. */
    data object Authorized : AdbProbeResult

    /** Первое подключение ждёт подтверждения ключа в системном окне на ТВ. */
    data class AuthPending(val detail: String? = null) : AdbProbeResult

    /** ADB недоступен: порт не слушает, выключена отладка по сети или ошибка протокола. */
    data class Unavailable(val detail: String? = null) : AdbProbeResult
}

/** Итог установки APK через ADB. */
sealed interface AdbInstallResult {
    data object Installed : AdbInstallResult

    /** ADB недоступен — можно вернуться к обычной установке через PackageInstaller. */
    data class Unavailable(val detail: String? = null) : AdbInstallResult

    /** Нужно подтвердить ключ лаунчера на экране ТВ и повторить установку. */
    data class AuthPending(val detail: String? = null) : AdbInstallResult

    /** ADB подключён, но система ТВ отклонила установку. */
    data class Failed(val message: String, val detail: String? = null) : AdbInstallResult
}

/** Итог удаления приложения через ADB. */
sealed interface AdbUninstallResult {
    data object Uninstalled : AdbUninstallResult
    data class Unavailable(val detail: String? = null) : AdbUninstallResult
    data class AuthPending(val detail: String? = null) : AdbUninstallResult
    data class Failed(val message: String, val detail: String? = null) : AdbUninstallResult
}

internal fun readAdbSettingEnabled(context: Context): Boolean {
    return try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) != 0
    } catch (_: Throwable) {
        false
    }
}

internal fun systemProp(name: String): String? {
    return try {
        val clazz = Class.forName("android.os.SystemProperties")
        val get = clazz.getMethod("get", String::class.java)
        (get.invoke(null, name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }
}

internal fun listeningTcpPorts(): Set<Int> {
    val ports = HashSet<Int>()
    for (path in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
        try {
            val lines = File(path).readLines()
            for (i in 1 until lines.size) {
                val parts = lines[i].trim().split(Regex("\\s+"))
                if (parts.size < 4) continue
                if (!parts[3].equals("0A", ignoreCase = true)) continue
                val local = parts[1]
                val colon = local.lastIndexOf(':')
                if (colon < 0) continue
                val port = local.substring(colon + 1).toIntOrNull(16) ?: continue
                if (port in 1..65535) ports.add(port)
            }
        } catch (_: Throwable) {
        }
    }
    return ports
}

internal fun adbPropPort(): Int? =
    systemProp("service.adb.tcp.port")?.toIntOrNull()?.takeIf { it in 1..65535 }
        ?: systemProp("persist.adb.tcp.port")?.toIntOrNull()?.takeIf { it in 1..65535 }

/** ADB включён: либо это видно в настройках, либо уже открыт сетевой порт отладки. */
internal fun isAdbEnabled(context: Context): Boolean {
    if (readAdbSettingEnabled(context)) return true
    val listening = listeningTcpPorts()
    if (listening.contains(5555)) return true
    val propPort = adbPropPort() ?: return false
    return listening.contains(propPort)
}

/**
 * Устанавливает APK через локальный adbd по 127.0.0.1:<порт> (библиотека dadb).
 * На ТВ должна быть включена «Отладка по сети» (ADB over network). При первом подключении
 * Android показывает на экране ТВ запрос «Разрешить отладку?» — после подтверждения ключ
 * лаунчера сохраняется на ТВ, и установка идёт через `cmd package install-create /
 * install-write / install-commit` без системного окна подтверждения.
 */
object AdbInstaller {
    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val PROBE_SOCKET_TIMEOUT_MS = 30_000
    private const val INSTALL_SOCKET_TIMEOUT_MS = 60_000
    private const val MAX_DETAIL = 260

    private val SESSION_ID = Regex("\\[(\\d+)]")
    private val FAILURE_CODE = Regex("INSTALL_[A-Z_]+")

    private val _authorized = MutableStateFlow<Boolean?>(null)

    /** true — ADB проверен и готов к установке; false — не подтверждён или недоступен; null — ещё не проверяли. */
    val authorized: StateFlow<Boolean?> = _authorized.asStateFlow()

    /** Быстрая проверка подключения и авторизации ключа (для экрана «Подключение по ADB»). */
    fun probe(context: Context, socketTimeoutMs: Int = PROBE_SOCKET_TIMEOUT_MS): AdbProbeResult {
        val appContext = context.applicationContext
        return try {
            when (val connection = connect(appContext, socketTimeoutMs)) {
                is Connection.Ok -> {
                    closeQuietly(connection.dadb)
                    _authorized.value = true
                    AdbProbeResult.Authorized
                }
                is Connection.Pending -> {
                    _authorized.value = false
                    AdbProbeResult.AuthPending(connection.detail)
                }
                is Connection.Unavailable -> {
                    _authorized.value = false
                    AdbProbeResult.Unavailable(connection.detail)
                }
            }
        } catch (e: Throwable) {
            _authorized.value = false
            AdbProbeResult.Unavailable(e.message)
        }
    }

    /**
     * Пробует установить APK (одиночный или split-набор) через ADB-консоль.
     * Блокирующая функция: вызывать только из фонового потока.
     */
    fun install(
        context: Context,
        apks: List<File>,
        onProgress: (String) -> Unit = {}
    ): AdbInstallResult {
        val appContext = context.applicationContext
        if (apks.isEmpty()) return AdbInstallResult.Unavailable("нет APK для установки")
        if (apks.sumOf { it.length() } <= 0L) {
            return AdbInstallResult.Failed("Пакет повреждён или не подходит")
        }
        onProgress("Подключаемся к ADB…")
        val connection = try {
            connect(appContext, INSTALL_SOCKET_TIMEOUT_MS)
        } catch (e: Throwable) {
            return AdbInstallResult.Unavailable(e.message)
        }
        val ok = when (connection) {
            is Connection.Pending -> {
                _authorized.value = false
                return AdbInstallResult.AuthPending(connection.detail)
            }
            is Connection.Unavailable -> return AdbInstallResult.Unavailable(connection.detail)
            is Connection.Ok -> connection
        }
        _authorized.value = true
        return try {
            installOverAdb(ok.dadb, ok.cmdSupported, apks, onProgress)
        } finally {
            closeQuietly(ok.dadb)
        }
    }

    /**
     * Удаляет приложение через ADB-консоль (`pm/cmd package uninstall --user 0`).
     * Блокирующая функция: вызывать только из фонового потока.
     */
    fun uninstall(context: Context, packageName: String): AdbUninstallResult {
        val appContext = context.applicationContext
        val pkg = packageName.trim()
        if (pkg.isEmpty() || !Regex("^[A-Za-z0-9_.]+$").matches(pkg)) {
            return AdbUninstallResult.Failed("Некорректное имя пакета")
        }
        val connection = try {
            connect(appContext, INSTALL_SOCKET_TIMEOUT_MS)
        } catch (e: Throwable) {
            return AdbUninstallResult.Unavailable(e.message)
        }
        val ok = when (connection) {
            is Connection.Pending -> {
                _authorized.value = false
                return AdbUninstallResult.AuthPending(connection.detail)
            }
            is Connection.Unavailable -> return AdbUninstallResult.Unavailable(connection.detail)
            is Connection.Ok -> connection
        }
        _authorized.value = true
        return try {
            val bin = if (ok.cmdSupported) "cmd package" else "pm"
            val output = shellOutput(ok.dadb, "$bin uninstall --user 0 $pkg")
            if (output.contains("Success", ignoreCase = true)) {
                AdbUninstallResult.Uninstalled
            } else if (output.contains("DELETE_FAILED_DEVICE_POLICY_MANAGER") ||
                output.contains("DEVICE_POLICY_MANAGER") ||
                output.contains("not allowed", ignoreCase = true)
            ) {
                AdbUninstallResult.Failed(
                    "Система запрещает удаление этого приложения",
                    short(output)
                )
            } else if (output.contains("not installed", ignoreCase = true) ||
                output.contains("Unknown package", ignoreCase = true)
            ) {
                AdbUninstallResult.Failed("Приложение не установлено", short(output))
            } else {
                AdbUninstallResult.Failed("Не удалось удалить через ADB", short(output))
            }
        } catch (e: AdbTimeoutException) {
            AdbUninstallResult.Failed("ТВ не ответил вовремя", short(e.message))
        } catch (e: AdbException) {
            AdbUninstallResult.Failed("Потеряна связь с ADB", short(e.message))
        } catch (e: Throwable) {
            AdbUninstallResult.Failed("Не удалось удалить приложение", short(e.message))
        } finally {
            closeQuietly(ok.dadb)
        }
    }

    /** Выполняет shell-команду через локальный ADB (для управления ТВ из Кеши). */
    fun shell(context: Context, command: String, socketTimeoutMs: Int = 15_000): String? {
        val appContext = context.applicationContext ?: context
        val connection = try {
            connect(appContext, socketTimeoutMs)
        } catch (_: Throwable) {
            return null
        }
        return when (connection) {
            is Connection.Ok -> {
                _authorized.value = true
                try {
                    shellOutput(connection.dadb, command)
                } catch (_: Throwable) {
                    null
                } finally {
                    closeQuietly(connection.dadb)
                }
            }
            is Connection.Pending -> {
                _authorized.value = false
                null
            }
            is Connection.Unavailable -> {
                _authorized.value = false
                null
            }
        }
    }

    private sealed interface Connection {
        data class Ok(val dadb: Dadb, val cmdSupported: Boolean) : Connection
        data class Pending(val detail: String?) : Connection
        data class Unavailable(val detail: String?) : Connection
    }

    private fun connect(context: Context, socketTimeoutMs: Int): Connection {
        val keyPair = try {
            adbKeyPair(context)
        } catch (e: Throwable) {
            return Connection.Unavailable("не удалось подготовить ключ ADB: ${e.message ?: e.javaClass.simpleName}")
        }
        val hosts = ArrayList<String>(2)
        hosts.add("127.0.0.1")
        val localIp = try {
            favouriteLocalIp(context)
        } catch (_: Throwable) {
            null
        }
        if (!localIp.isNullOrBlank() && localIp != "127.0.0.1") hosts.add(localIp)

        var lastDetail: String? = null
        for (host in hosts) {
            for (port in candidateAdbPorts()) {
                var dadb: Dadb? = null
                try {
                    dadb = Dadb.create(
                        host = host,
                        port = port,
                        keyPair = keyPair,
                        connectTimeout = CONNECT_TIMEOUT_MS,
                        socketTimeout = socketTimeoutMs
                    )
                    val cmdSupported = dadb.supportsFeature("cmd")
                    val response = dadb.shell("echo kwantix_adb")
                    if (response.allOutput.contains("kwantix_adb") || response.exitCode == 0) {
                        return Connection.Ok(dadb, cmdSupported)
                    }
                    lastDetail = "оболочка ADB не ответила"
                } catch (e: AdbAuthException) {
                    closeQuietly(dadb)
                    return Connection.Pending(e.message)
                } catch (e: AdbTimeoutException) {
                    // Скорее всего, на ТВ открыт запрос подтверждения ключа и никто не нажал «OK».
                    closeQuietly(dadb)
                    return Connection.Pending(e.message)
                } catch (e: AdbConnectException) {
                    closeQuietly(dadb)
                    // TCP-соединение установилось, но dadb не получил CNXN: adbd ждёт
                    // подтверждения ключа на экране ТВ или соединение закрыли до подтверждения.
                    if (e.message?.startsWith("Connection handshake failed") == true) {
                        return Connection.Pending(e.message)
                    }
                    lastDetail = e.message ?: e.javaClass.simpleName
                } catch (e: AdbException) {
                    lastDetail = e.message ?: e.javaClass.simpleName
                } catch (e: Throwable) {
                    lastDetail = e.message ?: e.javaClass.simpleName
                }
                closeQuietly(dadb)
            }
        }
        return Connection.Unavailable(lastDetail)
    }

    /** Порты, на которых может слушать локальный adbd: системное свойство и стандартный 5555. */
    private fun candidateAdbPorts(): List<Int> {
        val ports = LinkedHashSet<Int>()
        adbPropPort()?.let { ports.add(it) }
        ports.add(5555)
        return ports.toList()
    }

    @Synchronized
    private fun adbKeyPair(context: Context): AdbKeyPair {
        val dir = File(context.filesDir, "adb")
        if (!dir.exists()) dir.mkdirs()
        val privateFile = File(dir, "adbkey")
        val publicFile = File(dir, "adbkey.pub")
        if (privateFile.length() <= 0L || publicFile.length() <= 0L) {
            generateKeyPair(privateFile, publicFile)
        }
        return try {
            AdbKeyPair.read(privateFile, publicFile)
        } catch (_: Throwable) {
            generateKeyPair(privateFile, publicFile)
            AdbKeyPair.read(privateFile, publicFile)
        }
    }

    private fun generateKeyPair(privateFile: File, publicFile: File) {
        try {
            privateFile.delete()
        } catch (_: Throwable) {
        }
        try {
            publicFile.delete()
        } catch (_: Throwable) {
        }
        AdbKeyPair.generate(privateFile, publicFile)
    }

    private fun installOverAdb(
        dadb: Dadb,
        cmdSupported: Boolean,
        apks: List<File>,
        onProgress: (String) -> Unit
    ): AdbInstallResult {
        val bin = if (cmdSupported) "cmd package" else "pm"
        val remoteDir = "/data/local/tmp/kwantix_${System.currentTimeMillis().toString(36)}"
        val staged = ArrayList<StagedApk>(apks.size)
        var sessionId: String? = null
        var finished = false
        try {
            onProgress("Отправляем пакет на ТВ…")
            shellOutput(dadb, "mkdir -p $remoteDir")
            apks.forEachIndexed { index, file ->
                val name = if (apks.size == 1) "base.apk" else "split_$index.apk"
                val remotePath = "$remoteDir/$name"
                when (val push = dadb.push(file, remotePath)) {
                    is SyncResult.Success -> staged.add(StagedApk(name, remotePath, file.length()))
                    is SyncResult.Failure -> return AdbInstallResult.Failed(
                        "Не удалось передать пакет на ТВ",
                        short(push.reason)
                    )
                }
            }
            onProgress("Устанавливаем через ADB…")
            val total = staged.sumOf { it.size }
            val create = shellOutput(dadb, "$bin install-create -r -S $total")
            val id = SESSION_ID.find(create)?.groupValues?.get(1)
            if (!create.contains("Success") || id == null) {
                return if (create.contains("Failure")) failure(create)
                else AdbInstallResult.Unavailable(short(create))
            }
            sessionId = id
            for (apk in staged) {
                val write = shellOutput(dadb, "$bin install-write -S ${apk.size} $id ${apk.name} ${apk.remotePath}")
                if (!write.contains("Success")) return failure(write)
            }
            val commit = shellOutput(dadb, "$bin install-commit $id")
            if (!commit.contains("Success")) return failure(commit)
            finished = true
            return AdbInstallResult.Installed
        } catch (e: AdbTimeoutException) {
            return AdbInstallResult.Failed("ТВ не ответил вовремя", short(e.message))
        } catch (e: AdbException) {
            return AdbInstallResult.Failed("Потеряна связь с ADB", short(e.message))
        } catch (e: Throwable) {
            return AdbInstallResult.Failed("Не удалось установить приложение", short(e.message))
        } finally {
            if (sessionId != null && !finished) {
                try {
                    shellOutput(dadb, "$bin install-abandon $sessionId")
                } catch (_: Throwable) {
                }
            }
            try {
                shellOutput(dadb, "rm -rf $remoteDir")
            } catch (_: Throwable) {
            }
        }
    }

    private data class StagedApk(val name: String, val remotePath: String, val size: Long)

    private fun shellOutput(dadb: Dadb, command: String): String {
        val response = dadb.shell(command)
        val err = response.errorOutput.trim()
        return buildString {
            append(response.output.trim())
            if (err.isNotEmpty() && !response.output.contains(err)) {
                if (isNotEmpty()) append('\n')
                append(err)
            }
        }.trim()
    }

    private fun failure(output: String): AdbInstallResult.Failed {
        val code = FAILURE_CODE.find(output)?.value
        val message = when {
            code == null -> "Не удалось установить приложение"
            code.contains("UPDATE_INCOMPATIBLE") ||
                code.contains("INCONSISTENT_CERTIFICATES") ||
                code.contains("SHARED_USER_INCOMPATIBLE") ||
                code.contains("CONFLICT") ->
                "Конфликт с установленной версией приложения"
            code.contains("VERSION_DOWNGRADE") || code.contains("OLDER_SDK") || code.contains("NEWER_SDK") ->
                "Версия приложения не подходит для этого ТВ"
            code.contains("INSUFFICIENT_STORAGE") -> "Недостаточно места на устройстве"
            code.contains("INVALID_APK") || code.contains("PARSE_") -> "Пакет повреждён или не подходит"
            code.contains("ABORTED") -> "Установка отменена"
            code.contains("BLOCKED") || code.contains("USER_RESTRICTED") || code.contains("VERIFICATION") ->
                "Установка заблокирована системой"
            code.contains("MISSING_SHARED_LIBRARY") -> "Не хватает системной библиотеки на ТВ"
            else -> "Не удалось установить приложение"
        }
        return AdbInstallResult.Failed(message, short(output))
    }

    private fun short(text: String?): String? =
        text?.trim()?.take(MAX_DETAIL)?.takeIf { it.isNotEmpty() }

    private fun closeQuietly(dadb: Dadb?) {
        try {
            dadb?.close()
        } catch (_: Throwable) {
        }
    }
}
