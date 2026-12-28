package ru.kwantix.home

import android.content.Context
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.abs

/** Набор цветов темы оформления лаунчера. */
data class KwPalette(
    val bgTop: Color,
    val bg: Color,
    val bgBottom: Color,
    val panel: Color,
    val surface: Color,
    val surfaceHi: Color,
    val border: Color,
    val text: Color,
    val textDim: Color,
    val textMuted: Color,
    val accent: Color,
    val accentLight: Color,
    val accentDeep: Color,
    val gold: Color,
    val green: Color,
    val red: Color,
    val heroBase: Color,
    val rating: Color,
    val onLight: Color,
    val isLight: Boolean = false
)

private val DARK_PALETTE = KwPalette(
    bgTop = Color(0xFF101012),
    bg = Color(0xFF0B0B0C),
    bgBottom = Color(0xFF08080A),
    panel = Color(0xFF151517),
    surface = Color(0xFF1B1B1D),
    surfaceHi = Color(0xFF2B2B2E),
    border = Color(0xFF343438),
    text = Color(0xFFF5F5F7),
    textDim = Color(0xFFB3B3B8),
    textMuted = Color(0xFF7D7D84),
    accent = Color(0xFFFFFFFF),
    accentLight = Color(0xFFFFFFFF),
    accentDeep = Color(0xFFD9D9DE),
    gold = Color(0xFFFFC857),
    green = Color(0xFF5AD469),
    red = Color(0xFFFF5C5C),
    heroBase = Color(0xFF0B0B0C),
    rating = Color(0xFF5AD469),
    onLight = Color(0xFF111113)
)

private val AMOLED_PALETTE = KwPalette(
    bgTop = Color(0xFF000000),
    bg = Color(0xFF000000),
    bgBottom = Color(0xFF000000),
    panel = Color(0xFF000000),
    surface = Color(0xFF0A0A0B),
    surfaceHi = Color(0xFF17171A),
    border = Color(0xFF2A2A2E),
    text = Color(0xFFFFFFFF),
    textDim = Color(0xFFB8B8BF),
    textMuted = Color(0xFF7C7C85),
    accent = Color(0xFFFFFFFF),
    accentLight = Color(0xFFFFFFFF),
    accentDeep = Color(0xFFE6E6EA),
    gold = Color(0xFFFFC857),
    green = Color(0xFF5AD469),
    red = Color(0xFFFF5C5C),
    heroBase = Color(0xFF000000),
    rating = Color(0xFF5AD469),
    onLight = Color(0xFF0A0A0A)
)

private val GRAPHITE_PALETTE = KwPalette(
    bgTop = Color(0xFF101822),
    bg = Color(0xFF090D13),
    bgBottom = Color(0xFF05080C),
    panel = Color(0xFF10161F),
    surface = Color(0xFF161E29),
    surfaceHi = Color(0xFF263243),
    border = Color(0xFF354457),
    text = Color(0xFFF4F7FB),
    textDim = Color(0xFFB6C1CF),
    textMuted = Color(0xFF7E8A99),
    accent = Color(0xFF8CC8FF),
    accentLight = Color(0xFFA9D6FF),
    accentDeep = Color(0xFFC7E4FF),
    gold = Color(0xFFFFC857),
    green = Color(0xFF5AD489),
    red = Color(0xFFFF6B6B),
    heroBase = Color(0xFF090D13),
    rating = Color(0xFF5AD489),
    onLight = Color(0xFF0A1118)
)

private val NIGHT_BLUE_PALETTE = KwPalette(
    bgTop = Color(0xFF131735),
    bg = Color(0xFF090B1B),
    bgBottom = Color(0xFF050611),
    panel = Color(0xFF10142A),
    surface = Color(0xFF171D38),
    surfaceHi = Color(0xFF28335C),
    border = Color(0xFF39467A),
    text = Color(0xFFF3F5FF),
    textDim = Color(0xFFB5BCE2),
    textMuted = Color(0xFF7F88B6),
    accent = Color(0xFF95ADFF),
    accentLight = Color(0xFFB2C2FF),
    accentDeep = Color(0xFFD0DAFF),
    gold = Color(0xFFFFD166),
    green = Color(0xFF63D692),
    red = Color(0xFFFF6B7A),
    heroBase = Color(0xFF090B1B),
    rating = Color(0xFF63D692),
    onLight = Color(0xFF0C1024)
)

private val COLD_BLUE_PALETTE = KwPalette(
    bgTop = Color(0xFF0D1F35),
    bg = Color(0xFF071322),
    bgBottom = Color(0xFF040B14),
    panel = Color(0xFF0A1929),
    surface = Color(0xFF0F2438),
    surfaceHi = Color(0xFF1A3A58),
    border = Color(0xFF2A527A),
    text = Color(0xFFF2F8FF),
    textDim = Color(0xFFB6CCE2),
    textMuted = Color(0xFF7E9AB6),
    accent = Color(0xFF5FB3FF),
    accentLight = Color(0xFF8ACBFF),
    accentDeep = Color(0xFFBFE3FF),
    gold = Color(0xFFFFD166),
    green = Color(0xFF5AD692),
    red = Color(0xFFFF6B7A),
    heroBase = Color(0xFF071322),
    rating = Color(0xFF5AD692),
    onLight = Color(0xFF06121F)
)

private val EMERALD_PALETTE = KwPalette(
    bgTop = Color(0xFF0D1D14),
    bg = Color(0xFF06100B),
    bgBottom = Color(0xFF040A07),
    panel = Color(0xFF0D1912),
    surface = Color(0xFF13241A),
    surfaceHi = Color(0xFF223A2B),
    border = Color(0xFF30513C),
    text = Color(0xFFF2FBF5),
    textDim = Color(0xFFB2CBBD),
    textMuted = Color(0xFF7C9888),
    accent = Color(0xFF7CE2A4),
    accentLight = Color(0xFF98EDB9),
    accentDeep = Color(0xFFBAF3D0),
    gold = Color(0xFFFFC857),
    green = Color(0xFF6FE39B),
    red = Color(0xFFFF6B6B),
    heroBase = Color(0xFF06100B),
    rating = Color(0xFF6FE39B),
    onLight = Color(0xFF08130D)
)

private val AMBER_PALETTE = KwPalette(
    bgTop = Color(0xFF1C150D),
    bg = Color(0xFF100C08),
    bgBottom = Color(0xFF090604),
    panel = Color(0xFF1A130D),
    surface = Color(0xFF241A12),
    surfaceHi = Color(0xFF3A2B1E),
    border = Color(0xFF523D2A),
    text = Color(0xFFFFF6EC),
    textDim = Color(0xFFD4C0AA),
    textMuted = Color(0xFF9C8773),
    accent = Color(0xFFFFB45E),
    accentLight = Color(0xFFFFC885),
    accentDeep = Color(0xFFFFD6A6),
    gold = Color(0xFFFFC857),
    green = Color(0xFF7BD88F),
    red = Color(0xFFFF6B6B),
    heroBase = Color(0xFF100C08),
    rating = Color(0xFF7BD88F),
    onLight = Color(0xFF1B120A)
)

private val LIGHT_PALETTE = KwPalette(
    bgTop = Color(0xFFF7F9FD),
    bg = Color(0xFFEEF2F8),
    bgBottom = Color(0xFFE3E9F2),
    panel = Color(0xFFFFFFFF),
    surface = Color(0xFFFFFFFF),
    surfaceHi = Color(0xFFE5EBF4),
    border = Color(0xFFC5CFDD),
    text = Color(0xFF10131A),
    textDim = Color(0xFF4B5565),
    textMuted = Color(0xFF7C8698),
    accent = Color(0xFF2563EB),
    accentLight = Color(0xFF1D4ED8),
    accentDeep = Color(0xFF1E40AF),
    gold = Color(0xFFC98A04),
    green = Color(0xFF1E9E57),
    red = Color(0xFFD64545),
    heroBase = Color(0xFFEEF2F8),
    rating = Color(0xFF1E9E57),
    onLight = Color(0xFFFFFFFF),
    isLight = true
)

enum class KwThemeOption(val title: String, val palette: KwPalette) {
    DARK("Тёмная", DARK_PALETTE),
    AMOLED("AMOLED-чёрная", AMOLED_PALETTE),
    NIGHT_BLUE("Ночь", NIGHT_BLUE_PALETTE),
    GRAPHITE("Графит", GRAPHITE_PALETTE),
    COLD_BLUE("Холодный синий", COLD_BLUE_PALETTE),
    AMBER("Тёплый янтарь", AMBER_PALETTE),
    EMERALD("Изумруд", EMERALD_PALETTE),
    LIGHT("Дневная", LIGHT_PALETTE)
}

// Активная палитра: значения обновляет KwThemeManager, а Compose следит за изменениями.
var KwBgTop: Color by mutableStateOf(DARK_PALETTE.bgTop)
    private set
var KwBg: Color by mutableStateOf(DARK_PALETTE.bg)
    private set
var KwBgBottom: Color by mutableStateOf(DARK_PALETTE.bgBottom)
    private set
var KwPanel: Color by mutableStateOf(DARK_PALETTE.panel)
    private set
var KwSurface: Color by mutableStateOf(DARK_PALETTE.surface)
    private set
var KwSurfaceHi: Color by mutableStateOf(DARK_PALETTE.surfaceHi)
    private set
var KwBorder: Color by mutableStateOf(DARK_PALETTE.border)
    private set
var KwText: Color by mutableStateOf(DARK_PALETTE.text)
    private set
var KwTextDim: Color by mutableStateOf(DARK_PALETTE.textDim)
    private set
var KwTextMuted: Color by mutableStateOf(DARK_PALETTE.textMuted)
    private set
var KwAccent: Color by mutableStateOf(DARK_PALETTE.accent)
    private set
var KwAccentLight: Color by mutableStateOf(DARK_PALETTE.accentLight)
    private set
var KwAccentDeep: Color by mutableStateOf(DARK_PALETTE.accentDeep)
    private set
var KwGold: Color by mutableStateOf(DARK_PALETTE.gold)
    private set
var KwGreen: Color by mutableStateOf(DARK_PALETTE.green)
    private set
var KwRed: Color by mutableStateOf(DARK_PALETTE.red)
    private set
var KwHeroBase: Color by mutableStateOf(DARK_PALETTE.heroBase)
    private set
var KwRating: Color by mutableStateOf(DARK_PALETTE.rating)
    private set
var KwOnLight: Color by mutableStateOf(DARK_PALETTE.onLight)
    private set
var KwIsLight: Boolean by mutableStateOf(DARK_PALETTE.isLight)
    private set

/** Тонкая линия/граница, заметная и на тёмной, и на светлой теме. */
fun kwHairline(alpha: Float): Color =
    if (KwIsLight) Color.Black.copy(alpha = (alpha * 1.15f).coerceAtMost(1f))
    else Color.White.copy(alpha = alpha)

/** Полупрозрачная «стеклянная» подложка кнопок и пилюль. */
fun kwGlassWhite(alpha: Float): Color = Color.White.copy(alpha = alpha)

/** Затемнение фона диалогов/панелей поверх контента: на светлой теме мягче. */
fun kwScrim(alpha: Float = 0.72f): Color =
    if (KwIsLight) Color.Black.copy(alpha = (alpha * 0.46f).coerceAtLeast(0.22f))
    else Color.Black.copy(alpha = alpha)

/** Выбор и сохранение темы оформления. */
object KwThemeManager {
    private const val PREFS = "kwantix_theme"
    private const val KEY_THEME = "theme"

    var current by mutableStateOf(KwThemeOption.DARK)
        private set

    fun load(context: Context) {
        val stored = try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_THEME, null)
        } catch (_: Exception) {
            null
        }
        val option = KwThemeOption.entries.firstOrNull { it.name == stored } ?: KwThemeOption.DARK
        apply(option)
    }

    fun select(context: Context, option: KwThemeOption) {
        apply(option)
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_THEME, option.name)
                .apply()
        } catch (_: Exception) {
        }
    }

    private fun apply(option: KwThemeOption) {
        val p = option.palette
        KwBgTop = p.bgTop
        KwBg = p.bg
        KwBgBottom = p.bgBottom
        KwPanel = p.panel
        KwSurface = p.surface
        KwSurfaceHi = p.surfaceHi
        KwBorder = p.border
        KwText = p.text
        KwTextDim = p.textDim
        KwTextMuted = p.textMuted
        KwAccent = p.accent
        KwAccentLight = p.accentLight
        KwAccentDeep = p.accentDeep
        KwGold = p.gold
        KwGreen = p.green
        KwRed = p.red
        KwHeroBase = p.heroBase
        KwRating = p.rating
        KwOnLight = p.onLight
        KwIsLight = p.isLight
        current = option
    }
}

enum class Screen(val title: String) {
    Search("Поиск"),
    Home("Главная"),
    Channels("Каналы"),
    Favourite("Любимое"),
    Shorts("Шортсы"),
    Recommendations("Рекомендации"),
    Store("Магазин"),
    Apps("Приложения"),
    Settings("Настройки")
}

/**
 * On Android TV Compose defaults to a "pivot" bring-into-view spec that parks the focused
 * item at 30% of the viewport and cuts off the hero at startup. Scroll only as far as needed
 * to keep the focused item fully visible (same behavior as phones/tablets).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
object EdgeBringIntoViewSpec : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (containerSize <= 0f) return 0f
        val end = offset + size
        if (offset >= 0f && end <= containerSize) return 0f
        if (offset < 0f && end > containerSize) return 0f
        return if (abs(offset) < abs(end - containerSize)) offset else end - containerSize
    }
}

@Composable
fun KwantixTheme(content: @Composable () -> Unit) {
    val colors = if (KwIsLight) {
        lightColorScheme(
            primary = KwAccent,
            onPrimary = KwOnLight,
            background = KwBg,
            surface = KwSurface,
            onBackground = KwText,
            onSurface = KwText
        )
    } else {
        darkColorScheme(
            primary = KwAccent,
            onPrimary = KwOnLight,
            background = KwBg,
            surface = KwSurface,
            onBackground = KwText,
            onSurface = KwText
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

fun formatClock(now: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = now }
    return String.format(
        Locale.US,
        "%02d:%02d",
        c.get(Calendar.HOUR_OF_DAY),
        c.get(Calendar.MINUTE)
    )
}

fun formatDateRu(now: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = now }
    val months = arrayOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря"
    )
    val days = arrayOf("вс", "пн", "вт", "ср", "чт", "пт", "сб")
    val dow = days[c.get(Calendar.DAY_OF_WEEK) - 1]
    val month = months[c.get(Calendar.MONTH)]
    return "$dow, ${c.get(Calendar.DAY_OF_MONTH)} $month"
}

fun formatDateFullRu(now: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = now }
    val months = arrayOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря"
    )
    val days = arrayOf(
        "воскресенье", "понедельник", "вторник", "среда",
        "четверг", "пятница", "суббота"
    )
    val dow = days[c.get(Calendar.DAY_OF_WEEK) - 1]
    return "$dow, ${c.get(Calendar.DAY_OF_MONTH)} ${months[c.get(Calendar.MONTH)]}"
}

fun pluralRu(n: Int, one: String, few: String, many: String): String {
    val m10 = n % 10
    val m100 = n % 100
    return when {
        m10 == 1 && m100 != 11 -> one
        m10 in 2..4 && m100 !in 12..14 -> few
        else -> many
    }
}

fun formatDuration(ms: Long): String {
    val totalMinutes = max(1L, ms / 60000L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (hours > 0L) "$hours ч $minutes мин" else "$minutes мин"
}

/** Compact duration for "played today" labels: "45 мин", "1 ч 20 мин", "<1 мин". */
fun formatPlayedToday(ms: Long): String {
    if (ms <= 0L) return "0 мин"
    if (ms < 60_000L) return "<1 мин"
    val totalMinutes = ms / 60_000L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (hours > 0L) "$hours ч $minutes мин" else "$minutes мин"
}
