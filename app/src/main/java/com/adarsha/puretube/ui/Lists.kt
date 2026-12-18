package com.adarsha.puretube.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardDoubleArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** Tapping the tab you are already on (Home, Search, Library…) scrolls that list to the top. */
object ReselectBus { val events = MutableSharedFlow<String>(extraBufferCapacity = 2) }

/**
 * A "back to top" button that appears once you have scrolled down a little.
 * Far-down lists jump most of the way instantly and glide the rest, so it is quick even after hundreds of items.
 */
@Composable
fun BoxScope.BackToTop(state: LazyListState, route: String? = null, bottom: Dp = 16.dp, topIndex: Int = 0) {
    val scope = rememberCoroutineScope()
    val show by remember { derivedStateOf { state.firstVisibleItemIndex > topIndex + 2 } }
    suspend fun toTop() {
        if (state.firstVisibleItemIndex > topIndex + 15) state.scrollToItem(topIndex + 6)
        state.animateScrollToItem(topIndex)
    }
    if (route != null) LaunchedEffect(route) { ReselectBus.events.filter { it == route }.collect { toTop() } }
    AnimatedVisibility(show, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut(),
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = bottom)) {
        SmallFloatingActionButton(onClick = { scope.launch { toTop() } }, containerColor = Accent, contentColor = Color.White) {
            Icon(Icons.Default.KeyboardDoubleArrowUp, "Back to top")
        }
    }
}

/** Calls [onLoadMore] whenever the user gets within a few items of the end. Re-arms after each load. */
@Composable
fun LoadMoreWhenNearEnd(state: LazyListState, enabled: Boolean, buffer: Int = 5, onLoadMore: suspend () -> Unit) {
    val near by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - buffer
        }
    }
    LaunchedEffect(near, enabled) { if (near && enabled) onLoadMore() }
}

/** Footer for paged lists: spinner while loading, Retry after an error, or a manual "Load more". */
@Composable
fun LoadMoreFooter(loading: Boolean, error: String?, hasMore: Boolean, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Couldn't load more", fontWeight = FontWeight.SemiBold)
                Text(error, color = TextDim, fontSize = 12.sp, maxLines = 2)
                TextButton(onClick = onRetry) { Text("Retry") }
            }
            hasMore -> OutlinedButton(onClick = onRetry) { Text("Load more") }
            else -> Text("You've reached the end", color = TextDim, fontSize = 12.sp)
        }
    }
}
