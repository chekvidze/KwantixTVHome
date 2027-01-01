package ru.kwantix.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/** Настройки разделов главного экрана: что показывать, а что скрыть. */
@Composable
fun HomePrefsScreen(
    prefs: HomePrefs,
    onPrefsChange: (HomePrefs) -> Unit,
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val view = LocalView.current
    val firstFr = remember { FocusRequester() }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = firstFr, delayMs = 60L)
    }
    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(
            title = "Главный экран",
            subtitle = "Выберите, какие разделы показывать на главной"
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp)
        ) {
            HomePrefToggleRow(
                title = "Hero и рекомендации",
                description = "Большая карточка рекомендации с постером, описанием и кнопкой «Смотреть»",
                checked = prefs.showHero,
                onClick = { onPrefsChange(prefs.copy(showHero = !prefs.showHero)) },
                focusRequester = firstFr,
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            HomePrefToggleRow(
                title = "Плитки приложений",
                description = "Ряд «Приложения» с плитками и кнопкой «Все приложения»",
                checked = prefs.showApps,
                onClick = { onPrefsChange(prefs.copy(showApps = !prefs.showApps)) },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            HomePrefToggleRow(
                title = "Погода",
                description = "Погода Gismeteo в плашке рядом с часами",
                checked = prefs.showWeather,
                onClick = { onPrefsChange(prefs.copy(showWeather = !prefs.showWeather)) },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            HomePrefToggleRow(
                title = "Часы",
                description = "Текущее время в правом верхнем углу главной",
                checked = prefs.showClock,
                onClick = { onPrefsChange(prefs.copy(showClock = !prefs.showClock)) },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            HomePrefToggleRow(
                title = "Заставка ожидания",
                description = "Через 2 минуты бездействия на главной показывать часы, погоду и дату",
                checked = prefs.showScreensaver,
                onClick = { onPrefsChange(prefs.copy(showScreensaver = !prefs.showScreensaver)) },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(10.dp))
            HomePrefToggleRow(
                title = "Показать все разделы",
                description = "Вернуть стандартный вид главного экрана",
                checked = false,
                reset = true,
                onClick = { onPrefsChange(HomePrefs()) },
                onFocused = onContentFocused
            )
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(KwSurface.copy(alpha = 0.6f))
                    .border(1.dp, kwHairline(0.07f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 18.dp, vertical = 13.dp)
            ) {
                Text(
                    text = "Если скрыть hero, плитки, погоду и часы, на главной останется кнопка быстрого перехода к этим настройкам.",
                    color = KwTextDim,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                PillButton(
                    text = "Готово",
                    onClick = onClose,
                    primary = true,
                    compact = true
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun HomePrefToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    reset: Boolean = false
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.012f else 1f,
        animationSpec = tween(140),
        label = "homePrefScale"
    )
    val shape = RoundedCornerShape(18.dp)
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
                if (it.isFocused) onFocused?.invoke()
            }
            .clip(shape)
            .background(if (focused) KwSurfaceHi else KwSurface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KwText else kwHairline(0.07f),
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = KwText,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = description,
                color = KwTextDim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(16.dp))
        if (reset) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (focused) KwText else kwHairline(0.12f))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "Сбросить",
                    color = if (focused) KwOnLight else KwText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        } else {
            StatusChip(
                text = if (checked) "Включено" else "Скрыто",
                color = if (checked) KwGreen else KwGold
            )
        }
    }
}
