package ru.kwantix.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Recommend
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

@Composable
fun AppBackground(modifier: Modifier = Modifier) {
    val gradient = Brush.verticalGradient(
        listOf(KwBgTop, KwBg, KwBgBottom)
    )
    Box(
        modifier
            .fillMaxSize()
            .background(KwBg)
            .drawBehind {
                drawRect(gradient)
            }
    )
}

/** Small clock-only display: time in the top-right corner, no date. */
@Composable
fun ClockBlock(modifier: Modifier = Modifier) {
    val now by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            val wait = 60_000L - (value % 60_000L) + 40L
            delay(wait.coerceAtLeast(250L))
        }
    }
    Text(
        text = formatClock(now),
        color = KwText.copy(alpha = 0.95f),
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        maxLines = 1,
        modifier = modifier
    )
}

/** Clock-only top bar: no launcher title next to the clock. */
@Composable
fun TopBar(modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 30.dp, end = 34.dp, top = 16.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.weight(1f))
        ClockBlock()
    }
}

/** Screen title placed inside the content area (below the clock bar). */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(start = 30.dp, end = 30.dp, top = 0.dp, bottom = 10.dp)
    ) {
        Text(
            text = title,
            color = KwText,
            fontSize = 27.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.4).sp,
            lineHeight = 31.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = KwTextDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun LogoMark(modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val shape = RoundedCornerShape(size * 0.30f)
    Box(
        modifier
            .size(size)
            .shadow(
                elevation = size * 0.16f,
                shape = shape,
                clip = false,
                ambientColor = KwAccent.copy(alpha = 0.30f),
                spotColor = KwAccent.copy(alpha = 0.30f)
            )
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(KwAccentLight, KwAccent, KwAccentDeep)
                )
            )
            .border(1.dp, kwHairline(0.30f), shape),
        contentAlignment = Alignment.Center
    ) {
        // Верхний стеклянный блик.
        Box(
            Modifier
                .matchParentSize()
                .drawBehind {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.26f),
                            0.55f to Color.Transparent,
                            startY = 0f,
                            endY = this.size.height
                        )
                    )
                }
        )
        Text(
            text = "K",
            color = KwOnLight,
            fontSize = (size.value * 0.52f).sp,
            fontWeight = FontWeight.Black
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(size * 0.12f)
                .size(size * 0.15f)
                .clip(CircleShape)
                .background(KwGold)
        )
    }
}

/**
 * Боковое меню: узкая иконочная рейка (68dp) раскрывается в панель (200dp) при фокусе.
 * Фон непрозрачный, чтобы пункты меню не накладывались на контент.
 * Активный пункт — белая пилюля с тёмным содержимым.
 */
@Composable
fun Sidebar(
    expanded: Boolean,
    current: Screen,
    onSelect: (Screen) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val width by animateDpAsState(
        targetValue = if (expanded) 200.dp else 68.dp,
        animationSpec = tween(190),
        label = "sidebarWidth"
    )
    // В свёрнутой панели фокусируемым остаётся только активный раздел: при входе
    // в панель (LEFT/UP из контента) фокус всегда попадает на текущий пункт.
    // Когда панель раскрыта, доступны все пункты для перемещения вверх/вниз.
    val focusManager = LocalFocusManager.current
    val onItemClick: (Screen) -> Unit = { screen ->
        if (screen == current) {
            // Повторное нажатие на активный пункт возвращает фокус в содержимое.
            focusManager.moveFocus(FocusDirection.Right)
        } else {
            onSelect(screen)
        }
    }
    Column(
        modifier
            .width(width)
            .fillMaxHeight()
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .background(KwPanel)
            .clipToBounds()
            .padding(top = 26.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                Screen.Search,
                Screen.Home,
                Screen.Channels,
                Screen.Favourite,
                Screen.Shorts,
                Screen.Recommendations,
                Screen.Store,
                Screen.Apps
            ).forEach { screen ->
                SidebarItem(
                    screen = screen,
                    active = current == screen,
                    expanded = expanded,
                    canFocusItem = expanded || current == screen,
                    onClick = { onItemClick(screen) }
                )
            }
        }
        Spacer(Modifier.weight(1f))
        SidebarItem(
            screen = Screen.Settings,
            active = current == Screen.Settings,
            expanded = expanded,
            canFocusItem = expanded || current == Screen.Settings,
            onClick = { onItemClick(Screen.Settings) }
        )
    }
}

@Composable
private fun SidebarItem(
    screen: Screen,
    active: Boolean,
    expanded: Boolean,
    canFocusItem: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = tween(120),
        label = "menuScale"
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            active -> KwText
            focused -> KwSurfaceHi
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "menuBg"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            active -> KwOnLight
            focused -> KwText
            else -> KwText
        },
        animationSpec = tween(140),
        label = "menuContent"
    )
    val iconColor by animateColorAsState(
        targetValue = when {
            active -> KwOnLight
            focused -> KwText
            else -> KwTextDim
        },
        animationSpec = tween(140),
        label = "menuIcon"
    )
    val interaction = remember { MutableInteractionSource() }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(40.dp)
            .zIndex(if (focused) 1f else 0f)
            .focusProperties { canFocus = canFocusItem }
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .then(
                if (focused && !active) {
                    Modifier.border(2.dp, KwText, RoundedCornerShape(50))
                } else {
                    Modifier
                }
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                MenuIcon(screen, iconColor, Modifier.size(22.dp))
            }
            if (expanded) {
                Spacer(Modifier.width(12.dp))
                Text(
                    text = screen.title,
                    color = contentColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MenuIcon(screen: Screen, tint: Color, modifier: Modifier = Modifier) {
    when (screen) {
        Screen.Search -> Icon(Icons.Outlined.Search, contentDescription = null, modifier = modifier, tint = tint)
        Screen.Home -> Icon(Icons.Outlined.Home, contentDescription = null, modifier = modifier, tint = tint)
        Screen.Channels -> TvGlyph(modifier, tint)
        Screen.Favourite -> Icon(Icons.Outlined.FavoriteBorder, contentDescription = null, modifier = modifier, tint = tint)
        Screen.Shorts -> ShortsGlyph(modifier, tint)
        Screen.Recommendations -> Icon(Icons.Outlined.Recommend, contentDescription = null, modifier = modifier, tint = tint)
        Screen.Store -> Icon(Icons.Outlined.Storefront, contentDescription = null, modifier = modifier, tint = tint)
        Screen.Apps -> AppsGlyph(modifier, tint)
        Screen.Settings -> Icon(Icons.Outlined.Settings, contentDescription = null, modifier = modifier, tint = tint)
    }
}

@Composable
fun TvGlyph(modifier: Modifier = Modifier, tint: Color = KwText) {
    Canvas(modifier) {
        val sw = 2.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(tint, Offset(w * 0.34f, h * 0.18f), Offset(w * 0.5f, h * 0.32f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.66f, h * 0.18f), Offset(w * 0.5f, h * 0.32f), strokeWidth = sw, cap = StrokeCap.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.12f, h * 0.34f),
            size = Size(w * 0.76f, h * 0.48f),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(width = sw)
        )
        drawLine(tint, Offset(w * 0.37f, h * 0.88f), Offset(w * 0.63f, h * 0.88f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
fun ShortsGlyph(modifier: Modifier = Modifier, tint: Color = KwText) {
    Canvas(modifier) {
        val sw = 2.dp.toPx()
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.27f, h * 0.08f),
            size = Size(w * 0.46f, h * 0.84f),
            cornerRadius = CornerRadius(w * 0.16f),
            style = Stroke(width = sw)
        )
        val play = Path().apply {
            moveTo(w * 0.44f, h * 0.36f)
            lineTo(w * 0.65f, h * 0.50f)
            lineTo(w * 0.44f, h * 0.64f)
            close()
        }
        drawPath(play, tint)
    }
}

@Composable
fun AppsGlyph(modifier: Modifier = Modifier, tint: Color = KwText) {
    Canvas(modifier) {
        val gap = size.width * 0.14f
        val cell = (size.width - gap) / 2f
        val r = CornerRadius(cell * 0.28f)
        drawRoundRect(tint, Offset(0f, 0f), Size(cell, cell), r)
        drawRoundRect(tint.copy(alpha = 0.86f), Offset(cell + gap, 0f), Size(cell, cell), r)
        drawRoundRect(tint.copy(alpha = 0.86f), Offset(0f, cell + gap), Size(cell, cell), r)
        drawRoundRect(tint.copy(alpha = 0.62f), Offset(cell + gap, cell + gap), Size(cell, cell), r)
    }
}
