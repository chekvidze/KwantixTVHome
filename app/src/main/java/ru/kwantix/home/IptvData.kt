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

private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]")
fun normIptv(s: String): String =
    s.lowercase(Locale.ROOT).replace('ё', 'е').replace(NON_ALNUM, "")

// Метки качества и сдвига времени, которые часто добавляют к названию канала в плейлистах.
private val EPG_BRACKETS = Regex("\\[[^\\]]*\\]|\\([^)]*\\)|\\{[^}]*\\}")
private val EPG_PLUS_SHIFT = Regex("\\s*\\+\\s*\\d+\\s*$")
private val EPG_QUALITY = Regex(
    "(?iu)(?<![\\p{L}\\p{N}])(uhd|fhd|full\\s*hd|fullhd|hd|sd|hevc|h\\.?264|h\\.?265|x264|x265|4k|8k|1080[pi]?|720[pi]?|576[pi]?|480[pi]?)(?![\\p{L}\\p{N}])"
)
private val EPG_TV_CYR = Regex("(?iu)(?<![\\p{L}\\p{N}])тв(?![\\p{L}\\p{N}])")
private val EPG_TV_LAT = Regex("(?iu)(?<![\\p{L}\\p{N}])tv(?![\\p{L}\\p{N}])")

// Частые варианты названий одного канала в плейлистах и XMLTV.
private val EPG_CANONICAL = mapOf(
    "россияртр" to "россия1",
    "россия1" to "россия1",
    "россиятв" to "россия1",
    "твц" to "твцентр",
    "твцентр" to "твцентр",
    "россияк" to "россиякультура",
    "россиякультура" to "россиякультура",
    "культура" to "россиякультура"
)

private fun cleanEpgName(name: String): String {
    var s = name.trim()
    s = EPG_BRACKETS.replace(s, " ")
    s = EPG_PLUS_SHIFT.replace(s, " ")
    s = EPG_QUALITY.replace(s, " ")
    return s
}

/** Очищенное название канала для сопоставления с XMLTV: без качества (HD/FHD), скобок и сдвига (+2). */
fun epgAlias(name: String): String {
    val alias = normIptv(cleanEpgName(name))
    return alias.ifEmpty { normIptv(name) }
}

private fun stripTrailingTv(alias: String): String {
    if (alias.length < 5) return alias
    return when {
        alias.endsWith("тв") -> alias.dropLast(2)
        alias.endsWith("tv") -> alias.dropLast(2)
        else -> alias
    }
}

private fun canonicalEpg(value: String): String = EPG_CANONICAL[value] ?: value

/** Ключи названия канала для сопоставления с XMLTV: точное, без качества, без ТВ/TV и частые алиасы. */
fun epgMatchKeys(name: String): Set<String> {
    val out = LinkedHashSet<String>()
    fun add(raw: String) {
        if (raw.isEmpty()) return
        out.add(canonicalEpg(raw))
        val base = stripTrailingTv(raw)
        if (base.isNotEmpty()) out.add(canonicalEpg(base))
    }
    add(normIptv(name))
    val cleaned = cleanEpgName(name)
    add(epgAlias(name))
    // TV/ТВ в разных написаниях: «ТВ-3» и «TV3», «Шансон TV» и «Шансон ТВ».
    add(normIptv(EPG_TV_CYR.replace(cleaned, "tv")))
    add(normIptv(EPG_TV_LAT.replace(cleaned, "тв")))
    return out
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
                val candidates = rawEpg?.split(",").orEmpty()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { if (baseUrl != null) resolveUrl(baseUrl, it) else it }
                epg = candidates.joinToString(",").takeIf { it.isNotEmpty() }
            }
            l.startsWith("#EXTINF", ignoreCase = true) -> {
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

fun iptvHttpGet(url: String, userAgent: String = "KwantixIPTV/2.1"): HttpURLConnection {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 12_000
    c.readTimeout = 30_000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", userAgent)
    c.setRequestProperty("Accept", "*/*")
    return c
}

private const val MAX_PLAYLIST_BYTES = 32 * 1024 * 1024
private const val MAX_DECOMPRESSED_BYTES = 64 * 1024 * 1024
private const val MAX_EPG_DESC = 400
private const val MAX_EPG_PROGRAMS = 150_000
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
            return tag.substring(j + 1, end)
        }
        var end = j
        while (end < tag.length && !tag[end].isWhitespace() && tag[end] != '/') end++
        return tag.substring(j, end)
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
    } catch (_: Exception) {
    }
    return Charsets.UTF_8
}

/** Скачивает XMLTV (в т.ч. .gz) и оставляет только программы каналов из плейлиста. */
fun loadIptvEpg(channels: List<IptvChannel>, epgUrl: String, onProgress: (Int) -> Unit = {}): IptvEpg {
    val byId = HashMap<String, MutableList<IptvChannel>>()
    val byKey = HashMap<String, MutableList<IptvChannel>>()
    for (ch in channels) {
        ch.tvgId?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.let { id ->
            byId.getOrPut(id) { mutableListOf() }.add(ch)
        }
        for (key in epgMatchKeys(ch.name)) {
            byKey.getOrPut(key) { mutableListOf() }.add(ch)
        }
    }
    val conn = iptvHttpGet(epgUrl)
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("Сервер вернул HTTP $code")
        val total = conn.contentLengthLong
        val counting = Counting(conn.inputStream) { n ->
            if (total > 0) onProgress(((n * 100) / total).toInt().coerceAtMost(99))
        }
        val buffered = BufferedInputStream(counting, 64 * 1024)
        buffered.mark(2)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        val rawStream: InputStream = if (b0 == 0x1f && b1 == 0x8b) {
            BufferedInputStream(GZIPInputStream(buffered, 64 * 1024), 64 * 1024)
        } else {
            buffered
        }
        val charset = detectXmlCharset(rawStream)
        val stream: InputStream = rawStream

        val byEpgId = HashMap<String, MutableList<IptvProgram>>()
        var programCount = 0
        val icons = HashMap<String, String>()
        val epgToChannels = HashMap<String, List<IptvChannel>>()
        val knownEpgIds = HashSet<String>()
        val epgChannels = ArrayList<Triple<String, List<String>, String?>>()
        var built = false

        fun epgKey(id: String): String = id.trim().lowercase(Locale.ROOT)

        fun matchChannels(idRaw: String, names: List<String>, epgIds: Set<String>): List<IptvChannel> {
            val id = epgKey(idRaw)
            val matched = LinkedHashSet<IptvChannel>()
            byId[id]?.let { matched.addAll(it) }
            fun allow(ch: IptvChannel): Boolean {
                val tid = ch.tvgId?.trim()?.lowercase(Locale.ROOT)
                return tid.isNullOrEmpty() || tid == id || tid !in epgIds
            }
            if (matched.isEmpty()) {
                val keys = LinkedHashSet<String>()
                for (n in names) keys.addAll(epgMatchKeys(n))
                for (k in keys) {
                    byKey[k]?.forEach { ch -> if (allow(ch)) matched.add(ch) }
                }
            }
            if (matched.isEmpty()) {
                for (k in epgMatchKeys(idRaw)) {
                    byKey[k]?.forEach { ch -> if (allow(ch)) matched.add(ch) }
                }
            }
            return matched.toList()
        }

        // Сопоставление после чтения всех <channel>: tvg-id имеет приоритет,
        // затем название (точное, без HD/FHD/скобок/ТВ/TV и частые алиасы), затем сам id как название.
        fun build() {
            if (built) return
            built = true
            for ((id, _, _) in epgChannels) knownEpgIds.add(epgKey(id))
            for ((id, names, icon) in epgChannels) {
                val key = epgKey(id)
                val matched = matchChannels(id, names, knownEpgIds)
                if (matched.isNotEmpty()) {
                    epgToChannels[key] = matched
                    if (icon != null) matched.forEach { icons.putIfAbsent(it.url, icon) }
                }
            }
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
        var pChannels: List<IptvChannel>? = null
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
                        curIcon = xmlAttr(body, "src")?.takeIf { it.isNotBlank() }?.let { resolveUrl(epgUrl, it) }
                    }
                    "programme" -> {
                        if (!built) build()
                        val chId = xmlAttr(body, "channel")
                        val key = chId?.let { epgKey(it) }
                        var mapped: List<IptvChannel>? = if (key != null) epgToChannels[key] else null
                        if (chId != null && mapped == null) {
                            // В XMLTV может не быть блока <channel> — сопоставляем по id напрямую.
                            val fallback = matchChannels(chId, emptyList(), knownEpgIds)
                            if (fallback.isNotEmpty()) {
                                mapped = fallback
                                if (key != null) epgToChannels[key] = fallback
                            }
                        }
                        pChannels = mapped
                        pEpgKey = key
                        pStart = parseEpgTime(xmlAttr(body, "start")) ?: 0L
                        pStop = parseEpgTime(xmlAttr(body, "stop")) ?: 0L
                        pActive = pChannels != null && pStop > minStop && pStart < maxStart &&
                            pStop > pStart && programCount < MAX_EPG_PROGRAMS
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
                        if (!id.isNullOrBlank()) epgChannels.add(Triple(id, curChNames.toList(), curIcon))
                        curChId = null
                    }
                    "programme" -> {
                        val key = pEpgKey
                        val list = pChannels
                        if (pActive && key != null && list != null && list.isNotEmpty() &&
                            pTitle.isNotBlank() && pStop > pStart && programCount < MAX_EPG_PROGRAMS
                        ) {
                            val existing = byEpgId[key]
                            if (existing == null || existing.size < MAX_EPG_PER_CHANNEL) {
                                val desc = pDesc.trim().take(MAX_EPG_DESC).ifEmpty { null }
                                val pr = IptvProgram(pStart, pStop, pTitle, pRating, desc)
                                val target = existing ?: ArrayList<IptvProgram>().also { byEpgId[key] = it }
                                target.add(pr)
                                programCount++
                            }
                        }
                        pActive = false
                        pChannels = null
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
            while (programCount < MAX_EPG_PROGRAMS) {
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
        onProgress(100)
        // Программы храним один раз на канал XMLTV и раздаём ссылками всем
        // подходящим каналам плейлиста (в плейлисте много дублей одного канала).
        val progs = HashMap<String, MutableList<IptvProgram>>()
        for ((id, list) in byEpgId) {
            val chs = epgToChannels[id] ?: continue
            if (list.isEmpty()) continue
            list.sortBy { pr -> pr.start }
            for (ch in chs) {
                val existing = progs[ch.url]
                when {
                    existing == null -> progs[ch.url] = list
                    existing === list -> {}
                    else -> {
                        val merged = ArrayList<IptvProgram>(existing.size + list.size)
                        merged.addAll(existing)
                        merged.addAll(list)
                        merged.sortBy { pr -> pr.start }
                        progs[ch.url] = merged
                    }
                }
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
