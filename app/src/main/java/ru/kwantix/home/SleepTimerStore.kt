package ru.kwantix.home

import android.content.Context
import kotlin.math.ceil

/**
 * Таймер сна: хранит момент срабатывания в SharedPreferences, поэтому переживает
 * перезапуск экрана и плеера. Режим «до конца передачи» сначала ждёт окончания
 * текущей передачи (или ставит дедлайн сразу, если передача уже идёт).
 */
object SleepTimerStore {
    private const val PREFS = "kwantix_sleep_timer"
    private const val KEY_DEADLINE = "deadline_ms"
    private const val KEY_UNTIL_PROGRAM = "until_program_end"
    private const val KEY_MINUTES = "minutes"

    val DURATIONS_MIN: List<Int> = listOf(15, 30, 60, 120)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun deadline(context: Context): Long =
        prefs(context).getLong(KEY_DEADLINE, 0L)

    fun isUntilProgramEnd(context: Context): Boolean =
        prefs(context).getBoolean(KEY_UNTIL_PROGRAM, false)

    fun minutes(context: Context): Int =
        prefs(context).getInt(KEY_MINUTES, 0)

    fun setMinutes(context: Context, minutes: Int) {
        val deadline = System.currentTimeMillis() + minutes * 60_000L
        prefs(context).edit()
            .putLong(KEY_DEADLINE, deadline)
            .putBoolean(KEY_UNTIL_PROGRAM, false)
            .putInt(KEY_MINUTES, minutes)
            .apply()
    }

    fun setDeadline(context: Context, deadlineMs: Long, untilProgramEnd: Boolean) {
        prefs(context).edit()
            .putLong(KEY_DEADLINE, deadlineMs)
            .putBoolean(KEY_UNTIL_PROGRAM, untilProgramEnd)
            .putInt(KEY_MINUTES, 0)
            .apply()
    }

    /** Режим «до конца передачи» выбран, но конкретный дедлайн ещё не известен. */
    fun setUntilProgramEnd(context: Context) {
        prefs(context).edit()
            .putLong(KEY_DEADLINE, 0L)
            .putBoolean(KEY_UNTIL_PROGRAM, true)
            .putInt(KEY_MINUTES, 0)
            .apply()
    }

    fun awaitingProgramEnd(context: Context): Boolean {
        val p = prefs(context)
        return p.getBoolean(KEY_UNTIL_PROGRAM, false) && p.getLong(KEY_DEADLINE, 0L) <= 0L
    }

    fun clear(context: Context) {
        prefs(context).edit()
            .remove(KEY_DEADLINE)
            .remove(KEY_UNTIL_PROGRAM)
            .remove(KEY_MINUTES)
            .apply()
    }

    fun hasActive(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val d = deadline(context)
        return d > now || isUntilProgramEnd(context)
    }

    fun isExpired(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val d = deadline(context)
        return d in 1..now
    }

    fun remainingMs(context: Context, now: Long = System.currentTimeMillis()): Long =
        (deadline(context) - now).coerceAtLeast(0L)

    fun formatRemaining(ms: Long): String {
        val totalSec = ceil(ms.coerceAtLeast(0L) / 1000.0).toLong()
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) {
            "%d:%02d:%02d".format(h, m, s)
        } else {
            "%d:%02d".format(m, s)
        }
    }

    fun humanRemaining(ms: Long): String {
        val totalMinutes = ceil(ms.coerceAtLeast(0L) / 60_000.0).toInt().coerceAtLeast(1)
        return if (totalMinutes >= 60) {
            val h = totalMinutes / 60
            val m = totalMinutes % 60
            if (m > 0) "$h ч $m мин" else "$h ч"
        } else {
            "$totalMinutes ${pluralRu(totalMinutes, "минута", "минуты", "минут")}"
        }
    }

    fun durationLabel(minutes: Int): String = when (minutes) {
        60 -> "1 час"
        120 -> "2 часа"
        180 -> "3 часа"
        else -> "$minutes ${pluralRu(minutes, "минута", "минуты", "минут")}"
    }
}
