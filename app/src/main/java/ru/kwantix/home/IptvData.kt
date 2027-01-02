package ru.kwantix.home

import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Каналы и телепрограмма, загруженные самим лаунчером: разбор M3U и XMLTV (в т.ч. .gz).
 * Работает полностью внутри лаунчера, без отдельных IPTV-приложений.
 */
data class IptvChannel(
    val name: String,
    val group: String = "",
    val url: String,
    val tvgId: String? = null,
    val logo: String? = null,
    val fallbackLogo: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val headers: Map<String, String> = emptyMap()
)

data class IptvProgram(
    val start: Long,
    val stop: Long,
    val title: String,
    val rating: String? = null,
    val desc: String? = null
)

data class IptvPlaylistResult(val channels: List<IptvChannel>, val epgUrl: String?)

class IptvEpg(
    val programs: Map<String, List<IptvProgram>> = emptyMap(),
    val icons: Map<String, String> = emptyMap()
) {
    fun now(url: String, t: Long): IptvProgram? =
        programs[url]?.firstOrNull { t >= it.start && t < it.stop }

    fun upcoming(url: String, t: Long): List<IptvProgram> =
        programs[url]?.filter { it.stop > t }.orEmpty()
}

/** Уникальный ключ канала для расписаний и иконок: один URL могут делить разные каналы. */
fun iptvChannelKey(url: String, name: String): String =
    url.trim() + "\u0000" + name.trim().lowercase(Locale.ROOT)

// Метки качества, стран, регионов и сдвига времени, которые добавляют к названию канала.
private val EPG_BRACKET = Regex("\\[([^\\]]*)\\]")
private val EPG_PAREN = Regex("\\(([^)]*)\\)")
private val EPG_BRACE = Regex("\\{[^}]*\\}")
private val EPG_SHIFT_PAREN = Regex("\\(\\s*([+-])\\s*(\\d{1,2})\\s*\\)")
private val EPG_SHIFT_STAND = Regex("(^|\\s)([+-])\\s*(\\d{1,2})(?=\\s|$)")
private val EPG_QUALITY = Regex(
    "(?iu)(?<![\\p{L}\\p{N}])(uhd|fhd|full\\s*hd|fullhd|hd|sd|hevc|h\\.?264|h\\.?265|x264|x265|4k|8k|1080[pi]?|720[pi]?|576[pi]?|480[pi]?)(?![\\p{L}\\p{N}])"
)
private val EPG_COUNTRY = Regex("^[A-Za-z]{2,3}$")
private val EPG_DIGITS_PLUS = Regex("\\d+\\+?")
private val EPG_IGNORE_REGIONS = setOf("триколор", "орион", "заглушка", "тест")

// Частые варианты названий одного канала в плейлистах и XMLTV.
private val EPG_CANONICAL = mapOf(
    "россияртр" to "россия1",
    "россия1" to "россия1",
    "россиятв" to "россия1",
    "твц" to "твцентр",
    "твцентр" to "твцентр",
    "россияк" to "россиякультура",
    "россиякультура" to "россиякультура",
    "культура" to "россиякультура",
    "каналdisney" to "disney",
    "каналдисней" to "disney",
    "дисней" to "disney"
)

private fun canonicalEpg(value: String): String = EPG_CANONICAL[value] ?: value

/** Нормализация названия: регистр, ё→е, латинская x→кириллическая х, только буквы/цифры/+. */
private fun epgNormKey(s: String): String {
    val lower = s.lowercase(Locale.ROOT).replace('ё', 'е').replace('x', 'х')
    val sb = StringBuilder(lower.length)
    for (ch in lower) {
        if (ch.isLetterOrDigit() || ch == '+') sb.append(ch)
    }
    return sb.toString()
}

private data class EpgNameInfo(
    val raw: String,
    val countries: Set<String>,
    val shift: Int,
    val regions: Set<String>,
    val qualities: Set<String>,
    val core: String,
    val rawKey: String
)

private fun parseEpgName(raw: String): EpgNameInfo {
    val s0 = raw.trim()
    val countries = LinkedHashSet<String>()
    for (m in EPG_BRACKET.findAll(s0)) {
        val x = m.groupValues[1].trim()
        if (EPG_COUNTRY.matches(x)) countries.add(x.uppercase(Locale.ROOT))
    }
    var s = s0
    var shift = 0
    val pm = EPG_SHIFT_PAREN.find(s)
    if (pm != null) {
        val n = pm.groupValues[2].toIntOrNull() ?: 0
        shift = if (pm.groupValues[1] == "-") -n else n
        s = s.substring(0, pm.range.first) + " " + s.substring(pm.range.last + 1)
    } else {
        val sm = EPG_SHIFT_STAND.find(s)
        if (sm != null) {
            val n = sm.groupValues[3].toIntOrNull() ?: 0
            shift = if (sm.groupValues[2] == "-") -n else n
            val signStart = sm.groups[2]!!.range.first
            val signEnd = sm.groups[3]!!.range.last + 1
            s = s.substring(0, signStart) + s.substring(signEnd)
        }
    }
    val regions = LinkedHashSet<String>()
    for (m in EPG_PAREN.findAll(s)) {
        val x = m.groupValues[1].trim()
        if (x.isEmpty()) continue
        if (EPG_QUALITY.matches(x) || EPG_DIGITS_PLUS.matches(x)) continue
        for (part in x.split(',', '/')) {
            val key = epgNormKey(part)
            if (key.isNotEmpty() && key !in EPG_IGNORE_REGIONS) regions.add(key)
        }
    }
    val qualities = LinkedHashSet<String>()
    for (m in EPG_QUALITY.findAll(s)) {
        qualities.add(m.groupValues[1].lowercase(Locale.ROOT).replace(" ", ""))
    }
    var coreText = EPG_BRACKET.replace(s, " ")
    coreText = EPG_PAREN.replace(coreText, " ")
    coreText = EPG_BRACE.replace(coreText, " ")
    coreText = EPG_QUALITY.replace(coreText, " ")
    return EpgNameInfo(
        raw = raw,
        countries = countries,
        shift = shift,
        regions = regions,
        qualities = qualities,
        core = epgNormKey(coreText),
        rawKey = epgNormKey(s0)
    )
}

private fun epgBaseTv(key: String): String {
    if (key.length >= 5 && (key.endsWith("тв") || key.endsWith("tv"))) return key.dropLast(2)
    return key
}

private fun epgKeys(info: EpgNameInfo): Set<String> {
    val core = info.core
    if (core.isEmpty()) return emptySet()
    val out = LinkedHashSet<String>()
    out.add(core)
    out.add(canonicalEpg(core))
    val base = epgBaseTv(core)
    out.add(base)
    out.add(canonicalEpg(base))
    if (info.regions.isNotEmpty()) {
        val cc = info.regions.sorted().joinToString("")
        out.add(core + cc)
        out.add(canonicalEpg(core + cc))
        out.add(epgBaseTv(core) + cc)
    }
    out.remove("")
    return out
}

private fun epgScore(p: EpgNameInfo, e: EpgNameInfo, isId: Boolean): Int? {
    if (p.shift != e.shift) return null
    if (p.core.isEmpty() || e.core.isEmpty()) return null
    var score = 0
    if (p.countries.isNotEmpty()) {
        if (p.countries.none { it in e.countries }) return null
        score += 50
    } else if (e.countries.isNotEmpty()) {
        return null
    }
    val pr = p.regions
    val er = e.regions
    val pcomb = p.core + pr.sorted().joinToString("")
    val ecomb = e.core + er.sorted().joinToString("")
    if (pr.isNotEmpty()) {
        if (er.isNotEmpty()) {
            val overlap = pr.any { it in er }
            if (!overlap && pcomb != ecomb) return null
            if (overlap) score += 25
        } else {
            score -= 30
        }
    } else if (er.isNotEmpty()) {
        score -= 15
    }
    val pc = p.core
    val ec = e.core
    when {
        pc == ec -> score += 1000
        pcomb == ecomb -> score += 920
        canonicalEpg(pcomb) == canonicalEpg(ecomb) -> score += 880
        canonicalEpg(pc) == canonicalEpg(ec) -> score += 800
        epgBaseTv(pc) == epgBaseTv(ec) -> score += 500
        canonicalEpg(epgBaseTv(pc)) == canonicalEpg(epgBaseTv(ec)) -> score += 420
        else -> return null
    }
    if (p.qualities.any { it in e.qualities }) score += 5
    if (p.rawKey == e.rawKey) score += 20
    if (isId) score -= 40
    return score
}

private val doubleQuoteAttr = Regex("""([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"""")
private val singleQuoteAttr = Regex("""([A-Za-z0-9_-]+)\s*=\s*'([^']*)'""")
private val epgAttr = Regex("""([A-Za-z0-9_-]+)\s*=\s*["']([^"']*)["']""")

private fun isPlayableUrl(url: String): Boolean {
    val lower = url.lowercase(Locale.ROOT)
    return lower.startsWith("http://") || lower.startsWith("https://") ||
        lower.startsWith("rtmp://") || lower.startsWith("rtsp://") ||
        lower.startsWith("udp://") || lower.startsWith("rtp://")
}

/** Разбор EXTINF: запятая внутри кавычек не считается разделителем названия. */
private fun parseExtInf(line: String): Pair<String, Map<String, String>> {
    val body = line.substringAfter(":", "")
    var inQuotes = false
    var commaPos = -1
    for (i in body.indices) {
        val c = body[i]
        if (c == '"') {
            inQuotes = !inQuotes
        } else if (c == ',' && !inQuotes) {
            commaPos = i
            break
        }
    }
    if (commaPos < 0) {
        // Строка с незакрытыми/лишними кавычками: отделяем название по последней запятой.
        commaPos = body.lastIndexOf(',')
    }
    val attrsPart: String
    val title: String
    if (commaPos >= 0) {
        attrsPart = body.substring(0, commaPos)
        title = body.substring(commaPos + 1).trim()
    } else {
        attrsPart = body
        title = ""
    }
    val attrs = HashMap<String, String>()
    doubleQuoteAttr.findAll(attrsPart).forEach { m ->
        attrs[m.groupValues[1].lowercase(Locale.ROOT)] = m.groupValues[2].trim()
    }
    if (attrs.isEmpty()) {
        singleQuoteAttr.findAll(attrsPart).forEach { m ->
            attrs[m.groupValues[1].lowercase(Locale.ROOT)] = m.groupValues[2].trim()
        }
    }
    return title to attrs
}

private fun decodeHeaderValue(value: String): String {
    val raw = value.trim()
    if (raw.indexOf('%') < 0 && raw.indexOf('+') < 0) return raw
    return try {
        // '+' в заголовках (например, в Cookie/токенах) — это плюс, а не пробел.
        java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        raw
    }
}

private fun canonicalHeaderName(name: String): String = when (name.trim().lowercase(Locale.ROOT)) {
    "user-agent", "user_agent", "useragent" -> "User-Agent"
    "referer", "referrer" -> "Referer"
    "origin" -> "Origin"
    "cookie" -> "Cookie"
    "authorization" -> "Authorization"
    "accept" -> "Accept"
    "accept-language" -> "Accept-Language"
    "x-forwarded-for" -> "X-Forwarded-For"
    else -> name.trim()
}

private fun putHeader(map: MutableMap<String, String>, name: String, value: String?) {
    val cleanName = canonicalHeaderName(name)
    val cleanValue = value?.trim().orEmpty()
    if (cleanName.isEmpty() || cleanValue.isEmpty()) return
    val existing = map.keys.firstOrNull { it.equals(cleanName, ignoreCase = true) }
    if (existing != null) map.remove(existing)
    map[cleanName] = cleanValue
}

private fun applyHeaderPairs(pairs: String, target: MutableMap<String, String>, raw: Boolean = false) {
    pairs.split("&").forEach { pair ->
        if (pair.isBlank()) return@forEach
        val key = pair.substringBefore("=", "").trim()
        val value = pair.substringAfter("=", "").trim()
        if (key.isNotEmpty() && value.isNotEmpty()) {
            val k = if (raw) decodeHeaderValue(key) else key
            val v = if (raw) decodeHeaderValue(value) else value
            putHeader(target, k, v)
        }
    }
}

fun parseM3u(text: String, baseUrl: String? = null): IptvPlaylistResult {
    var epg: String? = null
    val out = mutableListOf<IptvChannel>()
    var pendingName: String? = null
    var pendingAttrs: Map<String, String> = emptyMap()
    var pendingUserAgent: String? = null
    var pendingReferer: String? = null
    var pendingHeaders: Map<String, String> = emptyMap()
    var pendingGroup: String? = null
    var hasPendingMeta = false

    for (raw in text.removePrefix("\uFEFF").lineSequence()) {
        val l = raw.trim()
        if (l.isEmpty()) continue
        when {
            l.startsWith("#EXTM3U", ignoreCase = true) -> {
                val attrs = epgAttr.findAll(l).associate {
                    it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2].trim()
                }
                val rawEpg = attrs["url-tvg"]?.takeIf { it.isNotBlank() }
                    ?: attrs["x-tvg-url"]?.takeIf { it.isNotBlank() }
                    ?: attrs["tvg-url"]?.takeIf { it.isNotBlank() }
                if (!rawEpg.isNullOrBlank()) {
                    val candidates = splitEpgUrls(rawEpg)
                        .map { if (baseUrl != null) resolveUrl(baseUrl, it) else it }
                        .filter { it.isNotBlank() }
                    // Повторный #EXTM3U без url-tvg не должен стирать ссылку на телепрограмму.
                    if (candidates.isNotEmpty()) epg = candidates.joinToString(",")
                }
            }
            l.startsWith("#EXTINF", ignoreCase = true) || l.startsWith("#ECYINF", ignoreCase = true) -> {
                val (name, attrs) = parseExtInf(l)
                pendingName = name.ifBlank { attrs["tvg-name"].orEmpty() }
                pendingAttrs = attrs
                hasPendingMeta = true
            }
            l.startsWith("#EXTGRP:", ignoreCase = true) -> {
                pendingGroup = l.substringAfter(":").trim().ifEmpty { null }
                hasPendingMeta = true
            }
            l.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                val opt = l.substringAfter(":").trim()
                val key = opt.substringBefore("=", "").trim().lowercase(Locale.ROOT)
                val value = decodeHeaderValue(opt.substringAfter("=", "").trim())
                if (value.isNotEmpty()) {
                    when (key) {
                        "http-user-agent" -> {
                            pendingUserAgent = value
                            pendingHeaders = LinkedHashMap(pendingHeaders).also { putHeader(it, "User-Agent", value) }
                        }
                        "http-referrer", "http-referer" -> {
                            pendingReferer = value
                            pendingHeaders = LinkedHashMap(pendingHeaders).also { putHeader(it, "Referer", value) }
                        }
                        "http-origin" -> {
                            pendingHeaders = LinkedHashMap(pendingHeaders).also { putHeader(it, "Origin", value) }
                        }
                        "http-cookie" -> {
                            pendingHeaders = LinkedHashMap(pendingHeaders).also { putHeader(it, "Cookie", value) }
                        }
                    }
                }
            }
            l.startsWith("#EXTHTTP:", ignoreCase = true) -> {
                val json = l.substringAfter(":").trim()
                try {
                    val obj = JSONObject(json)
                    val headers = LinkedHashMap(pendingHeaders)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k, "").trim()
                        if (k.isNotBlank() && v.isNotEmpty()) {
                            val canon = canonicalHeaderName(k)
                            putHeader(headers, canon, v)
                            if (canon.equals("User-Agent", ignoreCase = true)) pendingUserAgent = v
                            if (canon.equals("Referer", ignoreCase = true)) pendingReferer = v
                        }
                    }
                    pendingHeaders = headers
                } catch (_: Exception) {
                }
            }
            l.startsWith("#KODIPROP:", ignoreCase = true) -> {
                val opt = l.substringAfter(":").trim()
                val eq = opt.indexOf('=')
                if (eq > 0) {
                    val key = opt.substring(0, eq).trim().lowercase(Locale.ROOT)
                    val rawValue = opt.substring(eq + 1).trim()
                    when {
                        key == "inputstream.adaptive.stream_headers" -> {
                            val headers = LinkedHashMap(pendingHeaders)
                            applyHeaderPairs(rawValue, headers, raw = true)
                            headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                                ?.value?.let { pendingUserAgent = it }
                            headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                                ?.value?.let { pendingReferer = it }
                            pendingHeaders = headers
                        }
                        key == "inputstream.adaptive.manifest_type" -> {
                            // Тип манифеста (hls/dash) определяется автоматически при воспроизведении.
                        }
                    }
                }
            }
            l.startsWith("#") -> {
                // Комментарии и неизвестные директивы.
            }
            else -> {
                var rawUrl = l
                val pipeHeaders = LinkedHashMap<String, String>()
                val pipeIdx = rawUrl.indexOf('|')
                if (pipeIdx > 0) {
                    val suffix = rawUrl.substring(pipeIdx + 1)
                    rawUrl = rawUrl.substring(0, pipeIdx).trim()
                    // Kodi-подобные опции после URL: |User-Agent=...&Referer=...
                    applyHeaderPairs(suffix, pipeHeaders, raw = true)
                }
                if (isPlayableUrl(rawUrl) || hasPendingMeta) {
                    val attrs = pendingAttrs
                    val name = pendingName?.takeIf { it.isNotBlank() }
                        ?: attrs["tvg-name"]?.takeIf { it.isNotBlank() }
                        ?: "Канал ${out.size + 1}"
                    val group = attrs["group-title"]?.takeIf { it.isNotBlank() }
                        ?: pendingGroup
                        ?: ""
                    val logo = (attrs["tvg-logo"] ?: attrs["logo"])?.trim()?.takeIf { it.isNotEmpty() }
                    val headers = LinkedHashMap<String, String>()
                    pendingHeaders.forEach { (k, v) -> putHeader(headers, k, v) }
                    pipeHeaders.forEach { (k, v) -> putHeader(headers, k, v) }
                    val headerUa = headers.entries
                        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                    val headerRef = headers.entries
                        .firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
                    val ua = pipeHeaders.entries
                        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                        ?: pendingUserAgent?.takeIf { it.isNotBlank() }
                        ?: headerUa?.takeIf { it.isNotBlank() }
                    val ref = pipeHeaders.entries
                        .firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
                        ?: pendingReferer?.takeIf { it.isNotBlank() }
                        ?: headerRef?.takeIf { it.isNotBlank() }
                    out += IptvChannel(
                        name = name.trim(),
                        group = group.trim(),
                        url = rawUrl,
                        tvgId = attrs["tvg-id"]?.trim()?.takeIf { it.isNotEmpty() },
                        logo = logo,
                        fallbackLogo = null,
                        userAgent = ua?.takeIf { it.isNotBlank() },
                        referer = ref?.takeIf { it.isNotBlank() },
                        headers = headers
                    )
                }
                pendingName = null
                pendingAttrs = emptyMap()
                pendingUserAgent = null
                pendingReferer = null
                pendingHeaders = emptyMap()
                pendingGroup = null
                hasPendingMeta = false
            }
        }
    }
    return IptvPlaylistResult(out, epg)
}

private class Counting(inp: InputStream, val onBytes: (Long) -> Unit) : FilterInputStream(inp) {
    var n = 0L
    override fun read(): Int {
        val r = super.read()
        if (r >= 0) {
            n++
            onBytes(n)
        }
        return r
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val r = super.read(b, off, len)
        if (r > 0) {
            n += r
            onBytes(n)
        }
        return r
    }
}

/** Ссылки на телепрограмму: запятые и переносы не должны разрывать URL с query-параметрами. */
fun splitEpgUrls(raw: String): List<String> {
    val out = ArrayList<String>()
    for (line in raw.split('\n', '\r')) {
        val s = line.trim()
        if (s.isEmpty()) continue
        var start = 0
        var i = 0
        while (i < s.length) {
            if (s[i] == ',') {
                var j = i + 1
                while (j < s.length && s[j].isWhitespace()) j++
                val rest = s.substring(j)
                if (rest.startsWith("http://", ignoreCase = true) ||
                    rest.startsWith("https://", ignoreCase = true)
                ) {
                    val part = s.substring(start, i).trim()
                    if (part.isNotEmpty()) out.add(part)
                    start = j
                    i = j
                    continue
                }
            }
            i++
        }
        val tail = s.substring(start).trim()
        if (tail.isNotEmpty()) out.add(tail)
    }
    return out.distinct()
}

/** Зеркало EPGX: тот же файл epg.xml.gz, но с рабочего для части сетей адреса. */
private const val EPGX_MIRROR_BASE = "https://iptvx.one"

/**
 * Адреса для загрузки телепрограммы: для ссылок epgx.net первым идёт зеркало iptvx.one
 * (epgx.net отдаёт тот же файл, но на некоторых провайдерах загрузка обрывается),
 * затем исходная ссылка как запасной вариант.
 */
fun epgUrlCandidates(raw: String): List<String> {
    val url = raw.trim()
    if (url.isEmpty()) return emptyList()
    val out = ArrayList<String>(2)
    val parsed = try {
        URL(url)
    } catch (_: Exception) {
        null
    }
    val host = parsed?.host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
    if (parsed != null && (host == "epgx.net" || host.endsWith(".epgx.net"))) {
        val path = parsed.path.orEmpty()
        val mirrorPath = when {
            path.isEmpty() || path == "/" -> "/epg/epg.xml.gz"
            path.equals("/epg.xml.gz", ignoreCase = true) -> "/epg/epg.xml.gz"
            path.startsWith("/epg/") -> path
            else -> "/epg$path"
        }
        val query = parsed.query?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
        out.add(EPGX_MIRROR_BASE + mirrorPath + query)
    }
    if (out.none { it == url }) out.add(url)
    return out
}

internal const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 13; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

/** HTTP-соединение для плейлиста и EPG: ручные редиректы (включая http↔https) и повторы при сбоях. */
fun iptvHttpGet(url: String, userAgent: String = BROWSER_USER_AGENT): HttpURLConnection {
    var lastError: IOException? = null
    for (attempt in 0 until 2) {
        try {
            return openIptvHttpGet(url, userAgent)
        } catch (e: IOException) {
            lastError = e
            if (attempt == 0 && e !is java.net.UnknownHostException) {
                try {
                    Thread.sleep(500L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
                continue
            }
            throw e
        }
    }
    throw lastError ?: IOException("Не удалось подключиться к серверу")
}

private fun openIptvHttpGet(url: String, userAgent: String): HttpURLConnection {
    var current = url.trim()
    var redirects = 0
    while (true) {
        val parsed = try {
            URL(current)
        } catch (_: Exception) {
            throw IOException("Некорректная ссылка")
        }
        val proto = parsed.protocol.lowercase(Locale.ROOT)
        if (proto != "http" && proto != "https") throw IOException("Неподдерживаемая ссылка")
        val c = try {
            parsed.openConnection() as? HttpURLConnection
        } catch (_: Exception) {
            null
        } ?: throw IOException("Неподдерживаемая ссылка")
        c.connectTimeout = 18_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Accept", "*/*")
        c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
        val code = try {
            c.responseCode
        } catch (e: IOException) {
            try {
                c.disconnect()
            } catch (_: Exception) {
            }
            throw e
        }
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
            val location = c.getHeaderField("Location")?.trim().orEmpty()
            try {
                c.disconnect()
            } catch (_: Exception) {
            }
            if (location.isEmpty()) throw IOException("Сервер вернул HTTP $code без адреса перенаправления")
            redirects++
            if (redirects > 6) throw IOException("Слишком много перенаправлений")
            current = try {
                URL(parsed, location).toString()
            } catch (_: Exception) {
                throw IOException("Некорректное перенаправление")
            }
            continue
        }
        return c
    }
}

private const val MAX_PLAYLIST_BYTES = 32 * 1024 * 1024
private const val MAX_DECOMPRESSED_BYTES = 64 * 1024 * 1024
private const val MAX_EPG_DESC = 400
private const val MAX_EPG_PER_CHANNEL = 300

/** Текст из байтов: gzip, BOM (UTF-8/UTF-16), UTF-8 с откатом на windows-1251. */
fun decodeIptvText(bytes: ByteArray): String {
    if (bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == 0x1F &&
        (bytes[1].toInt() and 0xFF) == 0x8B
    ) {
        try {
            val out = ByteArrayOutputStream()
            GZIPInputStream(bytes.inputStream()).use { gz ->
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val n = gz.read(buffer)
                    if (n == -1) break
                    total += n
                    if (total > MAX_DECOMPRESSED_BYTES) break
                    out.write(buffer, 0, n)
                }
            }
            if (out.size() > 0) return decodeIptvText(out.toByteArray())
        } catch (_: Exception) {
            // Не gzip или повреждённый поток — пробуем разобрать исходные байты.
        }
    }
    if (bytes.size >= 3 &&
        (bytes[0].toInt() and 0xFF) == 0xEF &&
        (bytes[1].toInt() and 0xFF) == 0xBB &&
        (bytes[2].toInt() and 0xFF) == 0xBF
    ) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == 0xFF &&
        (bytes[1].toInt() and 0xFF) == 0xFE
    ) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    if (bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == 0xFE &&
        (bytes[1].toInt() and 0xFF) == 0xFF
    ) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    return try {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) {
        try {
            String(bytes, Charset.forName("windows-1251"))
        } catch (_: Exception) {
            String(bytes, Charsets.UTF_8)
        }
    }
}

fun downloadIptvText(url: String): String {
    val c = iptvHttpGet(url)
    try {
        val code = c.responseCode
        if (code !in 200..299) throw IOException("Сервер вернул HTTP $code")
        val out = ByteArrayOutputStream()
        c.inputStream.use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                if (out.size().toLong() + n > MAX_PLAYLIST_BYTES) throw IOException("Файл слишком большой")
                out.write(buf, 0, n)
            }
        }
        return decodeIptvText(out.toByteArray())
    } finally {
        try {
            c.disconnect()
        } catch (_: Exception) {
        }
    }
}

private val TIME_PATTERNS = listOf(
    "yyyyMMddHHmmss Z",
    "yyyyMMddHHmmss ZZZ",
    "yyyyMMddHHmmss XXX",
    "yyyyMMddHHmmssZ",
    "yyyyMMddHHmmssXX",
    "yyyyMMddHHmm Z",
    "yyyyMMddHHmm ZZZ",
    "yyyyMMddHHmm XXX",
    "yyyyMMddHHmmXX",
    "yyyyMMddHHmmss",
    "yyyyMMddHHmm"
)

private fun parseTime(s: String?): Long? {
    if (s.isNullOrBlank()) return null
    val value = s.trim()
    for (pattern in TIME_PATTERNS) {
        try {
            val format = SimpleDateFormat(pattern, Locale.US)
            format.isLenient = false
            if (!pattern.contains("Z") && !pattern.contains("X")) {
                format.timeZone = TimeZone.getDefault()
            }
            val date = format.parse(value)
            if (date != null) return date.time
        } catch (_: Exception) {
            // Пробуем следующий формат.
        }
    }
    return null
}

private fun unescapeXml(s: String): String {
    if (s.indexOf('&') < 0) return s
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '&') {
            val semi = s.indexOf(';', i + 1)
            if (semi in (i + 2)..(i + 12)) {
                val ent = s.substring(i + 1, semi)
                val rep: String? = when (ent) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    else -> {
                        val code: Int? = if (ent.startsWith("#x") || ent.startsWith("#X")) {
                            ent.substring(2).toIntOrNull(16)
                        } else if (ent.startsWith("#")) {
                            ent.substring(1).toIntOrNull()
                        } else null
                        if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else null
                    }
                }
                if (rep != null) {
                    sb.append(rep)
                    i = semi + 1
                    continue
                }
            }
        }
        sb.append(c)
        i++
    }
    return sb.toString()
}

private fun xmlAttr(tag: String, name: String): String? {
    var from = 0
    while (true) {
        val idx = tag.indexOf(name, from)
        if (idx < 0) return null
        from = idx + name.length
        if (idx > 0 && !tag[idx - 1].isWhitespace()) continue
        var j = from
        while (j < tag.length && tag[j].isWhitespace()) j++
        if (j >= tag.length || tag[j] != '=') continue
        j++
        while (j < tag.length && tag[j].isWhitespace()) j++
        if (j >= tag.length) return null
        val q = tag[j]
        if (q == '"' || q == '\'') {
            val end = tag.indexOf(q, j + 1)
            if (end < 0) return null
            return unescapeXml(tag.substring(j + 1, end))
        }
        var end = j
        while (end < tag.length && !tag[end].isWhitespace() && tag[end] != '/') end++
        return unescapeXml(tag.substring(j, end))
    }
}

private fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
    val y = if (m <= 2) y0 - 1 else y0
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era.toLong() * 146097L + doe - 719468L
}

/** Быстрый разбор времени XMLTV вида «20261212132000 +0300». */
private fun parseEpgTime(s: String?): Long? {
    if (s.isNullOrBlank()) return null
    val t = s.trim()
    if (t.length >= 14) {
        var digits = true
        for (i in 0 until 14) {
            val c = t[i]
            if (c < '0' || c > '9') {
                digits = false
                break
            }
        }
        if (digits) {
            val y = t.substring(0, 4).toInt()
            val mo = t.substring(4, 6).toInt()
            val d = t.substring(6, 8).toInt()
            val h = t.substring(8, 10).toInt()
            val mi = t.substring(10, 12).toInt()
            val se = t.substring(12, 14).toInt()
            var p = 14
            while (p < t.length && t[p] == ' ') p++
            var offMin: Int? = null
            if (p >= t.length) {
                offMin = TimeZone.getDefault().getOffset(
                    (daysFromCivil(y, mo, d) * 86400L + h * 3600L + mi * 60L + se) * 1000L
                ) / 60000
            } else {
                val z = t[p]
                if (z == 'Z' || z == 'z') {
                    offMin = 0
                } else if (z == '+' || z == '-') {
                    val digitsOnly = t.substring(p + 1).replace(":", "")
                    if (digitsOnly.length >= 4) {
                        val hh = digitsOnly.substring(0, 2).toIntOrNull()
                        val mm = digitsOnly.substring(2, 4).toIntOrNull()
                        if (hh != null && mm != null) {
                            val v = hh * 60 + mm
                            offMin = if (z == '-') -v else v
                        }
                    }
                }
            }
            if (offMin != null && mo in 1..12 && d in 1..31 && h in 0..23 && mi in 0..59 && se in 0..60) {
                val epoch = daysFromCivil(y, mo, d) * 86400L + h * 3600L + mi * 60L + se - offMin * 60L
                return epoch * 1000L
            }
        }
    }
    return parseTime(t)
}

private fun resolveUrl(base: String, value: String): String {
    val v = value.trim()
    if (v.startsWith("http://") || v.startsWith("https://") || v.startsWith("data:")) return v
    return try {
        URL(URL(base), v).toString()
    } catch (_: Exception) {
        v
    }
}

private val XML_ENCODING = Regex("""<\?xml[^>]*encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

/** Кодировка XMLTV из BOM или объявления <?xml encoding="...">. */
private fun detectXmlCharset(input: InputStream): Charset {
    try {
        if (!input.markSupported()) return Charsets.UTF_8
        input.mark(4096)
        val head = ByteArray(2048)
        var n = 0
        while (n < head.size) {
            val r = input.read(head, n, head.size - n)
            if (r <= 0) break
            n += r
        }
        input.reset()
        if (n >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) {
            return Charsets.UTF_8
        }
        if (n >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        if (n >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) return Charsets.UTF_16LE
        val ascii = String(head, 0, minOf(n, 512), Charsets.ISO_8859_1)
        val name = XML_ENCODING.find(ascii)?.groupValues?.get(1)?.trim().orEmpty()
        if (name.isNotEmpty()) {
            return try {
                Charset.forName(name)
            } catch (_: Exception) {
                Charsets.UTF_8
            }
        }
        if (n > 0) {
            // Без объявления кодировки: если байты не UTF-8, скорее всего это windows-1251.
            return try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(head, 0, n))
                Charsets.UTF_8
            } catch (_: Exception) {
                try {
                    Charset.forName("windows-1251")
                } catch (_: Exception) {
                    Charsets.UTF_8
                }
            }
        }
    } catch (_: Exception) {
    }
    return Charsets.UTF_8
}

private data class EpgChannelEntry(val id: String, val names: List<String>, val icon: String?)

private fun openZipXmlStream(input: InputStream): InputStream {
    val zip = ZipInputStream(input, Charsets.UTF_8)
    while (true) {
        val entry = zip.nextEntry ?: throw IOException("В ZIP-архиве нет XML-телепрограммы")
        if (entry.isDirectory) continue
        val name = entry.name.lowercase(Locale.ROOT)
        if (name.endsWith(".xml") || name.endsWith(".xmltv") || name.contains("epg")) {
            return BufferedInputStream(zip, 64 * 1024)
        }
    }
}

/** Скачивает XMLTV (в т.ч. .gz/.zip) и оставляет программы и иконки каналов из плейлиста. */
fun loadIptvEpg(channels: List<IptvChannel>, epgUrl: String, onProgress: (Int) -> Unit = {}): IptvEpg {
    val channelKeys = channels.map { iptvChannelKey(it.url, it.name) }
    val playlistInfos = channels.map { parseEpgName(it.name) }
    val conn = iptvHttpGet(epgUrl)
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("Сервер вернул HTTP $code")
        val total = conn.contentLengthLong
        val counting = Counting(conn.inputStream) { n ->
            if (total > 0) onProgress(((n * 100) / total).toInt().coerceAtMost(99))
        }
        val buffered = BufferedInputStream(counting, 64 * 1024)
        buffered.mark(4)
        val b0 = buffered.read()
        val b1 = buffered.read()
        val b2 = buffered.read()
        val b3 = buffered.read()
        buffered.reset()
        val decodedStream: InputStream = when {
            b0 == 0x1f && b1 == 0x8b ->
                BufferedInputStream(GZIPInputStream(buffered, 64 * 1024), 64 * 1024)
            b0 == 0x50 && b1 == 0x4b &&
                (b2 == 0x03 || b2 == 0x05 || b2 == 0x07) &&
                (b3 == 0x04 || b3 == 0x06 || b3 == 0x08) ->
                openZipXmlStream(buffered)
            else -> buffered
        }
        val charset = detectXmlCharset(decodedStream)
        val stream: InputStream = decodedStream

        val epgChannels = ArrayList<EpgChannelEntry>()
        val epgIdToIndex = HashMap<String, Int>()
        val mappedEpgByChannel = IntArray(channels.size) { -1 }
        val assignedChannels = BooleanArray(channels.size)
        val channelTargetsByEpgId = HashMap<String, MutableList<Int>>()
        val icons = HashMap<String, String>()
        val fallbackChecked = HashSet<String>()
        val byEpgId = HashMap<String, MutableList<IptvProgram>>()
        var built = false

        fun build() {
            if (built) return
            built = true
            val epgInfos = ArrayList<List<Pair<EpgNameInfo, Boolean>>>(epgChannels.size)
            val epgIndex = HashMap<String, MutableList<Int>>()
            for ((idx, ch) in epgChannels.withIndex()) {
                val id = ch.id.trim()
                val idKey = id.lowercase(Locale.ROOT)
                if (idKey.isNotEmpty()) epgIdToIndex.putIfAbsent(idKey, idx)
                val sources = ArrayList<Pair<EpgNameInfo, Boolean>>()
                for (nm in ch.names) sources.add(parseEpgName(nm) to false)
                if (id.isNotEmpty()) sources.add(parseEpgName(id) to true)
                epgInfos.add(sources)
                val seenKeys = HashSet<String>()
                for ((info, _) in sources) {
                    for (key in epgKeys(info)) {
                        if (seenKeys.add(key)) epgIndex.getOrPut(key) { mutableListOf() }.add(idx)
                    }
                }
            }
            // Точный tvg-id из плейлиста имеет приоритет; другие EPG-id для такого канала не подставляем.
            for (i in channels.indices) {
                val tid = channels[i].tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (tid.isEmpty()) continue
                val epgIdx = epgIdToIndex[tid] ?: continue
                mappedEpgByChannel[i] = epgIdx
                assignedChannels[i] = true
            }
            // Остальные каналы: выбираем ровно один лучший EPG-канал по названию.
            for (i in channels.indices) {
                if (assignedChannels[i]) continue
                val p = playlistInfos[i]
                val candidates = LinkedHashSet<Int>()
                for (key in epgKeys(p)) {
                    epgIndex[key]?.let { candidates.addAll(it) }
                }
                var bestScore: Int? = null
                var bestIdx = -1
                for (epgIdx in candidates.sorted()) {
                    for ((info, isId) in epgInfos[epgIdx]) {
                        val sc = epgScore(p, info, isId) ?: continue
                        if (bestScore == null || sc > bestScore) {
                            bestScore = sc
                            bestIdx = epgIdx
                        }
                    }
                }
                if (bestIdx >= 0) {
                    mappedEpgByChannel[i] = bestIdx
                    assignedChannels[i] = true
                }
            }
            for (i in channels.indices) {
                val epgIdx = mappedEpgByChannel[i]
                if (epgIdx < 0) continue
                val entry = epgChannels[epgIdx]
                val idKey = entry.id.trim().lowercase(Locale.ROOT)
                if (idKey.isNotEmpty()) {
                    channelTargetsByEpgId.getOrPut(idKey) { mutableListOf() }.add(i)
                }
                val icon = entry.icon
                if (!icon.isNullOrBlank()) icons[channelKeys[i]] = icon
            }
        }

        fun targetsForProgrammeChannel(idKey: String): List<Int>? {
            if (!built) build()
            channelTargetsByEpgId[idKey]?.let { return it }
            if (!fallbackChecked.add(idKey)) return null
            // В XMLTV может не быть блока <channel> — сопоставляем по tvg-id или названию,
            // но только со свободными каналами, чтобы у канала осталось одно расписание.
            val exact = channels.indices.firstOrNull { i ->
                !assignedChannels[i] &&
                    channels[i].tvgId?.trim()?.lowercase(Locale.ROOT) == idKey
            }
            var bestIdx = if (exact != null) exact else -1
            if (bestIdx < 0) {
                val info = parseEpgName(idKey)
                var bestScore: Int? = null
                for (i in channels.indices) {
                    if (assignedChannels[i]) continue
                    val sc = epgScore(playlistInfos[i], info, true) ?: continue
                    if (bestScore == null || sc > bestScore) {
                        bestScore = sc
                        bestIdx = i
                    }
                }
            }
            if (bestIdx < 0) return null
            assignedChannels[bestIdx] = true
            val list = mutableListOf(bestIdx)
            channelTargetsByEpgId[idKey] = list
            return list
        }

        val minStop = System.currentTimeMillis() - 2 * 3600_000L
        val maxStart = System.currentTimeMillis() + 36 * 3600_000L

        var curChId: String? = null
        var curChNames = ArrayList<String>()
        var curIcon: String? = null
        var inProgramme = false
        var pActive = false
        var pStart = 0L
        var pStop = 0L
        var pTitle = ""
        var pDesc = ""
        var pRating: String? = null
        var pTargets: List<Int>? = null
        var pEpgKey: String? = null
        var inRating = false
        var capture: String? = null
        val cap = StringBuilder()

        fun handleTag(raw: String) {
            if (raw.isEmpty()) return
            val closing = raw[0] == '/'
            val body = if (closing) raw.substring(1) else raw
            if (body.isEmpty()) return
            var end = 0
            while (end < body.length && !body[end].isWhitespace() && body[end] != '/') end++
            val name = body.substring(0, end)
            if (!closing) {
                when (name) {
                    "channel" -> {
                        curChId = xmlAttr(body, "id")
                        curChNames = ArrayList()
                        curIcon = null
                    }
                    "display-name" -> if (curChId != null) {
                        cap.setLength(0)
                        capture = "display"
                    }
                    "icon" -> if (curChId != null && curIcon == null) {
                        curIcon = xmlAttr(body, "src")?.trim()?.takeIf { it.isNotEmpty() }?.let { resolveUrl(epgUrl, it) }
                    }
                    "programme" -> {
                        if (!built) build()
                        val chId = xmlAttr(body, "channel")
                        val key = chId?.trim()?.lowercase(Locale.ROOT)
                        val targets = if (key != null) targetsForProgrammeChannel(key) else null
                        pTargets = targets
                        pEpgKey = key
                        pStart = parseEpgTime(xmlAttr(body, "start")) ?: 0L
                        pStop = parseEpgTime(xmlAttr(body, "stop")) ?: 0L
                        pActive = targets != null && pStop > minStop && pStart < maxStart && pStop > pStart
                        pTitle = ""
                        pDesc = ""
                        pRating = null
                        inProgramme = true
                        inRating = false
                        capture = null
                    }
                    "title" -> if (inProgramme && pActive) {
                        cap.setLength(0)
                        capture = "title"
                    }
                    "desc" -> if (inProgramme && pActive) {
                        cap.setLength(0)
                        capture = "desc"
                    }
                    "rating" -> if (inProgramme && pActive) inRating = true
                    "value" -> if (inProgramme && pActive && inRating) {
                        cap.setLength(0)
                        capture = "rating"
                    }
                }
            } else {
                when (name) {
                    "display-name" -> if (capture == "display") {
                        val v = unescapeXml(cap.toString().trim())
                        if (v.isNotEmpty()) curChNames.add(v)
                        capture = null
                    }
                    "title" -> if (capture == "title") {
                        pTitle = unescapeXml(cap.toString().trim())
                        capture = null
                    }
                    "desc" -> if (capture == "desc") {
                        pDesc = unescapeXml(cap.toString().trim())
                        capture = null
                    }
                    "value" -> if (capture == "rating") {
                        pRating = unescapeXml(cap.toString().trim()).ifEmpty { null }
                        capture = null
                    }
                    "rating" -> inRating = false
                    "channel" -> {
                        val id = curChId
                        if (!id.isNullOrBlank()) {
                            epgChannels.add(EpgChannelEntry(id, curChNames.toList(), curIcon))
                        }
                        curChId = null
                    }
                    "programme" -> {
                        val key = pEpgKey
                        val targets = pTargets
                        if (pActive && key != null && targets != null && targets.isNotEmpty() &&
                            pTitle.isNotBlank() && pStop > pStart
                        ) {
                            val existing = byEpgId[key]
                            if (existing == null || existing.size < MAX_EPG_PER_CHANNEL) {
                                val desc = pDesc.trim().take(MAX_EPG_DESC).ifEmpty { null }
                                val pr = IptvProgram(pStart, pStop, pTitle, pRating, desc)
                                val target = existing ?: ArrayList<IptvProgram>().also { byEpgId[key] = it }
                                target.add(pr)
                            }
                        }
                        pActive = false
                        pTargets = null
                        pEpgKey = null
                        inProgramme = false
                        inRating = false
                        capture = null
                    }
                }
            }
        }

        stream.use { s ->
            val reader = BufferedReader(InputStreamReader(s, charset), 128 * 1024)
            val buf = CharArray(64 * 1024)
            val tagBuf = StringBuilder(256)
            var inTag = false
            var quote = '\u0000'
            while (true) {
                val n = reader.read(buf)
                if (n < 0) break
                var i = 0
                while (i < n) {
                    val c = buf[i++]
                    if (inTag) {
                        if (quote != '\u0000') {
                            if (tagBuf.length < 16_384) tagBuf.append(c)
                            if (c == quote) quote = '\u0000'
                        } else if (c == '"' || c == '\'') {
                            quote = c
                            if (tagBuf.length < 16_384) tagBuf.append(c)
                        } else if (c == '>') {
                            handleTag(tagBuf.toString())
                            tagBuf.setLength(0)
                            inTag = false
                        } else if (tagBuf.length < 16_384) {
                            tagBuf.append(c)
                        }
                    } else if (c == '<') {
                        inTag = true
                        quote = '\u0000'
                        tagBuf.setLength(0)
                    } else if (capture != null) {
                        cap.append(c)
                    }
                }
            }
        }
        // build() мог не вызываться, если в XMLTV нет ни одной передачи — только каналы и иконки.
        build()
        onProgress(100)
        // Программы храним один раз на канал XMLTV и раздаём ссылками каналам плейлиста;
        // каждому каналу плейлиста соответствует только один выбранный EPG-канал.
        val progs = HashMap<String, MutableList<IptvProgram>>()
        for ((id, list) in byEpgId) {
            val targets = channelTargetsByEpgId[id] ?: continue
            if (list.isEmpty()) continue
            list.sortBy { pr -> pr.start }
            for (channelIdx in targets) {
                val key = channelKeys[channelIdx]
                if (!progs.containsKey(key)) progs[key] = list
            }
        }
        return IptvEpg(progs, icons)
    } finally {
        try {
            conn.disconnect()
        } catch (_: Exception) {
        }
    }
}
