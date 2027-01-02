package ru.kwantix.home

import android.content.Context
import android.net.ConnectivityManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Collections
import java.util.Locale

/**
 * Локальный сайт «Любимое» на порту 8080: отдаёт страницу favourite.html
 * и JSON API для поиска/выбора до 15 каналов RuTube с телефона по QR-коду.
 */
object FavouriteServer {
    private const val JSON_CT = "application/json; charset=utf-8"
    private const val HTML_CT = "text/html; charset=utf-8"
    private const val MAX_BODY = 64 * 1024

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var wantRunning = false
    private var serverSocket: ServerSocket? = null
    private var serverThread: Thread? = null
    private val lock = Any()

    fun start(context: Context) {
        val app = context.applicationContext ?: context
        synchronized(lock) {
            if (wantRunning) return
            wantRunning = true
            lastError = null
            val existing = serverThread
            if (existing != null && existing.isAlive) {
                // Старый поток ещё завершает accept: он сам увидит wantRunning = true и продолжит работу.
                return
            }
            val t = Thread({ runServer(app) }, "kwantix-favourite-server")
            t.isDaemon = true
            serverThread = t
            t.start()
        }
    }

    fun stop() {
        synchronized(lock) {
            wantRunning = false
            try {
                serverSocket?.close()
            } catch (_: Exception) {
            }
            serverSocket = null
        }
        isRunning = false
    }

    private fun runServer(context: Context) {
        try {
            while (wantRunning) {
                var socket: ServerSocket? = null
                try {
                    socket = ServerSocket()
                    socket.reuseAddress = true
                    socket.bind(InetSocketAddress("0.0.0.0", FAVOURITE_PORT))
                    synchronized(lock) {
                        if (!wantRunning) {
                            try {
                                socket.close()
                            } catch (_: Exception) {
                            }
                            return
                        }
                        serverSocket = socket
                    }
                    isRunning = true
                    lastError = null
                    while (wantRunning && !socket.isClosed) {
                        val client = try {
                            socket.accept()
                        } catch (_: Exception) {
                            if (!wantRunning) break
                            continue
                        }
                        val worker = Thread({ handleClient(context, client) }, "kwantix-fav-http")
                        worker.isDaemon = true
                        try {
                            worker.start()
                        } catch (_: Exception) {
                            try {
                                client.close()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (e: Exception) {
                    isRunning = false
                    lastError = if (e is BindException) {
                        "Порт $FAVOURITE_PORT занят другим приложением"
                    } else {
                        e.message ?: "Не удалось запустить сайт (порт $FAVOURITE_PORT)"
                    }
                    if (wantRunning) {
                        try {
                            Thread.sleep(1500L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                } finally {
                    try {
                        socket?.close()
                    } catch (_: Exception) {
                    }
                    synchronized(lock) {
                        if (serverSocket === socket) serverSocket = null
                    }
                }
            }
        } finally {
            isRunning = false
            synchronized(lock) {
                if (serverThread === Thread.currentThread()) serverThread = null
            }
        }
    }

    private fun handleClient(context: Context, socket: Socket) {
        try {
            socket.soTimeout = 8000
            val input = BufferedInputStream(socket.getInputStream())
            val out = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                respond(out, 400, JSON_CT, errorJson("Некорректный запрос"))
                return
            }
            val method = parts[0].uppercase(Locale.ROOT)
            val target = parts[1]
            val headers = HashMap<String, String>()
            var headerCount = 0
            while (headerCount < 100) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] =
                        line.substring(idx + 1).trim()
                }
                headerCount++
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY) ?: 0
            val body = if (method == "POST" && contentLength > 0) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else {
                ""
            }
            val qIdx = target.indexOf('?')
            val path = if (qIdx >= 0) target.substring(0, qIdx) else target
            val query = if (qIdx >= 0) parseQuery(target.substring(qIdx + 1)) else emptyMap()

            when {
                method == "GET" && (path == "/" || path == "/$FAVOURITE_PAGE" || path == "/index.html") -> {
                    val html = context.resources.openRawResource(R.raw.favourite).use { it.readBytes() }
                    respondBytes(out, 200, HTML_CT, html)
                }
                method == "GET" && path == "/api/state" -> {
                    respond(out, 200, JSON_CT, stateJson(context))
                }
                method == "GET" && path == "/api/search" -> {
                    handleSearch(out, query)
                }
                method == "POST" && path == "/api/add" -> {
                    handleAdd(context, out, body)
                }
                method == "POST" && path == "/api/remove" -> {
                    handleRemove(context, out, body)
                }
                method == "GET" && (path == "/shorts" || path == "/$SHORTS_PAGE") -> {
                    val html = context.resources.openRawResource(R.raw.shorts).use { it.readBytes() }
                    respondBytes(out, 200, HTML_CT, html)
                }
                method == "GET" && (path == "/kesha" || path == "/$KESHA_PAGE") -> {
                    val html = context.resources.openRawResource(R.raw.kesha).use { it.readBytes() }
                    respondBytes(out, 200, HTML_CT, html)
                }
                method == "GET" && path == "/api/kesha/state" -> {
                    respond(out, 200, JSON_CT, KeshaStore.stateJson(context))
                }
                method == "POST" && path == "/api/kesha/save" -> {
                    try {
                        respond(out, 200, JSON_CT, KeshaStore.saveFromJson(context, body))
                    } catch (e: Exception) {
                        respond(out, 400, JSON_CT, errorJson(e.message ?: "Не удалось сохранить настройки"))
                    }
                }
                method == "GET" && path == "/api/shorts/state" -> {
                    respond(out, 200, JSON_CT, shortsResultJson(
                        ShortsFilterStore.UpdateResult(
                            ok = true,
                            tags = ShortsFilterStore.load(context)
                        )
                    ))
                }
                method == "GET" && path == "/api/shorts/tags" -> {
                    handleShortsTags(out, query)
                }
                method == "POST" && path == "/api/shorts/add" -> {
                    handleShortsAdd(context, out, body)
                }
                method == "POST" && path == "/api/shorts/remove" -> {
                    handleShortsRemove(context, out, body)
                }
                method == "POST" && path == "/api/shorts/clear" -> {
                    val res = ShortsFilterStore.clear(context)
                    respond(out, 200, JSON_CT, shortsResultJson(res))
                }
                path == "/favicon.ico" -> {
                    respondBytes(out, 204, "image/x-icon", ByteArray(0))
                }
                else -> {
                    respond(out, 404, JSON_CT, errorJson("Не найдено"))
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun handleSearch(out: OutputStream, query: Map<String, String>) {
        val q = query["q"].orEmpty().trim()
        if (q.isEmpty()) {
            respond(out, 400, JSON_CT, errorJson("Введите ник или ссылку RuTube"))
            return
        }
        val page = query["page"]?.toIntOrNull()?.coerceIn(1, 50) ?: 1
        try {
            val res = FavouriteRepository.searchOrResolve(q, page)
            val arr = JSONArray()
            for (c in res.results) arr.put(channelJson(c))
            val obj = JSONObject()
                .put("results", arr)
                .put("hasNext", res.hasNext)
                .put("resolved", res.resolved)
                .put("page", page)
            respond(out, 200, JSON_CT, obj.toString())
        } catch (e: Exception) {
            val status = if (e is IllegalArgumentException) 400 else 502
            respond(out, status, JSON_CT, errorJson(favouriteErrorMessage(e)))
        }
    }

    private fun handleAdd(context: Context, out: OutputStream, body: String) {
        val o = try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
        if (o == null) {
            respond(out, 400, JSON_CT, errorJson("Некорректные данные канала"))
            return
        }
        val id = favOptLong(o, "id", 0L)
        val name = o.optString("name", "").trim()
        if (id <= 0L || name.isEmpty()) {
            respond(out, 400, JSON_CT, errorJson("Некорректные данные канала"))
            return
        }
        val avatar = sanitizeHttpUrl(o.optString("avatar", ""))
        val api = o.optString("api", "").trim().takeIf { it.startsWith("https://rutube.ru/api/") }
        val channel = FavChannel(
            id = id,
            name = name.take(120),
            avatar = avatar,
            videoCount = favOptInt(o, "videoCount", 0).coerceAtLeast(0),
            subscribers = favOptInt(o, "subscribers", 0).coerceAtLeast(0),
            description = o.optString("description", "").take(400),
            api = api
        )
        val res = FavouriteStore.addChannel(context, channel)
        if (!res.ok) {
            respond(out, 409, JSON_CT, errorJson(res.error ?: "Не удалось добавить канал"))
            return
        }
        if (res.added) {
            val app = context.applicationContext ?: context
            val prefetch = Thread({
                runCatching { FavouriteRepository.fetchAndCacheVideos(app, channel) }
            }, "kwantix-fav-prefetch")
            prefetch.isDaemon = true
            try {
                prefetch.start()
            } catch (_: Exception) {
            }
        }
        respond(out, 200, JSON_CT, stateJson(context, res.channels, ok = true))
    }

    private fun handleRemove(context: Context, out: OutputStream, body: String) {
        val o = try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
        val id = if (o != null) favOptLong(o, "id", 0L) else 0L
        if (id <= 0L) {
            respond(out, 400, JSON_CT, errorJson("Некорректный канал"))
            return
        }
        val remaining = FavouriteStore.removeChannel(context, id)
        respond(out, 200, JSON_CT, stateJson(context, remaining, ok = true))
    }

    private fun shortsResultJson(res: ShortsFilterStore.UpdateResult): String {
        val arr = JSONArray()
        for (t in res.tags) arr.put(t)
        val o = JSONObject()
            .put("hashtags", arr)
            .put("max", SHORTS_MAX_HASHTAGS)
            .put("ok", res.ok)
            .put("added", res.added)
        if (res.error != null) o.put("error", res.error)
        return o.toString()
    }

    private fun parseShortsTags(o: JSONObject): List<String> {
        val tokens = ArrayList<String>()
        val single = o.optString("hashtag", "").trim()
        if (single.isNotEmpty()) tokens.addAll(ShortsFilterStore.splitInput(single))
        when (val h = o.opt("hashtags")) {
            is JSONArray -> {
                for (i in 0 until h.length()) {
                    val s = h.optString(i, "")
                    if (s.isNotBlank()) tokens.addAll(ShortsFilterStore.splitInput(s))
                }
            }
            is String -> if (h.isNotBlank()) tokens.addAll(ShortsFilterStore.splitInput(h))
            else -> Unit
        }
        return tokens
    }

    private fun handleShortsTags(out: OutputStream, query: Map<String, String>) {
        val refresh = query["refresh"] == "1" || query["refresh"] == "true"
        try {
            val tags = FavouriteRepository.fetchRutubePopularHashtags(refresh)
            val arr = JSONArray()
            for (t in tags) arr.put(t)
            respond(out, 200, JSON_CT, JSONObject().put("tags", arr).toString())
        } catch (e: Exception) {
            respond(out, 502, JSON_CT, errorJson(favouriteErrorMessage(e)))
        }
    }

    private fun handleShortsAdd(context: Context, out: OutputStream, body: String) {
        val o = try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
        if (o == null) {
            respond(out, 400, JSON_CT, errorJson("Некорректные данные хештега"))
            return
        }
        val tokens = parseShortsTags(o)
        if (tokens.isEmpty()) {
            val res = ShortsFilterStore.UpdateResult(
                ok = false,
                error = "Введите хештег",
                tags = ShortsFilterStore.load(context),
                added = 0
            )
            respond(out, 400, JSON_CT, shortsResultJson(res))
            return
        }
        val res = ShortsFilterStore.addAll(context, tokens)
        respond(out, 200, JSON_CT, shortsResultJson(res))
    }

    private fun handleShortsRemove(context: Context, out: OutputStream, body: String) {
        val o = try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
        val tokens = if (o != null) parseShortsTags(o) else emptyList()
        if (tokens.isEmpty()) {
            val res = ShortsFilterStore.UpdateResult(
                ok = false,
                error = "Не указан хештег",
                tags = ShortsFilterStore.load(context),
                added = 0
            )
            respond(out, 400, JSON_CT, shortsResultJson(res))
            return
        }
        var removed = 0
        var lastError: String? = null
        for (t in tokens) {
            val r = ShortsFilterStore.remove(context, t)
            if (r.ok) removed++ else lastError = r.error
        }
        val tags = ShortsFilterStore.load(context)
        val ok = removed > 0
        val res = ShortsFilterStore.UpdateResult(
            ok = ok,
            error = if (ok) null else (lastError ?: "Хештег не найден"),
            tags = tags,
            added = 0
        )
        respond(out, 200, JSON_CT, shortsResultJson(res))
    }

    private fun sanitizeHttpUrl(raw: String): String? {
        val v = raw.trim()
        return if (v.startsWith("https://") || v.startsWith("http://")) v.take(500) else null
    }

    private fun channelJson(c: FavChannel): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("name", c.name)
        put("avatar", c.avatar ?: "")
        put("videoCount", c.videoCount)
        put("subscribers", c.subscribers)
        put("description", c.description)
        put("api", c.api ?: "")
    }

    private fun stateJson(
        context: Context,
        channels: List<FavChannel> = FavouriteStore.loadChannels(context),
        ok: Boolean = false
    ): String {
        val arr = JSONArray()
        for (c in channels) arr.put(channelJson(c))
        val o = JSONObject()
            .put("channels", arr)
            .put("max", FAVOURITE_MAX_CHANNELS)
        if (ok) o.put("ok", true)
        return o.toString()
    }

    private fun errorJson(message: String): String =
        JSONObject().put("error", message).toString()

    private fun parseQuery(raw: String): Map<String, String> {
        val out = HashMap<String, String>()
        if (raw.isEmpty()) return out
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            try {
                out[URLDecoder.decode(key, "UTF-8")] = URLDecoder.decode(value, "UTF-8")
            } catch (_: Exception) {
                out[key] = value
            }
        }
        return out
    }

    private fun readLine(input: InputStream): String? {
        val out = StringBuilder()
        var any = false
        while (true) {
            val b = try {
                input.read()
            } catch (_: Exception) {
                return null
            }
            if (b < 0) return if (any) out.toString() else null
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (out.length < 8192) out.append(b.toChar())
            }
        }
        return out.toString()
    }

    private fun respond(out: OutputStream, code: Int, contentType: String, body: String) {
        respondBytes(out, code, contentType, body.toByteArray(Charsets.UTF_8))
    }

    private fun respondBytes(out: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            409 -> "Conflict"
            500 -> "Internal Server Error"
            502 -> "Bad Gateway"
            else -> "OK"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        if (code != 204) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
            sb.append("Content-Length: ").append(body.size).append("\r\n")
        }
        sb.append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
        sb.append("Pragma: no-cache\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (code != 204 && body.isNotEmpty()) out.write(body)
        out.flush()
    }
}

/** Локальный IPv4 телевизора в домашней сети (для ссылки и QR-кода). */
fun favouriteLocalIp(context: Context): String? {
    val candidates = ArrayList<Pair<String, String>>()
    fun addCandidate(iface: String, ip: String) {
        if (ip.isNotBlank() && candidates.none { it.second == ip }) {
            candidates.add(iface to ip)
        }
    }
    try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val lp = if (cm != null && network != null) cm.getLinkProperties(network) else null
        lp?.linkAddresses?.forEach { link ->
            val addr = link.address
            if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                addCandidate(lp.interfaceName ?: "", addr.hostAddress ?: "")
            }
        }
    } catch (_: Throwable) {
    }
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        if (interfaces != null) {
            for (nif in Collections.list(interfaces)) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        addCandidate(nif.name ?: "", addr.hostAddress ?: "")
                    }
                }
            }
        }
    } catch (_: Throwable) {
    }
    fun score(pair: Pair<String, String>): Int {
        val name = pair.first.lowercase(Locale.ROOT)
        return when {
            name.startsWith("wlan") -> 0
            name.startsWith("eth") -> 1
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") -> 2
            else -> 3
        }
    }
    return candidates.sortedBy { score(it) }.firstOrNull()?.second
}
