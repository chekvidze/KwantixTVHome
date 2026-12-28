package ru.kwantix.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
fun AppsScreen(
    ranked: List<RankedApp>,
    usageAccess: Boolean,
    onLaunch: (AppItem) -> Unit,
    onAppLongPress: (AppItem) -> Unit,
    onContentFocused: () -> Unit
) {
    val firstFr = remember { FocusRequester() }
    val view = LocalView.current
    var firstFocused by remember { mutableStateOf(false) }
    val firstPkg = ranked.firstOrNull()?.app?.packageName
    val countText = "${ranked.size} ${pluralRu(ranked.size, "приложение", "приложения", "приложений")}"
    val subtitle = if (usageAccess) {
        "$countText · сначала самые используемые"
    } else {
        "$countText · сначала запущенные из лаунчера"
    }

    Column(Modifier.fillMaxSize()) {
        TopBar()
        ScreenHeader(title = "Приложения", subtitle = subtitle)
        if (ranked.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Приложения не найдены",
                    color = KwTextDim,
                    fontSize = 16.sp
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(
                    items = ranked,
                    key = { _, item -> item.app.packageName }
                ) { index, item ->
                    AppCard(
                        app = item.app,
                        onClick = { onLaunch(item.app) },
                        onLongClick = { onAppLongPress(item.app) },
                        modifier = Modifier.fillMaxWidth(),
                        focusRequester = if (index == 0) firstFr else null,
                        onFocused = {
                            onContentFocused()
                            if (item.app.packageName == firstPkg) firstFocused = true
                        }
                    )
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (ranked.isEmpty()) return@LaunchedEffect
        requestFocusWhenReady(
            view = view,
            requester = firstFr,
            isFocused = { firstFocused },
            initialDelayMs = 50L,
            retryDelayMs = 90L,
            timeoutMs = 1_600L
        )
    }
}
