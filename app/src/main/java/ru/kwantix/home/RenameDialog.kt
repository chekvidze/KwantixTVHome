package ru.kwantix.home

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/** Диалог переименования приложения с экранной ТВ-клавиатурой. */
@Composable
fun RenameAppDialog(
    app: AppItem,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember(app.packageName) { mutableStateOf(app.label) }
    var ru by remember { mutableStateOf(true) }
    val firstKeyFr = remember { FocusRequester() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogView = LocalView.current
        LaunchedEffect(Unit) {
            requestFocusNow(view = dialogView, requester = firstKeyFr, delayMs = 70L)
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(kwScrim(0.72f))
                .padding(18.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Text(
                    text = "Переименовать приложение",
                    color = KwText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${app.originalLabel.ifBlank { app.label }} · ${app.packageName}",
                    color = KwTextDim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(KwBg)
                        .border(1.dp, kwHairline(0.12f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = value.ifBlank { "Введите название" },
                        color = if (value.isBlank()) KwTextMuted else KwText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${value.length}/$TV_KEYBOARD_MAX_QUERY",
                        color = KwTextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(10.dp))
                TvKeyboardPanel(
                    query = value,
                    onQueryChange = { value = it.take(TV_KEYBOARD_MAX_QUERY) },
                    ru = ru,
                    onToggleLanguage = { ru = !ru },
                    firstKeyFocusRequester = firstKeyFr,
                    onContentFocused = {}
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillButton(
                        text = "Исходное имя",
                        onClick = { value = app.originalLabel.ifBlank { app.label } },
                        primary = false,
                        compact = true
                    )
                    Spacer(Modifier.weight(1f))
                    PillButton(
                        text = "Отмена",
                        onClick = onDismiss,
                        primary = false,
                        compact = true
                    )
                    PillButton(
                        text = "Сохранить",
                        onClick = {
                            val clean = value.trim()
                            onSave(clean.ifEmpty { app.originalLabel.ifBlank { app.label } })
                        },
                        compact = true
                    )
                }
            }
        }
    }
}
