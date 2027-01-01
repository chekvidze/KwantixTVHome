package ru.kwantix.home

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale

const val FAVOURITE_MAX_CHANNELS = 15
const val FAVOURITE_PORT = 8080
const val FAVOURITE_PAGE = "favourite.html"
const val SHORTS_PAGE = "shorts.html"
const val SHORTS_MAX_HASHTAGS = 30
const val SHORTS_TAG_MIN_LEN = 2
const val SHORTS_TAG_MAX_LEN = 40

/** Канал RuTube, выбранный на сайте «Любимое» и показываемый в лаунчере. */
data class FavChannel(
    val id: Long,
    val name: String,
    val avatar: String? = null,
    val videoCount: Int = 0,
    val subscribers: Int = 0,
    val description: String = "",
    val api: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("avatar", avatar ?: "")
        put("videoCount", videoCount)
        put("subscribers", subscribers)
        put("description", description.take(400))
        put("api", api ?: "")
    }

    companion object {
        fun fromJson(o: JSONObject): FavChannel? {
            val id = favOptLong(o, "id", 0L)
            val name = o.optString("name", "").trim()
            if (id <= 0L || name.isEmpty()) return null
            return FavChannel(
                id = id,
                name = name.take(120),
                avatar = o.optString("avatar", "").trim().ifEmpty { null },
                videoCount = favOptInt(o, "videoCount", 0).coerceAtLeast(0),
                subscribers = favOptInt(o, "subscribers", 0).coerceAtLeast(0),
                description = o.optString("description", "").take(400),
                api = o.optString("api", "").trim().ifEmpty { null }
            )
        }
    }
}

/** Видео канала RuTube в разделе «Любимое». */
data class FavVideo(
    val id: String,
    val title: String,
    val thumbnail: String? = null,
    val durationSec: Int = 0,
    val isLive: Boolean = false,
    /** Вертикальный RuTube Клип (shorts): показывается отдельно и не растягивается. */
    val isClip: Boolean = false,
    /** Хэштеги из описания видео (до 6) — показываются под заголовком в «Шортсах». */
    val hashtags: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("thumbnail", thumbnail ?: "")
        put("durationSec", durationSec)
        put("isLive", isLive)
        put("isClip", isClip)
        put("hashtags", JSONArray().apply { for (t in hashtags) put(t) })
    }

    companion object {
        fun fromJson(o: JSONObject): FavVideo? {
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) return null
            val title = o.optString("title", "").trim().ifEmpty { "Без названия" }
            val tags = ArrayList<String>()
            o.optJSONArray("hashtags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val t = arr.optString(i, "").trim()
                    if (t.isNotEmpty()) tags.add(t)
                }
            }
            return FavVideo(
                id = id,
                title = title,
                thumbnail = o.optString("thumbnail", "").trim().ifEmpty { null },
                durationSec = favOptInt(o, "durationSec", 0).coerceAtLeast(0),
                isLive = o.optBoolean("isLive", false),
                isClip = o.optBoolean("isClip", false),
                hashtags = tags
            )
        }
    }
}

/** Вертикальное видео из ленты рекомендаций или поиска шортсов RuTube. */
data class RecommendedShort(
    val id: String,
    val title: String,
    val description: String = "",
    val thumbnail: String? = null,
    val durationSec: Int = 0,
    val authorName: String = "",
    val authorAvatar: String? = null,
    /** id автора/канала RuTube (0 — неизвестен). */
    val authorId: Long = 0L
) {
    val key: String get() = id
}

/** Страница ленты рекомендаций «Шортсов». */
data class ShortsFeedPage(
    val items: List<RecommendedShort>,
    val hasMore: Boolean
)

/** Хранилище выбранных хештегов для фильтра ленты «Шортсы». */
object ShortsFilterStore {
    private const val PREFS = "kwantix_shorts_filter"
    private const val KEY_TAGS = "hashtags"
    private val TAG_RE = Regex("""^[\p{L}\p{N}_]+$""")
    private val SPLIT_RE = Regex("""[\s,;]+""")

    data class UpdateResult(
        val ok: Boolean,
        val error: String? = null,
        val tags: List<String> = emptyList(),
        val added: Int = 0
    )

    /** Нижний регистр, без «#»; только буквы, цифры и «_», длина от 2 до 40 символов. */
    fun normalize(raw: String): String? {
        val t = raw.trim().trimStart('#').trimEnd('_').trim().lowercase(Locale.ROOT)
        if (t.length < SHORTS_TAG_MIN_LEN || t.length > SHORTS_TAG_MAX_LEN) return null
        if (!TAG_RE.matches(t)) return null
        return t
    }

    /** Разбивает ручной ввод на несколько хештегов по пробелам, запятым и «;». */
    fun splitInput(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(SPLIT_RE).map { it.trim() }.filter { it.isNotEmpty() }
    }

    @Synchronized
    fun load(context: Context): List<String> {
        val raw = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TAGS, "[]")
        } catch (_: Exception) {
            "[]"
        } ?: "[]"
        val out = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val n = normalize(arr.optString(i, "")) ?: continue
                if (out.any { it == n }) continue
                out.add(n)
                if (out.size >= SHORTS_MAX_HASHTAGS) break
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun saveLocked(context: Context, tags: List<String>) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TAGS, JSONArray(tags.take(SHORTS_MAX_HASHTAGS)).toString())
                .commit()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun addAll(context: Context, rawTags: List<String>): UpdateResult {
        val cur = load(context).toMutableList()
        val tokens = ArrayList<String>()
        for (raw in rawTags) tokens.addAll(splitInput(raw))
        if (tokens.isEmpty()) {
            return UpdateResult(false, "Введите хештег", cur, 0)
        }
        val normalized = ArrayList<String>(tokens.size)
        for (raw in tokens) {
            val n = normalize(raw)
            if (n == null) {
                val sample = raw.trim().take(24).ifEmpty { "хештег" }
                return UpdateResult(
                    ok = false,
                    error = "Неверный хештег «$sample»: от $SHORTS_TAG_MIN_LEN до $SHORTS_TAG_MAX_LEN символов, буквы, цифры и _",
                    tags = cur,
                    added = 0
                )
            }
            normalized.add(n)
        }
        var added = 0
        var overflow = false
        for (tag in normalized) {
            if (cur.contains(tag)) continue
            if (cur.size >= SHORTS_MAX_HASHTAGS) {
                overflow = true
                continue
            }
            cur.add(tag)
            added++
        }
        if (added > 0) saveLocked(context, cur)
        return when {
            added == 0 && overflow -> UpdateResult(
                false,
                "Можно выбрать не больше $SHORTS_MAX_HASHTAGS хештегов",
                cur,
                0
            )
            added == 0 -> UpdateResult(
                false,
                if (normalized.distinct().size == 1) "Хештег уже в фильтре" else "Хештеги уже в фильтре",
                cur,
                0
            )
            overflow -> UpdateResult(
                false,
                "Добавлено $added, но можно выбрать не больше $SHORTS_MAX_HASHTAGS хештегов",
                cur,
                added
            )
            else -> UpdateResult(true, null, cur, added)
        }
    }

    fun add(context: Context, raw: String): UpdateResult = addAll(context, listOf(raw))

    @Synchronized
    fun remove(context: Context, raw: String): UpdateResult {
        val cur = load(context)
        val n = normalize(raw) ?: return UpdateResult(false, "Неверный хештег", cur, 0)
        if (n !in cur) return UpdateResult(false, "Хештега нет в фильтре", cur, 0)
        val next = cur.filterNot { it == n }
        saveLocked(context, next)
        return UpdateResult(true, null, next, 0)
    }

    @Synchronized
    fun clear(context: Context): UpdateResult {
        saveLocked(context, emptyList())
        return UpdateResult(true, null, emptyList(), 0)
    }
}

/** Канал RuTube, на который пользователь подписался в разделе «Шортсы». */
data class ShortsChannel(
    val id: Long,
    val name: String,
    val avatar: String? = null
)

/** Локальные подписки на каналы из «Шортсов» (до 50 каналов). */
object ShortsSubscriptionStore {
    private const val PREFS = "kwantix_shorts_subs"
    private const val KEY_CHANNELS = "channels"
    const val MAX_CHANNELS = 50

    @Synchronized
    fun load(context: Context): List<ShortsChannel> {
        val raw = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CHANNELS, "[]")
        } catch (_: Exception) {
            "[]"
        } ?: "[]"
        val out = ArrayList<ShortsChannel>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", 0L)
                if (id <= 0L) continue
                if (out.any { it.id == id }) continue
                out.add(
                    ShortsChannel(
                        id = id,
                        name = o.optString("name", "").trim().ifEmpty { "Канал" },
                        avatar = o.optString("avatar", "").trim().ifEmpty { null }
                    )
                )
                if (out.size >= MAX_CHANNELS) break
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun saveLocked(context: Context, list: List<ShortsChannel>) {
        try {
            val arr = JSONArray()
            for (c in list.take(MAX_CHANNELS)) {
                arr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("name", c.name)
                        .put("avatar", c.avatar ?: "")
                )
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CHANNELS, arr.toString())
                .commit()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun subscribe(context: Context, channel: ShortsChannel): List<ShortsChannel> {
        val cur = load(context).toMutableList()
        if (channel.id <= 0L) return cur
        val clean = channel.copy(
            name = channel.name.trim().ifEmpty { "Канал" },
            avatar = channel.avatar?.trim()?.ifEmpty { null }
        )
        val idx = cur.indexOfFirst { it.id == clean.id }
        if (idx >= 0) {
            cur[idx] = clean
        } else {
            if (cur.size >= MAX_CHANNELS) return cur
            cur.add(clean)
        }
        saveLocked(context, cur)
        return cur
    }

    @Synchronized
    fun unsubscribe(context: Context, channelId: Long): List<ShortsChannel> {
        val cur = load(context)
        val next = cur.filterNot { it.id == channelId }
        if (next.size != cur.size) saveLocked(context, next)
        return next
    }

    @Synchronized
    fun toggle(context: Context, channel: ShortsChannel): List<ShortsChannel> {
        val subscribed = load(context).any { it.id == channel.id }
        return if (subscribed) unsubscribe(context, channel.id)
        else subscribe(context, channel)
    }
}

/** Запрос на воспроизведение видео из раздела «Любимое». */
data class FavPlayRequest(
    val video: FavVideo,
    val channelId: Long,
    val channelName: String,
    val channelAvatar: String? = null
)

internal fun favOptLong(o: JSONObject, key: String, def: Long = 0L): Long {
    val v = o.opt(key) ?: return def
    return when (v) {
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong() ?: def
        else -> def
    }
}

internal fun favOptInt(o: JSONObject, key: String, def: Int = 0): Int =
    favOptLong(o, key, def.toLong()).toInt()

private val FAV_HASHTAG_RE = Regex("""#[\p{L}\p{N}_]+""")

/** Достаёт хэштеги из описания видео: уникальные, без учёта регистра, не больше [limit]. */
internal fun extractFavHashtags(text: String?, limit: Int = 6): List<String> {
    if (text.isNullOrBlank() || limit <= 0) return emptyList()
    val out = ArrayList<String>(limit)
    for (m in FAV_HASHTAG_RE.findAll(text)) {
        val tag = m.value.trimEnd('_')
        if (tag.length < 2) continue
        if (out.any { it.equals(tag, ignoreCase = true) }) continue
        out.add(tag)
        if (out.size >= limit) break
    }
    return out
}

/** Хранилище выбранных каналов (до 15) и кеша видео/шортсов по каждому каналу. */
object FavouriteStore {
    private const val PREFS = "kwantix_favourite"
    private const val KEY_CHANNELS = "channels"
    // 2 — добавлен признак клипа (isClip); старые кеши перезагружаем.
    private const val VIDEO_CACHE_SCHEMA = 2
    // 1 — отдельный кеш вертикальных шортсов канала (origin_type=rshorts).
    private const val SHORTS_CACHE_SCHEMA = 1

    private data class VideoMemEntry(
        val lastModified: Long,
        val length: Long,
        val cached: CachedVideos
    )

    private val videoMem = HashMap<Long, VideoMemEntry>()
    private val shortsMem = HashMap<Long, VideoMemEntry>()

    data class CachedVideos(val savedAt: Long, val videos: List<FavVideo>)
    data class AddResult(
        val ok: Boolean,
        val error: String? = null,
        val channels: List<FavChannel>,
        val added: Boolean = false
    )

    @Synchronized
    fun loadChannels(context: Context): List<FavChannel> {
        val raw = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CHANNELS, "[]")
        } catch (_: Exception) {
            "[]"
        } ?: "[]"
        val out = ArrayList<FavChannel>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                FavChannel.fromJson(o)?.let { out.add(it) }
                if (out.size >= FAVOURITE_MAX_CHANNELS) break
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun saveChannelsLocked(context: Context, list: List<FavChannel>) {
        val arr = JSONArray()
        for (ch in list.take(FAVOURITE_MAX_CHANNELS)) arr.put(ch.toJson())
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CHANNELS, arr.toString())
                .commit()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun addChannel(context: Context, channel: FavChannel): AddResult {
        val cur = loadChannels(context).toMutableList()
        val idx = cur.indexOfFirst { it.id == channel.id }
        if (idx >= 0) {
            val old = cur[idx]
            cur[idx] = old.copy(
                name = channel.name.ifBlank { old.name },
                avatar = channel.avatar ?: old.avatar,
                videoCount = if (channel.videoCount > 0) channel.videoCount else old.videoCount,
                subscribers = if (channel.subscribers > 0) channel.subscribers else old.subscribers,
                description = channel.description.ifBlank { old.description },
                api = channel.api ?: old.api
            )
            saveChannelsLocked(context, cur)
            return AddResult(ok = true, channels = cur, added = false)
        }
        if (cur.size >= FAVOURITE_MAX_CHANNELS) {
            return AddResult(
                ok = false,
                error = "Можно выбрать не больше $FAVOURITE_MAX_CHANNELS каналов. Уберите один из выбранных.",
                channels = cur
            )
        }
        cur.add(channel)
        saveChannelsLocked(context, cur)
        return AddResult(ok = true, channels = cur, added = true)
    }

    @Synchronized
    fun removeChannel(context: Context, id: Long): List<FavChannel> {
        val cur = loadChannels(context).filterNot { it.id == id }
        saveChannelsLocked(context, cur)
        videoMem.remove(id)
        shortsMem.remove(id)
        try {
            videoCacheFile(context, id).delete()
            shortsCacheFile(context, id).delete()
        } catch (_: Exception) {
        }
        return cur
    }

    private fun favDir(context: Context): File =
        File(context.filesDir, "favourite").apply { mkdirs() }

    private fun videoCacheFile(context: Context, id: Long): File =
        File(favDir(context), "videos_$id.json")

    private fun shortsCacheFile(context: Context, id: Long): File =
        File(favDir(context), "shorts_$id.json")

    @Synchronized
    fun loadVideos(context: Context, id: Long): CachedVideos? =
        loadCache(context, "videos_$id.json", videoMem, id, VIDEO_CACHE_SCHEMA)

    @Synchronized
    fun saveVideos(context: Context, id: Long, videos: List<FavVideo>): CachedVideos =
        saveCache(context, "videos_$id.json", videoMem, id, videos, VIDEO_CACHE_SCHEMA)

    @Synchronized
    fun loadShorts(context: Context, id: Long): CachedVideos? =
        loadCache(context, "shorts_$id.json", shortsMem, id, SHORTS_CACHE_SCHEMA)

    @Synchronized
    fun saveShorts(context: Context, id: Long, videos: List<FavVideo>): CachedVideos =
        saveCache(context, "shorts_$id.json", shortsMem, id, videos, SHORTS_CACHE_SCHEMA)

    private fun loadCache(
        context: Context,
        name: String,
        mem: HashMap<Long, VideoMemEntry>,
        id: Long,
        schema: Int
    ): CachedVideos? {
        val file = try {
            File(favDir(context), name)
        } catch (_: Throwable) {
            return null
        }
        if (!file.exists() || file.length() <= 0L) {
            mem.remove(id)
            return null
        }
        val modified = file.lastModified()
        val length = file.length()
        mem[id]?.let { hit ->
            if (hit.lastModified == modified && hit.length == length) return hit.cached
        }
        return try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optInt("schema", 0) < schema) return null
            val savedAt = root.optLong("savedAt", 0L)
            val arr = root.optJSONArray("videos") ?: return null
            val out = ArrayList<FavVideo>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                FavVideo.fromJson(o)?.let { out.add(it) }
            }
            val cached = CachedVideos(savedAt, out)
            mem[id] = VideoMemEntry(modified, length, cached)
            cached
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveCache(
        context: Context,
        name: String,
        mem: HashMap<Long, VideoMemEntry>,
        id: Long,
        videos: List<FavVideo>,
        schema: Int
    ): CachedVideos {
        val now = System.currentTimeMillis()
        val saved = CachedVideos(now, videos)
        try {
            val root = JSONObject().apply {
                put("schema", schema)
                put("savedAt", now)
                put("videos", JSONArray().apply { for (v in videos) put(v.toJson()) })
            }
            val dir = favDir(context)
            val file = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            FileOutputStream(tmp).use { it.write(root.toString().toByteArray(Charsets.UTF_8)) }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            mem[id] = VideoMemEntry(file.lastModified(), file.length(), saved)
        } catch (_: Throwable) {
            mem.remove(id)
        }
        return saved
    }
}

class FavouriteHttpException(val code: Int, val body: String? = null) :
    IOException("HTTP $code")

fun favouriteErrorMessage(e: Throwable): String = when (e) {
    is FavouriteHttpException -> when (e.code) {
        404 -> "Не найдено на RuTube"
        403 -> "RuTube ограничил доступ"
        429 -> "Слишком много запросов к RuTube, попробуйте позже"
        in 500..599 -> "RuTube временно недоступен (HTTP ${e.code})"
        else -> "RuTube ответил ошибкой (HTTP ${e.code})"
    }
    is SocketTimeoutException -> "RuTube не отвечает. Проверьте интернет на телевизоре."
    is UnknownHostException -> "Нет связи с RuTube. Проверьте интернет на телевизоре."
    is IllegalArgumentException -> e.message?.takeIf { it.isNotBlank() } ?: "Некорректный запрос"
    is JSONException -> "RuTube вернул неожиданный ответ"
    else -> e.message?.takeIf { it.isNotBlank() } ?: "Не удалось связаться с RuTube"
}

/** Клиент открытых API RuTube: поиск каналов, видео канала и получение HLS-потока. */
object FavouriteRepository {
    private const val RUTUBE = "https://rutube.ru"
    private const val MAX_JSON_BYTES = 4 * 1024 * 1024
    private const val MAX_HTML_BYTES = 1_500_000

    data class SearchPage(
        val results: List<FavChannel>,
        val hasNext: Boolean,
        val resolved: Boolean
    )

    data class VideosPage(val videos: List<FavVideo>, val hasNext: Boolean)

    data class StreamInfo(val url: String, val title: String, val referer: String)

    private val PERSON_LINK_RE = Regex("""(?i)rutube\.ru/(?:video/person|channel)/(\d+)""")
    private val VIDEO_LINK_RE = Regex("""(?i)rutube\.ru/(?:video|shorts|play/embed)/([0-9a-fA-F\-]{16,})""")
    private val SLUG_LINK_RE = Regex("""(?i)rutube\.ru/u/([A-Za-z0-9_.\-]+)""")
    private val SLUG_QUERY_RE = Regex("""(?i)[?&]slug=([A-Za-z0-9_.\-]+)""")
    private val AUTHOR_JSON_RE = Regex(""""author"\s*:\s*(\{[^{}]*\})""")
    private val OG_TITLE_RE = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val PAGE_TITLE_RE = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            val allow = minOf(n, maxBytes - total)
            if (allow > 0) out.write(buf, 0, allow)
            total += n
            if (total >= maxBytes) break
        }
        return out.toByteArray()
    }

    private fun httpGetText(
        url: String,
        accept: String = "application/json",
        maxBytes: Int = MAX_JSON_BYTES,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", Playback.BROWSER_UA)
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.7")
            conn.setRequestProperty("Accept-Encoding", "identity")
            val code = try {
                conn.responseCode
            } catch (e: IOException) {
                throw e
            }
            if (code !in 200..299) {
                val errBody = try {
                    conn.errorStream?.use { s -> decodeIptvText(readLimited(s, 2048)) }
                } catch (_: Exception) {
                    null
                }
                throw FavouriteHttpException(code, errBody)
            }
            val bytes = conn.inputStream.use { readLimited(it, maxBytes) }
            return decodeIptvText(bytes)
        } finally {
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseChannel(o: JSONObject): FavChannel? {
        val id = favOptLong(o, "id", 0L)
        val name = o.optString("name", "").trim()
        if (id <= 0L || name.isEmpty()) return null
        val icon = o.optString("icon", "").trim()
        val picture = o.optString("picture", "").trim()
        val avatar = icon.ifEmpty { picture }.ifEmpty { null }
        return FavChannel(
            id = id,
            name = name.take(120),
            avatar = avatar,
            videoCount = favOptInt(o, "video_count", 0).coerceAtLeast(0),
            subscribers = favOptInt(o, "subscribers_count", 0).coerceAtLeast(0),
            description = o.optString("description", "").take(400),
            api = o.optString("content", "").trim().ifEmpty { null }
        )
    }

    fun searchChannels(query: String, page: Int = 1): SearchPage {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$RUTUBE/api/search/combined/cards/list?query=$q" +
            "&page=${page.coerceIn(1, 50)}&fields=video_count,is_official&content_type=channel"
        val root = JSONObject(httpGetText(url))
        val arr = root.optJSONArray("results") ?: JSONArray()
        val out = ArrayList<FavChannel>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseChannel(o)?.let { out.add(it) }
        }
        return SearchPage(out, root.optBoolean("has_next", false), resolved = false)
    }

    private fun channelFromAuthor(author: JSONObject?, fallbackId: Long): FavChannel? {
        if (author == null) return null
        val id = favOptLong(author, "id", fallbackId)
        val name = author.optString("name", "").trim()
        if (id <= 0L || name.isEmpty()) return null
        val avatar = author.optString("avatar_url", "").trim().ifEmpty { null }
        return FavChannel(id = id, name = name.take(120), avatar = avatar)
    }

    private fun channelFromPage(pageUrl: String): FavChannel? {
        val html = httpGetText(
            pageUrl,
            accept = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            maxBytes = MAX_HTML_BYTES
        )
        for (match in AUTHOR_JSON_RE.findAll(html)) {
            val raw = match.groupValues[1]
            val obj = try {
                JSONObject(raw)
            } catch (_: Exception) {
                null
            } ?: continue
            val id = favOptLong(obj, "id", 0L)
            val name = obj.optString("name", "").trim()
            if (id > 0L && name.isNotEmpty()) {
                val avatar = obj.optString("avatar_url", "").trim()
                    .replace("\\/", "/")
                    .ifEmpty { null }
                return FavChannel(id = id, name = name.take(120), avatar = avatar)
            }
        }
        // Запасной вариант: хотя бы название со страницы канала.
        val title = (OG_TITLE_RE.find(html)?.groupValues?.getOrNull(1)
            ?: PAGE_TITLE_RE.find(html)?.groupValues?.getOrNull(1))
            ?.trim()
            ?.replace("&quot;", "\"")
            ?.replace("&amp;", "&")
            ?.removeSuffix(" — RUTUBE")
            ?.removeSuffix(" - RUTUBE")
            ?.trim()
        val idFromUrl = Regex("""/video/person/(\d+)|/channel/(\d+)""")
            .find(pageUrl)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toLongOrNull()
        if (idFromUrl != null && !title.isNullOrEmpty()) {
            return FavChannel(id = idFromUrl, name = title.take(120))
        }
        return null
    }

    private fun channelFromId(id: Long): FavChannel {
        if (id <= 0L) throw IOException("Некорректный идентификатор канала")
        // У канала обычно есть видео — берём имя и аватар автора из первого видео.
        val fromVideos = runCatching {
            val root = JSONObject(httpGetText("$RUTUBE/api/video/person/$id/?page=1"))
            val first = root.optJSONArray("results")?.optJSONObject(0)
            channelFromAuthor(first?.optJSONObject("author"), id)
        }.getOrNull()
        if (fromVideos != null) return fromVideos
        return channelFromPage("$RUTUBE/video/person/$id/")
            ?: throw IOException("Канал RuTube не найден")
    }

    private fun channelFromVideoId(videoId: String): FavChannel? {
        val root = JSONObject(httpGetText("$RUTUBE/api/video/$videoId/"))
        return channelFromAuthor(root.optJSONObject("author"), 0L)
    }

    private fun resolveLink(link: String): FavChannel? {
        PERSON_LINK_RE.find(link)?.let { m ->
            return runCatching { channelFromId(m.groupValues[1].toLong()) }.getOrNull()
        }
        VIDEO_LINK_RE.find(link)?.let { m ->
            return runCatching { channelFromVideoId(m.groupValues[1]) }.getOrNull()
        }
        SLUG_LINK_RE.find(link)?.let { m ->
            return runCatching { channelFromPage("$RUTUBE/u/${m.groupValues[1]}/") }.getOrNull()
        }
        SLUG_QUERY_RE.find(link)?.let { m ->
            return runCatching { channelFromPage("$RUTUBE/u/${m.groupValues[1]}/") }.getOrNull()
        }
        val clean = if (link.startsWith("http://") || link.startsWith("https://")) link else "https://$link"
        if (clean.contains("rutube.ru/")) {
            return runCatching { channelFromPage(clean) }.getOrNull()
        }
        return null
    }

    /** Поиск по нику или разбор ссылки RuTube (канал, пользователь, видео). */
    fun searchOrResolve(raw: String, page: Int = 1): SearchPage {
        val q = raw.trim().trimStart('@').trim()
        if (q.isEmpty()) throw IllegalArgumentException("Введите ник или ссылку RuTube")
        val lower = q.lowercase(Locale.ROOT)
        val looksLink = lower.contains("rutube.ru") ||
            lower.startsWith("http://") || lower.startsWith("https://")
        if (looksLink) {
            if (!lower.contains("rutube.ru")) {
                throw IllegalArgumentException("Поддерживаются только ссылки RuTube")
            }
            val ch = resolveLink(q) ?: throw IOException("Не удалось распознать ссылку RuTube")
            return SearchPage(listOf(ch), hasNext = false, resolved = true)
        }
        if (q.length >= 4 && q.all { it.isDigit() }) {
            val ch = runCatching { channelFromId(q.toLong()) }.getOrNull()
            if (ch != null) return SearchPage(listOf(ch), hasNext = false, resolved = true)
        }
        return searchChannels(q, page)
    }

    private fun channelVideosBase(channel: FavChannel): String =
        channel.api?.takeIf { it.startsWith("https://rutube.ru/api/") }
            ?: "$RUTUBE/api/video/person/${channel.id}/"

    private fun parseVideoItem(o: JSONObject): FavVideo? {
        if (o.optBoolean("is_hidden", false) || o.optBoolean("is_deleted", false)) return null
        if (o.optBoolean("is_audio", false) || o.optBoolean("is_paid", false)) return null
        val future = o.opt("future_publication")
        if (future != null && future != JSONObject.NULL && future.toString().isNotBlank()) return null
        val id = o.optString("id", "").trim()
        if (id.isEmpty()) return null
        val title = o.optString("title", "").trim().ifEmpty { "Без названия" }
        val thumb = o.optString("thumbnail_url", "").trim().ifEmpty { null }
        val origin = o.optString("origin_type", "").trim().lowercase(Locale.ROOT)
        val videoUrl = o.optString("video_url", "")
        val sourceUrl = o.optString("source_url", "")
        val isClip = origin == "rshorts" || origin == "shorts" ||
            videoUrl.contains("/shorts/") || sourceUrl.contains("/shorts/")
        return FavVideo(
            id = id,
            title = title,
            thumbnail = thumb,
            durationSec = favOptInt(o, "duration", 0).coerceAtLeast(0),
            isLive = o.optBoolean("is_livestream", false),
            isClip = isClip,
            hashtags = extractFavHashtags(o.optString("description", ""))
        )
    }

    fun fetchVideos(channel: FavChannel): VideosPage {
        val base = channelVideosBase(channel)
        val sep = if (base.contains("?")) "&" else "?"
        val root = JSONObject(httpGetText("$base${sep}page=1"))
        val arr = root.optJSONArray("results") ?: JSONArray()
        val out = ArrayList<FavVideo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseVideoItem(o)?.let { out.add(it) }
        }
        return VideosPage(out, root.optBoolean("has_next", false))
    }

    /**
     * Вертикальные шортсы канала: API отдаёт их по фильтру origin_type=rshorts,
     * по 20 на страницу. Забираем до [maxPages] страниц; ошибка второй страницы
     * не отменяет уже полученные клипы.
     */
    fun fetchShorts(channel: FavChannel, maxPages: Int = 2): List<FavVideo> {
        val base = channelVideosBase(channel)
        val sep = if (base.contains("?")) "&" else "?"
        val out = ArrayList<FavVideo>()
        val seen = HashSet<String>()
        val pages = maxPages.coerceIn(1, 5)
        for (page in 1..pages) {
            val root = try {
                JSONObject(httpGetText("$base${sep}origin_type=rshorts&page=$page"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (page == 1) throw e
                break
            }
            if (root.has("detail")) {
                if (page == 1) throw IOException(root.optString("detail", "RuTube вернул ошибку"))
                break
            }
            val arr = root.optJSONArray("results") ?: break
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val v = parseVideoItem(o) ?: continue
                if (!v.isClip) continue
                if (!seen.add(v.id)) continue
                out.add(v)
            }
            if (!root.optBoolean("has_next", false) || arr.length() == 0) break
        }
        return out
    }

    private fun shortTitle(raw: String, description: String): String {
        val clean = raw.trim().replace(Regex("""\s+"""), " ")
        if (clean.isNotEmpty()) return clean.take(140)
        val first = description.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
            .replace(Regex("""\s+"""), " ")
        return first.take(140).ifEmpty { "Без названия" }
    }

    /** Описание без первой строки-заголовка и лишних пустых строк. */
    private fun shortDescription(rawTitle: String, rawDescription: String): String {
        val clean = rawDescription.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (clean.isEmpty()) return ""
        val normTitle = rawTitle.trim().replace(Regex("""\s+"""), " ").lowercase(Locale.ROOT)
        val flatDesc = clean.replace(Regex("""\s+"""), " ").lowercase(Locale.ROOT)
        if (normTitle.isNotEmpty() && flatDesc == normTitle) return ""
        val lines = clean.split('\n').toMutableList()
        if (normTitle.isNotEmpty()) {
            while (lines.isNotEmpty()) {
                val first = lines.first().trim()
                val flat = first.replace(Regex("""\s+"""), " ").lowercase(Locale.ROOT)
                if (first.isEmpty() || flat == normTitle) lines.removeAt(0) else break
            }
        }
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.size - 1)
        val sb = StringBuilder()
        var blanks = 0
        for (line in lines) {
            val l = line.trimEnd()
            if (l.isBlank()) {
                blanks++
                if (blanks > 1) continue
            } else {
                blanks = 0
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(l)
        }
        return sb.toString().trim()
    }

    /**
     * Рекомендации вертикальных клипов RuTube: публичная лента сайта
     * (/pangolin/api/web/shorts/lenta/), по 3 ролика на страницу.
     */
    fun fetchRutubeRecommendedShorts(page: Int): ShortsFeedPage {
        val p = page.coerceIn(1, 200)
        val root = JSONObject(
            httpGetText(
                "$RUTUBE/pangolin/api/web/shorts/lenta/?page=$p",
                connectTimeoutMs = 7_000,
                readTimeoutMs = 12_000
            )
        )
        val arr = root.optJSONArray("results") ?: JSONArray()
        val out = ArrayList<RecommendedShort>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("is_hidden", false) || o.optBoolean("is_deleted", false)) continue
            if (o.optBoolean("is_adv", false)) continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val descRaw = o.optString("description", "")
            val title = shortTitle(o.optString("title", ""), descRaw)
            val author = o.optJSONObject("author")
            val authorName = author?.optString("name", "")?.trim().orEmpty()
            val avatar = author?.optString("avatar_url", "")?.trim()?.ifEmpty { null }
            val thumb = o.optString("thumbnail_url", "").trim().ifEmpty {
                o.optString("preview_url", "").trim().ifEmpty { null }
            }
            out.add(
                RecommendedShort(
                    id = id,
                    title = title,
                    description = shortDescription(title, descRaw),
                    thumbnail = thumb,
                    durationSec = favOptInt(o, "duration", 0).coerceAtLeast(0),
                    authorName = authorName.ifEmpty { "RuTube" },
                    authorAvatar = avatar,
                    authorId = (author?.optLong("id", 0L) ?: 0L).coerceAtLeast(0L)
                )
            )
        }
        val hasMore = arr.length() > 0 && root.optString("next", "").trim().isNotEmpty()
        return ShortsFeedPage(out, hasMore)
    }

    /**
     * Нативный поиск шортсов RuTube по запросу (хештегу):
     * /pangolin/api/web/shorts/lenta/video/search. Отдаёт только id, название
     * и описание — автора, обложку и длительность догружает [fetchRutubeShortDetails].
     */
    fun searchRutubeShorts(query: String, page: Int = 1, limit: Int = 20): ShortsFeedPage {
        val q = query.trim().trimStart('#').trim()
        if (q.isEmpty()) throw IllegalArgumentException("Пустой хештег")
        val enc = URLEncoder.encode("#$q", "UTF-8")
        val p = page.coerceIn(1, 50)
        val lim = limit.coerceIn(1, 100)
        val root = JSONObject(
            httpGetText(
                "$RUTUBE/pangolin/api/web/shorts/lenta/video/search?query=$enc&page=$p&limit=$lim",
                connectTimeoutMs = 7_000,
                readTimeoutMs = 12_000
            )
        )
        val arr = root.optJSONArray("results") ?: JSONArray()
        val out = ArrayList<RecommendedShort>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val origin = o.optString("origin_type", "").trim().lowercase(Locale.ROOT)
            if (origin.isNotEmpty() && origin != "rshorts") continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val descRaw = o.optString("description", "")
            val title = shortTitle(o.optString("title", ""), descRaw)
            out.add(
                RecommendedShort(
                    id = id,
                    title = title,
                    description = shortDescription(title, descRaw)
                )
            )
        }
        val hasMore = arr.length() > 0 && root.optString("next", "").trim().isNotEmpty()
        return ShortsFeedPage(out, hasMore)
    }

    /** Детали шортса RuTube по id: автор, обложка, длительность, описание. */
    fun fetchRutubeShortDetails(id: String): RecommendedShort? {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return null
        val encId = URLEncoder.encode(cleanId, "UTF-8")
        val o = JSONObject(
            httpGetText(
                "$RUTUBE/api/video/$encId/",
                connectTimeoutMs = 7_000,
                readTimeoutMs = 12_000
            )
        )
        if (o.optBoolean("is_hidden", false) || o.optBoolean("is_deleted", false)) return null
        val descRaw = o.optString("description", "")
        val title = shortTitle(o.optString("title", ""), descRaw)
        val author = o.optJSONObject("author")
        val authorName = author?.optString("name", "")?.trim().orEmpty()
        val avatar = author?.optString("avatar_url", "")?.trim()?.ifEmpty { null }
        val thumb = o.optString("thumbnail_url", "").trim().ifEmpty {
            o.optString("preview_url", "").trim().ifEmpty {
                o.optString("picture_url", "").trim().ifEmpty { null }
            }
        }
        return RecommendedShort(
            id = cleanId,
            title = title,
            description = shortDescription(title, descRaw),
            thumbnail = thumb,
            durationSec = favOptInt(o, "duration", 0).coerceAtLeast(0),
            authorName = authorName.ifEmpty { "RuTube" },
            authorAvatar = avatar,
            authorId = (author?.optLong("id", 0L) ?: 0L).coerceAtLeast(0L)
        )
    }

    /**
     * Шортсы конкретного канала RuTube: /api/video/person/{id}/?page=N.
     * В выдаче канала бывают и обычные видео — оставляем только origin_type=rshorts.
     */
    fun fetchRutubeChannelShorts(authorId: Long, page: Int = 1): ShortsFeedPage {
        if (authorId <= 0L) return ShortsFeedPage(emptyList(), false)
        val p = page.coerceIn(1, 50)
        val root = JSONObject(
            httpGetText(
                "$RUTUBE/api/video/person/$authorId/?page=$p",
                connectTimeoutMs = 7_000,
                readTimeoutMs = 12_000
            )
        )
        val arr = root.optJSONArray("results") ?: JSONArray()
        val out = ArrayList<RecommendedShort>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("is_hidden", false) || o.optBoolean("is_deleted", false)) continue
            if (o.optBoolean("is_adv", false)) continue
            val origin = o.optString("origin_type", "").trim().lowercase(Locale.ROOT)
            if (origin != "rshorts") continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val descRaw = o.optString("description", "")
            val title = shortTitle(o.optString("title", ""), descRaw)
            val author = o.optJSONObject("author")
            val authorName = author?.optString("name", "")?.trim().orEmpty()
            val avatar = author?.optString("avatar_url", "")?.trim()?.ifEmpty { null }
            val thumb = o.optString("thumbnail_url", "").trim().ifEmpty {
                o.optString("preview_url", "").trim().ifEmpty {
                    o.optString("picture_url", "").trim().ifEmpty { null }
                }
            }
            val parsedAuthorId = (author?.optLong("id", 0L) ?: 0L).takeIf { it > 0L } ?: authorId
            out.add(
                RecommendedShort(
                    id = id,
                    title = title,
                    description = shortDescription(title, descRaw),
                    thumbnail = thumb,
                    durationSec = favOptInt(o, "duration", 0).coerceAtLeast(0),
                    authorName = authorName.ifEmpty { "RuTube" },
                    authorAvatar = avatar,
                    authorId = parsedAuthorId
                )
            )
        }
        val hasMore = arr.length() > 0 &&
            (root.optBoolean("has_next", false) || root.optString("next", "").trim().isNotEmpty())
        return ShortsFeedPage(out, hasMore)
    }

    private val SHORTS_HASHTAG_RE = Regex("""#[\p{L}\p{N}_]+""")
    private const val POPULAR_TAGS_PAGES = 8
    private const val POPULAR_TAGS_TTL_MS = 10 * 60 * 1000L
    private const val POPULAR_TAGS_MAX = 40
    private val popularTagsLock = Any()
    private var popularTagsCache: List<String> = emptyList()
    private var popularTagsAt = 0L

    private fun extractShortsHashtags(title: String, description: String): List<String> {
        val text = "$title $description"
        if (text.isBlank()) return emptyList()
        val out = ArrayList<String>()
        for (m in SHORTS_HASHTAG_RE.findAll(text)) {
            val n = ShortsFilterStore.normalize(m.value) ?: continue
            if (n !in out) out.add(n)
        }
        return out
    }

    /**
     * Популярные хештеги для сайта выбора фильтра: собираются из первых страниц
     * публичной ленты шортсов RuTube и кешируются на 10 минут.
     */
    fun fetchRutubePopularHashtags(refresh: Boolean = false): List<String> {
        synchronized(popularTagsLock) {
            val now = System.currentTimeMillis()
            if (!refresh && popularTagsCache.isNotEmpty() &&
                now - popularTagsAt < POPULAR_TAGS_TTL_MS
            ) {
                return popularTagsCache
            }
            val counts = HashMap<String, Int>()
            val pool = java.util.concurrent.Executors.newFixedThreadPool(POPULAR_TAGS_PAGES) { r ->
                Thread(r, "kwantix-shorts-tags").apply { isDaemon = true }
            }
            try {
                val futures = (1..POPULAR_TAGS_PAGES).map { page ->
                    pool.submit(java.util.concurrent.Callable {
                        try {
                            val o = JSONObject(
                                httpGetText(
                                    "$RUTUBE/pangolin/api/web/shorts/lenta/?page=$page",
                                    connectTimeoutMs = 5_000,
                                    readTimeoutMs = 8_000
                                )
                            )
                            val arr = o.optJSONArray("results") ?: JSONArray()
                            val tags = ArrayList<String>()
                            for (i in 0 until arr.length()) {
                                val it = arr.optJSONObject(i) ?: continue
                                if (it.optBoolean("is_adv", false)) continue
                                tags.addAll(
                                    extractShortsHashtags(
                                        it.optString("title", ""),
                                        it.optString("description", "")
                                    )
                                )
                            }
                            tags
                        } catch (e: Exception) {
                            null
                        }
                    })
                }
                var okPages = 0
                for (f in futures) {
                    val tags = try {
                        f.get(12, java.util.concurrent.TimeUnit.SECONDS)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    okPages++
                    for (t in tags) counts[t] = (counts[t] ?: 0) + 1
                }
                if (okPages == 0) {
                    if (popularTagsCache.isNotEmpty()) return popularTagsCache
                    throw IOException("Не удалось загрузить популярные хештеги RuTube")
                }
                val sorted = counts.entries
                    .sortedWith(
                        compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }
                    )
                    .map { it.key }
                    .take(POPULAR_TAGS_MAX)
                if (sorted.isNotEmpty()) {
                    popularTagsCache = sorted
                    popularTagsAt = System.currentTimeMillis()
                    return sorted
                }
                if (popularTagsCache.isNotEmpty()) return popularTagsCache
                return emptyList()
            } finally {
                pool.shutdownNow()
            }
        }
    }

    fun fetchAndCacheVideos(context: Context, channel: FavChannel): List<FavVideo>? =
        runCatching {
            fetchVideos(channel).videos.also { FavouriteStore.saveVideos(context, channel.id, it) }
        }.getOrNull()

    private fun collectStreamUrls(node: Any?, out: MutableList<String>, depth: Int = 0) {
        if (depth > 4 || out.size >= 8) return
        when (node) {
            is JSONObject -> {
                val keys = node.keys()
                while (keys.hasNext()) collectStreamUrls(node.opt(keys.next()), out, depth + 1)
            }
            is JSONArray -> {
                for (i in 0 until node.length()) collectStreamUrls(node.opt(i), out, depth + 1)
            }
            is String -> {
                val v = node.trim()
                if (v.startsWith("http") && v.contains(".m3u8", ignoreCase = true)) out.add(v)
            }
        }
    }

    /** Получает подписанный HLS-поток видео (или прямого эфира) через play/options. */
    fun resolveStream(videoId: String): StreamInfo {
        val id = URLEncoder.encode(videoId.trim(), "UTF-8")
        val root = JSONObject(httpGetText("$RUTUBE/api/play/options/$id/?no_404=true"))
        val acl = root.optJSONObject("acl_access")
        if (acl != null && !acl.optBoolean("allowed", true)) {
            val reason = acl.optString("err_text", "").trim()
            throw IOException(reason.ifEmpty { "Видео недоступно на RuTube" })
        }
        val candidates = ArrayList<String>()
        val balancer = root.optJSONObject("video_balancer")
        if (balancer != null) {
            for (key in listOf("m3u8", "default")) {
                val v = balancer.optString(key, "").trim()
                if (v.startsWith("http")) candidates.add(v)
            }
            val keys = balancer.keys()
            while (keys.hasNext()) {
                val v = balancer.optString(keys.next(), "").trim()
                if (v.startsWith("http") && v.contains(".m3u8", ignoreCase = true)) candidates.add(v)
            }
        }
        val live = root.optJSONObject("live_streams")
        if (live != null) {
            val hls = live.optJSONArray("hls")
            if (hls != null) {
                for (i in 0 until hls.length()) {
                    val item = hls.optJSONObject(i) ?: continue
                    val v = item.optString("url", "").trim()
                    if (v.startsWith("http")) candidates.add(v)
                }
            }
            val keys = live.keys()
            while (keys.hasNext()) collectStreamUrls(live.opt(keys.next()), candidates)
        }
        val master = candidates.firstOrNull { it.startsWith("http") }
            ?: throw IOException("RuTube не вернул ссылку на видео")
        // Берём сразу лучший вариант из master-плейлиста, чтобы плеер не мог
        // выбрать низкое качество из-за адаптивного переключения.
        val stream = runCatching { pickBestHlsVariant(master) }.getOrDefault(master)
        val title = root.optString("title", "").trim()
        return StreamInfo(stream, title, "$RUTUBE/video/${videoId.trim()}/")
    }

    /** Выбирает HLS-вариант с максимальным разрешением (и битрейтом при равенстве). */
    private fun pickBestHlsVariant(url: String): String {
        if (!url.contains(".m3u8", ignoreCase = true)) return url
        val text = httpGetText(
            url,
            accept = "*/*",
            maxBytes = 512 * 1024,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 10_000
        )
        if (!text.contains("#EXT-X-STREAM-INF")) return url
        val lines = text.lineSequence().map { it.trim() }.toList()
        val resRe = Regex("RESOLUTION=(\\d+)x(\\d+)")
        val bwRe = Regex("BANDWIDTH=(\\d+)")
        var bestUrl: String? = null
        var bestPixels = -1L
        var bestBandwidth = -1L
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val m = resRe.find(line)
                val pixels = if (m != null) {
                    (m.groupValues[1].toLongOrNull() ?: 0L) * (m.groupValues[2].toLongOrNull() ?: 0L)
                } else {
                    0L
                }
                val bandwidth = bwRe.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                var j = i + 1
                while (j < lines.size && (lines[j].isEmpty() || lines[j].startsWith("#"))) j++
                if (j < lines.size) {
                    val candidate = lines[j]
                    if (candidate.startsWith("http") &&
                        (pixels > bestPixels || (pixels == bestPixels && bandwidth > bestBandwidth))
                    ) {
                        bestPixels = pixels
                        bestBandwidth = bandwidth
                        bestUrl = candidate
                    }
                    i = j + 1
                    continue
                }
            }
            i++
        }
        return bestUrl ?: url
    }
}
