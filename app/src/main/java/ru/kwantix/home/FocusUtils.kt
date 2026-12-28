package ru.kwantix.home

import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.delay

/**
 * Быстрый запрос фокуса: ждём окно и первый кадр, а затем повторяем запрос
 * только пока нужный элемент реально не получил фокус. Это заменяет длинные
 * «слепые» циклы (до 60 попыток), из-за которых фокус на ТВ появлялся с задержкой.
 */
suspend fun requestFocusWhenReady(
    view: View,
    requester: FocusRequester,
    isFocused: () -> Boolean,
    initialDelayMs: Long = 32L,
    retryDelayMs: Long = 64L,
    timeoutMs: Long = 1_500L
): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    withFrameNanos { }
    if (initialDelayMs > 0L) delay(initialDelayMs)
    while (!isFocused() && SystemClock.uptimeMillis() < deadline) {
        if (view.hasWindowFocus()) {
            runCatching { requester.requestFocus() }
        }
        withFrameNanos { }
        delay(retryDelayMs)
    }
    return isFocused()
}

/** Один запрос фокуса после короткой задержки и готовности окна (для диалогов и возвратов). */
suspend fun requestFocusNow(
    view: View,
    requester: FocusRequester,
    delayMs: Long = 32L
) {
    withFrameNanos { }
    if (delayMs > 0L) delay(delayMs)
    var waits = 0
    while (!view.hasWindowFocus() && waits < 16) {
        withFrameNanos { }
        delay(16L)
        waits++
    }
    runCatching { requester.requestFocus() }
}
