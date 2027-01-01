package ru.kwantix.home

import android.content.Context
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Родительский контроль каналов: 4-значный PIN-код, автоматическая защита
 * каналов 18+ и ручная блокировка отдельных каналов долгим нажатием в «Каналах».
 */
object ParentalControl {
    private const val PREFS = "kwantix_parental_control"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_LOCKED = "locked_channels"
    private const val KEY_BLOCKED_APPS = "blocked_apps"
    private const val KEY_PIN_SETTINGS = "pin_settings"
    private const val KEY_WATCH_LIMIT_MIN = "watch_limit_min"
    private const val KEY_WATCH_USED_MS = "watch_used_ms"
    private const val KEY_WATCH_DAY = "watch_day"
    private const val KEY_LIMIT_BYPASS = "limit_bypass"
    private const val KEY_LIMIT_BYPASS_DAY = "limit_bypass_day"

    const val PIN_LENGTH = 4
    const val UNLOCK_SESSION_MS = 5 * 60_000L

    private val PIN_RE = Regex("^\\d{4}$")
    private val ADULT_RE = Regex(
        "(^|[^0-9a-zа-яё])(" +
            "18\\s*\\+|18\\s*(плюс|plus)|для\\s+взрослых|" +
            "взросл(ый|ая|ое|ые|ого|ому|ым|ых|ыми)|эротик\\w*|" +
            "xxx|adult\\w*|porn\\w*|ночн(ой|ая|ое|ые)\\s+(канал|эфир|показ|клуб)" +
            ")",
        RegexOption.IGNORE_CASE
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun hashPin(pin: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest("kwantix-parental:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun hasPin(context: Context): Boolean =
        !prefs(context).getString(KEY_PIN_HASH, null).isNullOrBlank()

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false) && hasPin(context)

    fun setPin(context: Context, pin: String): Boolean {
        if (!PIN_RE.matches(pin)) return false
        prefs(context).edit().putString(KEY_PIN_HASH, hashPin(pin)).apply()
        return true
    }

    fun verifyPin(context: Context, pin: String): Boolean {
        val saved = prefs(context).getString(KEY_PIN_HASH, null) ?: return false
        return PIN_RE.matches(pin) && hashPin(pin) == saved
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled && !hasPin(context)) return
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun channelKey(channel: HomeChannel): String =
        channel.url.trim().ifEmpty { channel.name.trim() }

    fun isAdultChannel(channel: HomeChannel): Boolean {
        val text = listOf(
            channel.name,
            channel.group,
            channel.currentTitle.orEmpty(),
            channel.currentDesc.orEmpty()
        ).joinToString(" ").lowercase(Locale.ROOT)
        return ADULT_RE.containsMatchIn(text)
    }

    fun manuallyLockedKeys(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_LOCKED, emptySet())?.toSet() ?: emptySet()

    fun isManuallyLocked(context: Context, channel: HomeChannel): Boolean =
        channelKey(channel) in manuallyLockedKeys(context)

    fun setManuallyLocked(context: Context, channel: HomeChannel, locked: Boolean) {
        val next = manuallyLockedKeys(context).toMutableSet()
        val key = channelKey(channel)
        if (key.isEmpty()) return
        if (locked) next.add(key) else next.remove(key)
        prefs(context).edit().putStringSet(KEY_LOCKED, next).apply()
    }

    fun clearManualLocks(context: Context) {
        prefs(context).edit().remove(KEY_LOCKED).apply()
    }

    /** Канал требует PIN-код при включённом родительском контроле. */
    fun isRestricted(context: Context, channel: HomeChannel): Boolean =
        isEnabled(context) && (isAdultChannel(channel) || isManuallyLocked(context, channel))

    // ------------------------------------------------------ blocked apps

    fun blockedApps(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_BLOCKED_APPS, emptySet())?.toSet() ?: emptySet()

    fun setAppBlocked(context: Context, packageName: String, blocked: Boolean) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        val next = blockedApps(context).toMutableSet()
        if (blocked) next.add(pkg) else next.remove(pkg)
        prefs(context).edit().putStringSet(KEY_BLOCKED_APPS, next).apply()
    }

    fun isAppBlocked(context: Context, packageName: String): Boolean =
        isEnabled(context) && packageName in blockedApps(context)

    fun clearBlockedApps(context: Context) {
        prefs(context).edit().remove(KEY_BLOCKED_APPS).apply()
    }

    // ------------------------------------------------------ settings PIN

    fun isSettingsPinEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PIN_SETTINGS, false)

    fun setSettingsPinEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PIN_SETTINGS, enabled).apply()
    }

    // ------------------------------------------------------ daily watch limit

    private fun dayKey(now: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now))

    fun watchLimitMinutes(context: Context): Int =
        prefs(context).getInt(KEY_WATCH_LIMIT_MIN, 0).coerceAtLeast(0)

    fun setWatchLimitMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_WATCH_LIMIT_MIN, minutes.coerceAtLeast(0)).apply()
    }

    fun watchUsedMs(context: Context, now: Long = System.currentTimeMillis()): Long {
        val p = prefs(context)
        val today = dayKey(now)
        if (p.getString(KEY_WATCH_DAY, "") != today) {
            p.edit().putString(KEY_WATCH_DAY, today).putLong(KEY_WATCH_USED_MS, 0L).apply()
            return 0L
        }
        return p.getLong(KEY_WATCH_USED_MS, 0L)
    }

    fun addWatchMs(context: Context, deltaMs: Long, now: Long = System.currentTimeMillis()): Long {
        val p = prefs(context)
        val today = dayKey(now)
        val base = if (p.getString(KEY_WATCH_DAY, "") == today) p.getLong(KEY_WATCH_USED_MS, 0L) else 0L
        val next = base + deltaMs.coerceAtLeast(0L)
        p.edit()
            .putString(KEY_WATCH_DAY, today)
            .putLong(KEY_WATCH_USED_MS, next)
            .apply()
        return next
    }

    fun isLimitBypassedToday(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(context)
        return p.getBoolean(KEY_LIMIT_BYPASS, false) && p.getString(KEY_LIMIT_BYPASS_DAY, "") == dayKey(now)
    }

    fun bypassWatchLimitToday(context: Context, now: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putBoolean(KEY_LIMIT_BYPASS, true)
            .putString(KEY_LIMIT_BYPASS_DAY, dayKey(now))
            .apply()
    }

    fun watchLimitReached(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!isEnabled(context)) return false
        val limit = watchLimitMinutes(context)
        if (limit <= 0) return false
        if (isLimitBypassedToday(context, now)) return false
        return watchUsedMs(context, now) >= limit * 60_000L
    }
}

/** Диалог выбора приложений, которые требуют PIN при запуске. */
@Composable
fun BlockedAppsDialog(
    apps: List<AppItem>,
    blockedPackages: Set<String>,
    onToggle: (AppItem, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val focusTarget = remember { FocusRequester() }
        val dialogView = LocalView.current
        LaunchedEffect(apps.size) {
            requestFocusNow(view = dialogView, requester = focusTarget, delayMs = 60L)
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
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = "Заблокированные приложения",
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "При запуске отмеченных приложений лаунчер попросит PIN родительского контроля",
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(14.dp))
                if (apps.isEmpty()) {
                    Text(
                        text = "Приложения не найдены.",
                        color = KwTextDim,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 14.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(apps, key = { it.packageName }) { app ->
                            val blocked = app.packageName in blockedPackages
                            BlockedAppRow(
                                app = app,
                                blocked = blocked,
                                focusRequester = if (app == apps.first()) focusTarget else null,
                                onToggle = { onToggle(app, !blocked) }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillButton(
                        text = "Закрыть",
                        onClick = onDismiss,
                        primary = apps.isEmpty(),
                        focusRequester = if (apps.isEmpty()) focusTarget else null
                    )
                }
            }
        }
    }
}

@Composable
private fun BlockedAppRow(
    app: AppItem,
    blocked: Boolean,
    focusRequester: FocusRequester?,
    onToggle: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (KwIsLight) KwSurfaceHi.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.05f))
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(KwSurfaceHi),
            contentAlignment = Alignment.Center
        ) {
            if (app.icon != null) {
                Image(
                    bitmap = app.icon,
                    contentDescription = app.label,
                    modifier = Modifier.fillMaxSize(0.8f),
                    contentScale = ContentScale.Fit
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = app.label,
            color = KwText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        PillButton(
            text = if (blocked) "Разблокировать" else "Заблокировать",
            onClick = onToggle,
            primary = blocked,
            compact = true,
            focusRequester = focusRequester
        )
    }
}

/**
 * Экран ввода 4-значного PIN-кода с экранной цифровой клавиатурой (D-pad/пульт)
 * и поддержкой цифр с аппаратной клавиатуры. [validate] проверяет введённый код;
 * при ошибке показывается сообщение и ввод сбрасывается.
 */
@Composable
fun ParentalPinDialog(
    title: String,
    subtitle: String,
    validate: (String) -> Boolean,
    onSuccess: (String) -> Unit,
    onDismiss: () -> Unit,
    errorMessage: String = "Неверный PIN-код",
    initialDelayMs: Long = 40L
) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var focusTick by remember { mutableIntStateOf(0) }
    val firstKeyFr = remember { FocusRequester() }
    val currentValidate by rememberUpdatedState(validate)
    val currentSuccess by rememberUpdatedState(onSuccess)

    fun submitDigit(digit: Char) {
        if (pin.length >= ParentalControl.PIN_LENGTH) return
        val next = pin + digit
        pin = next
        error = null
        if (next.length == ParentalControl.PIN_LENGTH) {
            if (currentValidate(next)) {
                currentSuccess(next)
            } else {
                error = errorMessage
                pin = ""
                focusTick++
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogView = LocalView.current
        LaunchedEffect(focusTick) {
            requestFocusNow(
                view = dialogView,
                requester = firstKeyFr,
                delayMs = if (focusTick == 0) initialDelayMs else 16L
            )
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.78f))
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val code = event.nativeKeyEvent.keyCode
                    val digit: Char? = when {
                        code in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 ->
                            ('0'.code + (code - AndroidKeyEvent.KEYCODE_0)).toChar()
                        code in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 ->
                            ('0'.code + (code - AndroidKeyEvent.KEYCODE_NUMPAD_0)).toChar()
                        else -> null
                    }
                    when {
                        digit != null -> {
                            submitDigit(digit)
                            true
                        }
                        code == AndroidKeyEvent.KEYCODE_DEL ||
                            code == AndroidKeyEvent.KEYCODE_FORWARD_DEL -> {
                            pin = pin.dropLast(1)
                            error = null
                            true
                        }
                        else -> false
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 22.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    color = KwTextDim,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(ParentalControl.PIN_LENGTH) { index ->
                        val filled = index < pin.length
                        Box(
                            Modifier
                                .size(15.dp)
                                .clip(CircleShape)
                                .background(
                                    if (filled) KwText else kwHairline(0.10f)
                                )
                                .border(
                                    1.5.dp,
                                    if (filled) KwText else kwHairline(0.42f),
                                    CircleShape
                                )
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = error ?: "",
                    color = KwRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.height(18.dp)
                )
                Spacer(Modifier.height(6.dp))
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                    listOf("Очистить", "0", "Удалить")
                )
                rows.forEachIndexed { rowIndex, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { label ->
                            val wide = label.length > 1
                            PinPadKey(
                                label = label,
                                wide = wide,
                                focusRequester = if (label == "1") firstKeyFr else null,
                                onClick = {
                                    when (label) {
                                        "Очистить" -> {
                                            pin = ""
                                            error = null
                                        }
                                        "Удалить" -> {
                                            pin = pin.dropLast(1)
                                            error = null
                                        }
                                        else -> submitDigit(label[0])
                                    }
                                }
                            )
                        }
                    }
                    if (rowIndex < rows.lastIndex) Spacer(Modifier.height(8.dp))
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    text = "Отмена",
                    onClick = onDismiss,
                    primary = false,
                    compact = true
                )
            }
        }
    }
}

@Composable
private fun PinPadKey(
    label: String,
    wide: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Box(
        Modifier
            .width(if (wide) 104.dp else 80.dp)
            .height(42.dp)
            .then(frModifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(if (focused) KwText else KwSurfaceHi)
            .border(
                width = 2.dp,
                color = if (focused) KwText else kwHairline(0.10f),
                shape = shape
            )
            .kwClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (focused) KwOnLight else KwText,
            fontSize = if (wide) 12.sp else 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false
        )
    }
}
