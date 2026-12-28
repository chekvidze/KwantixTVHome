package ru.kwantix.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * Не даёт экрану гаснуть и системе считать приложение бездействующим, пока
 * [active] == true (например, во время просмотра каналов или видео).
 * При уходе с экрана возвращает окну прежнее значение флага.
 */
@Composable
fun KeepScreenOn(active: Boolean = true) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        if (!active) return@DisposableEffect onDispose {}
        val wasOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            if (!wasOn) view.keepScreenOn = false
        }
    }
}
