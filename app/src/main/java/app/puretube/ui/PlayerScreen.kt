package app.puretube.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.view.LayoutInflater
import android.view.TextureView
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.WatchLater
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import app.puretube.R
import app.puretube.data.*
import app.puretube.player.PlayerHolder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PState(val pos: Long, val buf: Long, val dur: Long, val playing: Boolean, val buffering: Boolean, val ended: Boolean)

@Composable
fun rememberPlayerState(): State<PState> {
    val s = remember { mutableStateOf(PState(0, 0, 0, false, false, false)) }
    LaunchedEffect(Unit) {
        val p = PlayerHolder.player
        while (true) {
            s.value = PState(p.currentPosition, p.bufferedPosition, p.duration.coerceAtLeast(0), p.isPlaying,
                p.playbackState == Player.STATE_BUFFERING, p.playbackState == Player.STATE_ENDED)
            delay(200)
        }
    }
    return s
}

/** Pick a vivid accent colour from a thumbnail. */
@Composable
fun rememberAccent(url: String?): Pair<Color, Color> {
    val ctx = LocalContext.current
    var pair by remember { mutableStateOf(Accent to Accent2) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).allowHardware(false).size(160).build())
        val bmp = ((r as? SuccessResult)?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        val p = Palette.from(bmp).generate()
        val a = p.vibrantSwatch?.rgb ?: p.lightVibrantSwatch?.rgb ?: p.dominantSwatch?.rgb ?: return@LaunchedEffect
        val b = p.lightVibrantSwatch?.rgb ?: p.mutedSwatch?.rgb ?: a
        pair = vivid(a) to vivid(ColorUtils.blendARGB(b, 0xFFFFFFFF.toInt(), 0.25f))
    }
    return pair
}

private suspend fun ambientFromStoryboard(fs: org.schabi.newpipe.extractor.stream.Frameset, posMs: Long): Color? = runCatching {
    val b = fs.getFrameBoundsAt(posMs)
    val page = spritePage(fs.urls[b[0]]) ?: return null
    val w = (b[3] - b[1]).coerceAtMost(page.width - b[1]); val h = (b[4] - b[2]).coerceAtMost(page.height - b[2])
    val crop = Bitmap.createBitmap(page, b[1], b[2], w, h)
    val p = Palette.from(crop).maximumColorCount(8).generate()
    (p.vibrantSwatch ?: p.dominantSwatch)?.rgb?.let { vivid(it) }
}.getOrNull()

private fun vivid(c: Int): Color {
    val hsl = FloatArray(3); ColorUtils.colorToHSL(c, hsl)
    hsl[1] = hsl[1].coerceAtLeast(0.55f); hsl[2] = hsl[2].coerceIn(0.5f, 0.68f)
    return Color(ColorUtils.HSLToColor(hsl))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    fullscreen: Boolean,
    inPip: Boolean,
    onFullscreen: (Boolean) -> Unit,
    onMinimize: () -> Unit,
    onChannel: (String) -> Unit,
    onPlaylist: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val video by PlayerHolder.current.collectAsState()
    val info by PlayerHolder.info.collectAsState()
    val loading by PlayerHolder.loading.collectAsState()
    val error by PlayerHolder.error.collectAsState()
    val moments by PlayerHolder.moments.collectAsState()
    val sponsors by PlayerHolder.sponsors.collectAsState()
    val quality by PlayerHolder.selected.collectAsState()
    val ps by rememberPlayerState()
    val (thumbA, thumbB) = rememberAccent(video?.thumbnail)
    var liveAccent by remember { mutableStateOf<Color?>(null) }
    val accentA by androidx.compose.animation.animateColorAsState(liveAccent ?: thumbA, androidx.compose.animation.core.tween(900), label = "a")
    val accentB by androidx.compose.animation.animateColorAsState(thumbB, androidx.compose.animation.core.tween(900), label = "b")
    var controls by remember { mutableStateOf(true) }
    var scrubbing by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var captions by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(false) }
    var seekFlash by remember { mutableStateOf<String?>(null) }
    var rippleSide by remember { mutableIntStateOf(0) }
    var rippleSecs by remember { mutableIntStateOf(0) }
    var rippleTick by remember { mutableIntStateOf(0) }
    var rippleAt by remember { mutableLongStateOf(0L) }
    fun seekBy(side: Int) {
        val p = PlayerHolder.player
        val now = System.currentTimeMillis()
        rippleSecs = if (side == rippleSide && now - rippleAt < 1000) rippleSecs + 10 else 10
        rippleSide = side; rippleAt = now; rippleTick++
        p.seekTo((p.currentPosition + side * 10_000L).coerceIn(0, p.duration.coerceAtLeast(0)))
    }
    LaunchedEffect(rippleTick) { delay(1000); if (System.currentTimeMillis() - rippleAt >= 1000) rippleSide = 0 }
    var gestureHud by remember { mutableStateOf<String?>(null) }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    val transcript by PlayerHolder.transcript.collectAsState()

    // auto-hide controls
    LaunchedEffect(controls, ps.playing, scrubbing) {
        if (controls && ps.playing && !scrubbing) { delay(3500); controls = false }
    }
    LaunchedEffect(seekFlash) { if (seekFlash != null) { delay(650); seekFlash = null } }
    LaunchedEffect(gestureHud) { if (gestureHud != null) { delay(900); gestureHud = null } }
    LaunchedEffect(Unit) { PlayerHolder.toast.collect { if (!it.startsWith("Skipped")) seekFlash = it } }

    // ambient colour follows the scene: sampled from the small storyboard frames, off the main thread
    val frameset = info?.previewFrames?.maxByOrNull { it.frameWidth }
    LaunchedEffect(frameset, Store.ambientMode) {
        while (Store.ambientMode && frameset != null) {
            delay(5000)
            if (!PlayerHolder.player.isPlaying) continue
            val pos = PlayerHolder.player.currentPosition   // the player may only be touched on the main thread
            val c = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ambientFromStoryboard(frameset, pos) }
            if (c != null) liveAccent = c
        }
    }
    LaunchedEffect(video?.url) { liveAccent = null }

    val takeShot: () -> Unit = {
        val sv = playerView?.videoSurfaceView as? android.view.SurfaceView
        val v = video
        if (sv != null && v != null) app.puretube.player.Capture.screenshot(ctx, sv, v.title, PlayerHolder.player.currentPosition) { uri ->
            seekFlash = if (uri != null) "📸 Saved to Pictures/PureTube" else "Screenshot failed"
        }
    }
    val clipMsg by app.puretube.player.Capture.clipResult.collectAsState()
    LaunchedEffect(clipMsg) { clipMsg?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show(); app.puretube.player.Capture.clipResult.value = null } }
    val currentMoment = moments.lastOrNull { it.startSec * 1000 <= ps.pos }
    val captionLine = if (captions) transcript.lastOrNull { it.startMs <= ps.pos && it.endMs + 400 >= ps.pos }?.text else null

    // ---------------------------------------------------------------- video surface
    val surface: @Composable (Modifier) -> Unit = { mod ->
        Box(mod.background(Color.Black)) {
            AndroidView(
                factory = { c ->
                    (LayoutInflater.from(c).inflate(R.layout.player_view, null) as PlayerView).also {
                        it.player = PlayerHolder.player; it.keepScreenOn = true; playerView = it
                    }
                },
                update = { it.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize()
            )
            var poster by remember { mutableStateOf(true) }
            DisposableEffect(video?.url) {
                poster = true
                val l = object : Player.Listener { override fun onRenderedFirstFrame() { poster = false } }
                PlayerHolder.player.addListener(l)
                onDispose { PlayerHolder.player.removeListener(l) }
            }
            LaunchedEffect(PlayerHolder.audioOnly.collectAsState().value) { if (PlayerHolder.audioOnly.value) poster = true }
            androidx.compose.animation.AnimatedVisibility(poster, enter = fadeIn(tween(250)), exit = fadeOut(tween(450)), modifier = Modifier.fillMaxSize()) {
                androidx.compose.animation.Crossfade(video?.thumbnail, animationSpec = tween(350), label = "poster") { thumb ->
                    coil.compose.AsyncImage(thumb, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().background(Color.Black))
                }
            }
            // soft dim while a sponsor section is skipped (also in picture-in-picture)
            val dim by PlayerHolder.skipDim.collectAsState()
            if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
            val audioOnlyNow by PlayerHolder.audioOnly.collectAsState()
            val audioLabel by PlayerHolder.audioLabel.collectAsState()
            if (audioOnlyNow) AudioVisualizer(video?.thumbnail, accentA, accentB,
                (if (Store.hifiAudio) "HI-FI · " else "") + (audioLabel ?: "Audio"), Modifier.fillMaxSize())
            if (!inPip) {
                // gesture layer
                Box(Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                      try {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var startDist = 0f
                            do {
                                val ev = awaitPointerEvent()
                                val pts = ev.changes.filter { it.pressed }
                                if (pts.size >= 2) {
                                    val d = (pts[0].position - pts[1].position).getDistance()
                                    if (startDist == 0f) startDist = d
                                    else {
                                        val r = d / startDist
                                        if (r > 1.15f && !zoom) { zoom = true; gestureHud = "Zoomed to fill" }
                                        if (r < 0.87f && zoom) { zoom = false; gestureHud = "Original size" }
                                    }
                                    ev.changes.forEach { it.consume() }
                                }
                            } while (ev.changes.any { it.pressed })
                        }
                      } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
                    }
                    .pointerInput(fullscreen) {
                        detectTapGestures(
                            onTap = { o ->
                                // while the ripple is showing, single taps on the same side keep seeking (like YouTube)
                                val side = if (o.x < size.width / 2) -1 else 1
                                if (rippleSide == side && System.currentTimeMillis() - rippleAt < 1000) seekBy(side) else controls = !controls
                            },
                            onDoubleTap = { o -> seekBy(if (o.x < size.width / 2) -1 else 1) })
                    }
                    .pointerInput(fullscreen) {
                        var total = 0f; var startX = 0f
                        val am = ctx.getSystemService(AudioManager::class.java)
                        detectVerticalDragGestures(
                            onDragStart = { o -> total = 0f; startX = o.x / size.width },
                            onDragEnd = { runCatching {
                                if (!fullscreen && total < -90) onFullscreen(true)
                                else if (!fullscreen && total > 140) onMinimize()
                                else if (fullscreen && startX in 0.3f..0.7f && total > 110) onFullscreen(false)
                                else if (fullscreen && startX in 0.3f..0.7f && total < -110) onFullscreen(false)
                            } },
                            onVerticalDrag = { _, dy -> runCatching {
                                total += dy
                                if (fullscreen && startX < 0.3f) {
                                    val lp = activity.window.attributes
                                    val cur = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                                    lp.screenBrightness = (cur - dy / size.height).coerceIn(0.02f, 1f)
                                    activity.window.attributes = lp
                                    gestureHud = "☀ ${(lp.screenBrightness * 100).toInt()}%"
                                } else if (fullscreen && startX > 0.7f) {
                                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                    val step = -dy / size.height * max * 1.5f
                                    if (kotlin.math.abs(step) >= 0.35f) {
                                        val v = (am.getStreamVolume(AudioManager.STREAM_MUSIC) + if (step > 0) 1 else -1).coerceIn(0, max)
                                        am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                                        gestureHud = "🔊 ${v * 100 / max}%"
                                    }
                                }
                            } })
                    })

                SeekRipple(rippleSide, rippleSecs, rippleTick)
                UpNextOverlay(accentA)
                captionLine?.let {
                    Text(it, color = Color.White, fontSize = if (fullscreen) 18.sp else 14.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls) 70.dp else 18.dp, start = 24.dp, end = 24.dp)
                            .background(Color(0xB3000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
                }
                val skip by PlayerHolder.lastSkip.collectAsState()
                LaunchedEffect(skip) { if (skip != null) { delay(4500); PlayerHolder.lastSkip.value = null } }
                skip?.let {
                    Row(Modifier.align(Alignment.TopCenter).padding(top = 48.dp).clip(RoundedCornerShape(50)).background(Color(0xCC000000))
                        .padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Skipped " + (if (it.category == "selfpromo") "self-promotion" else "sponsor"), color = Color.White, fontSize = 13.sp)
                        TextButton(onClick = { PlayerHolder.undoSkip() }) { Text("Undo", color = SponsorGreen, fontWeight = FontWeight.Bold) }
                    }
                }
                (seekFlash ?: gestureHud)?.let {
                    Text(it, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                        modifier = Modifier.align(Alignment.Center).background(Color(0x99000000), RoundedCornerShape(50)).padding(horizontal = 18.dp, vertical = 8.dp))
                }
                if ((loading || ps.buffering) && error == null) CircularProgressIndicator(color = accentA, strokeWidth = 3.dp,
                    modifier = Modifier.align(Alignment.Center).size(52.dp))
                AnimatedVisibility((controls || !ps.playing) && error == null, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                    Controls(fullscreen, ps, video, quality, moments, sponsors, currentMoment, accentA, accentB, info?.previewFrames?.maxByOrNull { it.frameWidth },
                        onScrub = { scrubbing = it },
                        onMinimize = onMinimize, onFullscreen = onFullscreen,
                        onSettings = { sheet = "menu" }, onQuality = { sheet = "quality" }, onShot = takeShot,
                        captions = captions, onCaptions = { captions = !captions },
                        zoom = zoom, onZoom = { zoom = !zoom })
                }
                // on top of everything, so Retry is never hidden behind the play button
                error?.let { msg ->
                    val detail by PlayerHolder.errorDetail.collectAsState()
                    Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
                        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Couldn't play this video", color = Color.White, fontWeight = FontWeight.Bold)
                            Text(msg, color = Color(0xCCFFFFFF), fontSize = 13.sp, maxLines = 3, textAlign = TextAlign.Center)
                            detail?.let { Text(it, color = Color(0x80FFFFFF), fontSize = 10.sp, maxLines = 2, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = { PlayerHolder.resume() }) { Text("Retry") }
                                OutlinedButton(onClick = { onMinimize() }) { Text("Close", color = Color.White) }
                            }
                            // YouTube blocked this Wi-Fi: offer to send PureTube's traffic over mobile data instead
                            val blocked = (detail ?: "").contains("NotBot") || msg.contains("blocked this connection")
                            val onCell by app.puretube.net.Connectivity.onCellular.collectAsState()
                            if (blocked && !onCell) {
                                val ctx = androidx.compose.ui.platform.LocalContext.current
                                TextButton(onClick = {
                                    app.puretube.net.Connectivity.useMobileData { ok ->
                                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                                            if (ok) { android.widget.Toast.makeText(ctx, "Using mobile data for PureTube until you close the app", android.widget.Toast.LENGTH_LONG).show(); PlayerHolder.resume() }
                                            else android.widget.Toast.makeText(ctx, "Mobile data isn't available", android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }) { Text("Use mobile data instead", color = Accent2) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (inPip) { surface(Modifier.fillMaxSize()); return }

    if (fullscreen) {
        surface(Modifier.fillMaxSize())
    } else {
        val bg = if (Store.ambientMode) Brush.verticalGradient(listOf(accentA.copy(alpha = .45f), accentB.copy(alpha = .12f), Bg, Bg)) else Brush.verticalGradient(listOf(Bg, Bg))
        Column(Modifier.fillMaxSize().background(bg).statusBarsPadding()) {
            // ambient glow around the video
            Box(Modifier.fillMaxWidth().padding(horizontal = 0.dp)) {
                surface(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            }
            androidx.compose.animation.AnimatedContent(video?.url, transitionSpec = {
                (fadeIn(tween(320, delayMillis = 60)) + slideInVertically(tween(320)) { it / 14 }) togetherWith fadeOut(tween(160))
            }, label = "details") { _ ->
                Details(video, info, info?.description?.content, accentA, ps, moments, currentMoment, onChannel, onPlaylist,
                    onSheet = { sheet = it }, captions = captions, onCaptions = { captions = !captions }, onShot = takeShot)
            }
        }
    }

    // ---------------------------------------------------------------- sheets
    if (sheet != null) {
        // panels open fully and scroll, so nothing is cut off in landscape; they stay a readable width on wide screens
        ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = Surface1,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetMaxWidth = 640.dp, contentWindowInsets = { WindowInsets.navigationBars }) {
          Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            when (sheet) {
                "menu" -> MenuSheet(quality, captions, { sheet = it }, { captions = !captions; sheet = null })
                "quality" -> QualitySheet { sheet = null }
                "speed" -> SpeedSheet(accentA)
                "sleep" -> SleepSheet { sheet = null }
                "clip" -> ClipSheet(info, ps.pos, ps.dur, accentA) { sheet = null }
                "loop" -> LoopSheet(moments, ps.dur, accentA) { sheet = null }
                "download" -> DownloadSheet(video, info) { sheet = null }
                "ask" -> AskSheet { sheet = null }
            }
            Spacer(Modifier.height(24.dp))
          }
        }
    }
}

// ==================================================================== overlay controls
@Composable
internal fun Controls(
    fullscreen: Boolean, ps: PState, video: VideoItem?, quality: Quality?, moments: List<KeyMoment>,
    sponsors: List<SponsorSegment>, current: KeyMoment?, a: Color, b: Color, frameset: org.schabi.newpipe.extractor.stream.Frameset?,
    onScrub: (Boolean) -> Unit, onMinimize: () -> Unit, onFullscreen: (Boolean) -> Unit,
    onSettings: () -> Unit, onQuality: () -> Unit, onShot: () -> Unit, captions: Boolean, onCaptions: () -> Unit,
    zoom: Boolean, onZoom: () -> Unit,
) {
    val p = PlayerHolder.player
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color(0x22000000), Color(0x22000000), Color(0xCC000000))))) {
        // top bar
        Row(Modifier.fillMaxWidth().align(Alignment.TopStart).padding(horizontal = if (fullscreen) 24.dp else 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (fullscreen) onFullscreen(false) else onMinimize() }) {
                Icon(if (fullscreen) Icons.Default.ArrowBack else Icons.Default.KeyboardArrowDown, null, tint = Color.White)
            }
            Text(if (fullscreen) video?.title ?: "" else "", color = Color.White, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val ap by PlayerHolder.autoplayOn.collectAsState()
            AutoplaySwitch(ap) { PlayerHolder.setAutoplay(!ap) }
            IconButton(onClick = onShot) { Icon(Icons.Default.PhotoCamera, "Screenshot", tint = Color.White) }
            IconButton(onClick = onCaptions) { Icon(if (captions) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionOff, null, tint = Color.White) }
            IconButton(onClick = onZoom) { Icon(if (zoom) Icons.Default.ZoomInMap else Icons.Default.ZoomOutMap, null, tint = Color.White) }
            Text((if (Store.hifiVideo) "HI-FI " else "") + (quality?.label ?: "AUTO"),
                style = androidx.compose.ui.text.TextStyle(brush = Brush.horizontalGradient(listOf(a, b)), fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold, fontSize = 12.sp),
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0x33FFFFFF))
                    .clickable(onClick = onQuality).padding(horizontal = 10.dp, vertical = 4.dp))
            IconButton(onClick = onSettings) { Icon(Icons.Default.Tune, null, tint = Color.White) }
        }
        // centre
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (fullscreen) 36.dp else 22.dp)) {
            val canPrev by PlayerHolder.canPrevious.collectAsState()
            Box(Modifier.graphicsLayer { alpha = if (canPrev) 1f else 0.45f }) {
                MotionButton(Icons.Default.SkipPrevious, 40, nudge = -14f) { PlayerHolder.previous() }
            }
            MotionButton(Icons.Default.Replay10, 44, spin = -50f) { p.seekTo((p.currentPosition - 10_000).coerceAtLeast(0)) }
            val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            Box(Modifier.size(64.dp).pressScale(src, 0.9f).clip(CircleShape).background(Color.White)
                .clickable(interactionSource = src, indication = null) { if (ps.ended) p.seekTo(0); if (p.isPlaying) p.pause() else PlayerHolder.resume() },
                contentAlignment = Alignment.Center) {
                PlayPauseIcon(ps.playing, ps.ended, Color.Black, 36)
            }
            MotionButton(Icons.Default.Forward10, 44, spin = 50f) { p.seekTo(p.currentPosition + 10_000) }
            MotionButton(Icons.Default.SkipNext, 40, nudge = 14f) { PlayerHolder.next() }
        }
        // bottom
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = if (fullscreen) 28.dp else 12.dp, vertical = if (fullscreen) 14.dp else 2.dp)) {
            // one size and one typeface for every timer in this row: now / total, time left and end time
            val ts = if (fullscreen) 16.sp else 14.sp
            val timeStyle = androidx.compose.ui.text.TextStyle(brush = Brush.horizontalGradient(listOf(a, b)), alpha = 0.75f,
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = ts)
            Row(verticalAlignment = Alignment.CenterVertically) {
                RollingClock(ps.pos, ts, brush = Brush.horizontalGradient(listOf(a, b)))
                Text(" / ", color = Color(0x99FFFFFF), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = ts)
                Text(clock(ps.dur), style = timeStyle)
                Spacer(Modifier.width(10.dp))
                // the chapter you're in (real chapters or auto-generated ones); the video title when there are none
                val chapter = moments.lastOrNull { it.startSec * 1000 <= ps.pos }?.title
                val label = chapter ?: current?.title
                if (label != null) {
                    androidx.compose.animation.AnimatedContent(label, Modifier.weight(1f), transitionSpec = {
                        (androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(300)) + androidx.compose.animation.slideInVertically { it / 2 }) togetherWith
                            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200))
                    }, label = "chapter") { t ->
                        Text((if (chapter != null) "› " else "• ") + t, color = Color(0xCCFFFFFF), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else Spacer(Modifier.weight(1f))
                if (fullscreen && ps.dur > 0) {
                    val speed = p.playbackParameters.speed
                    val ends = System.currentTimeMillis() + ((ps.dur - ps.pos) / speed).toLong()
                    Text("-" + clock(ps.dur - ps.pos), style = timeStyle)
                    Text("  ·  ends " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ends)),
                        color = Color(0x99FFFFFF), fontSize = ts, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(end = 8.dp))
                }
                IconButton(onClick = { onFullscreen(!fullscreen) }, modifier = Modifier.size(36.dp)) {
                    Icon(if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, null, tint = Color.White)
                }
            }
            val la by PlayerHolder.loopA.collectAsState(); val lb by PlayerHolder.loopB.collectAsState()
            FancyProgressBar(ps.pos, ps.buf, ps.dur, moments, sponsors, a, b, frameset, la, lb,
                onScrubbing = onScrub, onSeek = { p.seekTo(it) })
        }
    }
}

/** Small autoplay switch for the player's top bar (a play icon riding on a track, like YouTube's). */
@Composable
private fun AutoplaySwitch(on: Boolean, onToggle: () -> Unit) {
    val x by animateFloatAsState(if (on) 1f else 0f, spring(0.7f, 500f), label = "ap")
    Box(Modifier.padding(horizontal = 6.dp).size(width = 38.dp, height = 22.dp).clip(RoundedCornerShape(50))
        .background(Color(0x55FFFFFF)).clickable(onClick = onToggle), contentAlignment = Alignment.CenterStart) {
        Box(Modifier.padding(start = (2 + 16 * x).dp).size(18.dp).clip(CircleShape).background(if (on) Color.White else Color(0xFF9CA3AF)),
            contentAlignment = Alignment.Center) {
            Icon(if (on) Icons.Default.PlayArrow else Icons.Default.Pause, if (on) "Autoplay on" else "Autoplay off",
                tint = Color.Black, modifier = Modifier.size(13.dp))
        }
    }
}

/** "Up next" card that counts down over the video when it ends. */
@Composable
private fun BoxScope.UpNextOverlay(accent: Color) {
    val next by PlayerHolder.upNext.collectAsState()
    val secs by PlayerHolder.upNextIn.collectAsState()
    val n = next
    AnimatedVisibility(secs != null && n != null, enter = fadeIn(tween(250)), exit = fadeOut(tween(200)), modifier = Modifier.matchParentSize()) {
        if (n == null) return@AnimatedVisibility
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                Text("Up next in ${secs ?: 0}", color = TextDim, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    coil.compose.AsyncImage(n.thumbnail, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.width(112.dp).height(63.dp).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.widthIn(max = 200.dp)) {
                        Text(n.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        Text(n.channel, color = TextDim, fontSize = 12.sp, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = { PlayerHolder.cancelUpNext() }) { Text("Cancel", color = Color.White) }
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Color.White).clickable { PlayerHolder.playUpNext() }
                        .padding(horizontal = 18.dp, vertical = 8.dp)) { Text("Play now", color = Color.Black, fontWeight = FontWeight.SemiBold) }
                }
                val prog by animateFloatAsState(((5 - (secs ?: 5)) / 5f), tween(1000, easing = androidx.compose.animation.core.LinearEasing), label = "cd")
                Box(Modifier.padding(top = 10.dp).width(160.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                    Box(Modifier.fillMaxWidth(prog).fillMaxHeight().background(accent))
                }
            }
        }
    }
}

@Composable
private fun RoundBtn(icon: ImageVector, size: Int, onClick: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0x33FFFFFF)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size((size * 0.6).dp))
    }
}

// ==================================================================== details below the video
@Composable
private fun Details(
    video: VideoItem?, info: org.schabi.newpipe.extractor.stream.StreamInfo?, description: String?, accent: Color, ps: PState,
    moments: List<KeyMoment>, current: KeyMoment?,
    onChannel: (String) -> Unit, onPlaylist: (String) -> Unit, onSheet: (String) -> Unit, captions: Boolean, onCaptions: () -> Unit,
    onShot: () -> Unit,
) {
    val ctx = LocalContext.current
    val subs by Store.subscriptions.collectAsState()
    val transcript by PlayerHolder.transcript.collectAsState()
    val tLang by PlayerHolder.transcriptLang.collectAsState()
    val audioOnly by PlayerHolder.audioOnly.collectAsState()
    val sleepAt by PlayerHolder.sleepAt.collectAsState()
    var tab by remember(video?.url) { mutableIntStateOf(0) }
    var follow by remember { mutableStateOf(true) }
    var filter by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf(false) }   // true while WE are scrolling
    val v = video ?: return
    val headerCount = 4
    val queue by PlayerHolder.queue.collectAsState()
    val qIndex by PlayerHolder.queueIndex.collectAsState()
    val qTitle by PlayerHolder.queueTitle.collectAsState()
    // endless "Recommended": starts with this video's related list, then explores outward as you scroll
    var related by remember(info) { mutableStateOf(info?.let { Yt.related(it) } ?: emptyList()) }
    val relFrontier = remember(info) { ArrayDeque(related.filterIsInstance<VideoItem>()) }
    val relSeen = remember(info) { HashSet(related.filterIsInstance<VideoItem>().map { Yt.normalize(it.url) } + listOfNotNull(video?.url)) }
    var relLoading by remember(info) { mutableStateOf(false) }
    val tabs = buildList {
        if (queue.isNotEmpty()) add("Playlist")
        add("Recommended"); add("Comments"); add("Key moments"); add("Transcript"); add("Notes"); add("Description")
    }
    val tabName = tabs.getOrElse(tab) { tabs[0] }

    // ---- comments: loaded the first time the tab opens, then page by page as you scroll ----
    val pageUrl = video?.url
    var comments by remember(pageUrl) { mutableStateOf<List<app.puretube.data.Comment>>(emptyList()) }
    var cNext by remember(pageUrl) { mutableStateOf<org.schabi.newpipe.extractor.Page?>(null) }
    var cLoaded by remember(pageUrl) { mutableStateOf(false) }
    var cLoading by remember(pageUrl) { mutableStateOf(false) }
    var cError by remember(pageUrl) { mutableStateOf<String?>(null) }
    var cDisabled by remember(pageUrl) { mutableStateOf(false) }
    var cTotal by remember(pageUrl) { mutableStateOf(-1) }
    val replies = remember(pageUrl) { androidx.compose.runtime.mutableStateMapOf<String, Pair<List<app.puretube.data.Comment>, org.schabi.newpipe.extractor.Page?>>() }
    val repliesLoading = remember(pageUrl) { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    val cScope = rememberCoroutineScope()
    fun loadComments() {
        val u = pageUrl ?: return
        if (cLoading) return
        cLoading = true; cError = null
        cScope.launch {
            runCatching { val n = cNext; if (!cLoaded || n == null) app.puretube.data.Comments.first(u) else app.puretube.data.Comments.more(u, n) }
                .onSuccess { p ->
                    if (!cLoaded) { comments = p.items; cTotal = p.total; cDisabled = p.disabled } else comments = comments + p.items
                    cNext = p.next; cLoaded = true
                }.onFailure { cError = "Couldn't load comments." }
            cLoading = false
        }
    }
    fun loadReplies(c: app.puretube.data.Comment) {
        val u = pageUrl ?: return
        if (repliesLoading[c.id] == true) return
        val page = replies[c.id]?.second ?: c.replies.takeIf { replies[c.id] == null } ?: return
        repliesLoading[c.id] = true
        cScope.launch {
            runCatching { app.puretube.data.Comments.more(u, page) }.onSuccess { p ->
                replies[c.id] = (replies[c.id]?.first.orEmpty() + p.items) to p.next
            }
            repliesLoading.remove(c.id)
        }
    }
    LaunchedEffect(tabName, pageUrl) { if (tabName == "Comments" && !cLoaded) loadComments() }
    LoadMoreWhenNearEnd(listState, enabled = tabName == "Comments" && cLoaded && cNext != null && !cLoading) { loadComments() }

    val activeLine = transcript.indexOfLast { it.startMs <= ps.pos }
    LaunchedEffect(activeLine, tabName, follow) {
        if (tabName == "Transcript" && follow && activeLine >= 0 && filter.isEmpty()) {
            auto = true
            runCatching { listState.animateScrollToItem(headerCount + activeLine, -220) }
            auto = false
        }
    }
    // if the user scrolls the transcript themselves, stop following until they tap "Now"
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling && !auto && tabName == "Transcript") follow = false
        }
    }

    LoadMoreWhenNearEnd(listState, enabled = tabName == "Recommended" && !relLoading && relFrontier.isNotEmpty(), buffer = 5) {
        relLoading = true
        val more = runCatching { Yt.expand(relFrontier, relSeen, 12) }.getOrDefault(emptyList())
        related = related + more
        relLoading = false
    }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(14.dp)) {
                Text(v.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 23.sp)
                Spacer(Modifier.height(4.dp))
                Text(listOfNotNull(if (v.views >= 0) formatCount(v.views) + " views" else null, v.fullDate()).joinToString(" · "),
                    color = TextDim, fontSize = 12.5.sp)
                Spacer(Modifier.height(12.dp))
                val ch = ChannelItem(v.channelUrl ?: "", v.channel, null)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.weight(1f).clickable { v.channelUrl?.let(onChannel) }, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(accent), contentAlignment = Alignment.Center) {
                            Text(v.channel.take(1).uppercase(), fontWeight = FontWeight.Black, color = Color.Black)
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(v.channel, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (v.channelUrl != null) SubscribeButton(
                        subs.firstOrNull { it.url.trimEnd('/') == ch.url.trimEnd('/') } ?: ch,
                        subs.any { it.url.trimEnd('/') == ch.url.trimEnd('/') })
                }
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    val liked by Store.liked.collectAsState()
                    val isLiked = liked.any { it.url == v.url }
                    val likes = info?.likeCount ?: -1
                    Chip(if (isLiked) Icons.Default.ThumbUp else Icons.Outlined.ThumbUp,
                        if (likes > 0) formatCount(likes + if (isLiked) 1 else 0) else "Like") { Store.toggleLike(v) }
                }
                item {
                    val later by Store.later.collectAsState()
                    val mine by Store.myPlaylists.collectAsState()
                    val saved = later.any { it.url == v.url } || mine.any { p -> p.videos.any { it.url == v.url } }
                    var open by remember { mutableStateOf(false) }
                    if (open) SaveToDialog(v) { open = false }
                    Chip(if (saved) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd, if (saved) "Saved" else "Save") { open = true }
                }
                item { Chip(Icons.Default.AutoAwesome, "Ask") { onSheet("ask") } }
                item { Chip(Icons.Default.HighQuality, PlayerHolder.selected.value?.label ?: "Quality") { onSheet("quality") } }
                item { Chip(Icons.Default.Speed, "${PlayerHolder.player.playbackParameters.speed}x") { onSheet("speed") } }
                item { Chip(Icons.Default.Headphones, if (audioOnly) "Audio only ✓" else "Audio only") { PlayerHolder.setAudioOnly(!audioOnly) } }
                item {
                    val atEnd by PlayerHolder.sleepAtEnd.collectAsState()
                    val now by produceState(System.currentTimeMillis(), sleepAt) { while (sleepAt > 0) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
                    Chip(Icons.Default.Bedtime, when { atEnd -> "Sleep: end of video"; sleepAt > 0 -> "Sleep ${clock((sleepAt - now).coerceAtLeast(0))}"; else -> "Sleep" }) { onSheet("sleep") }
                }
                item { Chip(if (captions) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionOff, "Captions") { onCaptions() } }
                item {
                    val la by PlayerHolder.loopA.collectAsState(); val lb by PlayerHolder.loopB.collectAsState()
                    Chip(Icons.Default.Repeat, if (la >= 0 && lb > la) "Looping ${clock(la)}–${clock(lb)}" else "Loop") { onSheet("loop") }
                }
                item {
                    var ss by remember { mutableStateOf(Store.skipSilence) }
                    Chip(Icons.Default.FastForward, if (ss) "Skip silence ✓" else "Skip silence") { ss = !ss; PlayerHolder.setSkipSilence(ss) }
                }
                item {
                    val dls by app.puretube.download.Downloads.done.collectAsState()
                    val job by app.puretube.download.Downloads.active.collectAsState()
                    val have = dls.firstOrNull { it.url == Yt.normalize(v.url) }
                    val mine = job?.takeIf { it.title == v.title }
                    Chip(if (have != null) Icons.Default.DownloadDone else Icons.Default.Download,
                        when { mine != null -> "Downloading ${mine.percent}%"; have != null -> "Downloaded · ${have.label}"; else -> "Download" }) {
                        val inf = info ?: return@Chip
                        val pick = app.puretube.download.Downloads.preferred(app.puretube.download.Downloads.options(inf))
                        if (pick != null && have == null) app.puretube.download.Downloads.enqueue(ctx, v, pick) else onSheet("download")
                    }
                }
                item { Chip(Icons.Default.PhotoCamera, "Screenshot") { onShot() } }
                item {
                    val prog by app.puretube.player.Capture.clipProgress.collectAsState()
                    Chip(Icons.Default.ContentCut, prog?.let { "Clipping $it%" } ?: "Clip") { onSheet("clip") }
                }
                item { Chip(Icons.Default.Share, "Share") {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "${v.url}&t=${ps.pos / 1000}"), "Share"))
                } }
            }
        }
        item {
            ScrollableTabRow(selectedTabIndex = tab.coerceIn(0, tabs.lastIndex), containerColor = Color.Transparent, edgePadding = 12.dp,
                indicator = { pos -> TabRowDefaults.SecondaryIndicator(Modifier.tabIndicatorOffset(pos[tab.coerceIn(0, tabs.lastIndex)]), color = accent) }) {
                tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, selectedContentColor = Fg, unselectedContentColor = TextDim,
                    text = { Text(t, fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal) }) }
            }
        }
        when (tabName) {
            "Key moments" -> {
                if (moments.isEmpty()) item { Centered("No key moments yet", "They appear from chapters, from the transcript, or when Claude adds them.") }
                else {
                    item {
                        Text("Source: " + moments.first().source + if (moments.first().source == "Auto") " outline from the transcript · connect Claude for better key moments" else "",
                            color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                    }
                    itemsIndexed(moments) { _, m ->
                        val active = m == current
                        Row(Modifier.fillMaxWidth().clickable { PlayerHolder.seekTo(m.startSec * 1000); PlayerHolder.player.play() }
                            .background(if (active) accent.copy(alpha = .18f) else Color.Transparent).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(clock(m.startSec * 1000), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = accent,
                                modifier = Modifier.width(76.dp))
                            Text(m.title, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            "Transcript" -> {
                item {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(filter, { filter = it }, placeholder = { Text("Search transcript") }, singleLine = true,
                            leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(24.dp), modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        FilterChip(follow, { follow = !follow }, label = { Text("Auto-scroll") })
                    }
                    CaptionPicker(info, tLang, accent)
                    if (transcript.isEmpty()) Centered("No transcript", "This video has no captions, or they are still loading.")
                }
                val shown = if (filter.isBlank()) transcript.withIndex().toList()
                    else transcript.withIndex().filter { it.value.text.contains(filter, ignoreCase = true) }
                itemsIndexed(shown, key = { _, it -> it.index }) { _, (i, line) ->
                    val active = i == activeLine
                    Row(Modifier.fillMaxWidth().clickable { PlayerHolder.seekTo(line.startMs); follow = true }
                        .background(if (active) accent.copy(alpha = .16f) else Color.Transparent).padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Text(clock(line.startMs), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (active) accent else TextDim,
                            modifier = Modifier.width(62.dp).padding(top = 2.dp))
                        Text(line.text, fontSize = 14.sp, color = if (active) Fg else Fg.copy(alpha = 0.82f),
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
            "Notes" -> {
                item { NotesPanel(v, ps.pos, accent) }
            }
            "Playlist" -> {
                item {
                    Text((qTitle ?: "Playlist") + " · ${qIndex + 1}/${queue.size}", fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
                itemsIndexed(queue, key = { i, it -> "q$i" + it.url }) { i, item ->
                    QueueRow(item, i == qIndex, accent) { PlayerHolder.playQueue(qTitle ?: "Playlist", queue, i) }
                }
            }
            "Recommended" -> {
                item {
                    val ap by PlayerHolder.autoplayOn.collectAsState()
                    val nx by PlayerHolder.upNext.collectAsState()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (ap) "Autoplay is on" + (nx?.let { " · up next: ${it.title}" } ?: "") else "Autoplay is off · nothing plays automatically",
                            color = TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Switch(ap, { PlayerHolder.setAutoplay(it) }, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                if (related.isEmpty()) item { Centered(if (info == null) "Loading…" else "No recommendations for this video") }
                itemsIndexed(related, key = { i, it -> "r$i" }) { _, item ->
                    when (item) {
                        is VideoItem -> QueueRow(item, false, accent) { PlayerHolder.play(item.url) }
                        is PlaylistItem -> PlaylistRow(item) { onPlaylist(item.url) }
                    }
                }
                if (relLoading) item { LoadMoreFooter(true, null, true) {} }
            }
            "Comments" -> {
                if (cDisabled) item { Centered("Comments are turned off", "The creator has disabled comments on this video.") }
                else {
                    if (cTotal > 0) item {
                        Text("${formatCount(cTotal.toLong())} comments", style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
                    }
                    if (cLoaded && comments.isEmpty() && !cLoading && cError == null) item { Centered("No comments yet", "Be the first on YouTube.") }
                    comments.forEach { c ->
                        item(key = "c" + c.id) {
                            CommentRow(c, accent, onSeek = { PlayerHolder.seekTo(it) },
                                repliesShown = replies[c.id]?.first?.isNotEmpty() == true, loadingReplies = repliesLoading[c.id] == true,
                                onReplies = { if (replies[c.id]?.first?.isNotEmpty() == true) replies.remove(c.id) else loadReplies(c) })
                        }
                        replies[c.id]?.let { (rs, more) ->
                            rs.forEach { r -> item(key = "r" + c.id + r.id) { CommentRow(r, accent, reply = true, onSeek = { PlayerHolder.seekTo(it) }) } }
                            if (more != null) item(key = "rm" + c.id) {
                                TextButton(onClick = { loadReplies(c) }, modifier = Modifier.padding(start = 60.dp)) {
                                    Text(if (repliesLoading[c.id] == true) "Loading…" else "Show more replies", color = Accent)
                                }
                            }
                        }
                    }
                    item(key = "cfoot") { LoadMoreFooter(cLoading, cError, cNext != null || !cLoaded) { loadComments() } }
                }
            }
            else -> item {
                RichText(app.puretube.data.Text.fromHtml(description.orEmpty()), 14.sp, Fg.copy(alpha = 0.88f),
                    Modifier.padding(14.dp)) { PlayerHolder.seekTo(it) }
            }
        }
        item { Spacer(Modifier.height(90.dp)) }
    }
    if (tabName != "Transcript") BackToTop(listState)
    // Transcript shortcuts: jump to the top, or snap back to what is playing now
    if (tabName == "Transcript" && transcript.isNotEmpty()) {
        Column(Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallFloatingActionButton(onClick = {
                follow = false
                scope.launch { auto = true; runCatching { listState.animateScrollToItem(2) }; auto = false }
            }, containerColor = Surface2) { Icon(Icons.Default.VerticalAlignTop, "Top") }
            if (!follow) ExtendedFloatingActionButton(onClick = { follow = true },
                containerColor = accent, contentColor = Color.Black,
                icon = { Icon(Icons.Default.MyLocation, null) }, text = { Text("Now " + clock(ps.pos), fontWeight = FontWeight.Bold) })
        }
    }
    }
}

/** Choose the caption language, or have it translated into English. */
@Composable
private fun CaptionPicker(info: org.schabi.newpipe.extractor.stream.StreamInfo?, label: String?, accent: Color) {
    val translate by PlayerHolder.captionTranslate.collectAsState()
    val lang by PlayerHolder.captionLang.collectAsState()
    var open by remember { mutableStateOf(false) }
    val tracks = remember(info) { info?.let { Yt.captionTracks(it) } ?: emptyList() }
    Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            AssistChip(onClick = { open = true }, label = { Text(label ?: "Captions", maxLines = 1) },
                leadingIcon = { Icon(Icons.Default.Translate, null, modifier = Modifier.size(18.dp)) })
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem(text = { Text("Spoken language (default)") }, onClick = { open = false; PlayerHolder.setCaptions(null, translate) })
                tracks.forEach { t ->
                    DropdownMenuItem(text = { Text(t.displayLanguageName + if (t.isAutoGenerated) " (auto)" else "") },
                        onClick = { open = false; PlayerHolder.setCaptions(t.languageTag, translate) })
                }
            }
        }
        FilterChip(selected = translate, onClick = { PlayerHolder.setCaptions(lang, !translate) },
            label = { Text("Translate to English") }, leadingIcon = if (translate) ({ Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp)) }) else null)
    }
}

@Composable
private fun QueueRow(v: VideoItem, active: Boolean, accent: Color, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).background(if (active) accent.copy(alpha = .16f) else Color.Transparent)
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            coil.compose.AsyncImage(v.thumbnail, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.width(140.dp).height(79.dp).clip(RoundedCornerShape(10.dp)).background(Surface2))
            val d = formatDuration(v.durationSec)
            if (d.isNotEmpty()) Text(d, color = Color.White, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                .background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold, fontSize = 14.sp)
            Text(listOfNotNull(v.channel.ifBlank { null }, if (v.views >= 0) formatCount(v.views) + " views" else null).joinToString(" · "),
                color = TextDim, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
fun PlaylistRow(p: PlaylistItem, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            coil.compose.AsyncImage(p.thumbnail, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.width(140.dp).height(79.dp).clip(RoundedCornerShape(10.dp)).background(Surface2))
            Row(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0xCC000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.PlaylistPlay, null, modifier = Modifier.size(14.dp), tint = Color.White)
                if (p.count > 0) Text(" ${p.count}", color = Color.White, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text("Playlist" + (p.uploader?.let { " · $it" } ?: ""), color = TextDim, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun Chip(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(Fg.copy(alpha = 0.12f)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(label, fontSize = 13.sp)
    }
}

// ==================================================================== sheets
@Composable
private fun SheetRow(icon: ImageVector, title: String, value: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null); Spacer(Modifier.width(16.dp)); Text(title, Modifier.weight(1f))
        value?.let { Text(it, color = TextDim) }
    }
}

@Composable
internal fun MenuSheet(q: Quality?, captions: Boolean, open: (String) -> Unit, toggleCaptions: () -> Unit) {
    val audioOnly by PlayerHolder.audioOnly.collectAsState()
    val auto by PlayerHolder.autoQuality.collectAsState()
    SheetRow(Icons.Default.HighQuality, "Quality", (if (auto) "Auto · " else "") + (q?.label ?: "")) { open("quality") }
    SheetRow(Icons.Default.Speed, "Playback speed", "${PlayerHolder.player.playbackParameters.speed}x") { open("speed") }
    SheetRow(Icons.Default.ClosedCaption, "Captions", if (captions) "On" else "Off") { toggleCaptions() }
    SheetRow(Icons.Default.Headphones, "Audio only (saves data)", if (audioOnly) "On" else "Off") { PlayerHolder.setAudioOnly(!audioOnly) }
    SheetRow(Icons.Default.Bedtime, "Sleep timer", null) { open("sleep") }
}

@Composable
internal fun QualitySheet(close: () -> Unit) {
    val qs by PlayerHolder.qualities.collectAsState()
    val sel by PlayerHolder.selected.collectAsState()
    val auto by PlayerHolder.autoQuality.collectAsState()
    Text("Quality", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
    Text("Auto uses ${Store.preferredHeight}p on Wi-Fi and ${Store.mobileHeight}p on mobile data.", color = TextDim, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 20.dp))
    QRow("Auto", sel?.let { "now ${it.label}" } ?: "", auto) { PlayerHolder.setQuality(null); close() }
    qs.forEach { q ->
        val tag = when { q.height >= 2160 -> "4K"; q.height >= 1440 -> "QHD"; q.height >= 1080 -> "HD"; q.height >= 720 -> "HD"; else -> "" }
        QRow(q.label + (if (tag.isNotEmpty()) "  $tag" else ""), "${q.codec} · %.1f Mbps".format(q.bitrate / 1_000_000f), !auto && sel?.index == q.index) {
            PlayerHolder.setQuality(q); close()
        }
    }
}

@Composable
private fun QRow(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick); Spacer(Modifier.width(8.dp))
        Column { Text(title, fontWeight = FontWeight.SemiBold); if (sub.isNotEmpty()) Text(sub, color = TextDim, fontSize = 12.sp) }
    }
}

@Composable
internal fun SpeedSheet(accent: Color) {
    var s by remember { mutableFloatStateOf(PlayerHolder.player.playbackParameters.speed) }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text("%.2fx".format(s), fontSize = 32.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace, color = accent)
        Slider(s, { s = (it * 20).toInt() / 20f; PlayerHolder.setSpeed(s) }, valueRange = 0.25f..3f)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { v ->
                FilterChip(s == v, { s = v; PlayerHolder.setSpeed(v) }, label = { Text("${v}x") })
            }
        }
    }
}

/** Choose a download quality. Sizes are estimates. */
@Composable
internal fun DownloadSheet(v: VideoItem?, info: org.schabi.newpipe.extractor.stream.StreamInfo?, close: () -> Unit) {
    val ctx = LocalContext.current
    val opts = remember(info) { info?.let { app.puretube.download.Downloads.options(it) } ?: emptyList() }
    val have = app.puretube.download.Downloads.done.collectAsState().value.filter { it.url == Yt.normalize(v?.url ?: "") }
    fun size(b: Long) = if (b >= 1_000_000_000) "%.1f GB".format(b / 1e9) else "%.0f MB".format(b / 1e6)
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text("Download", style = MaterialTheme.typography.titleLarge)
        Text("Saved to Movies/PureTube (video) or Music/PureTube (audio) and playable here offline.", color = TextDim, fontSize = 12.sp)
        have.forEach { d ->
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DownloadDone, null, tint = SponsorGreen); Spacer(Modifier.width(8.dp))
                Text("Downloaded · ${d.label} · ${size(d.bytes)}", Modifier.weight(1f))
                TextButton(onClick = { app.puretube.download.Downloads.remove(d) }) { Text("Delete") }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (opts.isEmpty()) Text("No downloadable formats for this video.", color = TextDim)
        opts.forEach { o ->
            Row(Modifier.fillMaxWidth().clickable { if (v != null) app.puretube.download.Downloads.enqueue(ctx, v, o); close() }
                .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (o.height == 0) Icons.Default.MusicNote else Icons.Default.Movie, null, tint = TextDim)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) { Text(o.label, fontWeight = FontWeight.SemiBold); Text(o.detail, fontSize = 12.sp, color = TextDim) }
                Text("~" + size(o.bytes), color = TextDim, fontSize = 13.sp)
            }
        }
    }
}

/** Loop a section: set the start and end, or loop a key moment. */
@Composable
internal fun LoopSheet(moments: List<KeyMoment>, dur: Long, accent: Color, close: () -> Unit) {
    val a by PlayerHolder.loopA.collectAsState(); val b by PlayerHolder.loopB.collectAsState()
    val p = PlayerHolder.player
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text("Loop a section", style = MaterialTheme.typography.titleLarge)
        Text("Playback repeats between the start and end until you clear it.", color = TextDim, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            RollingClock(a.coerceAtLeast(0), 24.sp, brush = Brush.horizontalGradient(listOf(accent, Accent2)))
            Text("  →  ", color = TextDim, fontSize = 18.sp)
            RollingClock(b.coerceAtLeast(0), 24.sp, brush = Brush.horizontalGradient(listOf(Accent2, accent)))
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton("Start = now") { PlayerHolder.loopA.value = p.currentPosition; if (PlayerHolder.loopB.value in 0..p.currentPosition) PlayerHolder.loopB.value = -1 }
            GhostButton("End = now") {
                val now = p.currentPosition
                if (PlayerHolder.loopA.value < 0) PlayerHolder.loopA.value = (now - 10_000).coerceAtLeast(0)
                if (now > PlayerHolder.loopA.value + 500) { PlayerHolder.loopB.value = now; p.seekTo(PlayerHolder.loopA.value) }
            }
        }
        if (moments.size >= 2) {
            Spacer(Modifier.height(14.dp))
            Text("Or loop a key moment", style = MaterialTheme.typography.labelMedium, color = TextDim)
            moments.forEachIndexed { i, m ->
                val end = moments.getOrNull(i + 1)?.startSec?.times(1000) ?: dur
                Row(Modifier.fillMaxWidth().clickable {
                    PlayerHolder.loopA.value = m.startSec * 1000; PlayerHolder.loopB.value = end; p.seekTo(m.startSec * 1000); p.play(); close()
                }.padding(vertical = 8.dp)) {
                    Text(clock(m.startSec * 1000), fontFamily = FontFamily.Monospace, color = accent, modifier = Modifier.width(70.dp))
                    Text(m.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (a >= 0) GhostButton("Clear loop", Icons.Default.Close, Modifier.fillMaxWidth()) { PlayerHolder.clearLoop(); close() }
    }
}

/** Notes with timestamps: written while watching, tap one to jump back to that moment. */
@Composable
private fun NotesPanel(v: VideoItem, pos: Long, accent: Color) {
    val ctx = LocalContext.current
    var notes by remember(v.url) { mutableStateOf(Store.notes(v.url)) }
    var text by remember { mutableStateOf("") }
    var at by remember { mutableLongStateOf(-1L) }      // moment captured when you start typing
    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
        OutlinedTextField(text, {
            if (text.isEmpty() && it.isNotEmpty()) at = PlayerHolder.player.currentPosition
            text = it
        }, placeholder = { Text("Write a note at ${clock(pos)}…") }, modifier = Modifier.fillMaxWidth(), maxLines = 4,
            trailingIcon = {
                IconButton(onClick = {
                    if (text.isNotBlank()) {
                        notes = (notes + Store.Note(if (at >= 0) at else pos, text.trim(), System.currentTimeMillis())).sortedBy { it.ms }
                        Store.saveNotes(v, notes); text = ""; at = -1
                    }
                }) { Icon(Icons.Default.Send, "Add note", tint = accent) }
            })
        if (notes.isEmpty()) Text("Notes you add are saved with the exact moment, on this phone.", color = TextDim, fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 10.dp))
        notes.forEach { n ->
            Row(Modifier.fillMaxWidth().clickable { PlayerHolder.seekTo(n.ms); PlayerHolder.player.play() }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.Top) {
                Text(clock(n.ms), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = accent, modifier = Modifier.width(64.dp))
                Text(n.text, modifier = Modifier.weight(1f))
                Icon(Icons.Default.Close, "Delete", tint = TextDim, modifier = Modifier.size(18.dp).clickable {
                    notes = notes - n; Store.saveNotes(v, notes) })
            }
        }
        if (notes.isNotEmpty()) TextButton(onClick = {
            val body = "Notes on \"${v.title}\" (${v.channel})\n${v.url}\n\n" + notes.joinToString("\n") { "${clock(it.ms)}  ${it.text}" }
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), "Share notes"))
        }) { Icon(Icons.Default.Share, null); Text("  Share or export notes") }
    }
}

/** Pick a start and end (up to 3 minutes) and save it as an MP4. */
@Composable
internal fun ClipSheet(info: org.schabi.newpipe.extractor.stream.StreamInfo?, pos: Long, dur: Long, accent: Color, close: () -> Unit) {
    val ctx = LocalContext.current
    val prog by app.puretube.player.Capture.clipProgress.collectAsState()
    var start by remember { mutableLongStateOf(pos.coerceAtLeast(0)) }
    var end by remember { mutableLongStateOf((pos + 30_000).coerceAtMost(dur)) }
    val maxLen = 180_000L
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text("Make a clip", style = MaterialTheme.typography.titleLarge)
        Text("Saved to Movies/PureTube as an MP4 (up to 3 minutes).", color = TextDim, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            RollingClock(start, 24.sp, brush = Brush.horizontalGradient(listOf(accent, Accent2)))
            Text("  →  ", color = TextDim, fontSize = 18.sp)
            RollingClock(end, 24.sp, brush = Brush.horizontalGradient(listOf(Accent2, accent)))
            Spacer(Modifier.weight(1f))
            Text("${(end - start) / 1000}s", color = TextDim, fontFamily = FontFamily.Monospace)
        }
        if (dur > 0) RangeSlider(value = start.toFloat()..end.toFloat(), valueRange = 0f..dur.toFloat(), onValueChange = { r ->
            var s0 = r.start.toLong(); var e0 = r.endInclusive.toLong()
            if (e0 - s0 > maxLen) { if (s0 != start) e0 = s0 + maxLen else s0 = e0 - maxLen }
            start = s0; end = e0
        })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = { start = PlayerHolder.player.currentPosition; if (end <= start) end = (start + 15_000).coerceAtMost(dur) }, label = { Text("Start = now") })
            AssistChip(onClick = { end = PlayerHolder.player.currentPosition.coerceAtLeast(start + 1000) }, label = { Text("End = now") })
            AssistChip(onClick = { PlayerHolder.seekTo(start); PlayerHolder.player.play() }, label = { Text("Preview") })
        }
        Spacer(Modifier.height(14.dp))
        if (prog != null) {
            LinearProgressIndicator(progress = { (prog ?: 0) / 100f }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Row { Text("Exporting… $prog%", Modifier.weight(1f)); TextButton(onClick = { app.puretube.player.Capture.cancelClip() }) { Text("Cancel") } }
        } else GradientButton("Save clip", Icons.Default.ContentCut, Modifier.fillMaxWidth()) {
            info?.let { app.puretube.player.Capture.exportClip(ctx, it, start, end) }
        }
    }
}

@Composable
internal fun SleepSheet(close: () -> Unit) {
    val at by PlayerHolder.sleepAt.collectAsState(); val atEnd by PlayerHolder.sleepAtEnd.collectAsState()
    val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    Text("Sleep timer", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
    val status = when { atEnd -> "Pauses when this video ends"; at > 0 -> "Pauses in ${clock((at - now).coerceAtLeast(0))}"; else -> "Off" }
    Text(status, color = if (at > 0 || atEnd) Accent else TextDim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 6.dp))
    if (at > 0 || atEnd) SheetRow(Icons.Default.Close, "Turn off", null) { PlayerHolder.setSleepTimer(0); close() }
    SheetRow(Icons.Default.Bedtime, "End of this video", null) { PlayerHolder.setSleepAtEnd(); close() }
    listOf(5 to "5 minutes", 15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "1 hour", 90 to "1 hour 30 minutes").forEach { (m, l) ->
        SheetRow(Icons.Default.Bedtime, l, null) { PlayerHolder.setSleepTimer(m); close() }
    }
}


/** One comment (or reply): avatar, name, age, text with tappable timestamps, likes and a replies toggle. */
@Composable
private fun CommentRow(c: app.puretube.data.Comment, accent: Color, reply: Boolean = false, onSeek: (Long) -> Unit,
                       repliesShown: Boolean = false, loadingReplies: Boolean = false, onReplies: () -> Unit = {}) {
    var expanded by remember(c.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = if (reply) 56.dp else 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp)) {
        Avatar(c.avatar, if (reply) 26 else 34, name = c.author)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (c.pinned) { Icon(Icons.Default.PushPin, null, tint = TextDim, modifier = Modifier.size(13.dp)); Spacer(Modifier.width(4.dp)) }
                Text(c.author, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    color = if (c.byUploader) accent else TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (c.time.isNotBlank()) Text("  ·  " + c.time, fontSize = 12.sp, color = TextDim, maxLines = 1)
            }
            Spacer(Modifier.height(2.dp))
            Box(Modifier.clickable(interactionSource = null, indication = null) { expanded = !expanded }) {
                RichText(c.text, 14.sp, Fg, maxLines = if (expanded) Int.MAX_VALUE else 6, onSeek = onSeek)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.Default.ThumbUp, null, tint = TextDim, modifier = Modifier.size(14.dp))
                if (c.likes > 0) Text(" " + formatCount(c.likes.toLong()), fontSize = 12.sp, color = TextDim)
                if (c.hearted) { Spacer(Modifier.width(12.dp)); Icon(Icons.Default.Favorite, "Liked by the creator", tint = Color(0xFFEF4444), modifier = Modifier.size(14.dp)) }
                if (!reply && c.replyCount > 0) {
                    Spacer(Modifier.width(14.dp))
                    Text(when { loadingReplies -> "Loading replies…"; repliesShown -> "Hide replies"; else -> "${c.replyCount} " + if (c.replyCount == 1) "reply" else "replies" },
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Accent,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onReplies).padding(horizontal = 6.dp, vertical = 4.dp))
                }
            }
        }
    }
}
