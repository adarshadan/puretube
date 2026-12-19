package app.puretube.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import app.puretube.data.*
import app.puretube.mcp.McpService
import app.puretube.player.PlayerHolder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler

// ============================================================ HOME (subscriptions feed)
object FeedCache { var items: List<VideoItem> = emptyList(); var at = 0L }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onPlay: (VideoItem) -> Unit, onChannel: (String) -> Unit, onSearch: () -> Unit = {}, onSignIn: () -> Unit = {}) {
    val subs by Store.subscriptions.collectAsState()
    var feed by remember { mutableStateOf(FeedCache.items) }
    var refreshing by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("All") }
    var channelFilter by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun refresh() {
        refreshing = true
        feed = runCatching {
            Yt.feed(subs) { old, fixed -> kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) { Store.fixChannel(old, fixed) } }
        }.getOrDefault(feed)
        FeedCache.items = feed; FeedCache.at = System.currentTimeMillis()
        refreshing = false
        Yt.fillAvatars(Store.subscriptions.value) { old, fixed -> Store.fixChannel(old, fixed) }
    }
    LaunchedEffect(subs.size) {
        if (subs.isNotEmpty() && (FeedCache.items.isEmpty() || System.currentTimeMillis() - FeedCache.at > 15 * 60_000)) refresh()
    }

    var mode by remember { mutableStateOf(HomeMode.value) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Following", "For you").forEachIndexed { i, label -> PillChip(label, mode == i) { mode = i; HomeMode.value = i } }
        }
        if (mode == 1) { RecommendedList(onPlay, onChannel); return@Column }
        if (subs.isEmpty()) { ContinueWatching(onPlay); WelcomeHero(onSearch, onSignIn); return@Column }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(subs, key = { it.url }) { c ->
                val on = channelFilter == c.url
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(64.dp).clickable { channelFilter = if (on) null else c.url }) {
                    Box(Modifier.clip(RoundedCornerShape(50)).background(if (on) Accent else Bg).padding(2.dp)) { Avatar(c.avatar, 52, name = c.name) }
                    Text(c.name, fontSize = 11.sp, maxLines = 1, color = if (on) Fg else TextDim)
                }
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("All", "Today", "This week", "Live", "Unwatched")) { PillChip(it, filter == it) { filter = it } }
        }
        val now = System.currentTimeMillis()
        val shown = feed.filter { v ->
            (channelFilter == null || v.channelUrl?.trimEnd('/') == channelFilter?.trimEnd('/')) && when (filter) {
                "Today" -> now - v.uploadedMillis < 86_400_000
                "This week" -> now - v.uploadedMillis < 7 * 86_400_000L
                "Live" -> v.isLive
                "Unwatched" -> Store.position(v.url) == 0L
                else -> true
            }
        }
        val feedState = rememberLazyListState()
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = { scope.launch { refresh() } }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(state = feedState, modifier = Modifier.fillMaxSize()) {
                if (filter == "All" && channelFilter == null) item(key = "continue") { ContinueWatching(onPlay) }
                if (shown.isEmpty() && !refreshing) item { Centered("Nothing here", "Pull down to refresh.") }
                items(shown, key = { it.url }) { v ->
                    Box(Modifier.animateItem()) { VideoCard(v, { onPlay(v) }, v.channelUrl?.let { u -> { onChannel(u) } }) }
                }
            }
            BackToTop(feedState, "home")
        }
    }
}

/** Videos left part-way through, newest first; tap to pick up where you stopped, long-press to clear. */
@Composable
private fun ContinueWatching(onPlay: (VideoItem) -> Unit) {
    val history by Store.history.collectAsState()
    var cleared by remember { mutableStateOf(setOf<String>()) }
    val items = remember(history, cleared) {
        history.asSequence().filter { it.url !in cleared }.mapNotNull { v ->
            val pos = Store.position(v.url); val dur = v.durationSec * 1000
            if (pos < 30_000 || (dur > 0 && pos > dur * 0.92) || v.isLive) null else v to pos
        }.take(12).toList()
    }
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 4.dp, bottom = 8.dp)) {
        Text("Continue watching", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.first.url }) { (v, pos) ->
                Column(Modifier.width(200.dp).clip(RoundedCornerShape(12.dp))
                    .combinedClickable(onClick = { onPlay(v) }, onLongClick = { Store.savePosition(v.url, 0); cleared = cleared + v.url })) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Surface2)) {
                        coil.compose.AsyncImage(v.thumbnail, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        val left = ((v.durationSec * 1000 - pos) / 60_000).coerceAtLeast(1)
                        if (v.durationSec > 0) Text("${left} min left", color = androidx.compose.ui.graphics.Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                                .background(androidx.compose.ui.graphics.Color(0xB3000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
                        if (v.durationSec > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(androidx.compose.ui.graphics.Color(0x40FFFFFF))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth((pos / 1000f / v.durationSec).coerceIn(0f, 1f)).background(Accent))
                        }
                    }
                    Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp))
                    Text(v.channel, maxLines = 1, color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 2.dp))
                }
            }
        }
    }
}

/** First-run screen. */
@Composable
private fun WelcomeHero(onSearch: () -> Unit, onSignIn: () -> Unit) {
    val isAccount = Store.profile.value != "incognito" && Store.profile.value != "agent"
    Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1).border(1.dp, Stroke, RoundedCornerShape(16.dp)).padding(20.dp)) {
            Icon(Icons.Default.Subscriptions, null, tint = TextDim, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(14.dp))
            Text("Your subscriptions feed is empty", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Text("Sign in to import the channels you follow on YouTube, or search and subscribe to channels here.",
                style = MaterialTheme.typography.bodyMedium, color = TextDim)
            Spacer(Modifier.height(18.dp))
            if (isAccount) { GradientButton("Sign in with Google", null, Modifier.fillMaxWidth(), onSignIn); Spacer(Modifier.height(8.dp)) }
            GhostButton("Search channels", Icons.Default.Search, Modifier.fillMaxWidth(), onSearch)
        }
        Spacer(Modifier.height(20.dp))
        Text("Included", style = MaterialTheme.typography.labelMedium, color = TextDim, modifier = Modifier.padding(bottom = 6.dp))
        listOf(
            Triple(Icons.Default.Block, "No ads or Shorts", "Up to 4K, background play and picture-in-picture"),
            Triple(Icons.Default.Notes, "Transcripts and key moments", "Search what was said and jump to it"),
            Triple(Icons.Default.AutoAwesome, "Claude connection", "Let Claude search, summarise and add highlights"),
        ).forEach { (icon, t, d) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = TextDim, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Column { Text(t, style = MaterialTheme.typography.titleSmall); Text(d, style = MaterialTheme.typography.bodySmall, color = TextDim) }
            }
        }
        Spacer(Modifier.height(80.dp))
    }
}

object HomeMode { var value = 0 }
/** For you state survives tab switches: items shown, videos still to explore, and everything already shown. */
object RecCache {
    var items: List<VideoItem> = emptyList(); var seed = ""
    val frontier = ArrayDeque<VideoItem>(); val seen = HashSet<String>()
    fun reset() { items = emptyList(); frontier.clear(); seen.clear() }
}

/** Endless recommendations built only from what you watched in this app. Scroll and more keep coming. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecommendedList(onPlay: (VideoItem) -> Unit, onChannel: (String) -> Unit) {
    val history by Store.history.collectAsState()
    var items by remember { mutableStateOf(RecCache.items) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val recState = rememberLazyListState()
    suspend fun more() {
        if (loading) return
        loading = true
        if (RecCache.frontier.isEmpty()) {
            // (re)seed from your recent history, in a fresh order each time so a refresh shows new things
            history.take(40).forEach { RecCache.seen.add(Yt.normalize(it.url)) }
            RecCache.frontier.addAll(history.take(12).shuffled())
        }
        val fresh = runCatching { Yt.expand(RecCache.frontier, RecCache.seen) }.getOrDefault(emptyList())
        items = items + fresh; RecCache.items = items
        loading = false
    }
    suspend fun refresh() {
        refreshing = true; RecCache.reset(); items = emptyList(); more(); refreshing = false
        recState.scrollToItem(0)
    }
    LaunchedEffect(history.take(1).joinToString { it.url }) { if (history.isNotEmpty() && items.isEmpty()) more() }
    LoadMoreWhenNearEnd(recState, enabled = !loading && items.isNotEmpty(), buffer = 6) { more() }
    if (history.isEmpty()) { Centered("Nothing to recommend yet", "Watch a few videos. Suggestions are based only on what you watched in this app."); return }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { scope.launch { refresh() } }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = recState, modifier = Modifier.fillMaxSize()) {
            items(items, key = { "rec" + it.url }) { v -> Box(Modifier.animateItem()) { VideoCard(v, { onPlay(v) }, v.channelUrl?.let { u -> { onChannel(u) } }) } }
            item { if (loading || items.isEmpty()) LoadMoreFooter(true, null, true) {} else Spacer(Modifier.height(40.dp)) }
        }
        BackToTop(recState, "home")
    }
}

@Composable
fun Header(title: String, sub: String? = null) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        if (sub != null) Text(sub, fontSize = 13.sp, color = TextDim)
    }
}

// ============================================================ SEARCH
object SearchState { var query = ""; var page: Yt.SearchPage? = null; var items: List<Any> = emptyList(); var filter = "all"; var voiceRequest = false }

/** Opens the phone's speech recogniser and returns what was said (no microphone permission needed). */
class VoiceSearch : androidx.activity.result.contract.ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit) =
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Search YouTube")
    override fun parseResult(resultCode: Int, intent: android.content.Intent?): String? =
        intent?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
}

@Composable
fun SearchScreen(onPlay: (VideoItem) -> Unit, onChannel: (String) -> Unit, onPlayUrl: (String) -> Unit, onPlaylist: (String) -> Unit = {}) {
    var query by remember { mutableStateOf(SearchState.query) }
    var items by remember { mutableStateOf(SearchState.items) }
    var filter by remember { mutableStateOf(SearchState.filter) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var showSug by remember { mutableStateOf(false) }
    val subs by Store.subscriptions.collectAsState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var moreError by remember { mutableStateOf<String?>(null) }
    var hasMore by remember { mutableStateOf(SearchState.page?.next != null) }

    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    // scrolling the results also puts the keyboard away
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress }.collect { if (it) { keyboard?.hide(); focus.clearFocus() } }
    }
    var voiceResult by remember { mutableStateOf<String?>(null) }
    val voice = rememberLauncherForActivityResult(VoiceSearch()) { said -> if (!said.isNullOrBlank()) voiceResult = said }

    fun run(q: String) {
        if (q.isBlank()) return
        showSug = false
        keyboard?.hide(); focus.clearFocus()   // results are what matter now
        if (q.contains("youtu") && Yt.isPlaylistUrl(q)) { onPlaylist(q); return }
        if (Yt.videoId(q) != null && (q.contains("youtu") || q.contains("/"))) { onPlayUrl(q); return }
        if (q.contains("youtube.com/@") || q.contains("/channel/")) { onChannel(q); return }
        scope.launch {
            loading = true; error = null
            runCatching { Yt.search(q, filter) }.onSuccess {
                val uniq = it.items.distinctBy(::itemKey)
                SearchState.page = it; items = uniq; SearchState.items = uniq; SearchState.query = q
                hasMore = it.next != null; moreError = null
            }.onFailure { error = it.message }
            loading = false
            listState.scrollToItem(0)
        }
    }

    LaunchedEffect(voiceResult) { voiceResult?.let { query = it; run(it); voiceResult = null } }
    LaunchedEffect(SearchState.voiceRequest) {
        if (SearchState.voiceRequest) { SearchState.voiceRequest = false; voice.launch(Unit) }
    }
    LaunchedEffect(query) {
        if (query.isBlank()) { suggestions = emptyList(); return@LaunchedEffect }
        if (!showSug) return@LaunchedEffect
        delay(120)                       // tiny pause so fast typing doesn't fire a request per letter
        val r = Yt.suggestions(query)
        if (r.isNotEmpty() || query.length < 3) suggestions = r   // keep the previous list visible until new ones arrive
    }
    // infinite scroll: keeps fetching pages until enough NEW items arrive (some pages are mostly Shorts)
    suspend fun loadMore() {
        var p = SearchState.page ?: return
        if (loading || p.next == null) return
        loading = true; moreError = null
        try {
            var added = 0; var tries = 0
            while (added < 8 && p.next != null && tries < 4) {
                tries++
                val nx = Yt.searchMore(p)
                val seen = items.map(::itemKey).toHashSet()
                val fresh = nx.items.filter { seen.add(itemKey(it)) }
                items = items + fresh; added += fresh.size
                p = nx; SearchState.page = nx; SearchState.items = items
            }
            hasMore = p.next != null
        } catch (e: Exception) { moreError = e.message ?: e.javaClass.simpleName }
        loading = false
    }
    LoadMoreWhenNearEnd(listState, enabled = !loading && moreError == null && hasMore && items.isNotEmpty()) { loadMore() }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it; showSug = true },
            placeholder = { Text("Search or paste a link") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                Row {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear") }
                    IconButton(onClick = { voice.launch(Unit) }) { Icon(Icons.Default.Mic, "Search by voice") }
                }
            },
            singleLine = true, shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { run(query) }),
            modifier = Modifier.fillMaxWidth().padding(12.dp)
        )
        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("all" to "All", "videos" to "Videos", "channels" to "Channels", "playlists" to "Playlists").forEach { (k, l) ->
                PillChip(l, filter == k) { filter = k; SearchState.filter = k; run(query) }
            }
        }
        if (showSug && suggestions.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(Surface1, RoundedCornerShape(16.dp))) {
                suggestions.take(8).forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { query = s; run(s) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Search, null, tint = TextDim, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(12.dp)); Text(s)
                    }
                }
            }
        }
        if (loading && items.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        error?.let { Centered("Search failed", it) }
        Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(items, key = ::itemKey) { item ->
              Box(Modifier.animateItem()) {
                when (item) {
                    is VideoItem -> VideoCard(item, { onPlay(item) }, item.channelUrl?.let { u -> { onChannel(u) } })
                    is ChannelItem -> ChannelRow(item, { onChannel(item.url) }) {
                        SubscribeButton(item, subs.any { it.url.trimEnd('/') == item.url.trimEnd('/') })
                    }
                    is PlaylistItem -> PlaylistRow(item) { onPlaylist(item.url) }
                }
              }
            }
            if (items.isNotEmpty()) item { LoadMoreFooter(loading, moreError, hasMore) { moreError = null; scope.launch { loadMore() } } }
        }
        BackToTop(listState, "search")
        }
    }
}

private fun itemKey(it: Any): String = when (it) {
    is VideoItem -> "v" + it.url
    is ChannelItem -> "c" + it.url
    is PlaylistItem -> "p" + it.url
    else -> it.hashCode().toString()
}

// ============================================================ CHANNEL
@Composable
fun ChannelScreen(url: String, onPlay: (VideoItem) -> Unit, onBack: () -> Unit) {
    var page by remember { mutableStateOf<Yt.ChannelPage?>(null) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var next by remember { mutableStateOf<Page?>(null) }
    var tab by remember { mutableStateOf<ListLinkHandler?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    val subs by Store.subscriptions.collectAsState()
    val listState = rememberLazyListState()

    LaunchedEffect(url) {
        runCatching { Yt.channel(url) }.onSuccess { page = it; videos = it.videos; next = it.next; tab = it.tab }
            .onFailure { error = it.message }
    }
    var moreError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    suspend fun loadMore() {
        val n = next ?: return; val t = tab ?: return
        if (loadingMore) return
        loadingMore = true; moreError = null
        runCatching { Yt.channelMore(t, n) }
            .onSuccess { (v, nx) -> val seen = videos.map { it.url }.toHashSet(); videos = videos + v.filter { seen.add(it.url) }; next = nx }
            .onFailure { moreError = it.message ?: "Error" }
        loadingMore = false
    }
    LoadMoreWhenNearEnd(listState, enabled = !loadingMore && moreError == null && next != null && videos.isNotEmpty()) { loadMore() }

    Box(Modifier.fillMaxSize()) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item {
            Box {
                AsyncImage(page?.banner, null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(110.dp).background(Surface1))
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp).background(Bg.copy(alpha = .5f), RoundedCornerShape(50))) {
                    Icon(Icons.Default.ArrowBack, null)
                }
            }
        }
        val p = page
        if (p == null) item {
            if (error != null) Centered("Couldn't load channel", error) else LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
        } else {
            item {
                ChannelRow(p.channel, {}) { SubscribeButton(p.channel, subs.any { it.url.trimEnd('/') == p.channel.url.trimEnd('/') }) }
                p.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, maxLines = 3, fontSize = 13.sp, color = TextDim, modifier = Modifier.padding(horizontal = 14.dp))
                }
                Text("Videos", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(14.dp))
            }
            items(videos, key = { it.url }) { v -> Box(Modifier.animateItem()) { VideoCard(v, { onPlay(v) }) } }
            item { LoadMoreFooter(loadingMore, moreError, next != null) { moreError = null; scope.launch { loadMore() } } }
        }
    }
    BackToTop(listState)
    }
}

// ============================================================ PLAYLIST
@Composable
fun PlaylistScreen(url: String, onBack: () -> Unit) {
    var page by remember { mutableStateOf<Yt.PlaylistPage?>(null) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var next by remember { mutableStateOf<Page?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val saved by Store.playlists.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(url) {
        runCatching { Yt.playlist(url) }.onSuccess { page = it; videos = it.videos; next = it.next }.onFailure { error = it.message }
    }
    var moreError by remember { mutableStateOf<String?>(null) }
    suspend fun loadMore() {
        val n = next ?: return
        if (busy) return
        busy = true; moreError = null
        runCatching { Yt.playlistMore(url, n) }.onSuccess { (v, nx) -> videos = videos + v; next = nx }
            .onFailure { moreError = it.message ?: "Error" }
        busy = false
    }
    LoadMoreWhenNearEnd(listState, enabled = !busy && moreError == null && next != null && videos.isNotEmpty()) { loadMore() }
    /** Loads the whole playlist (up to 500) before queueing it. */
    fun playAll(shuffle: Boolean) {
        val p = page ?: return
        scope.launch {
            busy = true
            var all = videos; var n = next
            while (n != null && all.size < 500) { val r = runCatching { Yt.playlistMore(url, n!!) }.getOrNull() ?: break; all = all + r.first; n = r.second }
            videos = all; next = n; busy = false
            PlayerHolder.playQueue(p.playlist.name, all, 0, shuffle)
        }
    }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) }
                Text("Playlist", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
        }
        val p = page
        if (p == null) item { if (error != null) Centered("Couldn't load playlist", error) else LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp)) }
        else {
            item {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    AsyncImage(p.playlist.thumbnail, null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(16.dp)).background(Surface2))
                    Spacer(Modifier.height(10.dp))
                    Text(p.playlist.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text(listOfNotNull(p.playlist.uploader, if (p.playlist.count > 0) "${p.playlist.count} videos" else null).joinToString(" · "),
                        color = TextDim, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { playAll(false) }, enabled = !busy) { Icon(Icons.Default.PlayArrow, null); Text(" Play all") }
                        OutlinedButton(onClick = { playAll(true) }, enabled = !busy) { Icon(Icons.Default.Shuffle, null); Text(" Shuffle") }
                        val isSaved = saved.any { it.url == p.playlist.url }
                        IconButton(onClick = { Store.togglePlaylist(p.playlist) }) {
                            Icon(if (isSaved) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd, null, tint = if (isSaved) Accent else TextDim)
                        }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
            items(videos.withIndex().toList(), key = { "${it.index}" + it.value.url }) { (i, v) ->
                VideoCard(v, { PlayerHolder.playQueue(p.playlist.name, videos, i) })
            }
            item { LoadMoreFooter(busy, moreError, next != null) { moreError = null; scope.launch { loadMore() } } }
        }
    }
    BackToTop(listState)
    }
}

// ============================================================ LIBRARY
@Composable
fun LibraryScreen(onPlay: (VideoItem) -> Unit, onChannel: (String) -> Unit, onPlaylist: (String) -> Unit = {}) {
    var tab by remember { mutableIntStateOf(0) }
    val subs by Store.subscriptions.collectAsState()
    val history by Store.history.collectAsState()
    val saved by Store.playlists.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
        // Takeout gives a .zip; read subscriptions.csv straight out of it
        val text = if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                generateSequence { z.nextEntry }.firstOrNull { it.name.endsWith("subscriptions.csv", true) }
                    ?.let { String(z.readBytes()) } ?: ""
            }
        } else String(bytes)
        val list = text.lines().drop(1).mapNotNull { line ->
            val parts = line.split(",")
            if (parts.size < 3) return@mapNotNull null
            val url = parts[1].trim().replace("http://", "https://")
            if (!url.contains("youtube.com")) null else ChannelItem(url, parts.drop(2).joinToString(",").trim(), null)
        }
        val added = Store.addAll(list)
        Toast.makeText(ctx, if (list.isEmpty()) "No subscriptions found in that file" else "Imported $added channels", Toast.LENGTH_SHORT).show()
        // fill in avatars quietly
        scope.launch {
            Store.subscriptions.value.filter { it.avatar == null }.take(200).forEach { c ->
                runCatching { Yt.channel(c.url).channel }.onSuccess { full ->
                    Store.unsubscribe(c.url); Store.subscribe(c.copy(avatar = full.avatar))
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        val liked by Store.liked.collectAsState()
        val later by Store.later.collectAsState()
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val tabs = listOf("History", "Downloads", "Liked videos", "Watch later", "Playlists", "Subscriptions", "Notes")
            items(tabs.size) { i -> PillChip(tabs[i], tab == i) { tab = i } }
        }
        val libState = rememberLazyListState()
        LaunchedEffect(tab) { libState.scrollToItem(0) }
        Box(Modifier.fillMaxSize()) {
        val noted by Store.noted.collectAsState()
        if (tab == 1) DownloadsList(onPlay)
        else if (tab == 6) LazyColumn(state = libState, modifier = Modifier.fillMaxSize()) {
            if (noted.isEmpty()) item { Centered("No notes yet", "Open the Notes tab under any video to write notes with timestamps.") }
            items(noted, key = { "n" + it.url }) { v -> Box(Modifier.animateItem()) { VideoCard(v, { onPlay(v) }) } }
        } else if (tab == 2 || tab == 3) LazyColumn(state = libState, modifier = Modifier.fillMaxSize()) {
            val list = if (tab == 2) liked else later
            if (list.isEmpty()) item {
                Centered(if (tab == 2) "No liked videos yet" else "Nothing saved for later",
                    if (tab == 2) "Tap Like under any video." else "Tap Save under any video.")
            } else item {
                Text("${list.size} videos", color = TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradientButton("Play all", Icons.Default.PlayArrow) { PlayerHolder.playQueue(if (tab == 2) "Liked videos" else "Watch later", list) }
                    GhostButton("Shuffle", Icons.Default.Shuffle) { PlayerHolder.playQueue(if (tab == 2) "Liked videos" else "Watch later", list, 0, true) }
                }
            }
            items(list, key = { "l" + it.url }) { v -> Box(Modifier.animateItem()) { VideoCard(v, { onPlay(v) }) } }
        } else if (tab == 5) LazyColumn(state = libState, modifier = Modifier.fillMaxSize()) {
            item {
                Text("${subs.size} channels", color = TextDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
            }
            item {
                OutlinedButton(onClick = { importer.launch(arrayOf("text/*", "text/csv", "application/zip", "application/octet-stream")) },
                    modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Icon(Icons.Default.FileUpload, null); Spacer(Modifier.width(8.dp))
                    Text("Import from Google Takeout (.zip or .csv)")
                }
            }
            items(subs, key = { it.url }) { c ->
                ChannelRow(c, { onChannel(c.url) }) {
                    IconButton(onClick = { Store.unsubscribe(c.url) }) { Icon(Icons.Default.RemoveCircleOutline, null, tint = TextDim) }
                }
            }
        } else if (tab == 4) LazyColumn(state = libState, modifier = Modifier.fillMaxSize()) {
            item { MyPlaylistsSection(onPlay) }
            if (saved.isNotEmpty()) item { Text("Saved from YouTube", style = MaterialTheme.typography.labelMedium, color = TextDim,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)) }
            items(saved, key = { it.url }) { p -> PlaylistRow(p) { onPlaylist(p.url) } }
        } else LazyColumn(state = libState, modifier = Modifier.fillMaxSize()) {
            if (history.isNotEmpty()) item {
                TextButton(onClick = { Store.clearHistory() }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clear history") }
            } else item { Centered("No history yet") }
            items(history, key = { it.url }) { v -> VideoCard(v, { onPlay(v) }) }
        }
        BackToTop(libState, "library")
        }
    }
}

/** Downloaded videos and audio, playable offline; shows the download in progress at the top. */
@Composable
private fun DownloadsList(onPlay: (VideoItem) -> Unit) {
    val dls by app.puretube.download.Downloads.done.collectAsState()
    val job by app.puretube.download.Downloads.active.collectAsState()
    val queued by app.puretube.download.Downloads.pending.collectAsState()
    fun size(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "%.0f MB".format(b / 1e6)
    LazyColumn(Modifier.fillMaxSize()) {
        job?.let { j -> item {
            Column(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface1).padding(14.dp)) {
                Text(j.title, maxLines = 1, fontWeight = FontWeight.SemiBold)
                Text("${j.stage} · ${j.label} · ${j.percent}%" + if (queued > 1) " · ${queued - 1} queued" else "", fontSize = 12.sp, color = TextDim)
                LinearProgressIndicator(progress = { j.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        } }
        if (dls.isEmpty() && job == null) item { Centered("No downloads yet", "Tap Download under any video. You can set a default quality in Settings → Downloads.") }
        items(dls, key = { it.uri }) { d ->
            Row(Modifier.fillMaxWidth().clickable {
                onPlay(VideoItem(d.url, d.title, d.channel, null, d.thumb, d.durationSec, -1, null))
                if (d.audioOnly) PlayerHolder.setAudioOnly(true)
            }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    AsyncImage(d.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.width(128.dp).height(72.dp).clip(RoundedCornerShape(10.dp)).background(Surface2))
                    Icon(if (d.audioOnly) Icons.Default.MusicNote else Icons.Default.DownloadDone, null, tint = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.title, maxLines = 2, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text("${d.channel} · ${d.label} · ${size(d.bytes)}", fontSize = 12.sp, color = TextDim, maxLines = 1)
                }
                IconButton(onClick = { app.puretube.download.Downloads.remove(d) }) { Icon(Icons.Default.DeleteOutline, "Delete", tint = TextDim) }
            }
        }
    }
}

/** Your own playlists: create, open, play all, shuffle, rename, delete, remove videos. */
@Composable
private fun MyPlaylistsSection(onPlay: (VideoItem) -> Unit) {
    val mine by Store.myPlaylists.collectAsState()
    var openId by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Store.MyPlaylist?>(null) }
    var name by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Your playlists", style = MaterialTheme.typography.labelMedium, color = TextDim, modifier = Modifier.weight(1f))
            TextButton(onClick = { creating = true }) { Icon(Icons.Default.Add, null); Text(" New") }
        }
        if (mine.isEmpty()) Text("Long-press any video, or tap Save under a video, to add it to a playlist.", color = TextDim, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 16.dp))
        mine.forEach { p ->
            val open = openId == p.id
            Row(Modifier.fillMaxWidth().clickable { openId = if (open) null else p.id }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(96.dp).aspectRatio(16 / 9f).clip(RoundedCornerShape(8.dp)).background(Surface2), contentAlignment = Alignment.Center) {
                    p.videos.firstOrNull()?.thumbnail?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        ?: Icon(Icons.Default.PlaylistPlay, null, tint = TextDim)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { Text(p.name, fontWeight = FontWeight.SemiBold); Text("${p.videos.size} videos", fontSize = 12.sp, color = TextDim) }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null, tint = TextDim) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = p; name = p.name })
                        DropdownMenuItem(text = { Text("Delete playlist") }, onClick = { menu = false; Store.deletePlaylist(p.id) })
                    }
                }
            }
            if (open) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradientButton("Play all", Icons.Default.PlayArrow) { PlayerHolder.playQueue(p.name, p.videos) }
                    GhostButton("Shuffle", Icons.Default.Shuffle) { PlayerHolder.playQueue(p.name, p.videos, 0, true) }
                }
                p.videos.forEachIndexed { i, v ->
                    Row(Modifier.fillMaxWidth().clickable { PlayerHolder.playQueue(p.name, p.videos, i) }.padding(start = 28.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.width(80.dp).aspectRatio(16 / 9f).clip(RoundedCornerShape(6.dp)).background(Surface2))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) { Text(v.title, maxLines = 2, fontSize = 13.sp); Text(v.channel, fontSize = 11.sp, color = TextDim, maxLines = 1) }
                        IconButton(onClick = { Store.togglePlaylistVideo(p.id, v) }) { Icon(Icons.Default.Close, "Remove", tint = TextDim) }
                    }
                }
            }
        }
    }
    if (creating || renaming != null) AlertDialog(onDismissRequest = { creating = false; renaming = null },
        title = { Text(if (renaming != null) "Rename playlist" else "New playlist") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Name") }) },
        confirmButton = { TextButton(onClick = {
            renaming?.let { Store.renamePlaylist(it.id, name) } ?: Store.createPlaylist(name)
            creating = false; renaming = null; name = "" }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { creating = false; renaming = null }) { Text("Cancel") } })
}

// ============================================================ SETTINGS
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onSignIn: () -> Unit = {}, onAddAccount: () -> Unit = {}) {
    val ctx = LocalContext.current
    var wifiQ by remember { mutableIntStateOf(Store.preferredHeight) }
    var mobileQ by remember { mutableIntStateOf(Store.mobileHeight) }
    var sb by remember { mutableStateOf(Store.sponsorBlock) }
    var ambient by remember { mutableStateOf(Store.ambientMode) }
    var rotate by remember { mutableStateOf(Store.autoRotate) }
    var mcp by remember { mutableStateOf(Store.mcpEnabled) }
    var token by remember { mutableStateOf(Store.mcpToken) }
    val status by McpService.status.collectAsState()
    val heights = listOf(2160, 1440, 1080, 720, 480, 360, 240)

    val setState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(state = setState, modifier = Modifier.fillMaxSize()) {
        item { Header("Settings") }
        item { Section("Accounts") }
        item { AccountsCard(onSignIn, onAddAccount) }
        item { Section("Region & language") }
        item { RegionPicker() }
        item { Section("Appearance") }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (k, l) ->
                        PillChip(l, ThemeState.mode == k) { ThemeState.set(k) }
                    }
                }
                Text("System follows your phone's light or dark setting. Fullscreen video always stays dark.",
                    color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        item { Section("Playback") }
        item { QualityPicker("Quality on Wi-Fi", wifiQ, heights) { wifiQ = it; Store.preferredHeight = it } }
        item { QualityPicker("Quality on mobile data", mobileQ, heights) { mobileQ = it; Store.mobileHeight = it } }
        item { Toggle("Skip paid sponsor segments", "Off by default. Skips each sponsor once, with Undo. Never touches music or intros.", sb) { sb = it; Store.sponsorBlock = it } }
        item {
            var ha by remember { mutableStateOf(Store.hifiAudio) }
            Toggle("Hi-Fi audio", "Always the best audio stream, full 32-bit output with no processing. Applies after restarting the app.", ha) { ha = it; Store.hifiAudio = it }
        }
        item {
            var hv by remember { mutableStateOf(Store.hifiVideo) }
            Toggle("Hi-Fi video", "Highest resolution and frame rate on any network, sharpest codec (AV1/VP9), larger buffer. Uses more data.", hv) { hv = it; Store.hifiVideo = it }
        }
        item { FrameRatePicker() }
        item {
            var ss by remember { mutableStateOf(Store.skipSilence) }
            Toggle("Skip silence", "Speeds through pauses in talks, lectures and podcasts; speech stays at normal speed", ss) { ss = it; PlayerHolder.setSkipSilence(it) }
        }
        item { Section("Downloads") }
        item { DownloadSettings() }
        item { Section("Focus") }
        item { FocusCard() }
        item {
            val ap by PlayerHolder.autoplayOn.collectAsState()
            Toggle("Autoplay", "When a video ends, the next recommended one starts after a 5-second countdown", ap) { PlayerHolder.setAutoplay(it) }
        }
        item { Toggle("Ambient mode", "Background glows with the colours of the video", ambient) { ambient = it; Store.ambientMode = it } }
        item { Toggle("Rotate to fullscreen", "Turn the phone sideways to go fullscreen", rotate) { rotate = it; Store.autoRotate = it } }

        item { Section("Claude connection (MCP)") }
        item {
            Toggle("Let Claude connect to this app", "Runs a small server on your Wi-Fi so Claude can search, read transcripts, see frames and control playback", mcp) {
                mcp = it; Store.mcpEnabled = it
                if (it) McpService.start(ctx) else McpService.stop(ctx)
            }
        }
        if (mcp) {
            item {
                val endpoint = McpService.endpoint()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).background(Surface1, RoundedCornerShape(16.dp)).padding(14.dp)) {
                    Text("Status: $status", color = if (status == "Running") SponsorGreen else TextDim, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Mono("Endpoint", endpoint, ctx)
                    Mono("Access token", token, ctx)
                    TextButton(onClick = { Store.regenerateToken(); token = Store.mcpToken }) { Text("New token") }
                    Spacer(Modifier.height(4.dp))
                    Text("Claude Code (on a computer on the same Wi-Fi):", fontSize = 12.sp, color = TextDim)
                    Mono(null, "claude mcp add --transport http puretube $endpoint --header \"Authorization: Bearer $token\"", ctx)
                    TunnelCard(ctx)
                    Spacer(Modifier.height(8.dp))
                    Text("Claude Desktop (claude_desktop_config.json):", fontSize = 12.sp, color = TextDim)
                    Mono(null, "\"puretube\": {\"command\": \"npx\", \"args\": [\"-y\", \"mcp-remote\", \"$endpoint?token=$token\", \"--allow-http\"]}", ctx)
                }
            }
        }
        item { Section("Updates") }
        item { UpdatesCard() }
        item { Section("About") }
        item {
            Text("PureTube ${app.puretube.BuildConfig.VERSION_NAME} · no ads, no Shorts. Your data stays on this phone.",
                color = TextDim, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
        }
        item { Spacer(Modifier.height(80.dp)) }
    }
    BackToTop(setState, "settings")
    }
}

@Composable
private fun AccountsCard(onSignIn: () -> Unit, onAddAccount: () -> Unit) {
    val ctx = LocalContext.current
    val accounts by Store.accounts.collectAsState()
    val profile by Store.profile.collectAsState()
    var renaming by remember { mutableStateOf<Store.Account?>(null) }
    var removing by remember { mutableStateOf<Store.Account?>(null) }
    Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(14.dp)).background(Surface1)) {
        accounts.forEach { a ->
            val active = a.id == profile || (profile == "incognito" && a.id == Store.lastAccount)
            Row(Modifier.fillMaxWidth().clickable { switchTo(a.id) }.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                LetterAvatar(a.name, 36)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleSmall)
                    Text((if (a.signedIn) "Signed in with Google" else "Not signed in") + if (active) " · in use" else "",
                        style = MaterialTheme.typography.bodySmall, color = if (active) Accent else TextDim)
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Account options", tint = TextDim) }
                    DropdownMenu(menu, { menu = false }, containerColor = Surface2) {
                        DropdownMenuItem(text = { Text(if (a.signedIn) "Sync subscriptions" else "Sign in with Google") },
                            leadingIcon = { Icon(Icons.Default.Sync, null) }, onClick = { menu = false; switchTo(a.id); onSignIn() })
                        DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = false; renaming = a })
                        if (a.signedIn) DropdownMenuItem(text = { Text("Sign out") }, leadingIcon = { Icon(Icons.Default.Logout, null) }, onClick = {
                            menu = false
                            android.webkit.CookieManager.getInstance().removeAllCookies(null)
                            Store.signOut(a.id)
                            Toast.makeText(ctx, "Signed out of ${a.name}. Your subscriptions stay on this phone.", Toast.LENGTH_LONG).show()
                        })
                        DropdownMenuItem(text = { Text(if (a.id == "personal") "Clear all data" else "Remove account") },
                            leadingIcon = { Icon(Icons.Default.DeleteOutline, null) }, onClick = { menu = false; removing = a })
                    }
                }
            }
            HorizontalDivider(color = Stroke)
        }
        Row(Modifier.fillMaxWidth().clickable(onClick = onAddAccount).padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PersonAdd, null, tint = TextDim); Spacer(Modifier.width(14.dp)); Text("Add another Google account")
        }
    }
    renaming?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.name) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename account") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { if (name.isNotBlank()) Store.renameAccount(a.id, name.trim()); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
    removing?.let { a ->
        AlertDialog(onDismissRequest = { removing = null },
            title = { Text(if (a.id == "personal") "Clear all data for ${a.name}?" else "Remove ${a.name}?") },
            text = { Text("Its subscriptions, history, liked videos, Watch later and saved playlists are deleted from this phone. Your YouTube account itself is not affected.") },
            confirmButton = { TextButton(onClick = {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                Store.removeAccount(a.id); FeedCache.items = emptyList(); removing = null }) { Text("Remove", color = androidx.compose.ui.graphics.Color(0xFFF87171)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } })
    }
}

/** Content region and language: affects search results, trending topics, dates and caption defaults. */
@Composable
private fun RegionPicker() {
    var region by remember { mutableStateOf(Store.region) }
    var lang by remember { mutableStateOf(Store.language) }
    var pick by remember { mutableStateOf<String?>(null) }
    val countries = remember {
        org.schabi.newpipe.extractor.ServiceList.YouTube.supportedCountries.map { it.countryCode }
            .distinct().map { it to java.util.Locale("", it).displayCountry }.sortedBy { it.second }
    }
    val languages = remember {
        org.schabi.newpipe.extractor.ServiceList.YouTube.supportedLocalizations.map { it.languageCode }
            .distinct().map { it to java.util.Locale(it).let { l -> l.getDisplayLanguage(l).replaceFirstChar(Char::uppercase) } }.sortedBy { it.second }
    }
    fun apply() { app.puretube.App.applyRegion(); FeedCache.items = emptyList(); SearchState.items = emptyList(); SearchState.page = null }
    val deviceCountry = java.util.Locale.getDefault().displayCountry
    val deviceLang = java.util.Locale.getDefault().displayLanguage
    Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(14.dp)).background(Surface1)) {
        SettingRow(Icons.Default.Public, "Location", region?.let { java.util.Locale("", it).displayCountry } ?: "Phone setting ($deviceCountry)") { pick = "region" }
        HorizontalDivider(color = Stroke)
        SettingRow(Icons.Default.Translate, "Language", lang?.let { java.util.Locale(it).displayLanguage } ?: "Phone setting ($deviceLang)") { pick = "lang" }
    }
    if (pick != null) {
        val isRegion = pick == "region"
        val options = if (isRegion) countries else languages
        var q by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { pick = null }, title = { Text(if (isRegion) "Location" else "Language") },
            text = {
                Column {
                    OutlinedTextField(q, { q = it }, placeholder = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        item {
                            Text("Use phone setting", Modifier.fillMaxWidth().clickable {
                                if (isRegion) { Store.region = null; region = null } else { Store.language = null; lang = null }
                                apply(); pick = null }.padding(vertical = 12.dp), color = Accent)
                        }
                        items(options.filter { it.second.contains(q, true) || it.first.contains(q, true) }) { (code, name) ->
                            Text(name, Modifier.fillMaxWidth().clickable {
                                if (isRegion) { Store.region = code; region = code } else { Store.language = code; lang = code }
                                apply(); pick = null }.padding(vertical = 12.dp))
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { pick = null }) { Text("Close") } })
    }
}

@Composable
private fun DownloadSettings() {
    var q by remember { mutableStateOf(app.puretube.download.Downloads.defaultQuality) }
    var wifi by remember { mutableStateOf(app.puretube.download.Downloads.wifiOnly) }
    var open by remember { mutableStateOf(false) }
    val opts = listOf("ask" to "Ask every time", "2160" to "Up to 4K", "1440" to "Up to 1440p", "1080" to "Up to 1080p",
        "720" to "Up to 720p", "480" to "Up to 480p", "360" to "Up to 360p (smallest)", "audio" to "Audio only")
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 14.dp)) {
        Column(Modifier.weight(1f)) { Text("Download quality"); Text("Used when you tap Download", fontSize = 12.sp, color = TextDim) }
        Text(opts.first { it.first == q }.second, color = Accent, fontWeight = FontWeight.SemiBold)
        DropdownMenu(open, { open = false }) {
            opts.forEach { (k, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { q = k; app.puretube.download.Downloads.defaultQuality = k; open = false }) }
        }
    }
    Toggle("Download on Wi-Fi only", "Saves mobile data", wifi) { wifi = it; app.puretube.download.Downloads.wifiOnly = it }
}

/** Daily watching limit and a summary of the last 7 days. */
@Composable
private fun UpdatesCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf(app.puretube.update.Updater.token(ctx)) }
    var repo by remember { mutableStateOf(app.puretube.update.Updater.repo(ctx)) }
    var editing by remember { mutableStateOf(token.isBlank() || repo.isBlank()) }
    val msg by app.puretube.update.Updater.message.collectAsState()
    val prog by app.puretube.update.Updater.progress.collectAsState()
    var checking by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(14.dp)).background(Surface1).padding(14.dp)) {
        Text("Version ${app.puretube.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleSmall)
        Text("Updates come from a private GitHub repository you choose. PureTube checks when it opens.", fontSize = 12.sp, color = TextDim)
        Spacer(Modifier.height(10.dp))
        if (editing) {
            OutlinedTextField(repo, { repo = it }, singleLine = true, label = { Text("Repository (owner/name)") },
                placeholder = { Text("owner/puretube") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(token, { token = it }, singleLine = true, label = { Text("GitHub access token") },
                placeholder = { Text("github_pat_…") }, modifier = Modifier.fillMaxWidth())
            Text("Create one at github.com → Settings → Developer settings → Fine-grained tokens: repository access " +
                "\"Only select repositories\" → the update repository, permission Contents: Read-only.", fontSize = 11.sp, color = TextDim)
            Spacer(Modifier.height(8.dp))
            GradientButton("Save token", null, Modifier.fillMaxWidth()) {
                app.puretube.update.Updater.setToken(ctx, token); app.puretube.update.Updater.setRepo(ctx, repo); editing = false
                scope.launch { checking = true; app.puretube.update.Updater.check(ctx, manual = true); checking = false }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Repository and token saved", color = TextDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { editing = true }) { Text("Change") }
        }
        Spacer(Modifier.height(8.dp))
        GhostButton(if (checking) "Checking…" else "Check for updates", Icons.Default.SystemUpdate, Modifier.fillMaxWidth()) {
            scope.launch { checking = true; app.puretube.update.Updater.check(ctx, manual = true); checking = false }
        }
        prog?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) }
        msg?.let { Text(it, fontSize = 12.sp, color = TextDim, modifier = Modifier.padding(top = 8.dp)) }
    }
}

@Composable
private fun FocusCard() {
    var limit by remember { mutableIntStateOf(Store.dailyLimitMin) }
    var open by remember { mutableStateOf(false) }
    val opts = listOf(0, 15, 30, 45, 60, 90, 120, 180)
    fun fmt(m: Int) = if (m == 0) "Off" else if (m < 60) "$m min" else "${m / 60} h" + (if (m % 60 > 0) " ${m % 60} min" else "")
    val days = (6 downTo 0).map { Store.watchedMs(it) / 60_000 }
    val labels = (6 downTo 0).map { java.time.LocalDate.now().minusDays(it.toLong()).dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()) }
    val top = remember { Store.weekChannels().take(3) }
    Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(14.dp)).background(Surface1).padding(14.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = true }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Daily watching limit")
                Text("PureTube pauses and asks when you reach it", fontSize = 12.sp, color = TextDim)
            }
            Text(fmt(limit), color = Accent, fontWeight = FontWeight.SemiBold)
            DropdownMenu(open, { open = false }) {
                opts.forEach { m -> DropdownMenuItem(text = { Text(fmt(m)) }, onClick = { limit = m; Store.dailyLimitMin = m; open = false }) }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("Your week · ${days.sum()} min watched" + if (limit > 0) " · today ${days.last()} of $limit min" else "", style = MaterialTheme.typography.labelMedium, color = TextDim)
        Spacer(Modifier.height(10.dp))
        val max = (days.maxOrNull() ?: 0).coerceAtLeast(1)
        Row(Modifier.fillMaxWidth().height(90.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            days.forEachIndexed { i, m ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    if (m > 0) Text("$m", fontSize = 10.sp, color = TextDim)
                    Box(Modifier.width(18.dp).height((62f * m / max).coerceAtLeast(3f).dp).clip(RoundedCornerShape(5.dp))
                        .background(if (i == 6) Accent else Surface2))
                    Text(labels[i], fontSize = 11.sp, color = TextDim)
                }
            }
        }
        if (top.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("Most watched: " + top.joinToString(" · ") { "${it.first} (${it.second / 60_000} min)" }, fontSize = 12.sp, color = TextDim)
        }
    }
}

@Composable
private fun FrameRatePicker() {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(Store.fpsMode) }
    val rates = remember { (ctx as? MainActivity)?.supportedRates() ?: emptyList() }
    var open by remember { mutableStateOf(false) }
    val presets = listOf(
        "smooth" to ("Smoothest" to "Prefers 60 fps videos and your screen's fastest rate"),
        "match" to ("Match the video" to "Screen switches to a rate the video divides into evenly, so 24/25/30 fps videos don't judder"),
        "battery" to ("Battery saver" to "30 fps videos and a 60 Hz screen"))
    val fixed = listOf(23.976f to "23.976 (film)", 30f to "30", 60f to "60", 90f to "90", 120f to "120", 144f to "144", 165f to "165")
    fun supported(f: Float) = rates.any { kotlin.math.abs(it - f) < 1.5f } || (f < 30 && rates.any { r -> kotlin.math.abs(r / f - kotlin.math.round(r / f)) < 0.02f })
    val current = presets.firstOrNull { it.first == mode }?.second?.first
        ?: fixed.firstOrNull { "fixed:${it.first}" == mode }?.let { "${it.second} Hz screen" } ?: "Smoothest"
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row { Text("Frame rate", Modifier.weight(1f)); Text(current, color = Accent, fontWeight = FontWeight.SemiBold) }
        if (rates.isNotEmpty()) Text("Your screen supports " + rates.joinToString(" · ") { "$it Hz" } + ". YouTube videos are filmed at up to 60 fps.",
            fontSize = 12.sp, color = TextDim)
        DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 460.dp)) {
            presets.forEach { (k, v) ->
                DropdownMenuItem(text = { Column { Text(v.first); Text(v.second, fontSize = 12.sp, color = TextDim) } },
                    trailingIcon = { if (mode == k) Icon(Icons.Default.Check, null, tint = Accent) },
                    onClick = { mode = k; Store.fpsMode = k; open = false })
            }
            HorizontalDivider()
            Text("Fixed screen rate", fontSize = 12.sp, color = TextDim, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            fixed.forEach { (f, label) ->
                val ok = supported(f); val key = "fixed:$f"
                DropdownMenuItem(enabled = ok,
                    text = { Column { Text("$label Hz"); if (!ok) Text("Not supported by this screen", fontSize = 12.sp, color = TextDim)
                        else if (f < 30 && rates.none { kotlin.math.abs(it - f) < 1.5f }) Text("Shown judder-free using a ${rates.filter { r -> kotlin.math.abs(r / f - kotlin.math.round(r / f)) < 0.02f }.maxOrNull()} Hz screen", fontSize = 12.sp, color = TextDim) } },
                    trailingIcon = { if (mode == key) Icon(Icons.Default.Check, null, tint = Accent) },
                    onClick = { mode = key; Store.fpsMode = key; open = false })
            }
        }
    }
}

@Composable
private fun SettingRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TextDim); Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) { Text(title); Text(value, style = MaterialTheme.typography.bodySmall, color = TextDim) }
        Icon(Icons.Default.ChevronRight, null, tint = TextDim)
    }
}

@Composable private fun Section(t: String) =
    Text(t, color = TextDim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp))

@Composable private fun Toggle(title: String, sub: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title); Text(sub, fontSize = 12.sp, color = TextDim) }
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable private fun QualityPicker(title: String, value: Int, options: List<Int>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(title, Modifier.weight(1f)); Text("${value}p", color = Accent, fontWeight = FontWeight.SemiBold)
        DropdownMenu(open, { open = false }) {
            options.forEach { h -> DropdownMenuItem(text = { Text("${h}p" + if (h >= 2160) " (4K)" else "") }, onClick = { onPick(h); open = false }) }
        }
    }
}

/** "Use from anywhere": a secure public link so the Claude app, claude.ai and any computer can connect. */
@Composable
private fun TunnelCard(ctx: Context) {
    var on by remember { mutableStateOf(Store.tunnelEnabled) }
    val st by app.puretube.mcp.Tunnel.status.collectAsState()
    val url by app.puretube.mcp.Tunnel.url.collectAsState()
    var advanced by remember { mutableStateOf(Store.tunnelToken.isNotBlank()) }
    var tok by remember { mutableStateOf(Store.tunnelToken) }
    var host by remember { mutableStateOf(Store.tunnelHost) }
    fun restart() { if (on) { app.puretube.mcp.Tunnel.stop(); McpService.start(ctx) } }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp).background(Bg, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use from anywhere", fontWeight = FontWeight.SemiBold)
                Text("Claude app on this phone, claude.ai, or any computer — through a secure https link", fontSize = 12.sp, color = TextDim)
            }
            Switch(on, { on = it; Store.tunnelEnabled = it; if (it) McpService.start(ctx) else app.puretube.mcp.Tunnel.stop() })
        }
        if (on) {
            Spacer(Modifier.height(6.dp))
            Text("Link: $st", fontSize = 12.sp, color = if (st == "Connected") SponsorGreen else TextDim)
            app.puretube.mcp.Tunnel.connectorUrl()?.takeIf { url != null }?.let { cu ->
                Mono("Connector URL — paste this into Claude", cu, ctx)
                Text("Claude app: Settings → Connectors → Add custom connector → name \"PureTube\", paste the URL, Add. " +
                    "It works the same on claude.ai and Claude Desktop, and for Claude Code: claude mcp add --transport http puretube \"$cu\"",
                    fontSize = 11.sp, color = TextDim)
                if (Store.tunnelToken.isBlank()) Text("Quick link: the address changes whenever the link restarts (e.g. after a reboot). " +
                    "Add a permanent link below to keep it the same forever.", fontSize = 11.sp, color = TextDim, modifier = Modifier.padding(top = 4.dp))
            }
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide permanent link" else "Permanent link (optional)") }
            if (advanced) {
                Text("Create a free tunnel at one.dash.cloudflare.com → Networks → Tunnels, add a public hostname that points to " +
                    "http://localhost:${Store.mcpPort}, then paste its token and hostname here.", fontSize = 11.sp, color = TextDim)
                OutlinedTextField(tok, { tok = it }, singleLine = true, label = { Text("Tunnel token") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(host, { host = it }, singleLine = true, label = { Text("Public hostname, e.g. tube.example.com") }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { Store.tunnelToken = tok; Store.tunnelHost = host; restart() }) { Text("Save and reconnect") }
            }
        }
    }
}

@Composable private fun Mono(label: String?, value: String, ctx: Context) {
    Column(Modifier.padding(vertical = 4.dp)) {
        if (label != null) Text(label, fontSize = 12.sp, color = TextDim)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.weight(1f)
                .background(Bg, RoundedCornerShape(8.dp)).padding(8.dp))
            IconButton(onClick = {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("puretube", value))
                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
            }) { Icon(Icons.Default.ContentCopy, null, tint = TextDim) }
        }
    }
}
