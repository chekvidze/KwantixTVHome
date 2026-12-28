package ru.kwantix.home

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Настройка фильтра «Шортсов»: слева — ручной ввод хештегов пультом и список
 * выбранных, справа — QR-код на локальный сайт /shorts.html для выбора с телефона.
 */
@Composable
fun ShortsFilterScreen(
    onClose: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val scopeContext = context.applicationContext ?: context

    var tags by remember { mutableStateOf<List<String>>(emptyList()) }
    var loadedOnce by remember { mutableStateOf(false) }
    var localIp by remember { mutableStateOf<String?>(null) }
    var serverRunning by remember { mutableStateOf(FavouriteServer.isRunning) }
    var serverError by remember { mutableStateOf(FavouriteServer.lastError) }
    var draft by remember { mutableStateOf("") }
    var ru by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageError by remember { mutableStateOf(false) }
    var actionBusy by remember { mutableStateOf(false) }
    var restoreFocusTick by remember { mutableIntStateOf(0) }
    val firstKeyFr = remember { FocusRequester() }
    val doneFr = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        while (true) {
            val fresh = withContext(Dispatchers.IO) {
                val list = ShortsFilterStore.load(scopeContext)
                val ip = favouriteLocalIp(scopeContext)
                Triple(list, ip, FavouriteServer.isRunning to FavouriteServer.lastError)
            }
            if (!actionBusy && fresh.first != tags) tags = fresh.first
            if (fresh.second != localIp) localIp = fresh.second
            val running = fresh.third.first
            if (running != serverRunning) serverRunning = running
            val err = fresh.third.second
            if (err != serverError) serverError = err
            if (!loadedOnce) loadedOnce = true
            delay(1500L)
        }
    }

    LaunchedEffect(Unit) {
        requestFocusNow(view = view, requester = firstKeyFr, delayMs = 120L)
    }

    // После удаления хештега кнопка исчезает — возвращаем фокус на клавиатуру.
    LaunchedEffect(restoreFocusTick) {
        if (restoreFocusTick > 0) {
            requestFocusNow(view = view, requester = firstKeyFr, delayMs = 120L)
        }
    }

    val qrUrl = localIp?.let { "http://$it:$FAVOURITE_PORT/$SHORTS_PAGE" }
    val qrBitmap by produceState<Bitmap?>(initialValue = null, qrUrl) {
        value = if (qrUrl != null) {
            withContext(Dispatchers.IO) { generateFavouriteQr(qrUrl) }
        } else {
            null
        }
    }

    fun submitDraft() {
        if (actionBusy) return
        val raw = draft.trim()
        if (raw.isEmpty()) {
            message = "Введите хештег"
            messageError = true
            return
        }
        actionBusy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ShortsFilterStore.addAll(scopeContext, ShortsFilterStore.splitInput(raw))
            }
            tags = res.tags
            actionBusy = false
            if (res.added > 0) draft = ""
            if (res.ok) {
                message = if (res.added == 1) {
                    "Добавлено: #${res.tags.lastOrNull().orEmpty()}"
                } else {
                    "Добавлено хештегов: ${res.added}"
                }
                messageError = false
            } else {
                message = res.error ?: "Не удалось добавить хештег"
                messageError = true
            }
        }
    }

    fun removeTag(tag: String) {
        if (actionBusy) return
        actionBusy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ShortsFilterStore.remove(scopeContext, tag)
            }
            tags = res.tags
            actionBusy = false
            if (res.ok) {
                message = "Убран: #$tag"
                messageError = false
            } else {
                message = res.error ?: "Не удалось убрать хештег"
                messageError = true
            }
            restoreFocusTick++
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 520.dp
        Column(
            Modifier
                .fillMaxSize()
                .onFocusChanged { if (it.hasFocus) onContentFocused() }
        ) {
            TopBar()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 30.dp, end = 30.dp, bottom = if (compact) 6.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Фильтр шортсов по хештегу",
                        color = KwText,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.4).sp,
                        lineHeight = 30.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Шортсы по хештегам RuTube · выбрано ${tags.size} из $SHORTS_MAX_HASHTAGS",
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                PillButton(
                    text = "Готово",
                    onClick = onClose,
                    compact = true,
                    focusRequester = doneFr
                )
            }
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(start = 30.dp, end = 30.dp, bottom = if (compact) 12.dp else 20.dp),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 20.dp)
            ) {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Text(
                        text = if (tags.isEmpty()) "ВЫБРАННЫЕ ХЕШТЕГИ" else "ВЫБРАННЫЕ ХЕШТЕГИ · ${tags.size}",
                        color = KwTextDim,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.6.sp,
                        modifier = Modifier.padding(start = 4.dp, bottom = if (compact) 5.dp else 6.dp)
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(if (compact) 64.dp else 82.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(KwPanel.copy(alpha = 0.55f))
                            .border(1.dp, kwHairline(0.06f), RoundedCornerShape(16.dp))
                    ) {
                        when {
                            !loadedOnce -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    color = KwAccent,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            tags.isEmpty() -> Box(
                                Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = "Фильтр не задан — показываются рекомендации RuTube. Введите хештег или отметьте его на сайте с телефона.",
                                    color = KwTextDim,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            else -> LazyColumn(
                                Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(tags.asReversed(), key = { it }) { tag ->
                                    ShortsFilterTagRow(
                                        tag = tag,
                                        enabled = !actionBusy,
                                        onRemove = { removeTag(tag) }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(KwBg)
                                .border(1.dp, kwHairline(0.12f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (draft.isEmpty()) "#хештег" else "#$draft",
                                color = if (draft.isEmpty()) KwTextMuted else KwText,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${draft.length}/$SHORTS_TAG_MAX_LEN",
                                color = KwTextMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        PillButton(
                            text = "Добавить",
                            onClick = { submitDraft() },
                            compact = true
                        )
                    }
                    Text(
                        text = message ?: "Буквы, цифры и _ · можно ввести несколько через пробел",
                        color = when {
                            message == null -> KwTextMuted
                            messageError -> KwRed
                            else -> KwGreen
                        },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 3.dp)
                    )
                    TvKeyboardPanel(
                        query = draft,
                        onQueryChange = { value ->
                            draft = value.filter { it.isLetterOrDigit() || it == '_' }.take(SHORTS_TAG_MAX_LEN)
                            if (messageError) {
                                message = null
                                messageError = false
                            }
                        },
                        ru = ru,
                        onToggleLanguage = { ru = !ru },
                        firstKeyFocusRequester = firstKeyFr,
                        onContentFocused = onContentFocused,
                        maxLength = SHORTS_TAG_MAX_LEN,
                        hashtagMode = true,
                        onSubmit = { submitDraft() }
                    )
                }
                FavQrPanel(
                    compact = compact,
                    qrUrl = qrUrl,
                    qrBitmap = qrBitmap,
                    localIp = localIp,
                    serverRunning = serverRunning,
                    serverError = serverError,
                    qrDescription = "QR-код сайта выбора хештегов",
                    steps = "1. Наведите камеру телефона на QR-код.\n" +
                        "2. Отметьте нужные хештеги на сайте или введите свои.\n" +
                        "3. Лента «Шортсы» на телевизоре обновится сама.",
                    modifier = Modifier
                        .width(if (compact) 240.dp else 272.dp)
                        .fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun ShortsFilterTagRow(
    tag: String,
    enabled: Boolean,
    onRemove: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(KwSurface)
            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(11.dp))
            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "#$tag",
            color = KwText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        PillButton(
            text = "Убрать",
            onClick = { if (enabled) onRemove() },
            primary = false,
            compact = true
        )
    }
}
