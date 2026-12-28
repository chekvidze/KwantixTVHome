package ru.kwantix.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Click + optional long-press (DPAD center hold or touch hold) on cards. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.kwClickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return if (onLongClick != null) {
        this.combinedClickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        this.clickable(interactionSource = interaction, indication = null, onClick = onClick)
    }
}

/** Loads a poster (channels featured or Watch Next) off the main thread; caches in memory and on disk. */
@Composable
fun rememberPoster(uri: String?): ImageBitmap? {
    val context = LocalContext.current
    val poster by produceState<ImageBitmap?>(
        initialValue = uri?.let { PosterLoader.cached(it) },
        key1 = uri
    ) {
        val u = uri
        // При смене uri сбрасываем старую картинку, иначе остаётся логотип
        // предыдущего канала, пока не загрузится новый.
        value = u?.let { PosterLoader.cached(it) }
        if (value == null && !u.isNullOrBlank()) {
            value = withContext(Dispatchers.IO) { PosterLoader.load(context, u) }
        }
    }
    return poster
}

/**
 * Channel logos are small: decode them at a reduced size and keep them in a separate
 * memory cache, so the grid does not decode full-size posters on every scroll step.
 */
@Composable
fun rememberChannelLogo(uri: String?): ImageBitmap? {
    val context = LocalContext.current
    val logo by produceState<ImageBitmap?>(
        initialValue = uri?.let { LogoLoader.cached(it) },
        key1 = uri
    ) {
        val u = uri
        value = u?.let { LogoLoader.cached(it) }
        if (value == null && !u.isNullOrBlank()) {
            value = LogoLoader.load(context, u)
        }
    }
    return logo
}

@Composable
fun AppCard(
    app: AppItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    compact: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = tween(130),
        label = "appCardScale"
    )
    val shape = RoundedCornerShape(if (compact) 12.dp else 14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

    Column(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused?.invoke()
            }
            .kwClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(KwSurface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) KwText else kwHairline(0.10f),
                    shape = shape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (app.banner != null) {
                Image(
                    bitmap = app.banner,
                    contentDescription = app.label,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else if (app.icon != null) {
                Image(
                    bitmap = app.icon,
                    contentDescription = app.label,
                    modifier = Modifier
                        .fillMaxHeight(if (compact) 0.56f else 0.62f)
                        .aspectRatio(1f),
                    contentScale = ContentScale.Fit
                )
            } else {
                Box(
                    Modifier
                        .size(if (compact) 36.dp else 50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(kwHairline(0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = app.label.take(1).uppercase(),
                        color = KwText,
                        fontSize = if (compact) 17.sp else 23.sp,
                        fontWeight = FontWeight.Black
                    )
                }
            }
            if (badge != null) {
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(if (compact) 6.dp else 8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF111113).copy(alpha = 0.86f))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(KwGold)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = badge,
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(Modifier.height(if (compact) 5.dp else 7.dp))
        Text(
            text = app.label,
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = if (compact) 12.sp else 13.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        )
    }
}

@Composable
fun AllAppsCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = tween(130),
        label = "allAppsScale"
    )
    val shape = RoundedCornerShape(if (compact) 12.dp else 14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier

    Column(
        modifier
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused?.invoke()
            }
            .kwClickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(KwSurface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) KwText else kwHairline(0.10f),
                    shape = shape
                ),
            contentAlignment = Alignment.Center
        ) {
            AppsGlyph(
                modifier = Modifier.size(if (compact) 28.dp else 34.dp),
                tint = KwText.copy(alpha = 0.92f)
            )
        }
        Spacer(Modifier.height(if (compact) 5.dp else 7.dp))
        Text(
            text = "Все приложения",
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = if (compact) 12.sp else 13.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        )
    }
}

/**
 * Liquid glass pill button: многослойное полупрозрачное стекло — градиентная заливка,
 * верхний блик, тонкая светящаяся рамка, мягкая тень и контрастная «пилюля» в фокусе.
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    compact: Boolean = false,
    icon: (@Composable (Color) -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    onFocusState: ((Boolean) -> Unit)? = null,
    visualFocused: Boolean? = null,
    onLongClick: (() -> Unit)? = null
) {
    var internalFocused by remember { mutableStateOf(false) }
    val focused = visualFocused ?: internalFocused
    val isLight = KwIsLight
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1f,
        animationSpec = tween(130),
        label = "buttonScale"
    )
    val restTop = when {
        isLight && primary -> KwAccent.copy(alpha = 0.96f)
        isLight -> Color.White.copy(alpha = 0.92f)
        primary -> KwAccent.copy(alpha = 0.26f)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val restBottom = when {
        isLight && primary -> KwAccentDeep.copy(alpha = 0.96f)
        isLight -> Color(0xFFE4EAF3).copy(alpha = 0.82f)
        primary -> KwAccent.copy(alpha = 0.09f)
        else -> Color.White.copy(alpha = 0.04f)
    }
    val topColor by animateColorAsState(
        targetValue = if (focused) KwText else restTop,
        animationSpec = tween(130),
        label = "buttonTop"
    )
    val bottomColor by animateColorAsState(
        targetValue = if (focused) KwText.copy(alpha = 0.90f) else restBottom,
        animationSpec = tween(130),
        label = "buttonBottom"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            focused -> KwOnLight
            isLight && primary -> Color.White
            else -> KwText
        },
        animationSpec = tween(130),
        label = "buttonContent"
    )
    val borderStart by animateColorAsState(
        targetValue = when {
            focused -> KwText
            primary -> kwHairline(if (isLight) 0.34f else 0.46f)
            else -> kwHairline(0.28f)
        },
        animationSpec = tween(130),
        label = "buttonBorderStart"
    )
    val borderEnd by animateColorAsState(
        targetValue = when {
            focused -> if (isLight) KwAccent.copy(alpha = 0.85f) else KwAccentLight.copy(alpha = 0.80f)
            primary -> kwHairline(0.10f)
            else -> kwHairline(0.09f)
        },
        animationSpec = tween(130),
        label = "buttonBorderEnd"
    )
    val elevation by animateDpAsState(
        targetValue = if (focused) 14.dp else 5.dp,
        animationSpec = tween(130),
        label = "buttonElevation"
    )
    val shadowColor = if (focused) {
        KwAccent.copy(alpha = if (isLight) 0.55f else 0.42f)
    } else {
        Color.Black.copy(alpha = if (isLight) 0.26f else 0.55f)
    }
    val glossAlpha = if (focused) 0.34f else 0.22f
    val shadeAlpha = if (focused) 0.10f else 0.16f

    val shape = RoundedCornerShape(50)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    val focusModifier = if (visualFocused == null) {
        Modifier
            .then(frModifier)
            .onFocusChanged {
                internalFocused = it.isFocused
                onFocusState?.invoke(it.isFocused)
                if (it.isFocused) onFocused?.invoke()
            }
    } else {
        Modifier
    }
    val clickModifier = if (visualFocused == null) {
        Modifier.kwClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier
    }

    Row(
        modifier
            .height(if (compact) 38.dp else 42.dp)
            .zIndex(if (focused) 1f else 0f)
            .then(focusModifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = elevation,
                shape = shape,
                clip = false,
                ambientColor = shadowColor,
                spotColor = shadowColor
            )
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)), shape)
            .drawBehind {
                // Верхний блик «жидкого стекла».
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = glossAlpha),
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = size.height * 0.58f
                    ),
                    size = Size(size.width, size.height * 0.58f)
                )
                // Мягкая внутренняя тень снизу для объёма.
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black.copy(alpha = shadeAlpha),
                        startY = size.height * 0.50f,
                        endY = size.height
                    ),
                    topLeft = Offset(0f, size.height * 0.50f),
                    size = Size(size.width, size.height * 0.50f)
                )
                // Узкий блик по верхней кромке.
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = if (focused) 0.55f else 0.42f),
                            Color.Transparent
                        )
                    ),
                    topLeft = Offset(size.width * 0.16f, 1.2f),
                    size = Size(size.width * 0.68f, 1.4f),
                    cornerRadius = CornerRadius(size.height / 2f)
                )
            }
            .border(
                width = if (focused) 2.dp else 1.dp,
                brush = Brush.linearGradient(listOf(borderStart, borderEnd, borderStart)),
                shape = shape
            )
            .then(clickModifier)
            .padding(horizontal = if (compact) 18.dp else 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            icon(contentColor)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            color = contentColor,
            fontSize = if (compact) 14.sp else 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
fun StatusChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.32f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
fun KwDialog(
    title: String,
    message: String,
    primaryText: String,
    onPrimary: () -> Unit,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val primaryFr = remember { FocusRequester() }
        val dialogView = LocalView.current
        LaunchedEffect(Unit) {
            requestFocusNow(view = dialogView, requester = primaryFr, delayMs = 60L)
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
                    .widthIn(max = 540.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(26.dp)
            ) {
                Text(
                    text = title,
                    color = KwText,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = message,
                    color = KwTextDim,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
                Spacer(Modifier.height(22.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (secondaryText != null && onSecondary != null) {
                        PillButton(text = secondaryText, onClick = onSecondary, primary = false)
                        Spacer(Modifier.width(12.dp))
                    }
                    PillButton(
                        text = primaryText,
                        onClick = onPrimary,
                        focusRequester = primaryFr
                    )
                }
            }
        }
    }
}

data class DialogAction(
    val label: String,
    val destructive: Boolean = false,
    val onClick: () -> Unit
)

/** Focusable list of actions shown on long-press of an app (or other choice dialogs). */
@Composable
fun KwActionDialog(
    title: String,
    subtitle: String? = null,
    actions: List<DialogAction>,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val firstFr = remember { FocusRequester() }
        val dialogView = LocalView.current
        LaunchedEffect(Unit) {
            requestFocusNow(view = dialogView, requester = firstFr, delayMs = 60L)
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
                    .widthIn(max = 430.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = title,
                    color = KwText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions.forEachIndexed { index, action ->
                        ActionRow(
                            label = action.label,
                            destructive = action.destructive,
                            focusRequester = if (index == 0) firstFr else null,
                            onClick = action.onClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(
    label: String,
    destructive: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.02f else 1f,
        animationSpec = tween(120),
        label = "actionScale"
    )
    val shape = RoundedCornerShape(14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    val isLight = KwIsLight
    val rowTop = when {
        focused -> KwText
        isLight -> Color.White.copy(alpha = 0.90f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    val rowBottom = when {
        focused -> KwText.copy(alpha = 0.88f)
        isLight -> Color(0xFFE7ECF4).copy(alpha = 0.76f)
        else -> Color.White.copy(alpha = 0.04f)
    }
    val borderTop = if (focused) KwText else kwHairline(if (isLight) 0.20f else 0.18f)
    val borderBottom = if (focused) KwAccent.copy(alpha = 0.80f) else kwHairline(0.06f)

    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .zIndex(if (focused) 1f else 0f)
            .then(frModifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(Brush.verticalGradient(listOf(rowTop, rowBottom)), shape)
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = if (focused) 0.28f else 0.16f),
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = size.height * 0.55f
                    ),
                    size = Size(size.width, size.height * 0.55f)
                )
            }
            .border(
                width = if (focused) 2.dp else 1.dp,
                brush = Brush.linearGradient(listOf(borderTop, borderBottom)),
                shape = shape
            )
            .kwClickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = when {
                focused -> KwOnLight
                destructive -> KwRed
                else -> KwText
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
