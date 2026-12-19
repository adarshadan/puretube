package app.puretube.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.puretube.data.KeyMoment
import app.puretube.data.SponsorSegment
import app.puretube.net.Downloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.stream.Frameset
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import kotlinx.coroutines.launch

fun clock(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/** Odometer-style clock: each digit rolls when it changes. */
@Composable
fun RollingClock(ms: Long, size: TextUnit, brush: Brush? = null, color: Color = Color.White, weight: FontWeight = FontWeight.Bold) {
    val text = clock(ms)
    Row {
        text.forEachIndexed { i, ch ->
            AnimatedContent(
                targetState = ch,
                transitionSpec = {
                    (slideInVertically(tween(220)) { -it } + fadeIn(tween(220))) togetherWith
                        (slideOutVertically(tween(220)) { it } + fadeOut(tween(160)))
                }, label = "d$i"
            ) { c ->
                val st = if (brush != null) TextStyle(brush = brush, fontFamily = FontFamily.Monospace, fontSize = size, fontWeight = weight)
                    else TextStyle(color = color, fontFamily = FontFamily.Monospace, fontSize = size, fontWeight = weight)
                Text(c.toString(), style = st)
            }
        }
    }
}

/**
 * The progress bar: rounded, segmented by key moments, sponsor segments shown in green,
 * buffered layer, glowing gradient fill and a thumb that swells while dragging.
 * Scrubbing shows a storyboard preview with the time and the moment title.
 */
@Composable
fun FancyProgressBar(
    position: Long, buffered: Long, duration: Long,
    moments: List<KeyMoment>, sponsors: List<SponsorSegment>,
    accent: Color, accent2: Color,
    frameset: Frameset?,
    loopA: Long = -1, loopB: Long = -1,
    onScrubbing: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableIntStateOf(1) }
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    val frac = dragFrac ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val thick by animateDpAsState(if (dragFrac != null) 10.dp else 5.dp, label = "thick")
    val thumb by animateDpAsState(if (dragFrac != null) 22.dp else 13.dp, label = "thumb")
    val pulse = rememberInfiniteTransition(label = "glow")
    val glow by pulse.animateFloat(0.35f, 0.75f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "g")
    val density = LocalDensity.current

    Box(modifier.fillMaxWidth()) {
        // preview bubble
        val df = dragFrac
        if (df != null && duration > 0) {
            val t = (df * duration).toLong()
            val bubbleW = with(density) { 168.dp.toPx() }
            val x = (df * widthPx - bubbleW / 2).coerceIn(0f, (widthPx - bubbleW).coerceAtLeast(0f))
            Column(
                // floats above the bar without taking up space, so nothing around it moves while you drag
                Modifier.layout { m, _ ->
                    val p = m.measure(androidx.compose.ui.unit.Constraints())
                    layout(0, 0) { p.place(x.roundToInt(), with(density) { (-142).dp.roundToPx() }) }
                }.width(168.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                StoryboardFrame(frameset, t, Modifier.width(168.dp).height(94.dp)
                    .clip(RoundedCornerShape(12.dp)).border(2.dp, Color.White, RoundedCornerShape(12.dp)))
                Spacer(Modifier.height(4.dp))
                val title = moments.lastOrNull { it.startSec * 1000 <= t }?.title
                if (title != null) Text(title, color = Color.White, fontSize = 11.sp, maxLines = 1,
                    modifier = Modifier.background(Color(0xAA000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp))
                Text(clock(t), color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        Box(
            Modifier.fillMaxWidth().height(28.dp)
                .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
                .pointerInput(duration) {
                    detectTapGestures { o -> if (duration > 0) onSeek((o.x / widthPx * duration).toLong()) }
                }
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragFrac = (o.x / widthPx).coerceIn(0f, 1f); onScrubbing(true) },
                        onDragEnd = { dragFrac?.let { onSeek((it * duration).toLong()) }; dragFrac = null; onScrubbing(false) },
                        onDragCancel = { dragFrac = null; onScrubbing(false) },
                        onHorizontalDrag = { ch, _ -> dragFrac = (ch.position.x / widthPx).coerceIn(0f, 1f) }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Canvas(Modifier.fillMaxWidth().height(thumb)) {
                val h = thick.toPx(); val cy = size.height / 2; val top = cy - h / 2
                val r = CornerRadius(h / 2, h / 2)
                val gap = 3.dp.toPx()
                val cuts = if (duration > 0) moments.map { it.startSec * 1000f / duration }.filter { it > 0.005f && it < 0.995f }.sorted() else emptyList()
                val bounds = listOf(0f) + cuts + listOf(1f)
                val bufF = if (duration > 0) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f
                val fill = Brush.horizontalGradient(listOf(accent, accent2), 0f, size.width * frac.coerceAtLeast(0.01f))
                for (i in 0 until bounds.size - 1) {
                    val s = bounds[i] * size.width + if (i > 0) gap / 2 else 0f
                    val e = bounds[i + 1] * size.width - if (i < bounds.size - 2) gap / 2 else 0f
                    if (e <= s) continue
                    drawRoundRect(Color(0x33FFFFFF), Offset(s, top), Size(e - s, h), r)
                    val be = minOf(e, bufF * size.width)
                    if (be > s) drawRoundRect(Color(0x55FFFFFF), Offset(s, top), Size(be - s, h), r)
                    val pe = minOf(e, frac * size.width)
                    if (pe > s) drawRoundRect(fill, Offset(s, top), Size(pe - s, h), r)
                }
                if (duration > 0 && loopA >= 0) {
                    val s0 = loopA.toFloat() / duration * size.width
                    val e0 = if (loopB > loopA) loopB.toFloat() / duration * size.width else s0 + 3.dp.toPx()
                    drawRoundRect(Color.White.copy(alpha = 0.22f), Offset(s0, top - 5.dp.toPx()), Size(e0 - s0, h + 10.dp.toPx()), CornerRadius(4.dp.toPx()))
                    drawRect(Color.White, Offset(s0 - 1.dp.toPx(), top - 6.dp.toPx()), Size(2.dp.toPx(), h + 12.dp.toPx()))
                    if (loopB > loopA) drawRect(Color.White, Offset(e0 - 1.dp.toPx(), top - 6.dp.toPx()), Size(2.dp.toPx(), h + 12.dp.toPx()))
                }
                if (duration > 0) sponsors.forEach { sp ->
                    val s = sp.startMs.toFloat() / duration * size.width; val e = sp.endMs.toFloat() / duration * size.width
                    drawRoundRect(SponsorGreen.copy(alpha = .9f), Offset(s, top), Size((e - s).coerceAtLeast(2f), h), r)
                }
                val tx = frac * size.width
                drawCircle(accent2.copy(alpha = glow * 0.6f), radius = size.height / 2 + 4.dp.toPx(), center = Offset(tx, cy))
                drawCircle(Color.White, radius = size.height / 2.4f, center = Offset(tx, cy))
                drawCircle(accent2, radius = size.height / 5f, center = Offset(tx, cy))
            }
        }
    }
}

/** Downloads (and caches) one storyboard sprite sheet. */
suspend fun spritePage(url: String): Bitmap? {
    synchronized(SpriteCache.map) { SpriteCache.map[url]?.let { return it } }
    val bmp = withContext(Dispatchers.IO) {
        runCatching { Downloader.instance.getBytes(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
    } ?: return null
    synchronized(SpriteCache.map) { SpriteCache.map[url] = bmp }
    return bmp
}

private object SpriteCache {
    val map = object : LinkedHashMap<String, Bitmap>(8, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>?) = size > 6
    }
}

@Composable
fun StoryboardFrame(fs: Frameset?, timeMs: Long, modifier: Modifier) {
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    val b = remember(fs, timeMs / 2000) { fs?.getFrameBoundsAt(timeMs) }
    LaunchedEffect(fs, b?.toList()) {
        if (fs == null || b == null) return@LaunchedEffect
        val url = fs.urls.getOrNull(b[0]) ?: return@LaunchedEffect
        val page = spritePage(url) ?: return@LaunchedEffect
        val w = (b[3] - b[1]).coerceAtMost(page.width - b[1]); val h = (b[4] - b[2]).coerceAtMost(page.height - b[2])
        if (w > 0 && h > 0) bmp = Bitmap.createBitmap(page, b[1], b[2], w, h)
    }
    Box(modifier.background(Color.Black)) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

// ==================================================================== motion helpers

/** Shrinks slightly while pressed and springs back: makes every button feel physical. */
@Composable
fun Modifier.pressScale(source: androidx.compose.foundation.interaction.MutableInteractionSource, pressed: Float = 0.88f): Modifier {
    val isPressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (isPressed) pressed else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "press")
    return this.graphicsLayer { scaleX = s; scaleY = s }
}

/**
 * YouTube-style double-tap feedback, smoother: a soft half-circle washes over that side,
 * three chevrons ripple in sequence, and the amount adds up with each extra tap (10s, 20s, 30s…).
 */
@Composable
fun BoxScope.SeekRipple(side: Int, seconds: Int, tick: Int) {
    if (side == 0) return
    val alpha = remember { Animatable(0f) }
    val pulse = remember { Animatable(0.85f) }
    LaunchedEffect(tick) {
        alpha.snapTo(1f); pulse.snapTo(0.9f)
        pulse.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 400f))
    }
    LaunchedEffect(tick) { kotlinx.coroutines.delay(650); alpha.animateTo(0f, tween(350)) }
    val chev = rememberInfiniteTransition(label = "chev")
    val phase by chev.animateFloat(0f, 3f, infiniteRepeatable(tween(750, easing = LinearEasing)), label = "phase")
    Box(Modifier.fillMaxHeight().fillMaxWidth(0.42f).align(if (side < 0) Alignment.CenterStart else Alignment.CenterEnd)
        .graphicsLayer { this.alpha = alpha.value }) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.height * 0.95f * pulse.value
            val cx = if (side < 0) -r * 0.35f else size.width + r * 0.35f
            drawCircle(Color.White.copy(alpha = 0.16f), radius = r, center = Offset(cx, size.height / 2))
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Row {
                (0 until 3).forEach { i ->
                    val idx = if (side > 0) i else 2 - i
                    val lit = ((phase - idx).let { if (it < 0) it + 3 else it }) < 1f
                    Text(if (side > 0) "›" else "‹", color = Color.White.copy(alpha = if (lit) 1f else 0.35f),
                        fontSize = 30.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 1.dp))
                }
            }
            AnimatedContent(seconds, transitionSpec = {
                (slideInVertically(tween(180)) { it / 2 } + fadeIn(tween(180))) togetherWith (slideOutVertically(tween(150)) { -it / 2 } + fadeOut(tween(120)))
            }, label = "secs") { s ->
                Text("$s seconds", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Round control that rotates (for ±10s) or nudges sideways (for next/previous) when tapped. */
@Composable
fun MotionButton(icon: androidx.compose.ui.graphics.vector.ImageVector, size: Int, spin: Float = 0f, nudge: Float = 0f, onClick: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val rot = remember { Animatable(0f) }
    val dx = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(Modifier.size(size.dp).pressScale(source).clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x33FFFFFF))
        .clickable(interactionSource = source, indication = null) {
            onClick()
            if (spin != 0f) scope.launch { rot.snapTo(0f); rot.animateTo(spin, tween(140)); rot.animateTo(0f, spring(0.45f, 300f)) }
            if (nudge != 0f) scope.launch { dx.snapTo(0f); dx.animateTo(nudge, tween(120)); dx.animateTo(0f, spring(0.4f, 350f)) }
        }, contentAlignment = Alignment.Center) {
        androidx.compose.material3.Icon(icon, null, tint = Color.White,
            modifier = Modifier.size((size * 0.6).dp).graphicsLayer { rotationZ = rot.value; translationX = dx.value })
    }
}

/** Play/pause that morphs between icons instead of snapping. */
@Composable
fun PlayPauseIcon(playing: Boolean, ended: Boolean, tint: Color, size: Int) {
    AnimatedContent(when { ended -> 2; playing -> 1; else -> 0 }, transitionSpec = {
        (scaleIn(spring(0.55f, 500f), initialScale = 0.6f) + fadeIn(tween(120))) togetherWith (scaleOut(tween(120), targetScale = 0.6f) + fadeOut(tween(100)))
    }, label = "pp") { s ->
        androidx.compose.material3.Icon(when (s) { 2 -> Icons.Default.Replay; 1 -> Icons.Default.Pause
            else -> Icons.Default.PlayArrow }, null, tint = tint, modifier = Modifier.size(size.dp))
    }
}

/**
 * Audio-mode visualiser: mirrored spectrum bars that move with the music, in the video's colours,
 * over a dimmed thumbnail, with a soft glow that pulses on the bass.
 */
@Composable
fun AudioVisualizer(thumbnail: String?, a: Color, b: Color, label: String?, modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { app.puretube.player.AudioTap.enabled = true; onDispose { app.puretube.player.AudioTap.enabled = false } }
    val levels by app.puretube.player.AudioTap.levels.collectAsState()
    // ease between analyser frames so the bars glide instead of stepping
    val shown = remember { FloatArray(app.puretube.player.AudioTap.BANDS) }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { androidx.compose.runtime.withFrameNanos { frame = it } } }
    Box(modifier.background(Color.Black)) {
        coil.compose.AsyncImage(thumbnail, null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.28f })
        Canvas(Modifier.fillMaxSize()) {
            frame // redraw every frame
            for (i in shown.indices) shown[i] += (levels.getOrElse(i) { 0f } - shown[i]) * 0.35f
            val bass = (shown.take(5).average()).toFloat()
            drawCircle(Brush.radialGradient(listOf(a.copy(alpha = 0.35f + bass * 0.3f), Color.Transparent),
                center = Offset(size.width / 2, size.height / 2), radius = size.minDimension * (0.45f + bass * 0.35f)),
                radius = size.minDimension * (0.45f + bass * 0.35f), center = Offset(size.width / 2, size.height / 2))
            val n = shown.size
            val gap = size.width * 0.006f
            val bw = (size.width * 0.86f - gap * (2 * n - 1)) / (2 * n)
            val startX = size.width * 0.07f
            val mid = size.height * 0.5f
            val brush = Brush.verticalGradient(listOf(b, a, b), startY = mid - size.height * 0.4f, endY = mid + size.height * 0.4f)
            for (k in 0 until 2 * n) {
                val band = if (k < n) n - 1 - k else k - n          // low frequencies in the middle, mirrored outwards
                val h = (0.04f + shown[band] * 0.86f) * size.height * 0.42f
                val x = startX + k * (bw + gap)
                drawRoundRect(brush, Offset(x, mid - h), Size(bw, h * 2), CornerRadius(bw / 2, bw / 2))
            }
        }
        if (label != null) Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 52.dp).background(Color(0x66000000), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 3.dp))
    }
}
