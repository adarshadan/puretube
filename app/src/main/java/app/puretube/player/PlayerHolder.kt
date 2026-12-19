package app.puretube.player

import android.content.Context
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.puretube.data.KeyMoment
import app.puretube.data.Quality
import app.puretube.data.SponsorSegment
import app.puretube.data.Store
import app.puretube.download.Downloads
import app.puretube.net.Connectivity
import app.puretube.data.TranscriptLine
import app.puretube.data.VideoItem
import app.puretube.data.Yt
import app.puretube.net.Downloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.ByteArrayInputStream

/** One app-wide player, shared by the UI, the media notification and the MCP server. */
object PlayerHolder {
    private lateinit var app: Context
    lateinit var player: ExoPlayer; private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val current = MutableStateFlow<VideoItem?>(null)
    val info = MutableStateFlow<StreamInfo?>(null)
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val qualities = MutableStateFlow<List<Quality>>(emptyList())
    val selected = MutableStateFlow<Quality?>(null)
    val autoQuality = MutableStateFlow(true)
    val audioOnly = MutableStateFlow(false)
    val transcript = MutableStateFlow<List<TranscriptLine>>(emptyList())
    val transcriptLang = MutableStateFlow<String?>(null)
    val moments = MutableStateFlow<List<KeyMoment>>(emptyList())
    val sponsors = MutableStateFlow<List<SponsorSegment>>(emptyList())
    val sleepAt = MutableStateFlow(0L)
    /** Autoplay: the video queued to play next, and seconds left on the countdown (null = nothing pending). */
    val upNext = MutableStateFlow<VideoItem?>(null)
    val upNextIn = MutableStateFlow<Int?>(null)
    val autoplayOn = MutableStateFlow(true)
    private var countdown: Job? = null
    fun setAutoplay(on: Boolean) { Store.autoplay = on; autoplayOn.value = on; if (!on) cancelUpNext() }
    fun cancelUpNext() { countdown?.cancel(); upNextIn.value = null }
    fun playUpNext() { val v = upNext.value ?: return; cancelUpNext(); play(v.url) }

    /** Picks the first recommended video you haven't just watched. */
    private fun chooseNext(): VideoItem? {
        val inf = info.value ?: return null
        val recent = Store.history.value.take(30).map { it.url }.toSet()
        val cands = Yt.related(inf).filterIsInstance<VideoItem>().filterNot { it.isLive }
        return cands.firstOrNull { Yt.normalize(it.url) !in recent } ?: cands.firstOrNull()
    }

    private fun startCountdown() {
        val next = upNext.value ?: return
        countdown?.cancel()
        countdown = scope.launch {
            for (s in 5 downTo 1) { upNextIn.value = s; delay(1000) }
            upNextIn.value = null
            if (upNext.value == next) play(next.url)
        }
    }

    /** A-B loop: when both are set, playback repeats between them. */
    val loopA = MutableStateFlow(-1L)
    val loopB = MutableStateFlow(-1L)
    fun clearLoop() { loopA.value = -1; loopB.value = -1 }
    /** Focus mode: raised when today's watching limit is reached. */
    val limitReached = MutableStateFlow(false)
    fun setSkipSilence(on: Boolean) { Store.skipSilence = on; player.skipSilenceEnabled = on }

    /** Description of the audio being played, e.g. "Opus · 160 kbps". */
    val audioLabel = MutableStateFlow<String?>(null)
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Playlist queue (only used when you press Play all on a playlist). No autoplay otherwise. */
    val queue = MutableStateFlow<List<VideoItem>>(emptyList())
    val queueIndex = MutableStateFlow(-1)
    val queueTitle = MutableStateFlow<String?>(null)
    /** Last auto-skipped sponsor segment, so the user can undo it. */
    val lastSkip = MutableStateFlow<SponsorSegment?>(null)
    private val allowed = HashSet<Long>()
    val openPlayer = MutableSharedFlow<Unit>(extraBufferCapacity = 2)

    private var videoOnly: List<VideoStream> = emptyList()
    private var loadJob: Job? = null
    private var retriedFor: String? = null
    private const val SLEEP_FADE_MS = 60_000L
    private var sleepFading = false
    private var retries = 0
    private var lastRetryAt = 0L
    /** Where a sponsor skip was heading, so a failed skip resumes after the sponsor, not before it. */
    private var skipTarget = -1L; private var skipTargetAt = 0L

    private val ytDash by lazy { YoutubeHttpDataSource.Factory().setRangeParameterEnabled(true).setRnParameterEnabled(true) }
    private val ytProgressive by lazy { YoutubeHttpDataSource.Factory().setRangeParameterEnabled(false).setRnParameterEnabled(true) }
    private val plainHttp by lazy { DefaultHttpDataSource.Factory().setUserAgent(Downloader.USER_AGENT) }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        // Audio passes through AudioTap (for the visualiser). Hi-Fi audio keeps full 32-bit float precision to the output.
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(app) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(Store.hifiAudio)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(androidx.media3.exoplayer.audio.TeeAudioProcessor(AudioTap)))
                    .build()
        }.setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        val buffer = if (Store.hifiVideo) QuickResume(30_000, 120_000, 2_000, 4_000) { quickStart }
            else QuickResume(15_000, 60_000, 1_000, 2_500) { quickStart }
        player = ExoPlayer.Builder(app, renderers)
            .setLoadControl(buffer)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // keep the CPU and Wi-Fi awake while playing, so streaming and the sleep timer keep running with the screen off
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .build()
        // let Android change the screen's refresh rate to suit the video when it can do so without a blink
        player.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
        player.skipSilenceEnabled = Store.skipSilence
        autoplayOn.value = Store.autoplay
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Play pressed from PiP, the notification or headphones on a stopped-by-error player: recover it.
                if (playWhenReady && player.playerError != null) { scope.launch { resume() }; return }
                if (!playWhenReady && System.currentTimeMillis() < resumeGuardUntil &&
                    reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    player.play()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && sleepAtEnd.value) {
                    sleepAtEnd.value = false; toast.tryEmit("Sleep timer: video finished"); return
                }
                if (state == Player.STATE_ENDED) {
                    val q = queue.value; val i = queueIndex.value
                    if (i >= 0 && i + 1 < q.size) { queueIndex.value = i + 1; startLoad(q[i + 1].url, 0) }
                    else if (autoplayOn.value && loopA.value < 0) { upNext.value = upNext.value ?: chooseNext(); startCountdown() }
                }
            }
            override fun onPlayerError(e: PlaybackException) {
                // Stream URLs expire; refetch once and resume where we were.
                // Recovers by itself: fresh links first, then other ways of playing (see the routes below).
                val v = current.value ?: return
                val now = System.currentTimeMillis()
                if (retriedFor != v.url || now - lastRetryAt > 60_000) { retriedFor = v.url; retries = 0 }
                retries++; lastRetryAt = now
                // 1st failure: same way, fresh links. After that: the next way of playing this video.
                if (retries >= 2) {
                    if (!advanceRoute(info.value)) {
                        errorDetail.value = "${e.errorCodeName}: ${e.message ?: ""}".take(160)
                        error.value = "Couldn't play this video any of the ways we tried. Tap Retry."; return
                    }
                    toast.tryEmit("Trying another way to play this video (${routeNames[route]})")
                }
                val pos = if (skipTarget >= 0 && now - skipTargetAt < 15_000) skipTarget else player.currentPosition
                error.value = null
                scope.launch { delay(400L * retries); load(v.url, pos, fresh = true, retried = true); player.playWhenReady = true }
            }
        })
        scope.launch { tick() }
    }

    // ------------------------------------------------------------------ public API
    fun play(url: String, startMs: Long = -1L) {
        val idx = queue.value.indexOfFirst { it.url == url || Yt.videoId(it.url) == Yt.videoId(url) }
        if (idx >= 0) queueIndex.value = idx else { queue.value = emptyList(); queueIndex.value = -1; queueTitle.value = null }
        startLoad(url, startMs)
        openPlayer.tryEmit(Unit)
    }

    fun playQueue(title: String, list: List<VideoItem>, index: Int = 0, shuffle: Boolean = false) {
        if (list.isEmpty()) return
        val l = if (shuffle) list.shuffled() else list
        queue.value = l; queueTitle.value = title; queueIndex.value = if (shuffle) 0 else index
        startLoad(l[queueIndex.value].url, -1)
        openPlayer.tryEmit(Unit)
    }

    // ---- watch trail: like a browser's back/forward for the videos watched this session ----
    private val trail = ArrayList<String>()
    private var trailIdx = -1
    private var navigating = false
    val canPrevious = MutableStateFlow(false)
    private fun pushTrail(url: String) {
        if (navigating) { navigating = false; return }
        if (trailIdx >= 0 && Yt.videoId(trail[trailIdx]) == Yt.videoId(url)) return
        while (trail.size > trailIdx + 1) trail.removeAt(trail.size - 1)
        trail += url; trailIdx = trail.size - 1
        if (trail.size > 100) { trail.removeAt(0); trailIdx-- }
        syncNav()
    }
    private fun syncNav() { canPrevious.value = trailIdx > 0 || queueIndex.value > 0 }

    /** Next: the playlist's next video, else the one you went back from, else the best recommendation. */
    fun next() {
        val i = queueIndex.value
        if (i >= 0 && i + 1 < queue.value.size) { queueIndex.value = i + 1; startLoad(queue.value[i + 1].url, 0); return }
        if (trailIdx + 1 < trail.size) { trailIdx++; navigating = true; startLoad(trail[trailIdx], Store.position(trail[trailIdx]).takeIf { it > 0 } ?: 0); syncNav(); return }
        val n = upNext.value ?: chooseNext()
        if (n != null) startLoad(n.url, 0) else toast.tryEmit("No next video yet")
    }

    /** Previous: the playlist's previous video, else the video you watched before this one (where you left it). */
    fun previous() {
        val i = queueIndex.value
        if (i > 0) { queueIndex.value = i - 1; startLoad(queue.value[i - 1].url, 0); return }
        if (trailIdx > 0) { trailIdx--; navigating = true; startLoad(trail[trailIdx], Store.position(trail[trailIdx]).takeIf { it > 0 } ?: 0); syncNav(); return }
        player.seekTo(0)
    }

    private val skipMessages = ArrayList<androidx.media3.exoplayer.PlayerMessage>()
    /** Just after a skip, any pause that the user didn't ask for is undone. */
    private var resumeGuardUntil = 0L

    /**
     * Schedules one exact skip per segment at its start time. ExoPlayer fires these only when
     * playback reaches that point by itself, so there is no polling, no repeated seeking and no stutter.
     */
    private fun armSkips(segs: List<SponsorSegment>) {
        skipMessages.forEach { it.cancel() }; skipMessages.clear()
        val durMs = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        segs.filter { it.endMs - it.startMs in 2_000..600_000 && it.endMs < durMs - 1_000 }.forEach { seg ->
            // fire a moment early so the sound can fade out before the sponsor starts
            skipMessages += player.createMessage { _, _ ->
                if (seg.startMs in allowed || !Store.sponsorBlock) return@createMessage
                allowed += seg.startMs
                smoothSkip(seg)
            }.setLooper(android.os.Looper.getMainLooper()).setPosition((seg.startMs - FADE_MS).coerceAtLeast(0)).setDeleteAfterDelivery(true).send()
        }
    }

    private const val FADE_MS = 450L
    /** True for a moment after a sponsor skip: playback restarts as soon as a little video is ready. */
    @Volatile var quickStart = false

    /** Brief dim of the picture during a skip (0 = none, 1 = fully dark); the player screen draws it. */
    val skipDim = MutableStateFlow(0f)
    private var skipJob: Job? = null

    /**
     * A gentle skip: sound fades out, the picture dims softly, the jump lands on the nearest keyframe
     * (no stall decoding to an exact frame), then sound and picture fade back in. Playback never ends up paused.
     */
    private fun smoothSkip(seg: SponsorSegment) {
        val wasPlaying = player.playWhenReady
        val vol = player.volume.takeIf { it > 0f } ?: 1f
        skipJob?.cancel()
        skipJob = scope.launch {
            val steps = 15
            for (i in 1..steps) {                         // eased fade: quiet before the sponsor's first word
                val t = i / steps.toFloat(); val e = t * t * (3 - 2 * t)
                player.volume = vol * (1f - e); skipDim.value = 0.35f * e; delay(FADE_MS / steps)
            }
            quickStart = true
            skipTarget = seg.endMs; skipTargetAt = System.currentTimeMillis()
            player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            player.seekTo(seg.endMs)
            player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.DEFAULT)
            lastSkip.value = seg
            if (wasPlaying) { player.playWhenReady = true; resumeGuardUntil = System.currentTimeMillis() + 4000 }
            // wait (briefly) until the new spot is ready, then fade back in
            var waited = 0
            while (player.playbackState == Player.STATE_BUFFERING && waited < 3000) { delay(50); waited += 50 }
            if (wasPlaying && !player.playWhenReady) player.play()
            quickStart = false
            for (i in 1..20) {                            // gentle fade back in over ~0.6 s
                val t = i / 20f; val e = t * t * (3 - 2 * t)
                player.volume = vol * e; skipDim.value = 0.35f * (1f - e); delay(30)
            }
            player.volume = vol; skipDim.value = 0f
        }
    }

    /** Play/resume that also recovers a player that stopped on an error (e.g. after resuming from PiP). */
    fun resume() {
        val v = current.value ?: return
        if (player.playerError != null || player.playbackState == Player.STATE_IDLE) {
            val pos = if (skipTarget >= 0 && System.currentTimeMillis() - skipTargetAt < 120_000) skipTarget else player.currentPosition
            retries = 0; route = ROUTE_ADAPTIVE; error.value = null
            scope.launch { load(v.url, pos, fresh = true, retried = true); player.playWhenReady = true }
        } else player.play()
    }

    fun undoSkip() {
        val s = lastSkip.value ?: return
        allowed += s.startMs; lastSkip.value = null
        player.seekTo(s.startMs)
    }

    private fun startLoad(url: String, startMs: Long) {
        pushTrail(url)
        cancelUpNext(); upNext.value = null
        loadJob?.cancel()
        retriedFor = null; allowed.clear(); lastSkip.value = null; clearLoop(); route = ROUTE_ADAPTIVE
        skipJob?.cancel(); quickStart = false; skipDim.value = 0f; player.volume = 1f   // never carry a half-finished fade into the next video
        skipMessages.forEach { it.cancel() }; skipMessages.clear()
        loadJob = scope.launch { load(url, startMs, fresh = false, retried = false) }
    }

    fun setQuality(q: Quality?) {
        val inf = info.value ?: return
        autoQuality.value = q == null
        val pos = player.currentPosition
        val wasPlaying = player.playWhenReady
        selected.value = q ?: autoPick()
        prepare(inf, pos, wasPlaying)
    }

    fun setAudioOnly(on: Boolean) {
        if (audioOnly.value == on) return
        audioOnly.value = on
        val inf = info.value ?: return
        prepare(inf, player.currentPosition, player.playWhenReady)
    }

    fun setSpeed(s: Float) { player.playbackParameters = PlaybackParameters(s) }

    /** Pause when the current video finishes (instead of autoplaying the next). */
    val sleepAtEnd = MutableStateFlow(false)

    fun setSleepTimer(minutes: Int) {
        sleepAtEnd.value = false
        sleepAt.value = if (minutes <= 0) 0L else System.currentTimeMillis() + minutes * 60_000L
        if (sleepFading) { player.volume = 1f; sleepFading = false }
        toast.tryEmit(if (minutes <= 0) "Sleep timer off" else "Pausing in $minutes min (the last minute fades out)")
    }
    fun setSleepAtEnd() {
        sleepAt.value = 0L; sleepAtEnd.value = true
        toast.tryEmit("Pausing when this video ends")
    }

    fun seekTo(ms: Long) = player.seekTo(ms.coerceAtLeast(0))

    fun stop() {
        current.value?.let { Store.savePosition(it.url, player.currentPosition) }
        player.stop(); player.clearMediaItems()
        current.value = null; info.value = null
    }

    fun refreshMoments() {
        val inf = info.value ?: return
        moments.value = Yt.keyMoments(inf, transcript.value)
    }

    /** Which caption track is showing: language tag (null = spoken language) and whether translated to English. */
    val captionLang = MutableStateFlow<String?>(null)
    val captionTranslate = MutableStateFlow(false)

    fun setCaptions(lang: String?, translate: Boolean) {
        captionLang.value = lang; captionTranslate.value = translate
        scope.launch { loadTranscript(lang) }
    }

    suspend fun loadTranscript(lang: String?) {
        val inf = info.value ?: return
        runCatching { Yt.transcript(inf, lang, if (captionTranslate.value) "en" else null) }.onSuccess { (label, lines) ->
            transcriptLang.value = label; transcript.value = lines
            moments.value = Yt.keyMoments(inf, lines)
        }
    }

    // ------------------------------------------------------------------ internals
    /** Each load gets a number; a load that was replaced by a newer one stays silent. */
    @Volatile private var loadGen = 0
    /** The technical reason behind the last error, shown small under the plain message. */
    val errorDetail = MutableStateFlow<String?>(null)

    private suspend fun load(url: String, startMs: Long, fresh: Boolean, retried: Boolean) {
        val gen = ++loadGen
        loading.value = true; error.value = null; errorDetail.value = null
        try {
            // one quiet retry with fresh data before giving up (brief network or YouTube hiccups)
            val inf = try { Yt.stream(url, fresh) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                kotlinx.coroutines.delay(1500); if (gen != loadGen) return; Yt.stream(url, true)
            }
            val vid = Yt.infoToVideo(inf)
            if (!retried) {
                info.value = inf; current.value = vid
                transcript.value = emptyList(); transcriptLang.value = null
                moments.value = Yt.keyMoments(inf, emptyList()); sponsors.value = emptyList()
                Store.addHistory(vid)
            } else info.value = inf
            videoOnly = inf.videoOnlyStreams.filter { it.isUrl || it.deliveryMethod == DeliveryMethod.DASH }
            qualities.value = buildQualities(videoOnly)
            if (autoQuality.value || selected.value == null || !retried) {
                selected.value = if (autoQuality.value) autoPick() else matchQuality(selected.value) ?: autoPick()
            }
            val resume = when {
                startMs >= 0 -> startMs
                inf.streamType == StreamType.LIVE_STREAM -> 0
                else -> Store.position(vid.url).takeIf { it < (inf.duration * 1000 - 15_000) } ?: 0
            }
            prepare(inf, resume, true)
            if (!retried) {
                upNext.value = chooseNext()
                captionLang.value = null
                scope.launch { loadTranscript(null) }
                if (Store.sponsorBlock) scope.launch {
                    val segs = Yt.sponsorSegments(vid.url)
                    if (current.value?.url == vid.url) { sponsors.value = segs; armSkips(segs) }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e                                   // replaced by a newer load (autoplay, retry, another video): not an error
        } catch (e: Exception) {
            if (gen != loadGen) return                // an older load failing after a newer one started
            val d = Downloads.forVideo(url)
            if (d != null) {
                // offline: play the downloaded copy
                current.value = VideoItem(d.url, d.title, d.channel, null, d.thumb, d.durationSec, -1, null)
                info.value = null; qualities.value = emptyList(); audioLabel.value = "Offline · ${d.label}"
                player.setMediaItem(MediaItem.Builder().setUri(d.uri).setMediaMetadata(MediaMetadata.Builder().setTitle(d.title).setArtist(d.channel).build()).build(),
                    Store.position(d.url))
                player.prepare(); player.play()
            } else { errorDetail.value = (e.javaClass.simpleName + ": " + (e.message ?: "")).take(160); error.value = friendlyError(e) }
        } finally {
            if (gen == loadGen) loading.value = false
        }
    }

    /** Plain-language reason, instead of a technical exception message. */
    private fun friendlyError(e: Exception): String {
        val m = (e.message ?: "") + " " + e.javaClass.simpleName
        return when {
            !Connectivity.online.value || e is java.net.UnknownHostException -> "You're offline. Connect to the internet and tap Retry."
            e is java.net.SocketTimeoutException -> "YouTube took too long to answer. Tap Retry."
            "age" in m.lowercase() && "restrict" in m.lowercase() -> "This video is age-restricted and can't be played without signing in."
            "private" in m.lowercase() -> "This video is private."
            "unavailable" in m.lowercase() || "ContentNotAvailable" in m -> "This video isn't available."
            "NotBot" in m || "not a bot" in m.lowercase() -> "YouTube has temporarily blocked this connection (it wants a \"not a bot\" check). Try mobile data, or wait a while."
            "Sorry" in m || "HTML document" in m || "ReCaptcha" in m -> "YouTube is limiting requests right now. Wait a minute and tap Retry."
            else -> "Something went wrong loading this video. Tap Retry."
        }
    }

    private fun prepare(inf: StreamInfo, positionMs: Long, playWhenReady: Boolean) {
        val source = runCatching { buildSource(inf) }.getOrElse {
            error.value = "Could not build stream: ${it.message}"; return
        }
        player.setMediaSource(source, positionMs)
        player.prepare()
        player.playWhenReady = playWhenReady
        if (Store.sponsorBlock && sponsors.value.isNotEmpty()) armSkips(sponsors.value)
    }

    private fun mediaItem(inf: StreamInfo, uri: String) = MediaItem.Builder()
        .setUri(uri)
        .setMediaId(Yt.normalize(inf.url))
        .setMediaMetadata(MediaMetadata.Builder()
            .setTitle(inf.name).setArtist(inf.uploaderName)
            .setArtworkUri(Yt.bestImage(inf.thumbnails)?.let(Uri::parse)).build())
        .build()

    // ---- playback routes: if one way of playing fails, the next is tried automatically ----
    private const val ROUTE_ADAPTIVE = 0   // separate video + audio (all qualities)
    private const val ROUTE_MUXED = 1      // single combined stream (usually 360p)
    private const val ROUTE_HLS = 2        // HLS playlist, when YouTube offers one
    private const val ROUTE_AUDIO = 3      // sound only, last resort
    @Volatile private var route = ROUTE_ADAPTIVE
    private val routeNames = arrayOf("standard", "combined 360p", "HLS", "audio only")

    private fun routeAvailable(r: Int, inf: StreamInfo?): Boolean = inf != null && when (r) {
        ROUTE_ADAPTIVE -> inf.videoOnlyStreams.isNotEmpty() && inf.audioStreams.isNotEmpty()
        ROUTE_MUXED -> inf.videoStreams.any { it.isUrl }
        ROUTE_HLS -> !inf.hlsUrl.isNullOrEmpty()
        ROUTE_AUDIO -> inf.audioStreams.isNotEmpty()
        else -> false
    }
    /** Moves to the next route this video offers; false when none are left. */
    private fun advanceRoute(inf: StreamInfo?): Boolean {
        var r = route + 1
        while (r <= ROUTE_AUDIO && !routeAvailable(r, inf)) r++
        if (r > ROUTE_AUDIO) return false
        route = r; return true
    }

    private fun buildSource(inf: StreamInfo): MediaSource {
        Downloads.forVideo(inf.url)?.let { d ->
            if (!d.audioOnly || audioOnly.value) {
                audioLabel.value = "Downloaded · ${d.label}"
                return ProgressiveMediaSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(app))
                    .createMediaSource(mediaItem(inf, d.uri))
            }
        }
        if (inf.streamType == StreamType.LIVE_STREAM || inf.streamType == StreamType.AUDIO_LIVE_STREAM) {
            val hls = inf.hlsUrl
            require(!hls.isNullOrEmpty()) { "Live stream has no HLS url" }
            return HlsMediaSource.Factory(plainHttp).createMediaSource(mediaItem(inf, hls))
        }
        val audio = pickAudio(inf.audioStreams)
        audioLabel.value = audio?.let { a ->
            val codec = when { (a.codec ?: "").startsWith("opus") -> "Opus"; (a.codec ?: "").startsWith("mp4a") -> "AAC"; else -> a.codec ?: "Audio" }
            val kbps = if (a.averageBitrate > 0) a.averageBitrate else a.bitrate / 1000
            "$codec · $kbps kbps"
        }
        val q = selected.value
        if (audioOnly.value && audio != null) return ytSource(audio, inf)
        when (route) {
            ROUTE_MUXED -> inf.videoStreams.filter { it.isUrl }.maxByOrNull { it.height }?.let {
                return ProgressiveMediaSource.Factory(ytProgressive).createMediaSource(mediaItem(inf, it.content))
            }
            ROUTE_HLS -> inf.hlsUrl?.takeIf { it.isNotEmpty() }?.let {
                return HlsMediaSource.Factory(plainHttp).createMediaSource(mediaItem(inf, it))
            }
            ROUTE_AUDIO -> if (audio != null) return ytSource(audio, inf)
        }
        if (q != null && q.index >= 0 && audio != null) {
            val v = videoOnly[q.index]
            return MergingMediaSource(true, ytSource(v, inf), ytSource(audio, inf))
        }
        // Fallback: legacy muxed stream (usually 360p)
        val muxed = inf.videoStreams.filter { it.isUrl }.maxByOrNull { it.height }
            ?: error("No playable streams found")
        return ProgressiveMediaSource.Factory(ytProgressive).createMediaSource(mediaItem(inf, muxed.content))
    }

    private fun ytSource(s: Stream, inf: StreamInfo): MediaSource {
        val item = mediaItem(inf, s.content)
        val itag = s.itagItem
        try {
            if (itag != null) {
                val manifest = when (s.deliveryMethod) {
                    DeliveryMethod.PROGRESSIVE_HTTP ->
                        YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(s.content, itag, inf.duration)
                    DeliveryMethod.DASH ->
                        YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(s.content, itag, inf.duration)
                    else -> null
                }
                if (manifest != null) {
                    val parsed = DashManifestParser().parse(Uri.parse(s.content), ByteArrayInputStream(manifest.toByteArray()))
                    return DashMediaSource.Factory(DefaultDashChunkSource.Factory(ytDash), ytDash)
                        .createMediaSource(parsed, item)
                }
            }
        } catch (_: Exception) { /* fall back below */ }
        return ProgressiveMediaSource.Factory(ytProgressive).createMediaSource(item)
    }

    private fun pickAudio(list: List<AudioStream>): AudioStream? {
        val usable = list.filter { it.isUrl || it.deliveryMethod == DeliveryMethod.DASH }
        val original = usable.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }
            .ifEmpty { usable }
        return original.maxByOrNull { (if (it.averageBitrate > 0) it.averageBitrate else it.bitrate / 1000) }
    }

    // ------------------------------------------------------------------ quality logic
    private val decoders: Set<String> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
            .filter { Build.VERSION.SDK_INT < 29 || it.isHardwareAccelerated }
            .flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
    }

    private fun codecFamily(c: String?): String = when {
        c == null -> "unknown"
        c.startsWith("avc") -> "H.264"
        c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
        c.startsWith("av01") -> "AV1"
        else -> c
    }

    private fun supported(fam: String) = when (fam) {
        "H.264" -> true
        "VP9" -> "video/x-vnd.on2.vp9" in decoders
        "AV1" -> "video/av01" in decoders
        else -> true
    }

    private val TIERS = intArrayOf(144, 240, 360, 480, 720, 1080, 1440, 2160, 4320)
    /**
     * The standard quality name YouTube shows (1080p, 1440p…). Videos that aren't 16:9, such as 1920×960,
     * otherwise come out as odd sizes like "960p"; YouTube's own label for the stream is used first,
     * then the long side of the picture decides the tier.
     */
    internal fun tierOf(v: VideoStream): Int {
        Regex("""^(\d{3,4})p""").find(v.getResolution() ?: "")?.groupValues?.get(1)?.toIntOrNull()?.let { if (it in TIERS) return it }
        val w = v.width.coerceAtLeast(0); val h = v.height.coerceAtLeast(0)
        val long = maxOf(w, h); val short = minOf(w, h)
        val eq = maxOf(short, long * 9 / 16)          // height of the 16:9 frame this picture fills
        return TIERS.minByOrNull { kotlin.math.abs(it - eq) } ?: h
    }

    private fun buildQualities(list: List<VideoStream>): List<Quality> {
        val byRes = list.withIndex().groupBy { tierOf(it.value) to it.value.fps.coerceAtLeast(30).let { f -> if (f > 30) 60 else 30 } }
        val all = byRes.mapNotNull { (key, group) ->
            val (h, fps) = key
            val ok = group.filter { supported(codecFamily(it.value.codec)) }
            // Prefer H.264 up to 1080p (cooler, universal hardware decode); above that VP9, then AV1.
            val pick = ok.minByOrNull {
                if (Store.hifiVideo) when (codecFamily(it.value.codec)) {   // best picture per bit first
                    "AV1" -> 0; "VP9" -> 1; "H.264" -> 2; else -> 3
                } else when (codecFamily(it.value.codec)) {
                    "H.264" -> if (h <= 1080) 0 else 3
                    "VP9" -> 1
                    "AV1" -> 2
                    else -> 4
                }
            } ?: return@mapNotNull null
            val v = pick.value
            Quality("${h}p" + (if (fps > 30) "60" else ""), h, fps, codecFamily(v.codec), v.bitrate, pick.index)
        }.sortedWith(compareByDescending<Quality> { it.height }.thenByDescending { it.fps })
        // battery mode: keep 30 fps versions where both exist
        val capped = Store.fpsMode == "battery" ||
            (Store.fpsMode.startsWith("fixed:") && (Store.fpsMode.removePrefix("fixed:").toFloatOrNull() ?: 60f) <= 30f)
        return if (capped) all.filterNot { q -> q.fps > 30 && all.any { it.height == q.height && it.fps <= 30 } } else all
    }

    private fun onWifi(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !cm.isActiveNetworkMetered || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun autoPick(): Quality? {
        if (Store.hifiVideo) return qualities.value.maxWithOrNull(compareBy<Quality> { it.height }.thenBy { it.fps }.thenBy { it.bitrate })
        val target = if (onWifi()) Store.preferredHeight else Store.mobileHeight
        val qs = qualities.value
        return qs.filter { it.height <= target }.maxWithOrNull(compareBy<Quality> { it.height }.thenBy { it.fps })
            ?: qs.minByOrNull { it.height }
    }

    private fun matchQuality(q: Quality?): Quality? =
        q?.let { s -> qualities.value.firstOrNull { it.height == s.height && it.fps == s.fps } }

    // ------------------------------------------------------------------ periodic work
    private var pendingWatch = 0L
    private suspend fun tick() {
        var n = 0
        var last = System.currentTimeMillis()
        while (scope.isActive) {
            // check often while a loop is set, so the jump back is precise
            delay(if (loopB.value > 0) 60 else 400)
            val now = System.currentTimeMillis(); val dt = now - last; last = now
            val v = current.value ?: continue
            val pos = player.currentPosition
            val a = loopA.value; val b = loopB.value
            if (a >= 0 && b > a && player.isPlaying && pos >= b) player.seekTo(a)
            val sleep = sleepAt.value
            if (sleep > 0) {
                val left = sleep - System.currentTimeMillis()
                if (left <= 0) {
                    player.pause(); sleepAt.value = 0; toast.tryEmit("Sleep timer: paused")
                    player.volume = 1f; sleepFading = false
                } else if (left < SLEEP_FADE_MS && player.isPlaying && skipJob?.isActive != true) {
                    // the last minute fades gently to silence instead of stopping mid-sentence
                    val t = left / SLEEP_FADE_MS.toFloat()
                    player.volume = (t * t).coerceIn(0f, 1f); sleepFading = true
                }
            } else if (sleepFading) { player.volume = 1f; sleepFading = false }
            if (player.isPlaying) {
                pendingWatch += dt
                if (pendingWatch >= 10_000) { Store.addWatched(pendingWatch, v.channel.ifBlank { "Unknown" }); pendingWatch = 0 }
                val limit = Store.dailyLimitMin
                if (limit > 0 && !limitReached.value && Store.watchedMs() + pendingWatch >= (limit + Store.extraMinutesToday) * 60_000L) {
                    player.pause(); limitReached.value = true
                }
            }
            if (++n % 12 == 0 && player.isPlaying) Store.savePosition(v.url, pos)
        }
    }
}


/**
 * The standard buffering rules, except right after a sponsor skip (quick() is true),
 * when 0.35 s of video is enough to carry on. Built on DefaultLoadControl so every other
 * player callback keeps its normal behaviour.
 */
internal class QuickResume(minMs: Int, maxMs: Int, playMs: Int, rebufferMs: Int, private val quick: () -> Boolean) :
    DefaultLoadControl(androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        minMs, maxMs, playMs, rebufferMs, C.LENGTH_UNSET, false, 0, false) {
    override fun shouldStartPlayback(p: LoadControl.Parameters): Boolean =
        (quick() && p.bufferedDurationUs >= 350_000) || super.shouldStartPlayback(p)
}
