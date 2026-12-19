package app.puretube.ui

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.OrientationEventListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil.compose.AsyncImage
import app.puretube.data.Store
import app.puretube.data.VideoItem
import app.puretube.data.Yt
import app.puretube.player.PlaybackService
import app.puretube.player.PlayerHolder
import com.google.common.util.concurrent.ListenableFuture
import java.net.URLDecoder
import java.net.URLEncoder

class MainActivity : ComponentActivity() {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val pip = mutableStateOf(false)
    private var onPlayerRoute = false
    private var fsLocked = false        // fullscreen is held in landscape until the user leaves it
    private var sawLandscape = false
    private var restorePending = false
    private lateinit var orientationListener: OrientationEventListener

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN || !onPlayerRoute) return
                val physLand = deg in 65..115 || deg in 245..295
                val physPort = deg < 20 || deg > 340
                if (fsLocked) {
                    if (physLand) sawLandscape = true
                    // turning the phone back upright (after it was sideways) leaves fullscreen
                    if (sawLandscape && physPort) setFullscreen(false)
                } else if (restorePending && physPort) {
                    restorePending = false
                    requestedOrientation = if (Store.autoRotate) ActivityInfo.SCREEN_ORIENTATION_FULL_USER else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        }
        handleIntent(intent)
        setContent { PureTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    private val pendingPlaylist = kotlinx.coroutines.flow.MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 1)

    private fun handleIntent(i: Intent?) {
        val text = i?.dataString ?: i?.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = Regex("https?://\\S+").find(text)?.value ?: return
        if (Yt.isPlaylistUrl(url)) { pendingPlaylist.tryEmit(url); return }
        if (Yt.videoId(url) != null) {
            val t = Regex("[?&]t=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
            PlayerHolder.play(url, t?.times(1000) ?: -1)
        }
    }

    override fun onStart() {
        super.onStart()
        orientationListener.enable()
        controllerFuture = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        orientationListener.disable()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onStop()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (onPlayerRoute && PlayerHolder.player.isPlaying && !PlayerHolder.audioOnly.value) {
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pip.value = inPip
    }

    fun setPlayerRoute(on: Boolean) {
        onPlayerRoute = on
        if (!on) { fsLocked = false; restorePending = false; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        else if (!fsLocked) requestedOrientation =
            if (Store.autoRotate) ActivityInfo.SCREEN_ORIENTATION_FULL_USER else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    /** Called when the screen actually turns landscape on the player (by button, swipe or rotating the phone). */
    fun lockLandscape(byRotation: Boolean) {
        if (fsLocked) return
        fsLocked = true; sawLandscape = byRotation; restorePending = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    fun setFullscreen(on: Boolean) {
        if (on) {
            fsLocked = true; sawLandscape = false; restorePending = false
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            fsLocked = false; restorePending = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    /** Chooses the screen refresh rate for the current video according to the frame-rate setting. */
    fun applyRefreshRate(videoFps: Int?) {
        val d = if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        val cur = d?.mode ?: return
        val modes = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
        if (modes.isEmpty()) return
        val pick = when (Store.fpsMode) {
            "battery" -> modes.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }
            else -> if (Store.fpsMode.startsWith("fixed:")) {
                // a specific screen rate chosen by the user (23.976 picks the closest mode, usually 24 or 120 Hz)
                val want = Store.fpsMode.removePrefix("fixed:").toFloatOrNull() ?: 60f
                modes.firstOrNull { kotlin.math.abs(it.refreshRate - want) < 1f }
                    // no exact mode (e.g. 23.976 on a 60/120 Hz phone): use a whole multiple, so film still plays judder-free
                    ?: modes.filter { m -> val r = m.refreshRate / want; kotlin.math.abs(r - kotlin.math.round(r)) < 0.02f }.maxByOrNull { it.refreshRate }
                    ?: modes.minByOrNull { kotlin.math.abs(it.refreshRate - want) }
            } else null
        } ?: when (Store.fpsMode) {
            "match" -> videoFps?.takeIf { it > 0 }?.let { f ->
                // highest rate that is a whole multiple of the video's frame rate (e.g. 24 fps → 120 Hz, 30 → 90/120, 25 → 100/50)
                modes.filter { m -> val r = m.refreshRate / f; kotlin.math.abs(r - kotlin.math.round(r)) < 0.02f }.maxByOrNull { it.refreshRate }
            } ?: modes.maxByOrNull { it.refreshRate }
            else -> modes.maxByOrNull { it.refreshRate }
        } ?: return
        val lp = window.attributes
        if (lp.preferredDisplayModeId != pick.modeId) { lp.preferredDisplayModeId = pick.modeId; window.attributes = lp }
    }

    /** Refresh rates this phone supports, for the settings screen. */
    fun supportedRates(): List<Int> {
        val d = if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        return d?.supportedModes?.map { kotlin.math.round(it.refreshRate).toInt() }?.distinct()?.sorted() ?: emptyList()
    }

    fun immersive(on: Boolean) {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else c.show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    @Composable
    private fun Root() {
        val nav = rememberNavController()
        val entry by nav.currentBackStackEntryAsState()
        val route = entry?.destination?.route ?: "home"
        val current by PlayerHolder.current.collectAsState()
        val inPip by pip
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val onPlayer = route == "player"
        val fullscreen = onPlayer && landscape

        LaunchedEffect(onPlayer) { setPlayerRoute(onPlayer) }
        val sel by PlayerHolder.selected.collectAsState()
        LaunchedEffect(onPlayer, sel?.fps) { applyRefreshRate(if (onPlayer) sel?.fps else null) }
        LaunchedEffect(fullscreen, inPip) {
            immersive(fullscreen || inPip)
            if (fullscreen) lockLandscape(byRotation = true)
        }
        LaunchedEffect(Unit) {
            PlayerHolder.openPlayer.collect { if (nav.currentDestination?.route != "player") nav.navigate("player") { launchSingleTop = true } }
        }
        LaunchedEffect(Unit) { app.puretube.download.Downloads.message.collect { m ->
            if (m != null) { Toast.makeText(this@MainActivity, m, Toast.LENGTH_SHORT).show(); app.puretube.download.Downloads.message.value = null } } }
        LaunchedEffect(Unit) { PlayerHolder.toast.collect { if (nav.currentDestination?.route != "player") Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show() } }

        val play: (VideoItem) -> Unit = { PlayerHolder.play(it.url) }
        val openChannel: (String) -> Unit = { nav.navigate("channel/" + URLEncoder.encode(it, "UTF-8")) }
        val openPlaylist: (String) -> Unit = { nav.navigate("playlist/" + URLEncoder.encode(it, "UTF-8")) }
        LaunchedEffect(Unit) { pendingPlaylist.collect { openPlaylist(it) } }

        CrashReportDialog()
        UpdateDialog()
        val limitHit by PlayerHolder.limitReached.collectAsState()
        if (limitHit) AlertDialog(onDismissRequest = {},
            title = { Text("Daily limit reached") },
            text = { Text("You've watched ${Store.watchedMs() / 60_000} minutes today, your limit is ${Store.dailyLimitMin + Store.extraMinutesToday}. Take a break?") },
            confirmButton = { TextButton(onClick = { PlayerHolder.limitReached.value = false; PlayerHolder.stop() }) { Text("Stop for today") } },
            dismissButton = { TextButton(onClick = {
                Store.extraMinutesToday = Store.extraMinutesToday + 10; PlayerHolder.limitReached.value = false; PlayerHolder.player.play() }) { Text("10 more minutes") } })
        androidx.compose.runtime.CompositionLocalProvider(LocalNav provides nav) {
        Scaffold(
            containerColor = Bg,
            bottomBar = {
                if (!onPlayer && !route.startsWith("signin") && !route.startsWith("google")) Column(Modifier.widthIn(max = if (landscape) 720.dp else Dp.Unspecified)) {
                    androidx.compose.animation.AnimatedVisibility(current != null,
                        enter = slideInVertically(tween(280)) { it } + fadeIn(tween(200)),
                        exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(180))) {
                        MiniPlayer { nav.navigate("player") { launchSingleTop = true } }
                    }
                    if (!landscape) BottomBar(nav, route)
                }
            },
            contentWindowInsets = if (onPlayer) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets
        ) { pad ->
          Row(Modifier.fillMaxSize()) {
            if (landscape && !onPlayer && !route.startsWith("signin")) SideRail(nav, route)
            NavHost(nav, "home", Modifier.weight(1f).padding(if (onPlayer) PaddingValues(0.dp) else pad).let {
                    // on wide screens keep reading width comfortable instead of stretching edge to edge
                    if (landscape && !onPlayer) it.wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 900.dp) else it },
                // calm, consistent motion between screens
                enterTransition = { fadeIn(tween(220, delayMillis = 40)) + slideInHorizontally(tween(260)) { it / 18 } },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(220, delayMillis = 40)) + slideInHorizontally(tween(260)) { -it / 18 } },
                popExitTransition = { fadeOut(tween(160)) }) {
                composable("home") { ProfileFrame(onSearch = { nav.navigate("search") { launchSingleTop = true } }) { HomeScreen(play, openChannel, onSearch = { nav.navigate("search") { launchSingleTop = true } }, onSignIn = { nav.navigate("signin/sync") }) } }
                composable("signin/{mode}") { e ->
                    SignInScreen(newAccount = e.arguments?.getString("mode") == "new", onDone = { n ->
                        Toast.makeText(this@MainActivity, "Signed in. $n channels added.", Toast.LENGTH_LONG).show()
                        FeedCache.items = emptyList(); FeedCache.at = 0
                        nav.popBackStack("home", false)
                    }, onBack = { nav.popBackStack() })
                }
                composable("search") { SearchScreen(play, openChannel, { PlayerHolder.play(it) }, openPlaylist) }
                composable("playlist/{u}") { e -> PlaylistScreen(URLDecoder.decode(e.arguments?.getString("u") ?: "", "UTF-8")) { nav.popBackStack() } }
                composable("library") { ProfileFrame(title = "Library") { LibraryScreen(play, openChannel, openPlaylist) } }
                composable("settings") { SettingsScreen(onSignIn = { nav.navigate("signin/sync") }, onAddAccount = { nav.navigate("signin/new") }) }
                composable("channel/{u}") { e ->
                    ChannelScreen(URLDecoder.decode(e.arguments?.getString("u") ?: "", "UTF-8"), play) { nav.popBackStack() }
                }
                composable("player",
                    // the player rises from the mini player and sinks back into it, like a sheet
                    enterTransition = { slideInVertically(tween(320, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { it } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popEnterTransition = { fadeIn(tween(160)) },
                    popExitTransition = { slideOutVertically(tween(280, easing = androidx.compose.animation.core.FastOutLinearInEasing)) { it } + fadeOut(tween(260)) }) {
                    BackHandler(fullscreen) { setFullscreen(false) }
                    PlayerScreen(fullscreen, inPip,
                        onFullscreen = { setFullscreen(it) },
                        onMinimize = { nav.popBackStack() },
                        onChannel = { u -> nav.popBackStack(); openChannel(u) },
                        onPlaylist = { u -> nav.popBackStack(); openPlaylist(u) })
                }
            }
          }
        }
        }
        ConnectionBanner()   // drawn last so it sits above everything
    }
}

/** Compact app bar: wordmark, search, and an account button (switch account, add account, incognito, Claude). */
@Composable
fun TopBar(title: String? = null, onSearch: (() -> Unit)? = null) {
    val profile by Store.profile.collectAsState()
    val accounts by Store.accounts.collectAsState()
    var open by remember { mutableStateOf(false) }
    val nav = LocalNav.current
    val acct = accounts.firstOrNull { it.id == profile }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (title == null) {
            // the app icon's mark (a P whose bowl is a lens); a sapphire tile on the light theme
            if (ThemeState.light) Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))) {
                // light theme: the full sapphire icon as a small tile, so the mark keeps its colour
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.puretube.R.drawable.ic_launcher_bg), null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.puretube.R.drawable.ic_launcher_fg), null,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f })
            }
            else androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.puretube.R.drawable.ic_launcher_fg), null,
                modifier = Modifier.size(34.dp).graphicsLayer { scaleX = 1.45f; scaleY = 1.45f })
            Spacer(Modifier.width(8.dp))
            Text("PureTube", style = MaterialTheme.typography.titleLarge, maxLines = 1)
        } else Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 1)
        Spacer(Modifier.weight(1f))
        if (onSearch != null) {
            IconButton(onClick = { SearchState.voiceRequest = true; onSearch() }) { Icon(Icons.Default.Mic, "Search by voice") }
            IconButton(onClick = onSearch) { Icon(Icons.Default.Search, "Search") }
        }
        Box {
            Box(Modifier.size(34.dp).clip(CircleShape).clickable { open = true }, contentAlignment = Alignment.Center) {
                when (profile) {
                    "incognito" -> Box(Modifier.fillMaxSize().background(Surface2), contentAlignment = Alignment.Center) { Icon(Icons.Default.VisibilityOff, "Incognito", Modifier.size(18.dp)) }
                    "agent" -> Box(Modifier.fillMaxSize().background(Surface2), contentAlignment = Alignment.Center) { Icon(Icons.Default.AutoAwesome, "Claude", Modifier.size(18.dp), tint = Accent) }
                    else -> LetterAvatar(acct?.name ?: "You", 34)
                }
            }
            DropdownMenu(open, { open = false }, containerColor = Surface1, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(280.dp)) {
                Text("Accounts", style = MaterialTheme.typography.labelMedium, color = TextDim, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                accounts.forEach { a ->
                    DropdownMenuItem(
                        leadingIcon = { LetterAvatar(a.name, 28) },
                        trailingIcon = { if (a.id == profile) Icon(Icons.Default.Check, null, tint = Accent) },
                        text = { Column { Text(a.name, fontWeight = FontWeight.Medium); Text(if (a.signedIn) "Signed in" else "Not signed in", style = MaterialTheme.typography.bodySmall, color = TextDim) } },
                        onClick = { open = false; switchTo(a.id) })
                }
                DropdownMenuItem(leadingIcon = { Icon(Icons.Default.PersonAdd, null) }, text = { Text("Add account") },
                    onClick = { open = false; nav?.navigate("signin/new") })
                HorizontalDivider(color = Stroke)
                DropdownMenuItem(leadingIcon = { Icon(Icons.Default.VisibilityOff, null) },
                    trailingIcon = { if (profile == "incognito") Icon(Icons.Default.Check, null, tint = Accent) },
                    text = { Column { Text("Incognito"); Text("Nothing you watch is saved", style = MaterialTheme.typography.bodySmall, color = TextDim) } },
                    onClick = { open = false; switchTo(if (profile == "incognito") Store.lastAccount else "incognito") })
                DropdownMenuItem(leadingIcon = { Icon(Icons.Default.AutoAwesome, null) },
                    trailingIcon = { if (profile == "agent") Icon(Icons.Default.Check, null, tint = Accent) },
                    text = { Column { Text("Claude"); Text("What Claude follows and watches", style = MaterialTheme.typography.bodySmall, color = TextDim) } },
                    onClick = { open = false; switchTo("agent") })
                HorizontalDivider(color = Stroke)
                DropdownMenuItem(leadingIcon = { Icon(Icons.Default.ManageAccounts, null) }, text = { Text("Manage accounts") },
                    onClick = { open = false; nav?.navigate("settings") { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true } })
            }
        }
    }
}

fun switchTo(id: String) {
    if (id == Store.profile.value) return
    Store.setProfile(id); FeedCache.items = emptyList(); FeedCache.at = 0; RecCache.items = emptyList()
}

val LocalNav = androidx.compose.runtime.staticCompositionLocalOf<NavHostController?> { null }

/** Offline: a banner that stays until the connection returns. Back online: a short green note, then it slides away. */
@Composable
private fun ConnectionBanner() {
    val online by app.puretube.net.Connectivity.online.collectAsState()
    var show by remember { mutableStateOf(!online) }
    var wasOffline by remember { mutableStateOf(!online) }
    LaunchedEffect(online) {
        if (!online) { show = true; wasOffline = true }
        else if (wasOffline) { show = true; kotlinx.coroutines.delay(2500); show = false; wasOffline = false }
        else show = false
    }
    androidx.compose.animation.AnimatedVisibility(show, enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut(),
        modifier = Modifier.zIndex(10f)) {
        Row(Modifier.fillMaxWidth().background(if (online) Color(0xFF15803D) else Color(0xFF3F3F46)).statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (online) Icons.Default.Wifi else Icons.Default.WifiOff, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(if (online) "Back online" else "You're offline · downloaded videos still play",
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** Checks for a new version on start (at most every 6 hours) and offers to install it. */
@Composable
private fun UpdateDialog() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { app.puretube.update.Updater.check(ctx) }
    val rel by app.puretube.update.Updater.available.collectAsState()
    val prog by app.puretube.update.Updater.progress.collectAsState()
    var dismissed by remember { mutableStateOf(false) }
    val r = rel ?: return
    if (dismissed && prog == null) return
    AlertDialog(onDismissRequest = { if (prog == null) dismissed = true },
        title = { Text("PureTube ${r.version} is available") },
        text = {
            Column {
                Text(r.notes.ifBlank { "Bug fixes and improvements." }.take(600), style = MaterialTheme.typography.bodySmall)
                prog?.let { Spacer(Modifier.height(10.dp)); LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("Downloading… $it%", style = MaterialTheme.typography.bodySmall, color = TextDim) }
            }
        },
        confirmButton = { TextButton(enabled = prog == null, onClick = { scope.launch { app.puretube.update.Updater.install(ctx, r) } }) { Text("Update") } },
        dismissButton = { TextButton(enabled = prog == null, onClick = { dismissed = true }) { Text("Later") } })
}

/** If the app crashed last time, show what happened so it can be shared and fixed. */
@Composable
private fun CrashReportDialog() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val file = remember { app.puretube.App.crashFile(ctx) }
    var text by remember { mutableStateOf(if (file.exists()) file.readText() else null) }
    val t = text ?: return
    AlertDialog(onDismissRequest = { file.delete(); text = null },
        title = { Text("PureTube closed unexpectedly") },
        text = { Text("Share this report so the problem can be fixed.\n\n" + t.lines().take(8).joinToString("\n"), style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = {
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Share crash report"))
            file.delete(); text = null }) { Text("Share report") } },
        dismissButton = { TextButton(onClick = { file.delete(); text = null }) { Text("Dismiss") } })
}

/** Wraps Home and Library: the top bar plus an incognito / Claude banner when relevant. */
@Composable
fun ProfileFrame(title: String? = null, onSearch: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val profile by Store.profile.collectAsState()
    Column(Modifier.fillMaxSize()) {
        TopBar(title, onSearch)
        if (profile == "incognito" || profile == "agent") {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(8.dp)).background(Surface2)
                .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (profile == "agent") Icons.Default.AutoAwesome else Icons.Default.VisibilityOff, null, modifier = Modifier.size(14.dp), tint = TextDim)
                Spacer(Modifier.width(6.dp))
                Text(if (profile == "agent") "Claude's profile · what Claude follows and watches" else "Incognito · nothing you watch is saved",
                    style = MaterialTheme.typography.labelMedium, color = TextDim)
            }
        }
        key(profile) { content() }
    }
}

@Composable
private fun MiniPlayer(onOpen: () -> Unit) {
    val v by PlayerHolder.current.collectAsState()
    val ps by rememberPlayerState()
    val video = v ?: return
    val (a, _) = rememberAccent(video.thumbnail)
    val tint by animateColorAsState(a.copy(alpha = .22f), tween(600), label = "tint")
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    // swipe sideways to dismiss, swipe up to open
    val dragX = remember { androidx.compose.animation.core.Animatable(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val progress by androidx.compose.animation.core.animateFloatAsState(
        if (ps.dur > 0) (ps.pos.toFloat() / ps.dur).coerceIn(0f, 1f) else 0f, tween(220, easing = androidx.compose.animation.core.LinearEasing), label = "mp")
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
        .graphicsLayer { translationX = dragX.value; alpha = 1f - (kotlin.math.abs(dragX.value) / 900f).coerceIn(0f, 0.8f) }
        .pressScale(src, 0.97f)
        .pointerInput(Unit) {
            detectDragGestures(
                onDragEnd = {
                    when {
                        dragY < -60 -> { dragY = 0f; onOpen() }
                        kotlin.math.abs(dragX.value) > size.width * 0.35f -> scope.launch {
                            dragX.animateTo(if (dragX.value > 0) size.width * 1.2f else -size.width * 1.2f, tween(180)); PlayerHolder.stop(); dragX.snapTo(0f) }
                        else -> scope.launch { dragX.animateTo(0f, androidx.compose.animation.core.spring(0.6f, 400f)) }
                    }
                    dragY = 0f
                },
                onDrag = { ch, d -> ch.consume(); dragY += d.y; if (kotlin.math.abs(d.x) > kotlin.math.abs(d.y)) scope.launch { dragX.snapTo(dragX.value + d.x) } })
        }
        .clip(RoundedCornerShape(16.dp))
        .background(Brush.horizontalGradient(listOf(tint, Surface1, Surface1)))
        .border(1.dp, Stroke, RoundedCornerShape(16.dp)).clickable(interactionSource = src, indication = null, onClick = onOpen)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // live video keeps playing in the mini player while you browse
            Box(Modifier.width(112.dp).height(63.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                AsyncImage(video.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (!PlayerHolder.audioOnly.value) androidx.compose.ui.viewinterop.AndroidView(
                    factory = { c ->
                        (android.view.LayoutInflater.from(c).inflate(app.puretube.R.layout.player_view, null) as androidx.media3.ui.PlayerView)
                            .also { it.player = PlayerHolder.player }
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(10.dp))
            AnimatedContent(video.url, transitionSpec = { (fadeIn(tween(250)) + slideInVertically(tween(250)) { it / 3 }) togetherWith fadeOut(tween(150)) },
                modifier = Modifier.weight(1f), label = "mpText") { _ ->
                Column {
                    Text(video.title, maxLines = 1, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 2500))
                    Text(video.channel, maxLines = 1, color = TextDim, fontSize = 12.sp)
                }
            }
            IconButton(onClick = { val p = PlayerHolder.player; if (p.isPlaying) p.pause() else PlayerHolder.resume() }) {
                PlayPauseIcon(ps.playing, ps.ended, Fg, 24)
            }
            IconButton(onClick = { scope.launch { dragX.animateTo(900f, tween(200)); PlayerHolder.stop(); dragX.snapTo(0f) } }) { Icon(Icons.Default.Close, null) }
        }
        Box(Modifier.fillMaxWidth().height(2.dp).background(Fg.copy(alpha = 0.13f))) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Color(0xFFEF4444)))
        }
    }
}

/** Landscape navigation: a slim rail on the left keeps the full height for content. */
@Composable
private fun SideRail(nav: NavHostController, route: String) {
    val items = listOf(Triple("home", "Home", Icons.Outlined.Home to Icons.Filled.Home),
        Triple("search", "Search", Icons.Outlined.Search to Icons.Filled.Search),
        Triple("library", "Library", Icons.Outlined.VideoLibrary to Icons.Filled.VideoLibrary),
        Triple("settings", "Settings", Icons.Outlined.Settings to Icons.Filled.Settings))
    Row(Modifier.fillMaxHeight()) {
        Column(Modifier.fillMaxHeight().width(80.dp).background(Bg).systemBarsPadding().padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { (r, label, icons) ->
                val on = route == r
                Column(Modifier.width(64.dp).clip(RoundedCornerShape(16.dp)).background(if (on) Surface2 else Color.Transparent).clickable {
                    if (on) { ReselectBus.events.tryEmit(r); return@clickable }
                    if (r == "home") { if (!nav.popBackStack("home", false)) nav.navigate("home") { launchSingleTop = true }; return@clickable }
                    nav.navigate(r) { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true }
                }.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (on) icons.second else icons.first, label, tint = if (on) Fg else TextDim)
                    Text(label, fontSize = 11.sp, color = if (on) Fg else TextDim, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        VerticalDivider(color = Stroke)
    }
}

@Composable
private fun BottomBar(nav: NavHostController, route: String) {
    val items = listOf(Triple("home", "Home", Icons.Outlined.Home to Icons.Filled.Home),
        Triple("search", "Search", Icons.Outlined.Search to Icons.Filled.Search),
        Triple("library", "Library", Icons.Outlined.VideoLibrary to Icons.Filled.VideoLibrary),
        Triple("settings", "Settings", Icons.Outlined.Settings to Icons.Filled.Settings))
    Column(Modifier.fillMaxWidth().background(Bg)) {
        HorizontalDivider(color = Stroke)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            items.forEach { (r, label, icons) ->
                val on = route == r
                Column(Modifier.weight(1f).fillMaxHeight().clickable(interactionSource = null, indication = androidx.compose.material3.ripple(bounded = false, radius = 36.dp)) {
                    if (on) { ReselectBus.events.tryEmit(r); return@clickable }
                    // Home is the base screen: go back to it rather than stacking a new copy (this is what got stuck before)
                    if (r == "home") { if (!nav.popBackStack("home", false)) nav.navigate("home") { launchSingleTop = true }; return@clickable }
                    nav.navigate(r) { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true }
                }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(if (on) icons.second else icons.first, label, tint = if (on) Fg else TextDim, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.height(3.dp))
                    Text(label, fontSize = 11.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) Fg else TextDim)
                }
            }
        }
    }
}

/** Used by screenshot tests. */
@Composable
fun PreviewBottomBar() { BottomBar(rememberNavController(), "home") }
