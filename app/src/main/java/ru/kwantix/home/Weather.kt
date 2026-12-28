package ru.kwantix.home

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------- данные о погоде

data class WeatherCity(
    val id: Int,
    val name: String,
    val region: String = "",
    val country: String = "",
    val kind: String = "T"
)

data class WeatherNow(
    val cityId: Int,
    val cityName: String,
    val tempC: Int,
    val feelsC: Int?,
    val icon: String,
    val description: String,
    val updatedAt: Long
)

val WEATHER_REFRESH_MS = 30 * 60_000L

fun formatTemp(c: Int): String = when {
    c > 0 -> "+$c°"
    c < 0 -> "−${-c}°"
    else -> "0°"
}

object WeatherStore {
    private const val PREFS = "kwantix_weather"
    private const val KEY_CITY_ID = "city_id"
    private const val KEY_CITY_NAME = "city_name"
    private const val KEY_CITY_REGION = "city_region"
    private const val KEY_CITY_COUNTRY = "city_country"
    private const val KEY_CACHE_CITY = "cache_city_id"
    private const val KEY_CACHE_TEMP = "cache_temp"
    private const val KEY_CACHE_FEELS = "cache_feels"
    private const val KEY_CACHE_ICON = "cache_icon"
    private const val KEY_CACHE_DESC = "cache_desc"
    private const val KEY_CACHE_AT = "cache_at"

    private const val BASE = "https://www.gismeteo.ru/mq"
    private const val USER_AGENT = "KwantixTVHome/1.0.47 (Android TV; ru.kwantix.home)"

    val DEFAULT_CITY = WeatherCity(4368, "Москва", "Россия")

    val POPULAR_CITIES = listOf(
        WeatherCity(4368, "Москва", "Россия"),
        WeatherCity(4079, "Санкт-Петербург", "Россия"),
        WeatherCity(4690, "Новосибирск", "Россия"),
        WeatherCity(4517, "Екатеринбург", "Россия"),
        WeatherCity(4364, "Казань", "Россия"),
        WeatherCity(4355, "Нижний Новгород", "Россия"),
        WeatherCity(4565, "Челябинск", "Россия"),
        WeatherCity(4618, "Самара", "Россия"),
        WeatherCity(4578, "Омск", "Россия"),
        WeatherCity(5110, "Ростов-на-Дону", "Россия"),
        WeatherCity(4588, "Уфа", "Россия"),
        WeatherCity(4674, "Красноярск", "Россия"),
        WeatherCity(5026, "Воронеж", "Россия"),
        WeatherCity(4476, "Пермь", "Россия"),
        WeatherCity(5089, "Волгоград", "Россия"),
        WeatherCity(5136, "Краснодар", "Россия"),
        WeatherCity(5032, "Саратов", "Россия"),
        WeatherCity(4501, "Тюмень", "Россия"),
        WeatherCity(4787, "Иркутск", "Россия"),
        WeatherCity(4862, "Хабаровск", "Россия"),
        WeatherCity(4877, "Владивосток", "Россия"),
        WeatherCity(4313, "Ярославль", "Россия"),
        WeatherCity(5233, "Сочи", "Россия"),
        WeatherCity(4225, "Калининград", "Россия"),
        WeatherCity(3903, "Мурманск", "Россия"),
        WeatherCity(4995, "Симферополь", "Россия"),
        WeatherCity(5003, "Севастополь", "Россия"),
        WeatherCity(4248, "Минск", "Беларусь"),
        WeatherCity(5205, "Алматы", "Казахстан"),
        WeatherCity(5164, "Астана", "Казахстан")
    )

    fun city(context: Context): WeatherCity {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getInt(KEY_CITY_ID, -1)
        val name = prefs.getString(KEY_CITY_NAME, null)
        if (id > 0 && !name.isNullOrBlank()) {
            return WeatherCity(
                id = id,
                name = name,
                region = prefs.getString(KEY_CITY_REGION, "").orEmpty(),
                country = prefs.getString(KEY_CITY_COUNTRY, "").orEmpty()
            )
        }
        return DEFAULT_CITY
    }

    fun saveCity(context: Context, city: WeatherCity) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putInt(KEY_CITY_ID, city.id)
            .putString(KEY_CITY_NAME, city.name)
            .putString(KEY_CITY_REGION, city.region)
            .putString(KEY_CITY_COUNTRY, city.country)
        if (prefs.getInt(KEY_CACHE_CITY, -1) != city.id) {
            editor.remove(KEY_CACHE_CITY)
                .remove(KEY_CACHE_TEMP)
                .remove(KEY_CACHE_FEELS)
                .remove(KEY_CACHE_ICON)
                .remove(KEY_CACHE_DESC)
                .remove(KEY_CACHE_AT)
        }
        editor.apply()
    }

    fun loadCached(context: Context, city: WeatherCity): WeatherNow? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_CACHE_CITY, -1) != city.id) return null
        val at = prefs.getLong(KEY_CACHE_AT, 0L)
        if (at <= 0L) return null
        return WeatherNow(
            cityId = city.id,
            cityName = city.name,
            tempC = prefs.getInt(KEY_CACHE_TEMP, 0),
            feelsC = prefs.getInt(KEY_CACHE_FEELS, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
            icon = prefs.getString(KEY_CACHE_ICON, "").orEmpty(),
            description = prefs.getString(KEY_CACHE_DESC, "").orEmpty(),
            updatedAt = at
        )
    }

    private fun saveWeather(context: Context, weather: WeatherNow) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putInt(KEY_CACHE_CITY, weather.cityId)
            .putInt(KEY_CACHE_TEMP, weather.tempC)
            .putString(KEY_CACHE_ICON, weather.icon)
            .putString(KEY_CACHE_DESC, weather.description)
            .putLong(KEY_CACHE_AT, weather.updatedAt)
        if (weather.feelsC != null) editor.putInt(KEY_CACHE_FEELS, weather.feelsC)
        else editor.remove(KEY_CACHE_FEELS)
        editor.apply()
        if (!weather.cityName.isBlank()) {
            prefs.edit().putString(KEY_CITY_NAME, weather.cityName).apply()
        }
    }

    private fun httpGet(url: String, timeoutMs: Int = 9_000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9")
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun JSONArray?.firstString(): String? {
        val arr = this ?: return null
        if (arr.length() == 0) return null
        if (arr.isNull(0)) return null
        return arr.optString(0, "").takeIf { it.isNotBlank() }
    }

    private fun JSONArray?.firstInt(): Int? {
        val arr = this ?: return null
        if (arr.length() == 0) return null
        if (arr.isNull(0)) return null
        if (arr.opt(0) !is Number) return null
        return arr.optInt(0)
    }

    /** Загружает текущую погоду с Gismeteo (публичный веб-эндпоинт сайта) и кладёт её в кэш. */
    suspend fun fetchWeather(context: Context, city: WeatherCity): WeatherNow? = withContext(Dispatchers.IO) {
        val url = "$BASE/weather-and-cities/?ids=${city.id}&weather=cw&geo=ru&lang=ru"
        val body = httpGet(url) ?: return@withContext null
        val parsed = try {
            val root = JSONObject(body)
            if (!root.optJSONObject("meta")?.optBoolean("status", false)!!) return@withContext null
            val data = root.optJSONArray("data") ?: return@withContext null
            val item = data.optJSONObject(0) ?: return@withContext null
            val w = item.optJSONObject("weather") ?: return@withContext null
            val temp = w.optJSONArray("temperatureAir").firstInt() ?: return@withContext null
            val feels = w.optJSONArray("temperatureFeelsLike").firstInt()
            val icon = w.optJSONArray("iconWeather").firstString().orEmpty()
            val desc = w.optJSONArray("description").firstString().orEmpty()
            val cityObj = item.optJSONObject("city")
            val trName = cityObj
                ?.optJSONObject("translations")
                ?.optJSONObject("ru")
                ?.optJSONObject("city")
                ?.optString("name", "")
                .orEmpty()
            WeatherNow(
                cityId = city.id,
                cityName = trName.ifBlank { city.name },
                tempC = temp,
                feelsC = feels,
                icon = icon,
                description = desc,
                updatedAt = System.currentTimeMillis()
            )
        } catch (_: Throwable) {
            null
        } ?: return@withContext null
        saveWeather(context, parsed)
        parsed
    }

    /** Поиск города по названию через подсказки Gismeteo. null — ошибка сети. */
    suspend fun searchCities(query: String): List<WeatherCity>? = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        val encoded = try {
            URLEncoder.encode(q, "UTF-8")
        } catch (_: Throwable) {
            q
        }
        val url = "$BASE/city/q/?q=$encoded&geo=ru&latitude=55.7558&longitude=37.6176&limit=12"
        val body = httpGet(url, timeoutMs = 7_000) ?: return@withContext null
        try {
            val root = JSONObject(body)
            if (!root.optJSONObject("meta")?.optBoolean("status", false)!!) return@withContext null
            val data = root.optJSONArray("data") ?: return@withContext emptyList()
            val out = ArrayList<WeatherCity>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optInt("id", 0)
                if (id <= 0) continue
                val kind = item.optString("kind", "")
                val tr = item.optJSONObject("translations")?.optJSONObject("ru")
                val name = tr?.optJSONObject("city")?.optString("name", "").orEmpty()
                if (name.isBlank()) continue
                val region = tr?.optJSONObject("district")?.optString("name", "").orEmpty()
                val country = tr?.optJSONObject("country")?.optString("name", "").orEmpty()
                if (out.none { it.id == id }) {
                    out.add(
                        WeatherCity(
                            id = id,
                            name = name,
                            region = region,
                            country = country,
                            kind = kind
                        )
                    )
                }
            }
            // Города (T) — первыми, аэропорты (A) — в конце списка.
            out.sortedBy { if (it.kind == "A") 1 else 0 }
        } catch (_: Throwable) {
            null
        }
    }
}

// ------------------------------------------------------------- иконки погоды

enum class WeatherIconKind {
    CLEAR, PARTLY, CLOUDY, OVERCAST, RAIN, SNOW, SLEET, THUNDER, FOG, HAIL
}

fun weatherIconKind(icon: String, description: String): WeatherIconKind {
    val d = description.lowercase(Locale.ROOT)
    val code = icon.lowercase(Locale.ROOT)
    val token = code.substringAfterLast('_')
    return when {
        d.contains("гроз") || token.startsWith("t") -> WeatherIconKind.THUNDER
        d.contains("мокрый снег") || d.contains("снег с дожд") || d.contains("дождь со снег") ||
            d.contains("ледян") -> WeatherIconKind.SLEET
        d.contains("снег") || d.contains("метел") || d.contains("снеж") || token.startsWith("s") ->
            WeatherIconKind.SNOW
        d.contains("лив") || d.contains("дожд") || d.contains("морос") || token.startsWith("r") ->
            WeatherIconKind.RAIN
        d.contains("град") || token.startsWith("h") -> WeatherIconKind.HAIL
        d.contains("туман") || d.contains("дымк") || token.startsWith("f") -> WeatherIconKind.FOG
        d.contains("малооблач") || d.contains("переменная облач") -> WeatherIconKind.PARTLY
        d.contains("ясно") || d.contains("солнеч") -> WeatherIconKind.CLEAR
        d.contains("пасмурн") -> WeatherIconKind.OVERCAST
        d.contains("облачн") -> WeatherIconKind.CLOUDY
        token.startsWith("c1") -> WeatherIconKind.CLEAR
        token.startsWith("c2") -> WeatherIconKind.PARTLY
        token.startsWith("c3") -> WeatherIconKind.OVERCAST
        token.startsWith("c4") -> WeatherIconKind.CLOUDY
        else -> WeatherIconKind.CLOUDY
    }
}

/** Цветная векторная иконка погоды (солнце, луна, облака, дождь, снег, гроза, туман). */
@Composable
fun WeatherGlyph(
    icon: String,
    description: String,
    modifier: Modifier = Modifier,
    night: Boolean = icon.lowercase(Locale.ROOT).startsWith("n")
) {
    val kind = remember(icon, description) { weatherIconKind(icon, description) }
    val cloudColor = if (KwIsLight) Color(0xFF8296AE) else Color(0xFFD7DFEA)
    val cloudBack = if (KwIsLight) Color(0xFFA9B9CC) else Color(0xFFAAB6C6)
    val sunColor = KwGold
    val moonColor = Color(0xFFFFE08A)
    val rainColor = Color(0xFF5FB3FF)
    val snowColor = if (KwIsLight) Color(0xFF4A9BE8) else Color(0xFFB5E0FF)
    val boltColor = KwGold

    Canvas(modifier) {
        val s = minOf(size.width, size.height)
        val ox = (size.width - s) / 2f
        val oy = (size.height - s) / 2f

        fun sun(cx: Float, cy: Float, r: Float, full: Boolean) {
            if (full) {
                wxSun(ox + cx * s, oy + cy * s, r * s, sunColor)
            } else {
                wxSun(ox + cx * s, oy + cy * s, r * s, sunColor, rays = 8, rayScale = 1.35f)
            }
        }
        fun moon(cx: Float, cy: Float, r: Float) {
            wxMoon(ox + cx * s, oy + cy * s, r * s, moonColor)
        }
        fun cloud(cx: Float, cy: Float, w: Float, color: Color = cloudColor) {
            wxCloud(ox + cx * s, oy + cy * s, w * s, color)
        }
        fun drops(xs: List<Float>, y1: Float, y2: Float) {
            for (fx in xs) {
                drawLine(
                    color = rainColor,
                    start = Offset(ox + fx * s, oy + y1 * s),
                    end = Offset(ox + (fx - 0.06f) * s, oy + y2 * s),
                    strokeWidth = 0.065f * s,
                    cap = StrokeCap.Round
                )
            }
        }
        fun flakes(points: List<Pair<Float, Float>>) {
            val len = 0.055f * s
            val sw = 0.045f * s
            for ((fx, fy) in points) {
                val cx = ox + fx * s
                val cy = oy + fy * s
                drawLine(snowColor, Offset(cx - len, cy), Offset(cx + len, cy), sw, StrokeCap.Round)
                drawLine(snowColor, Offset(cx, cy - len), Offset(cx, cy + len), sw, StrokeCap.Round)
                drawLine(
                    snowColor,
                    Offset(cx - len * 0.7f, cy - len * 0.7f),
                    Offset(cx + len * 0.7f, cy + len * 0.7f),
                    sw,
                    StrokeCap.Round
                )
                drawLine(
                    snowColor,
                    Offset(cx - len * 0.7f, cy + len * 0.7f),
                    Offset(cx + len * 0.7f, cy - len * 0.7f),
                    sw,
                    StrokeCap.Round
                )
            }
        }

        when (kind) {
            WeatherIconKind.CLEAR -> {
                if (night) moon(0.50f, 0.50f, 0.24f) else sun(0.50f, 0.50f, 0.20f, true)
            }
            WeatherIconKind.PARTLY -> {
                if (night) moon(0.36f, 0.34f, 0.18f) else sun(0.36f, 0.34f, 0.15f, false)
                cloud(0.58f, 0.64f, 0.66f)
            }
            WeatherIconKind.CLOUDY -> {
                cloud(0.44f, 0.40f, 0.56f, cloudBack)
                cloud(0.56f, 0.58f, 0.68f)
            }
            WeatherIconKind.OVERCAST -> {
                cloud(0.42f, 0.38f, 0.60f, cloudBack)
                cloud(0.56f, 0.56f, 0.72f)
            }
            WeatherIconKind.RAIN -> {
                cloud(0.50f, 0.38f, 0.80f)
                drops(listOf(0.34f, 0.52f, 0.70f), 0.66f, 0.86f)
            }
            WeatherIconKind.SNOW -> {
                cloud(0.50f, 0.36f, 0.78f)
                flakes(listOf(0.30f to 0.76f, 0.52f to 0.84f, 0.72f to 0.74f))
            }
            WeatherIconKind.SLEET -> {
                cloud(0.50f, 0.36f, 0.78f)
                drops(listOf(0.36f, 0.56f), 0.66f, 0.84f)
                flakes(listOf(0.74f to 0.76f))
            }
            WeatherIconKind.THUNDER -> {
                cloud(0.50f, 0.34f, 0.80f)
                drops(listOf(0.30f, 0.72f), 0.64f, 0.82f)
                val bolt = Path().apply {
                    moveTo(ox + 0.52f * s, oy + 0.52f * s)
                    lineTo(ox + 0.41f * s, oy + 0.74f * s)
                    lineTo(ox + 0.51f * s, oy + 0.74f * s)
                    lineTo(ox + 0.43f * s, oy + 0.96f * s)
                    lineTo(ox + 0.63f * s, oy + 0.68f * s)
                    lineTo(ox + 0.53f * s, oy + 0.68f * s)
                    lineTo(ox + 0.61f * s, oy + 0.52f * s)
                    close()
                }
                drawPath(bolt, boltColor)
            }
            WeatherIconKind.FOG -> {
                cloud(0.50f, 0.34f, 0.76f)
                val sw = 0.07f * s
                drawLine(cloudColor, Offset(ox + 0.20f * s, oy + 0.68f * s), Offset(ox + 0.80f * s, oy + 0.68f * s), sw, StrokeCap.Round)
                drawLine(cloudBack, Offset(ox + 0.28f * s, oy + 0.80f * s), Offset(ox + 0.72f * s, oy + 0.80f * s), sw, StrokeCap.Round)
                drawLine(cloudColor, Offset(ox + 0.36f * s, oy + 0.92f * s), Offset(ox + 0.64f * s, oy + 0.92f * s), sw, StrokeCap.Round)
            }
            WeatherIconKind.HAIL -> {
                cloud(0.50f, 0.36f, 0.78f)
                val r = 0.045f * s
                for (p in listOf(0.34f to 0.74f, 0.50f to 0.86f, 0.66f to 0.74f)) {
                    drawCircle(snowColor, radius = r, center = Offset(ox + p.first * s, oy + p.second * s))
                }
            }
        }
    }
}

private fun DrawScope.wxSun(
    cx: Float,
    cy: Float,
    r: Float,
    color: Color,
    rays: Int = 8,
    rayScale: Float = 1.0f
) {
    drawCircle(color, radius = r, center = Offset(cx, cy))
    val inner = r * 1.45f
    val outer = r * 2.0f * rayScale.coerceAtMost(1.15f)
    for (i in 0 until rays) {
        val a = Math.toRadians((i * (360.0 / rays)) - 90.0)
        val dx = cos(a).toFloat()
        val dy = sin(a).toFloat()
        drawLine(
            color = color,
            start = Offset(cx + dx * inner, cy + dy * inner),
            end = Offset(cx + dx * outer, cy + dy * outer),
            strokeWidth = r * 0.36f,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.wxMoon(cx: Float, cy: Float, r: Float, color: Color) {
    val outer = Path().apply {
        addOval(Rect(cx - r, cy - r, cx + r, cy + r))
    }
    val cut = Path().apply {
        addOval(Rect(cx - r * 0.28f, cy - r * 1.18f, cx + r * 1.30f, cy + r * 0.62f))
    }
    val moon = Path().apply {
        op(outer, cut, PathOperation.Difference)
    }
    drawPath(moon, color)
}

private fun DrawScope.wxCloud(cx: Float, cy: Float, w: Float, color: Color) {
    val h = w * 0.62f
    val left = cx - w / 2f
    val top = cy - h / 2f
    drawRoundRect(
        color = color,
        topLeft = Offset(left, top + h * 0.42f),
        size = Size(w, h * 0.56f),
        cornerRadius = CornerRadius(h * 0.28f)
    )
    drawCircle(color, radius = w * 0.20f, center = Offset(left + w * 0.32f, top + h * 0.44f))
    drawCircle(color, radius = w * 0.26f, center = Offset(left + w * 0.55f, top + h * 0.34f))
    drawCircle(color, radius = w * 0.17f, center = Offset(left + w * 0.76f, top + h * 0.48f))
}

// -------------------------------------------------------- диалог выбора города

@Composable
fun WeatherCityDialog(
    current: WeatherCity,
    onSelect: (WeatherCity) -> Unit,
    onDismiss: () -> Unit
) {
    val view = LocalView.current
    var searchMode by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var ru by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<WeatherCity>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf(false) }
    val browseFirstFr = remember { FocusRequester() }
    val searchKeyFr = remember { FocusRequester() }
    val firstResultFr = remember { FocusRequester() }
    var firstResultFocus by remember { mutableStateOf(false) }
    var browseFocusReady by remember { mutableStateOf(false) }

    val popular = WeatherStore.POPULAR_CITIES
    val browseFocusIndex = remember(current.id) {
        popular.indexOfFirst { it.id == current.id }.let { if (it >= 0) it else 0 }
    }

    LaunchedEffect(searchMode) {
        if (!searchMode) {
            browseFocusReady = false
            requestFocusWhenReady(
                view = view,
                requester = browseFirstFr,
                isFocused = { browseFocusReady },
                initialDelayMs = 70L,
                retryDelayMs = 70L,
                timeoutMs = 1_200L
            )
        }
    }

    LaunchedEffect(searchMode, query) {
        if (!searchMode) return@LaunchedEffect
        firstResultFocus = false
        val q = query.trim()
        if (q.length < 2) {
            results = emptyList()
            searching = false
            searchError = false
            return@LaunchedEffect
        }
        searching = true
        searchError = false
        delay(450L)
        val found = WeatherStore.searchCities(q)
        if (found == null) {
            results = emptyList()
            searchError = true
        } else {
            results = found
            searchError = false
        }
        searching = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogView = LocalView.current
        LaunchedEffect(Unit) {
            requestFocusWhenReady(
                view = dialogView,
                requester = browseFirstFr,
                isFocused = { browseFocusReady },
                initialDelayMs = 70L,
                retryDelayMs = 70L,
                timeoutMs = 1_200L
            )
        }
        LaunchedEffect(searchMode) {
            if (searchMode) {
                requestFocusNow(view = dialogView, requester = searchKeyFr, delayMs = 90L)
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.72f))
                .padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(26.dp))
                    .padding(horizontal = 22.dp, vertical = 18.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (searchMode) "Поиск города" else "Город для погоды",
                            color = KwText,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (searchMode) {
                                "Начните вводить название — подсказки Gismeteo появятся ниже"
                            } else {
                                "Сейчас: ${current.name} · источник Gismeteo"
                            },
                            color = KwTextDim,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                if (!searchMode) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PillButton(
                            text = "Найти другой город",
                            onClick = {
                                query = ""
                                results = emptyList()
                                searchError = false
                                searchMode = true
                            },
                            primary = false,
                            compact = true
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "Популярные города",
                            color = KwTextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.0.sp
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 350.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(popular, key = { _, c -> c.id }) { index, city ->
                            CityTile(
                                city = city,
                                selected = city.id == current.id,
                                focusRequester = if (index == browseFocusIndex) browseFirstFr else null,
                                onFocused = { if (index == browseFocusIndex) browseFocusReady = true },
                                onClick = { onSelect(city) }
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Нет города в списке? Нажмите «Найти другой город» и введите название.",
                            color = KwTextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        PillButton(text = "Закрыть", onClick = onDismiss, primary = false, compact = true)
                    }
                } else {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(KwBg)
                            .border(1.dp, kwHairline(0.12f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = query.ifBlank { "Название города" },
                            color = if (query.isBlank()) KwTextMuted else KwText,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (searching) {
                            Text(
                                text = "Поиск…",
                                color = KwAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TvKeyboardPanel(
                        query = query,
                        onQueryChange = { query = it.take(24) },
                        ru = ru,
                        onToggleLanguage = { ru = !ru },
                        firstKeyFocusRequester = searchKeyFr,
                        onContentFocused = {},
                        maxLength = 24
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 92.dp, max = 180.dp)
                    ) {
                        when {
                            query.trim().length < 2 -> DialogHint("Введите хотя бы 2 буквы названия")
                            searching && results.isEmpty() -> DialogHint("Ищем город…")
                            searchError -> DialogHint("Не удалось связаться с Gismeteo. Проверьте интернет.")
                            results.isEmpty() -> DialogHint("Город не найден — попробуйте другое название")
                            else -> LazyColumn(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                itemsIndexed(results, key = { _, c -> c.id }) { index, city ->
                                    CityResultRow(
                                        city = city,
                                        selected = city.id == current.id,
                                        currentId = current.id,
                                        focusRequester = if (index == 0) firstResultFr else null,
                                        onFocused = { if (index == 0) firstResultFocus = true },
                                        onClick = { onSelect(city) }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PillButton(
                            text = "К списку городов",
                            onClick = { searchMode = false },
                            primary = false,
                            compact = true
                        )
                        Spacer(Modifier.weight(1f))
                        PillButton(text = "Закрыть", onClick = onDismiss, primary = false, compact = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogHint(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = KwTextDim,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun CityTile(
    city: WeatherCity,
    selected: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = tween(120),
        label = "cityTileScale"
    )
    val shape = RoundedCornerShape(13.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Column(
        Modifier
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clip(shape)
            .background(
                when {
                    focused -> KwSurfaceHi
                    selected -> lerp(KwSurface, KwAccent, 0.14f)
                    else -> KwBg
                }
            )
            .border(
                width = if (focused) 2.dp else if (selected) 1.5.dp else 1.dp,
                color = when {
                    focused -> KwText
                    selected -> KwAccent
                    else -> kwHairline(0.09f)
                },
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(
            text = city.name,
            color = KwText,
            fontSize = 13.sp,
            fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = if (selected) "выбран" else city.region.ifBlank { city.country },
            color = if (selected) KwAccent else KwTextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CityResultRow(
    city: WeatherCity,
    selected: Boolean,
    currentId: Int,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.015f else 1f,
        animationSpec = tween(120),
        label = "cityResultScale"
    )
    val shape = RoundedCornerShape(12.dp)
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
                if (it.isFocused) onFocused()
            }
            .clip(shape)
            .background(
                when {
                    focused -> KwSurfaceHi
                    selected -> lerp(KwSurface, KwAccent, 0.12f)
                    else -> KwBg
                }
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> KwText
                    selected -> KwAccent.copy(alpha = 0.7f)
                    else -> kwHairline(0.08f)
                },
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = city.name,
                color = KwText,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (city.region.isNotBlank() || city.country.isNotBlank()) {
                val sub = listOf(city.region, city.country)
                    .filter { it.isNotBlank() && !it.equals(city.name, ignoreCase = true) }
                    .distinct()
                    .joinToString(", ")
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        color = KwTextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (city.id == currentId) {
            Text(
                text = "выбран",
                color = KwAccent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
