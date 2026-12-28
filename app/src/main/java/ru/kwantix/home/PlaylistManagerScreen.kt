package ru.kwantix.home

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PlaylistDialogMode { AddPlaylist, EditEpg }

@Composable
fun PlaylistManagerScreen(
    info: ChannelsInfo,
    refreshKey: Int,
    onClose: () -> Unit,
    onChanged: () -> Unit,
    onContentFocused: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var dialogMode by remember { mutableStateOf<PlaylistDialogMode?>(null) }
    var focusKey by remember { mutableStateOf<String?>(null) }
    val firstFr = remember { FocusRequester() }
    val addUrlFr = remember { FocusRequester() }

    fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    val name = queryFileName(context, uri)
                    val bytes = try {
                        readLimited(context, uri, 32 * 1024 * 1024)
                    } catch (_: Exception) {
                        null
                    }
                    if (bytes == null) {
                        IptvRepository.ActionResult(false, "Не удалось прочитать файл")
                    } else {
                        IptvRepository.addFilePlaylist(context, name, bytes)
                    }
                }
                toast(result.message)
                onChanged()
            }
        }
    }

    LaunchedEffect(refreshKey) {
        // после обновления снимка возвращаем фокус, если он потерялся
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
                        text = "Плейлисты и телепрограмма",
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
                        text = "Встроенный плеер лаунчера · M3U-плейлисты и EPG загружаются прямо в лаунчере",
                        color = KwTextDim,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                PillButton(
                    text = "Обновить",
                    onClick = {
                        onChanged()
                        toast("Обновляем плейлист и телепрограмму…")
                    },
                    primary = false,
                    compact = true,
                    icon = { tint ->
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.width(17.dp).height(17.dp), tint = tint)
                    },
                    onFocusState = { focused ->
                        if (focused) focusKey = "hdr:refresh" else if (focusKey == "hdr:refresh") focusKey = null
                    }
                )
                Spacer(Modifier.width(8.dp))
                PillButton(
                    text = "Готово",
                    onClick = onClose,
                    compact = true,
                    onFocusState = { focused ->
                        if (focused) focusKey = "hdr:done" else if (focusKey == "hdr:done") focusKey = null
                    }
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 32.dp, end = 30.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)
            ) {
                if (info.syncing || info.epgLoading) {
                    item(key = "syncing") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(KwSurface)
                                .border(1.dp, KwGold.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), color = KwGold, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = IptvRepository.syncStage() ?: "Обновление плейлиста и телепрограммы…",
                                color = KwGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (!info.playlistError.isNullOrBlank() || !info.epgError.isNullOrBlank()) {
                    item(key = "errors") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF2A1C1C))
                                .border(1.dp, KwRed.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            info.playlistError?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = KwRed, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            info.epgError?.takeIf { it.isNotBlank() }?.let {
                                if (!info.playlistError.isNullOrBlank()) Spacer(Modifier.height(3.dp))
                                Text(it, color = KwGold, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }

                item(key = "actions") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PillButton(
                            text = "Добавить ссылку M3U",
                            onClick = { dialogMode = PlaylistDialogMode.AddPlaylist },
                            compact = true,
                            focusRequester = if (info.playlists.isEmpty()) addUrlFr else null,
                            icon = { tint ->
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.width(18.dp).height(18.dp), tint = tint)
                            },
                            onFocusState = { focused ->
                                if (focused) focusKey = "act:addurl" else if (focusKey == "act:addurl") focusKey = null
                            }
                        )
                        PillButton(
                            text = "Добавить файл M3U",
                            onClick = {
                                try {
                                    filePicker.launch("*/*")
                                } catch (_: Exception) {
                                    toast("На ТВ нет файлового менеджера для выбора файла")
                                }
                            },
                            primary = false,
                            compact = true,
                            onFocusState = { focused ->
                                if (focused) focusKey = "act:addfile" else if (focusKey == "act:addfile") focusKey = null
                            }
                        )
                    }
                }

                if (info.playlists.isEmpty()) {
                    item(key = "no-playlists") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(KwSurface)
                                .border(1.dp, kwHairline(0.07f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 18.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "Плейлист пока не добавлен",
                                color = KwText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Нажмите «Добавить ссылку M3U» и введите адрес плейлиста — каналы и телепрограмма сразу появятся в лаунчере. Можно выбрать и локальный M3U-файл.",
                                color = KwTextDim,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    items(info.playlists.size, key = { "pl:${info.playlists[it].id}" }) { index ->
                        val pl = info.playlists[index]
                        PlaylistRow(
                            playlist = pl,
                            focusRequester = if (index == 0) firstFr else null,
                            onFocusChanged = { focused ->
                                val key = "pl:${pl.id}"
                                if (focused) focusKey = key else if (focusKey == key) focusKey = null
                            },
                            onSelect = {
                                if (!pl.active) {
                                    IptvRepository.usePlaylist(context, pl.id)
                                    onChanged()
                                }
                            },
                            onDelete = {
                                IptvRepository.removePlaylist(context, pl.id)
                                toast("Плейлист «${pl.name}» удалён")
                                onChanged()
                            },
                            onDeleteFocused = { focused ->
                                val key = "del:${pl.id}"
                                if (focused) focusKey = key else if (focusKey == key) focusKey = null
                            }
                        )
                    }
                }

                item(key = "epg-header") {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "ТЕЛЕПРОГРАММА (EPG)",
                        color = KwTextDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.8.sp
                    )
                }
                item(key = "epg-card") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(KwSurface)
                            .border(1.dp, kwHairline(0.07f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = info.epgUrl.ifBlank { "Ссылка на EPG не задана" },
                                    color = if (info.epgUrl.isBlank()) KwTextMuted else KwText,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(3.dp))
                                val status = when {
                                    info.epgUrl.isBlank() -> "Укажите ссылку на XMLTV или добавьте её в M3U (url-tvg)"
                                    info.epgUpdatedAt > 0L -> "Загружена в ${formatClock(info.epgUpdatedAt)} · обновляется автоматически"
                                    info.epgLoading -> "Загрузка телепрограммы…"
                                    else -> "Телепрограмма ещё не загружена"
                                }
                                Text(
                                    text = status,
                                    color = KwTextDim,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            PillButton(
                                text = "Изменить EPG",
                                onClick = { dialogMode = PlaylistDialogMode.EditEpg },
                                primary = false,
                                compact = true,
                                onFocusState = { focused ->
                                    if (focused) focusKey = "epg:edit" else if (focusKey == "epg:edit") focusKey = null
                                }
                            )
                        }
                        if (info.epgUrl.isBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "EPG ищется в заголовке #EXTM3U (url-tvg / x-tvg-url). Если её там нет, вставьте ссылку на XMLTV-архив вручную.",
                                color = KwTextMuted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    // Первичный фокус: на активном плейлисте или на кнопке добавления.
    LaunchedEffect(Unit) {
        val target = if (info.playlists.isNotEmpty()) firstFr else addUrlFr
        requestFocusWhenReady(
            view = view,
            requester = target,
            isFocused = { focusKey != null && !focusKey.orEmpty().startsWith("hdr:") },
            initialDelayMs = 60L,
            retryDelayMs = 110L,
            timeoutMs = 2_400L
        )
    }

    when (dialogMode) {
        PlaylistDialogMode.AddPlaylist -> PlaylistUrlDialog(
            title = "Добавить M3U-плейлист",
            subtitle = "Введите ссылку на плейлист. Название подставится из адреса автоматически.",
            initial = "",
            confirmLabel = "Добавить",
            allowEmpty = false,
            onConfirm = { url ->
                dialogMode = null
                scope.launch {
                    val res = withContext(Dispatchers.IO) { IptvRepository.addUrlPlaylist(context, url) }
                    toast(res.message)
                    onChanged()
                }
            },
            onDismiss = { dialogMode = null }
        )
        PlaylistDialogMode.EditEpg -> PlaylistUrlDialog(
            title = "Ссылка на телепрограмму (EPG)",
            subtitle = "Вставьте ссылку на XMLTV / XMLTV.GZ. Очистите поле, чтобы брать адрес из M3U.",
            initial = info.epgUrl,
            confirmLabel = "Сохранить",
            allowEmpty = true,
            onConfirm = { url ->
                dialogMode = null
                IptvRepository.updateEpgUrl(context, url)
                toast(if (url.isBlank()) "EPG: используется ссылка из плейлиста" else "Ссылка EPG сохранена")
                onChanged()
            },
            onDismiss = { dialogMode = null }
        )
        null -> Unit
    }
}

@Composable
private fun PlaylistRow(
    playlist: PlaylistInfo,
    focusRequester: FocusRequester?,
    onFocusChanged: (Boolean) -> Unit,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onDeleteFocused: (Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val frModifier = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier
                .weight(1f)
                .height(54.dp)
                .then(frModifier)
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                }
                .clip(shape)
                .background(if (focused) KwSurfaceHi else KwSurface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) KwText else if (playlist.active) KwGreen.copy(alpha = 0.35f) else kwHairline(0.07f),
                    shape = shape
                )
                .kwClickable(onClick = onSelect)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (playlist.active) {
                Box(
                    Modifier
                        .width(22.dp)
                        .height(22.dp)
                        .clip(RoundedCornerShape(50))
                        .background(KwGreen.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        tint = KwGreen,
                        modifier = Modifier.width(15.dp).height(15.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = playlist.name,
                    color = KwText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = playlist.url?.takeIf { it.isNotBlank() } ?: "Локальный M3U-файл",
                    color = KwTextDim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = when {
                    playlist.active -> "АКТИВЕН"
                    focused -> "ВКЛЮЧИТЬ"
                    else -> ""
                },
                color = if (playlist.active) KwGreen else KwText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.0.sp,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(8.dp))
        PillButton(
            text = "Удалить",
            onClick = onDelete,
            primary = false,
            compact = true,
            onFocusState = onDeleteFocused,
            icon = { tint ->
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.width(17.dp).height(17.dp),
                    tint = tint
                )
            }
        )
    }
}

@Composable
private fun PlaylistUrlDialog(
    title: String,
    subtitle: String,
    initial: String,
    confirmLabel: String,
    allowEmpty: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var value by remember(initial) { mutableStateOf(initial) }
    var ru by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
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
                .padding(14.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(KwSurface)
                    .border(1.dp, kwHairline(0.10f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Text(
                    text = title,
                    color = KwText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = KwTextDim,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                val shown = if (value.length > 78) "…" + value.takeLast(78) else value
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(11.dp))
                        .background(KwBg)
                        .border(
                            1.dp,
                            if (error != null) KwRed.copy(alpha = 0.7f) else kwHairline(0.12f),
                            RoundedCornerShape(11.dp)
                        )
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = shown.ifEmpty { "https://…" },
                        color = if (value.isEmpty()) KwTextMuted else KwText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${value.length}/$TV_KEYBOARD_MAX_URL",
                        color = KwTextMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                if (error != null) {
                    Text(
                        text = error.orEmpty(),
                        color = KwRed,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 3.dp, start = 4.dp)
                    )
                }
                Spacer(Modifier.height(6.dp))
                TvKeyboardPanel(
                    query = value,
                    onQueryChange = {
                        value = it.filterNot { ch -> ch.isWhitespace() }.take(TV_KEYBOARD_MAX_URL)
                        error = null
                    },
                    ru = ru,
                    onToggleLanguage = { ru = !ru },
                    firstKeyFocusRequester = firstKeyFr,
                    onContentFocused = {},
                    maxLength = TV_KEYBOARD_MAX_URL,
                    urlMode = true
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PillButton(
                        text = "Вставить",
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val text = try {
                                cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            } catch (_: Exception) {
                                ""
                            }
                            val clean = text.trim().filterNot { it.isWhitespace() }
                            if (clean.isNotEmpty()) {
                                value = clean.take(TV_KEYBOARD_MAX_URL)
                                error = null
                            } else {
                                Toast.makeText(context, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
                            }
                        },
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
                        text = confirmLabel,
                        onClick = {
                            val clean = value.trim()
                            if (clean.isEmpty() && !allowEmpty) {
                                error = "Введите ссылку на плейлист"
                                return@PillButton
                            }
                            if (clean.isNotEmpty()) {
                                val lower = clean.lowercase()
                                if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                                    error = "Ссылка должна начинаться с http:// или https://"
                                    return@PillButton
                                }
                            }
                            onConfirm(clean)
                        },
                        compact = true
                    )
                }
            }
        }
    }
}

private fun queryFileName(context: Context, uri: Uri): String {
    try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0)?.trim().orEmpty()
                if (name.isNotEmpty()) return name.removeSuffix(".m3u8").removeSuffix(".m3u")
            }
        }
    } catch (_: Exception) {
    }
    return "Плейлист из файла"
}

private fun readLimited(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use { inp ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = inp.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
