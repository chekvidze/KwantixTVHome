package ru.kwantix.home

import android.content.Context
import java.io.IOException
import java.io.File
import java.net.URI
import java.util.IdentityHashMap
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Встроенный IPTV-репозиторий лаунчера: хранит плейлисты M3U и телепрограмму (XMLTV)
 * в собственных файлах, обновляет их в фоне и отдаёт каналы для плеера и карточек.
 * Работает полностью автономно, без сторонних IPTV-приложений.
 */
object IptvRepository {
    private const val PREFS = "kwantix_iptv"
    private const val KEY_PLAYLISTS = "playlists"
    private const val KEY_ACTIVE = "active_id"
    private const val KEY_EPG_URL = "epg_url"
    private const val KEY_AUTO_IMPORT = "auto_import_done"
    private const val KEY_PLAYLIST_ERROR = "playlist_error"
    private const val KEY_PLAYLIST_ERROR_AT = "playlist_error_at"
    private const val KEY_EPG_ERROR = "epg_error"
    private const val KEY_EPG_ERROR_AT = "epg_error_at"
    private const val KEY_LAST_PLAYLIST_ATTEMPT = "last_playlist_attempt"
    private const val KEY_LAST_EPG_ATTEMPT = "last_epg_attempt"

    private const val PLAYLIST_STALE_MS = 6 * 3600_000L
    private const val PLAYLIST_RETRY_MS = 60_000L
    private const val EPG_STALE_MS = 3 * 3600_000L
    private const val EPG_RETRY_MS = 3 * 60_000L
    private const val MAX_EPG_DESC = 400
    private const val MAX_EPG_PROGRAMS = 150_000
    private const val MAX_EPG_PER_CHANNEL = 300
    private const val MAX_EPG_CACHE_BYTES = 64L * 1024 * 1024
    private const val EPG_CACHE_VERSION = 3
    private const val KEEP_BEFORE_MS = 60 * 60_000L
    private const val KEEP_AFTER_MS = 24 * 3600_000L

    private val storeLock = Any()
    private val syncLock = Any()

    @Volatile
    private var syncing = false

    @Volatile
    private var syncStage: String? = null

    data class ActionResult(val ok: Boolean, val message: String)

    private data class PlaylistEntry(
        val id: String,
        val name: String,
        val url: String? = null,
        val file: Boolean = false
    )

    private data class Store(
        val playlists: List<PlaylistEntry>,
        val activeId: String,
        val epgUrl: String,
        val autoImportDone: Boolean,
        val playlistError: String?,
        val playlistErrorAt: Long,
        val epgError: String?,
        val epgErrorAt: Long,
        val lastPlaylistAttempt: Long,
        val lastEpgAttempt: Long
    )

    private data class EpgMeta(val savedAt: Long, val url: String)

    private data class CachedEpgFile(val stamp: String, val meta: EpgMeta, val epg: IptvEpg)

    @Volatile
    private var cachedEpg: CachedEpgFile? = null

    private data class CachedPlaylist(val stamp: String, val parsed: IptvPlaylistResult)

    @Volatile
    private var cachedPlaylist: CachedPlaylist? = null

    // -------------------------------------------------------------- public API

    fun isSyncing(): Boolean = syncing

    fun syncStage(): String? = if (syncing) syncStage else null

    /** Полная телепрограмма из кеша — для панели канала в плеере. */
    fun loadEpg(context: Context): IptvEpg? = try {
        loadEpgCache(context)?.epg
    } catch (_: Throwable) {
        null
    }

    /** Сбрасывает кэши плейлиста и телепрограммы (например, после восстановления копии). */
    fun clearCaches(context: Context) {
        cachedEpg = null
        cachedPlaylist = null
        try {
            val dir = iptvDir(context)
            File(dir, "epg_cache.json").delete()
            File(dir, "epg_cache.json.tmp").delete()
        } catch (_: Throwable) {
        }
    }

    fun loadChannelsInfo(context: Context): ChannelsInfo {
        val store = readStore(context)

        if (store.playlists.isEmpty()) {
            return ChannelsInfo(
                installed = false,
                label = "Kwantix TV",
                icon = null,
                packageName = context.packageName,
                channels = emptyList(),
                playlistLoaded = false,
                playlistCount = 0,
                activePlaylist = "",
                loading = false,
                error = null,
                playlists = emptyList(),
                activePlaylistId = "",
                epgUrl = "",
                epgLoading = false,
                epgUpdatedAt = 0L,
                epgError = null,
                playlistError = null,
                needsSync = false,
                syncing = syncing,
                source = ""
            )
        }

        val active = store.playlists.firstOrNull { it.id == store.activeId } ?: store.playlists.first()
        val now = System.currentTimeMillis()
        val cache = cacheFile(context, active.id)
        val hasCache = active.url != null && cache.exists() && cache.length() > 0L
        val playlistSource = when {
            active.url != null -> cache.takeIf { hasCache }
            else -> playlistSourceFile(context, active.id).takeIf { it.exists() }
        }
        val parsed: IptvPlaylistResult? = playlistSource?.let { parsePlaylistCached(it, active.url) }
        val cacheAge = if (active.url != null && hasCache) now - cache.lastModified() else Long.MAX_VALUE
        val playlistStale = active.url != null && (!hasCache || cacheAge > PLAYLIST_STALE_MS)
        val playlistCooldownOver = now - store.lastPlaylistAttempt > PLAYLIST_RETRY_MS
        val playlistMissingFile = active.file && playlistSource == null

        val effectiveEpgUrl = store.epgUrl.ifBlank { parsed?.epgUrl.orEmpty() }.trim()
        val epgFile = loadEpgCache(context)
        val epgUsable = epgFile != null &&
            (effectiveEpgUrl.isEmpty() || epgFile.meta.url == effectiveEpgUrl)
        val epg = if (epgUsable) epgFile?.epg else null
        val epgSavedAt = if (epgUsable) epgFile?.meta?.savedAt ?: 0L else 0L
        val epgEmpty = epg == null || (epg.programs.isEmpty() && epg.icons.isEmpty())
        val epgStale = effectiveEpgUrl.isNotEmpty() &&
            (epgSavedAt <= 0L || epgEmpty || now - epgSavedAt > EPG_STALE_MS)
        val epgCooldownOver = now - store.lastEpgAttempt > EPG_RETRY_MS

        val channels = parsed?.channels.orEmpty().mapIndexed { index, ch ->
            val epgKey = iptvChannelKey(ch.url, ch.name)
            val prog = epg?.now(epgKey, now)
            val logo = ch.logo
                ?: epg?.icons?.get(epgKey)?.takeIf { it.isNotBlank() }
                ?: ch.fallbackLogo
            val title = prog?.title?.takeIf { it.isNotBlank() }
            val desc = prog?.desc?.takeIf { it.isNotBlank() }
            val start = prog?.start ?: 0L
            val end = prog?.stop ?: 0L
            HomeChannel(
                id = index + 1,
                name = ch.name,
                group = ch.group,
                url = ch.url,
                logo = logo,
                epgKey = epgKey,
                tvgId = ch.tvgId,
                currentTitle = title,
                currentDesc = desc,
                currentStart = if (start > 0L && end > start) start else 0L,
                currentEnd = if (start > 0L && end > start) end else 0L,
                userAgent = ch.userAgent,
                referer = ch.referer,
                headers = ch.headers
            )
        }

        val needsPlaylistSync = playlistMissingFile ||
            (active.url != null && playlistStale && playlistCooldownOver)
        val needsEpgSync = parsed != null && parsed.channels.isNotEmpty() &&
            effectiveEpgUrl.isNotEmpty() && epgStale && epgCooldownOver
        val needsSync = !syncing && (needsPlaylistSync || needsEpgSync)

        val err = when {
            channels.isNotEmpty() -> null
            !store.playlistError.isNullOrBlank() -> store.playlistError
            playlistMissingFile -> "Файл плейлиста не найден"
            active.url != null && !hasCache -> null
            parsed == null -> store.playlistError
            parsed.channels.isEmpty() -> "В плейлисте нет каналов"
            else -> null
        }
        val neverTried = active.url != null && !hasCache && store.lastPlaylistAttempt == 0L
        val loadingNow = channels.isEmpty() && (syncing || neverTried)
        val epgLoadingNow = syncing && effectiveEpgUrl.isNotEmpty()

        return ChannelsInfo(
            installed = true,
            label = "Kwantix TV",
            icon = null,
            packageName = context.packageName,
            channels = channels,
            playlistLoaded = parsed != null,
            playlistCount = store.playlists.size,
            activePlaylist = active.name,
            loading = loadingNow,
            error = err,
            playlists = store.playlists.map {
                PlaylistInfo(
                    id = it.id,
                    name = it.name,
                    url = it.url,
                    file = it.file,
                    active = it.id == active.id
                )
            },
            activePlaylistId = active.id,
            epgUrl = effectiveEpgUrl,
            epgLoading = epgLoadingNow,
            epgUpdatedAt = epgSavedAt,
            epgError = store.epgError?.takeIf { it.isNotBlank() },
            playlistError = store.playlistError?.takeIf { it.isNotBlank() },
            needsSync = needsSync,
            syncing = syncing,
            source = "local"
        )
    }

    /** Добавляет плейлист по ссылке. Возвращает результат для тоста/подсказки. */
    fun addUrlPlaylist(context: Context, rawUrl: String, rawName: String = ""): ActionResult {
        val url = rawUrl.trim()
        if (url.isEmpty()) return ActionResult(false, "Введите ссылку на M3U-плейлист")
        val lower = url.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return ActionResult(false, "Ссылка должна начинаться с http:// или https://")
        }
        if (url.any { it.isWhitespace() }) {
            return ActionResult(false, "В ссылке не должно быть пробелов")
        }
        val name = rawName.trim().ifBlank { suggestPlaylistName(url) }
        val id = newId()
        synchronized(storeLock) {
            val store = readStore(context)
            val next = store.playlists + PlaylistEntry(id = id, name = name, url = url, file = false)
            saveStore(
                context,
                store.copy(
                    playlists = next,
                    activeId = id,
                    autoImportDone = true,
                    playlistError = null,
                    playlistErrorAt = 0L,
                    lastPlaylistAttempt = 0L
                )
            )
        }
        cacheFile(context, id).delete()
        return ActionResult(true, "Плейлист «$name» добавлен")
    }

    /** Добавляет локальный M3U-файл (байты из файлового пикера). */
    fun addFilePlaylist(context: Context, rawName: String, bytes: ByteArray): ActionResult {
        if (bytes.isEmpty()) return ActionResult(false, "Файл пустой")
        if (bytes.size > 32 * 1024 * 1024) return ActionResult(false, "Файл слишком большой")
        val text = decodeIptvText(bytes)
        if (!text.contains("#EXTM3U", ignoreCase = true) &&
            !text.contains("#EXTINF", ignoreCase = true)
        ) {
            return ActionResult(false, "В файле нет M3U-плейлиста")
        }
        val parsed = parseM3u(text)
        if (parsed.channels.isEmpty()) return ActionResult(false, "В плейлисте нет каналов")
        val id = newId()
        val name = rawName.trim().ifBlank { "Плейлист ${parsed.channels.size} каналов" }
        try {
            File(iptvDir(context), "pl_$id.m3u").writeText(text, Charsets.UTF_8)
        } catch (_: Exception) {
            return ActionResult(false, "Не удалось сохранить плейлист")
        }
        synchronized(storeLock) {
            val store = readStore(context)
            saveStore(
                context,
                store.copy(
                    playlists = store.playlists + PlaylistEntry(id = id, name = name, url = null, file = true),
                    activeId = id,
                    autoImportDone = true,
                    playlistError = null,
                    playlistErrorAt = 0L,
                    lastPlaylistAttempt = 0L,
                    lastEpgAttempt = 0L
                )
            )
        }
        return ActionResult(true, "Плейлист «$name» добавлен: ${parsed.channels.size} каналов")
    }

    fun usePlaylist(context: Context, id: String) {
        synchronized(storeLock) {
            val store = readStore(context)
            if (store.playlists.none { it.id == id }) return
            saveStore(
                context,
                store.copy(
                    activeId = id,
                    playlistError = null,
                    playlistErrorAt = 0L,
                    lastPlaylistAttempt = 0L,
                    lastEpgAttempt = 0L
                )
            )
        }
    }

    fun removePlaylist(context: Context, id: String) {
        synchronized(storeLock) {
            val store = readStore(context)
            val remaining = store.playlists.filterNot { it.id == id }
            val active = if (store.activeId == id) remaining.firstOrNull()?.id.orEmpty() else store.activeId
            saveStore(
                context,
                store.copy(
                    playlists = remaining,
                    activeId = active,
                    autoImportDone = true,
                    lastPlaylistAttempt = 0L,
                    lastEpgAttempt = 0L
                )
            )
        }
        try {
            File(iptvDir(context), "pl_$id.m3u").delete()
            cacheFile(context, id).delete()
        } catch (_: Exception) {
        }
    }

    /** Пустая строка сбрасывает ручную ссылку — тогда берётся url-tvg из M3U. */
    fun updateEpgUrl(context: Context, url: String) {
        val clean = url.trim()
        synchronized(storeLock) {
            val store = readStore(context)
            saveStore(
                context,
                store.copy(
                    epgUrl = clean,
                    epgError = null,
                    epgErrorAt = 0L,
                    lastEpgAttempt = 0L
                )
            )
        }
    }

    // ----------------------------------------------------------------- syncing

    /**
     * Скачивает/обновляет активный плейлист и телепрограмму. Вызывать с IO-потока.
     * Повторные вызовы выполняются по очереди.
     */
    fun sync(context: Context, force: Boolean = false) {
        synchronized(syncLock) {
            syncing = true
            try {
                doSync(context, force)
            } catch (_: Throwable) {
            } finally {
                syncStage = null
                syncing = false
            }
        }
    }

    private fun doSync(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        var store = readStore(context)

        if (store.playlists.isEmpty()) {
            if (!store.autoImportDone) saveStore(context, store.copy(autoImportDone = true))
            return
        }

        val active = store.playlists.firstOrNull { it.id == store.activeId } ?: store.playlists.first()
        val cache = cacheFile(context, active.id)
        val hasCache = active.url != null && cache.exists() && cache.length() > 0L
        var text: String? = null

        if (active.url != null) {
            val age = if (hasCache) now - cache.lastModified() else Long.MAX_VALUE
            val cooldownOver = force || now - store.lastPlaylistAttempt > PLAYLIST_RETRY_MS
            if ((force || !hasCache || age > PLAYLIST_STALE_MS) && cooldownOver) {
                syncStage = "Загрузка плейлиста…"
                try {
                    val downloaded = downloadIptvText(active.url)
                    val testParsed = parseM3u(downloaded)
                    if (testParsed.channels.isNotEmpty()) {
                        val tmp = File(iptvDir(context), "cache_${active.id}.m3u.tmp")
                        tmp.writeText(downloaded, Charsets.UTF_8)
                        if (cache.exists()) cache.delete()
                        if (!tmp.renameTo(cache)) {
                            tmp.copyTo(cache, overwrite = true)
                            tmp.delete()
                        }
                        updatePrefs(context) {
                            it.putLong(KEY_LAST_PLAYLIST_ATTEMPT, System.currentTimeMillis())
                                .putString(KEY_PLAYLIST_ERROR, "")
                                .putLong(KEY_PLAYLIST_ERROR_AT, System.currentTimeMillis())
                        }
                    } else {
                        throw IllegalStateException("В плейлисте нет каналов")
                    }
                } catch (e: Exception) {
                    val msg = friendlyPlaylistError(e)
                    updatePrefs(context) {
                        it.putLong(KEY_LAST_PLAYLIST_ATTEMPT, System.currentTimeMillis())
                            .putString(KEY_PLAYLIST_ERROR, msg)
                            .putLong(KEY_PLAYLIST_ERROR_AT, System.currentTimeMillis())
                    }
                }
            }
            if (cache.exists()) {
                text = try {
                    cache.readText(Charsets.UTF_8)
                } catch (_: Exception) {
                    null
                }
            }
        } else if (active.file) {
            val file = playlistSourceFile(context, active.id)
            if (file.exists()) {
                text = try {
                    file.readText(Charsets.UTF_8)
                } catch (_: Exception) {
                    null
                }
            } else {
                updatePrefs(context) {
                    it.putString(KEY_PLAYLIST_ERROR, "Файл плейлиста не найден")
                        .putLong(KEY_PLAYLIST_ERROR_AT, System.currentTimeMillis())
                }
            }
        }

        if (text == null) return
        val parsed = parseM3u(text, active.url)
        if (parsed.channels.isEmpty()) {
            updatePrefs(context) {
                it.putString(KEY_PLAYLIST_ERROR, "В плейлисте нет каналов")
                    .putLong(KEY_PLAYLIST_ERROR_AT, System.currentTimeMillis())
            }
            return
        }
        store = readStore(context)
        val effectiveEpg = store.epgUrl.ifBlank { parsed.epgUrl.orEmpty() }.trim()
        if (effectiveEpg.isEmpty()) return
        val cacheEpg = loadEpgCache(context)
        val cacheFresh = cacheEpg != null &&
            cacheEpg.meta.url == effectiveEpg &&
            (cacheEpg.epg.programs.isNotEmpty() || cacheEpg.epg.icons.isNotEmpty()) &&
            System.currentTimeMillis() - cacheEpg.meta.savedAt in 0..EPG_STALE_MS
        val cooldownOver = force || System.currentTimeMillis() - store.lastEpgAttempt > EPG_RETRY_MS
        if (cacheFresh && !force) return
        if (!cooldownOver) return
        syncStage = "Загрузка телепрограммы…"
        val epgSources = splitEpgUrls(effectiveEpg)
        var saved = false
        var lastError: Exception? = null
        val mergedProgs = HashMap<String, List<IptvProgram>>()
        val mergedIcons = HashMap<String, String>()
        var loadedSources = 0
        for ((index, sourceUrl) in epgSources.withIndex()) {
            val candidates = epgUrlCandidates(sourceUrl)
            for ((candidateIndex, epgUrl) in candidates.withIndex()) {
                syncStage = when {
                    candidates.size > 1 && candidateIndex > 0 -> "Загрузка телепрограммы (резервный адрес)…"
                    epgSources.size > 1 -> "Загрузка телепрограммы ${index + 1}/${epgSources.size}…"
                    else -> "Загрузка телепрограммы…"
                }
                try {
                    val epg = loadIptvEpg(parsed.channels, epgUrl) { }
                    if (epg.programs.isNotEmpty() || epg.icons.isNotEmpty()) {
                        for ((key, list) in epg.programs) {
                            if (list.isNotEmpty() && mergedProgs[key].isNullOrEmpty()) {
                                mergedProgs[key] = list
                            }
                        }
                        for ((key, icon) in epg.icons) {
                            if (icon.isNotBlank()) mergedIcons.putIfAbsent(key, icon)
                        }
                        loadedSources++
                        break
                    } else if (lastError == null) {
                        lastError = IOException("нет передач для каналов плейлиста")
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            // Если все каналы плейлиста уже получили программу, остальные источники не нужны.
            if (mergedProgs.isNotEmpty() &&
                parsed.channels.all { mergedProgs[iptvChannelKey(it.url, it.name)]?.isNotEmpty() == true }
            ) {
                break
            }
        }
        if (loadedSources > 0 && (mergedProgs.isNotEmpty() || mergedIcons.isNotEmpty())) {
            saveEpgCache(context, IptvEpg(mergedProgs, mergedIcons), effectiveEpg, parsed.channels)
            saved = true
        }
        if (saved) {
            updatePrefs(context) {
                it.putLong(KEY_LAST_EPG_ATTEMPT, System.currentTimeMillis())
                    .putString(KEY_EPG_ERROR, "")
                    .putLong(KEY_EPG_ERROR_AT, System.currentTimeMillis())
            }
        } else {
            val e = lastError ?: IOException("ссылка на телепрограмму не задана")
            updatePrefs(context) {
                it.putLong(KEY_LAST_EPG_ATTEMPT, System.currentTimeMillis())
                    .putString(KEY_EPG_ERROR, friendlyEpgError(e))
                    .putLong(KEY_EPG_ERROR_AT, System.currentTimeMillis())
            }
        }
    }

    private fun friendlyPlaylistError(e: Exception): String {
        val raw = e.message.orEmpty()
        return when {
            e is java.net.UnknownHostException -> "Не удалось загрузить плейлист: нет соединения"
            e is java.net.SocketTimeoutException || e is java.net.ConnectException ->
                "Не удалось загрузить плейлист: сервер не отвечает"
            e is javax.net.ssl.SSLException -> "Не удалось загрузить плейлист: ошибка защищённого соединения"
            raw.contains("HTTP") -> "Не удалось загрузить плейлист: $raw"
            raw.isNotBlank() -> "Не удалось загрузить плейлист: $raw"
            else -> "Не удалось загрузить плейлист"
        }
    }

    private fun friendlyEpgError(e: Exception): String {
        val raw = e.message.orEmpty()
        return when {
            e is java.net.UnknownHostException -> "Телепрограмма: нет соединения"
            e is java.net.SocketTimeoutException || e is java.net.ConnectException ->
                "Телепрограмма: сервер не отвечает"
            e is javax.net.ssl.SSLException -> "Телепрограмма: ошибка защищённого соединения"
            raw.contains("HTTP") -> "Телепрограмма: $raw"
            raw.isNotBlank() -> "Телепрограмма: $raw"
            else -> "Не удалось загрузить телепрограмму"
        }
    }

    // ------------------------------------------------------------ file storage

    private fun iptvDir(context: Context): File =
        File(context.filesDir, "iptv").apply { mkdirs() }

    private fun playlistSourceFile(context: Context, id: String): File =
        File(iptvDir(context), "pl_$id.m3u")

    private fun cacheFile(context: Context, id: String): File =
        File(iptvDir(context), "cache_$id.m3u")

    private fun epgCacheFile(context: Context): File =
        File(iptvDir(context), "epg_cache.json")

    private fun newId(): String =
        System.currentTimeMillis().toString(36) + (100..999).random().toString(36)

    private fun suggestPlaylistName(url: String): String {
        val host = try {
            URI(url).host.orEmpty().removePrefix("www.")
        } catch (_: Exception) {
            ""
        }
        return host.ifBlank { "Плейлист" }
    }

    private fun parsePlaylistCached(file: File, baseUrl: String?): IptvPlaylistResult? {
        return try {
            if (!file.exists()) return null
            val stamp = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            cachedPlaylist?.takeIf { it.stamp == stamp }?.let { return it.parsed }
            val parsed = parseM3u(file.readText(Charsets.UTF_8), baseUrl)
            cachedPlaylist = CachedPlaylist(stamp, parsed)
            parsed
        } catch (_: Exception) {
            null
        }
    }

    private fun loadEpgCache(context: Context): CachedEpgFile? {
        val file = epgCacheFile(context)
        if (!file.exists() || file.length() > MAX_EPG_CACHE_BYTES) return null
        return try {
            val stamp = "${file.length()}:${file.lastModified()}"
            cachedEpg?.takeIf { it.stamp == stamp }?.let { return it }
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val savedAt = root.optLong("saved_at", 0L)
            val url = root.optString("url", "")
            if (savedAt <= 0L) return null
            // Старый кэш (v0–v2) содержит ключи по одному URL и мог смешивать расписания каналов.
            if (root.optInt("v", 0) < EPG_CACHE_VERSION) return null
            val now = System.currentTimeMillis()
            val programs = HashMap<String, List<IptvProgram>>()

            fun putProgram(
                list: MutableList<IptvProgram>,
                start: Long,
                stop: Long,
                title: String,
                rating: String?,
                desc: String?
            ) {
                val cleanTitle = title.trim()
                if (start <= 0L || stop <= start || stop <= now - KEEP_BEFORE_MS || cleanTitle.isEmpty()) return
                list += IptvProgram(
                    start = start,
                    stop = stop,
                    title = cleanTitle,
                    rating = rating?.trim()?.ifBlank { null },
                    desc = desc?.trim()?.ifBlank { null }
                )
            }

            val groups = root.optJSONArray("groups")
            if (groups != null) {
                // Компактный формат v2: общий список передач один раз для группы одинаковых каналов.
                for (g in 0 until groups.length()) {
                    val group = groups.optJSONObject(g) ?: continue
                    val urls = group.optJSONArray("urls") ?: continue
                    val arr = group.optJSONArray("programs") ?: continue
                    val list = ArrayList<IptvProgram>(arr.length())
                    for (i in 0 until arr.length()) {
                        val p = arr.optJSONArray(i) ?: continue
                        if (p.length() < 3) continue
                        val rating = if (p.length() > 3 && !p.isNull(3)) p.optString(3, "") else null
                        val desc = if (p.length() > 4 && !p.isNull(4)) p.optString(4, "") else null
                        putProgram(list, p.optLong(0, 0L), p.optLong(1, 0L), p.optString(2, ""), rating, desc)
                    }
                    if (list.isEmpty()) continue
                    list.sortBy { it.start }
                    for (u in 0 until urls.length()) {
                        val channelUrl = urls.optString(u, "").trim()
                        if (channelUrl.isNotEmpty() && !programs.containsKey(channelUrl)) {
                            programs[channelUrl] = list
                        }
                    }
                }
            } else {
                // Старый формат: объект programs { url: [{start, stop, title, ...}] }.
                val progsObj = root.optJSONObject("programs")
                if (progsObj != null) {
                    val keys = progsObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val arr = progsObj.optJSONArray(key) ?: continue
                        val list = ArrayList<IptvProgram>(arr.length())
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            putProgram(
                                list,
                                o.optLong("start", 0L),
                                o.optLong("stop", 0L),
                                o.optString("title", ""),
                                o.optString("rating", ""),
                                o.optString("desc", "")
                            )
                        }
                        if (list.isNotEmpty()) {
                            list.sortBy { it.start }
                            programs[key] = list
                        }
                    }
                }
            }
            val icons = HashMap<String, String>()
            val iconsObj = root.optJSONObject("icons")
            if (iconsObj != null) {
                val keys = iconsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val v = iconsObj.optString(key, "").trim()
                    if (v.isNotEmpty()) icons[key] = v
                }
            }
            val meta = EpgMeta(savedAt, url)
            CachedEpgFile(stamp, meta, IptvEpg(programs, icons)).also { cachedEpg = it }
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveEpgCache(
        context: Context,
        epg: IptvEpg,
        epgUrl: String,
        channels: List<IptvChannel>
    ) {
        try {
            val now = System.currentTimeMillis()
            val root = JSONObject()
            root.put("saved_at", now)
            root.put("url", epgUrl)
            root.put("v", EPG_CACHE_VERSION)
            // Одинаковые списки передач (дубли канала в плейлисте) пишем один раз.
            val groups = ArrayList<Pair<MutableList<String>, JSONArray>>()
            val groupByList = IdentityHashMap<List<IptvProgram>, Int>()
            val keys = channels.map { iptvChannelKey(it.url, it.name) }
            var savedPrograms = 0
            for ((chIdx, ch) in channels.withIndex()) {
                val key = keys[chIdx]
                val list = epg.programs[key] ?: continue
                if (list.isEmpty()) continue
                val existing = groupByList[list]
                if (existing != null) {
                    groups[existing].first.add(key)
                    continue
                }
                if (savedPrograms >= MAX_EPG_PROGRAMS) break
                val arr = JSONArray()
                var inGroup = 0
                for (p in list) {
                    if (inGroup >= MAX_EPG_PER_CHANNEL) break
                    if (p.stop <= now - KEEP_BEFORE_MS) continue
                    if (p.start > now + KEEP_AFTER_MS) break
                    if (p.stop <= p.start || p.title.isBlank()) continue
                    val row = JSONArray()
                    row.put(p.start)
                    row.put(p.stop)
                    row.put(p.title)
                    row.put(if (p.rating.isNullOrBlank()) JSONObject.NULL else p.rating)
                    row.put(if (p.desc.isNullOrBlank()) JSONObject.NULL else p.desc.take(MAX_EPG_DESC))
                    arr.put(row)
                    savedPrograms++
                    inGroup++
                    if (savedPrograms >= MAX_EPG_PROGRAMS) break
                }
                if (arr.length() > 0) {
                    val groupKeys = ArrayList<String>()
                    groupKeys.add(key)
                    groupByList[list] = groups.size
                    groups.add(groupKeys to arr)
                }
            }
            val groupsArr = JSONArray()
            for ((urls, arr) in groups) {
                val urlsArr = JSONArray()
                for (u in urls) urlsArr.put(u)
                groupsArr.put(
                    JSONObject()
                        .put("urls", urlsArr)
                        .put("programs", arr)
                )
            }
            root.put("groups", groupsArr)
            val iconsObj = JSONObject()
            for ((chIdx, ch) in channels.withIndex()) {
                val key = keys[chIdx]
                val icon = epg.icons[key]?.trim().orEmpty()
                if (icon.isNotEmpty()) iconsObj.put(key, icon)
            }
            root.put("icons", iconsObj)
            val dir = iptvDir(context)
            val file = File(dir, "epg_cache.json")
            val tmp = File(dir, "epg_cache.json.tmp")
            synchronized(this) {
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }
            cachedEpg = null
        } catch (_: Throwable) {
        }
    }

    // --------------------------------------------------------------- prefs store

    private fun readStore(context: Context): Store {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val playlists = ArrayList<PlaylistEntry>()
        try {
            val arr = JSONArray(p.getString(KEY_PLAYLISTS, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                val name = o.optString("name").trim().ifBlank { "Плейлист" }
                val url = o.optString("url").trim().ifBlank { null }
                val file = o.optBoolean("file", false) || url == null
                if (url == null && !o.optBoolean("file", true)) continue
                playlists += PlaylistEntry(id = id, name = name, url = url, file = file)
            }
        } catch (_: Exception) {
        }
        return Store(
            playlists = playlists,
            activeId = p.getString(KEY_ACTIVE, "").orEmpty(),
            epgUrl = p.getString(KEY_EPG_URL, "").orEmpty(),
            autoImportDone = p.getBoolean(KEY_AUTO_IMPORT, false),
            playlistError = p.getString(KEY_PLAYLIST_ERROR, null)?.takeIf { it.isNotBlank() },
            playlistErrorAt = p.getLong(KEY_PLAYLIST_ERROR_AT, 0L),
            epgError = p.getString(KEY_EPG_ERROR, null)?.takeIf { it.isNotBlank() },
            epgErrorAt = p.getLong(KEY_EPG_ERROR_AT, 0L),
            lastPlaylistAttempt = p.getLong(KEY_LAST_PLAYLIST_ATTEMPT, 0L),
            lastEpgAttempt = p.getLong(KEY_LAST_EPG_ATTEMPT, 0L)
        )
    }

    private fun saveStore(context: Context, store: Store) {
        val arr = JSONArray()
        for (pl in store.playlists) {
            arr.put(
                JSONObject()
                    .put("id", pl.id)
                    .put("name", pl.name)
                    .put("url", pl.url ?: "")
                    .put("file", pl.file)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PLAYLISTS, arr.toString())
            .putString(KEY_ACTIVE, store.activeId)
            .putString(KEY_EPG_URL, store.epgUrl)
            .putBoolean(KEY_AUTO_IMPORT, store.autoImportDone)
            .putString(KEY_PLAYLIST_ERROR, store.playlistError ?: "")
            .putLong(KEY_PLAYLIST_ERROR_AT, store.playlistErrorAt)
            .putString(KEY_EPG_ERROR, store.epgError ?: "")
            .putLong(KEY_EPG_ERROR_AT, store.epgErrorAt)
            .putLong(KEY_LAST_PLAYLIST_ATTEMPT, store.lastPlaylistAttempt)
            .putLong(KEY_LAST_EPG_ATTEMPT, store.lastEpgAttempt)
            .apply()
    }

    private fun updatePrefs(context: Context, block: (android.content.SharedPreferences.Editor) -> Unit) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        block(editor)
        editor.apply()
    }
}
