package ru.kwantix.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

val RU_KEY_ROWS = listOf(
    "йцукенгшщзхъ",
    "фывапролджэ",
    "ячсмитьбюё"
)
val EN_KEY_ROWS = listOf(
    "qwertyuiop",
    "asdfghjkl",
    "zxcvbnm"
)
const val TV_KEYBOARD_MAX_QUERY = 40
const val TV_KEYBOARD_MAX_URL = 240
const val DIGIT_TAG_ROW = "1234567890_"
private const val URL_SYMBOL_ROW = ":/.-_?=&%#@+~"

/** Экранная ТВ-клавиатура (используется в «Поиске», в RuStore и при вводе ссылок). */
@Composable
fun TvKeyboardPanel(
    query: String,
    onQueryChange: (String) -> Unit,
    ru: Boolean,
    onToggleLanguage: () -> Unit,
    firstKeyFocusRequester: FocusRequester,
    onContentFocused: () -> Unit,
    maxLength: Int = TV_KEYBOARD_MAX_QUERY,
    urlMode: Boolean = false,
    hashtagMode: Boolean = false,
    onSubmit: (() -> Unit)? = null
) {
    val rows = if (ru) RU_KEY_ROWS else EN_KEY_ROWS
    val keyHeight = 38.dp
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
    ) {
        val maxKeys = 12
        val keyGap = 4.dp
        val keyWidth = ((maxWidth - keyGap * (maxKeys - 1)) / maxKeys).coerceIn(32.dp, 54.dp)
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            rows.forEachIndexed { rowIndex, row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGap, Alignment.CenterHorizontally)
                ) {
                    row.forEachIndexed { colIndex, ch ->
                        TvKeyCap(
                            label = ch.toString().uppercase(),
                            onClick = {
                                if (query.length < maxLength) onQueryChange(query + ch)
                            },
                            modifier = Modifier
                                .width(keyWidth)
                                .height(keyHeight),
                            focusRequester = if (rowIndex == 0 && colIndex == 0) firstKeyFocusRequester else null,
                            onFocused = onContentFocused,
                            fontSize = 14
                        )
                    }
                }
            }
            if (urlMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGap, Alignment.CenterHorizontally)
                ) {
                    URL_SYMBOL_ROW.forEach { ch ->
                        TvKeyCap(
                            label = ch.toString(),
                            onClick = {
                                if (query.length < maxLength) onQueryChange(query + ch)
                            },
                            modifier = Modifier
                                .width(keyWidth)
                                .height(keyHeight),
                            onFocused = onContentFocused,
                            fontSize = 15
                        )
                    }
                }
            }
            if (hashtagMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGap, Alignment.CenterHorizontally)
                ) {
                    DIGIT_TAG_ROW.forEach { ch ->
                        TvKeyCap(
                            label = ch.toString(),
                            onClick = {
                                if (query.length < maxLength) onQueryChange(query + ch)
                            },
                            modifier = Modifier
                                .width(keyWidth)
                                .height(keyHeight),
                            onFocused = onContentFocused,
                            fontSize = 15
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TvKeyCap(
                    label = if (ru) "ABC" else "АБВ",
                    onClick = onToggleLanguage,
                    modifier = Modifier.width(72.dp).height(keyHeight),
                    onFocused = onContentFocused,
                    fontSize = 13
                )
                if (hashtagMode) {
                    TvKeyCap(
                        label = "Добавить",
                        onClick = { onSubmit?.invoke() },
                        modifier = Modifier.width(230.dp).height(keyHeight),
                        onFocused = onContentFocused,
                        fontSize = 13
                    )
                } else {
                    TvKeyCap(
                        label = "Пробел",
                        onClick = {
                            if (query.length < maxLength) onQueryChange(query + " ")
                        },
                        modifier = Modifier.width(230.dp).height(keyHeight),
                        onFocused = onContentFocused,
                        fontSize = 13
                    )
                }
                TvKeyCap(
                    label = "Стереть",
                    onClick = { onQueryChange(query.dropLast(1)) },
                    modifier = Modifier.width(96.dp).height(keyHeight),
                    onFocused = onContentFocused,
                    fontSize = 13
                )
                TvKeyCap(
                    label = "Очистить",
                    onClick = { onQueryChange("") },
                    modifier = Modifier.width(96.dp).height(keyHeight),
                    onFocused = onContentFocused,
                    fontSize = 13
                )
            }
        }
    }
}

@Composable
private fun TvKeyCap(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    fontSize: Int = 14
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(110),
        label = "keyScale"
    )
    val shape = RoundedCornerShape(9.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier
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
                color = if (focused) KwText else kwHairline(0.08f),
                shape = shape
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (focused) KwText else KwText.copy(alpha = 0.86f),
            fontSize = fontSize.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}
