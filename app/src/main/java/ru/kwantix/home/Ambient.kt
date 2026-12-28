package ru.kwantix.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Живой фон лаунчера: вертикальный градиент темы и несколько медленно
 * дрейфующих цветовых пятен. Анимация читается в фазе отрисовки, поэтому
 * не вызывает рекомпозиций; фон приглушён, чтобы не мешать карточкам.
 */
@Composable
fun LivingBackground(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "livingBg")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI.toFloat()),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 30_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "livingBgPhase"
    )
    val bgTop = KwBgTop
    val bg = KwBg
    val bgBottom = KwBgBottom
    val accent = KwAccent
    val accentLight = KwAccentLight
    val gold = KwGold
    val isLight = KwIsLight
    val isAmoled = bgTop == Color.Black && bg == Color.Black && bgBottom == Color.Black

    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(bgTop, bg, bgBottom)))
                val w = size.width
                val h = size.height
                val minDim = minOf(w, h)
                val p = phase
                val baseAlpha = when {
                    isLight -> 0.22f
                    isAmoled -> 0.055f
                    else -> 0.14f
                }

                // Пятно 1: акцент, дрейфует по большой петле в верхней левой части.
                val c1 = Offset(
                    x = w * (0.24f + 0.12f * cos(p)),
                    y = h * (0.30f + 0.13f * sin(p * 0.9f))
                )
                val r1 = minDim * (0.72f + 0.08f * sin(p * 1.2f))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = baseAlpha), accent.copy(alpha = 0f)),
                        center = c1,
                        radius = r1
                    ),
                    radius = r1,
                    center = c1
                )

                // Пятно 2: светлый акцент, движется в противофазе справа.
                val c2 = Offset(
                    x = w * (0.82f + 0.10f * sin(p * 0.8f + 1.1f)),
                    y = h * (0.34f + 0.16f * cos(p * 0.7f))
                )
                val r2 = minDim * (0.66f + 0.07f * cos(p * 1.1f))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentLight.copy(alpha = baseAlpha * 0.85f),
                            accentLight.copy(alpha = 0f)
                        ),
                        center = c2,
                        radius = r2
                    ),
                    radius = r2,
                    center = c2
                )

                // Пятно 3: тёплый блик внизу, самый слабый.
                val c3 = Offset(
                    x = w * (0.62f + 0.16f * cos(p * 0.6f + 2.2f)),
                    y = h * (0.88f + 0.08f * sin(p * 0.8f + 0.5f))
                )
                val r3 = minDim * (0.58f + 0.06f * sin(p + 0.7f))
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            gold.copy(alpha = baseAlpha * 0.45f),
                            gold.copy(alpha = 0f)
                        ),
                        center = c3,
                        radius = r3
                    ),
                    radius = r3,
                    center = c3
                )

                // Мягкая виньетка по краям для глубины.
                val edge = (if (isLight) Color.Black else Color.Black).copy(
                    alpha = if (isLight) 0.05f else 0.22f
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Transparent, edge),
                        center = Offset(w * 0.5f, h * 0.48f),
                        radius = maxOf(w, h) * 0.78f
                    )
                )
            }
    )
}

/** Заставка при запуске: логотип Kwantix с мягким свечением и плавным исчезновением. */
@Composable
fun SplashOverlay(onFinished: () -> Unit) {
    val screenAlpha = remember { Animatable(1f) }
    val contentAlpha = remember { Animatable(0f) }
    val logoScale = remember { Animatable(0.84f) }

    LaunchedEffect(Unit) {
        launch { contentAlpha.animateTo(1f, tween(420)) }
        launch { logoScale.animateTo(1f, tween(560, easing = FastOutSlowInEasing)) }
        delay(1_320L)
        screenAlpha.animateTo(0f, tween(380))
        onFinished()
    }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = screenAlpha.value }
            .background(Brush.verticalGradient(listOf(KwBgTop, KwBg, KwBgBottom)))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Цветное свечение позади логотипа.
        Box(
            Modifier
                .size(420.dp)
                .drawBehind {
                    val r = size.minDimension / 2f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                KwAccent.copy(alpha = if (KwIsLight) 0.20f else 0.22f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = r
                        ),
                        radius = r,
                        center = center
                    )
                }
        )
        Column(
            Modifier.graphicsLayer {
                alpha = contentAlpha.value
                scaleX = logoScale.value
                scaleY = logoScale.value
            },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LogoMark(size = 108.dp)
            Spacer(Modifier.height(22.dp))
            Text(
                text = "Kwantix",
                color = KwText,
                fontSize = 42.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-1).sp,
                maxLines = 1
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "TV HOME",
                color = KwAccent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 5.sp,
                maxLines = 1
            )
        }
        Text(
            text = "Загрузка…",
            color = KwTextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 34.dp)
                .graphicsLayer { alpha = contentAlpha.value }
        )
    }
}

/** Заставка ожидания: большие часы, дата, погода, логотип и подсказка. */
@Composable
fun ScreensaverOverlay(
    weather: WeatherNow?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            val wait = 1_000L - (value % 1_000L) + 20L
            delay(wait.coerceAtLeast(250L))
        }
    }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        appear.animateTo(1f, tween(460, easing = FastOutSlowInEasing))
    }
    val pulse by rememberInfiniteTransition(label = "screensaverPulse").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "screensaverHintPulse"
    )

    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = appear.value }
            .pointerInput(Unit) {
                detectTapGestures(onPress = { onDismiss() })
            }
    ) {
        LivingBackground(Modifier.fillMaxSize())
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    if (KwIsLight) {
                        Brush.verticalGradient(
                            listOf(
                                KwBg.copy(alpha = 0.52f),
                                KwBg.copy(alpha = 0.76f)
                            )
                        )
                    } else {
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.24f),
                                Color.Black.copy(alpha = 0.54f)
                            )
                        )
                    }
                )
        )
        Box(Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 36.dp)) {
            Row(
                Modifier.align(Alignment.TopStart),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LogoMark(size = 34.dp)
                Spacer(Modifier.size(10.dp))
                Text(
                    text = "Kwantix TV Home",
                    color = KwTextDim,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                    maxLines = 1
                )
            }

            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = formatClock(now),
                    color = KwText,
                    fontSize = 104.sp,
                    lineHeight = 110.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-2).sp,
                    maxLines = 1
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = formatDateFullRu(now).replaceFirstChar { it.uppercase() },
                    color = KwTextDim,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
                if (weather != null) {
                    Spacer(Modifier.height(28.dp))
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                Brush.verticalGradient(
                                    if (KwIsLight) {
                                        listOf(
                                            Color.White.copy(alpha = 0.88f),
                                            Color(0xFFE6ECF5).copy(alpha = 0.72f)
                                        )
                                    } else {
                                        listOf(
                                            Color.White.copy(alpha = 0.14f),
                                            Color.White.copy(alpha = 0.05f)
                                        )
                                    }
                                )
                            )
                            .border(1.dp, kwHairline(0.22f), RoundedCornerShape(50))
                            .padding(horizontal = 22.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        WeatherGlyph(
                            icon = weather.icon,
                            description = weather.description,
                            modifier = Modifier.size(38.dp)
                        )
                        Spacer(Modifier.size(12.dp))
                        Text(
                            text = formatTemp(weather.tempC),
                            color = KwText,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1
                        )
                        Spacer(Modifier.size(12.dp))
                        Column {
                            if (weather.description.isNotBlank()) {
                                Text(
                                    text = weather.description,
                                    color = KwText,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = weather.cityName,
                                color = KwTextDim,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Text(
                text = "Нажмите любую кнопку, чтобы вернуться",
                color = KwTextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = pulse }
            )
        }
    }
}
