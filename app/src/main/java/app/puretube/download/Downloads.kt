package app.puretube.download

import app.puretube.player.PlayerHolder
import app.puretube.player.YoutubeHttpDataSource
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import app.puretube.R
import app.puretube.data.VideoItem
import app.puretube.data.Yt
import app.puretube.net.Downloader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File

/** One choice in the download sheet. height = 0 means audio only. */
data class DlOption(val label: String, val detail: String, val height: Int, val video: VideoStream?, val audio: AudioStream?, val bytes: Long)

/** A finished download, playable offline. */
data class Downloaded(val url: String, val title: String, val channel: String, val thumb: String?, val uri: String,
                      val label: String, val bytes: Long, val audioOnly: Boolean, val durationSec: Long)

/** Live state of the download currently running. */
data class DlJob(val title: String, val label: String, val percent: Int, val stage: String)

object Downloads {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Pair<VideoItem, DlOption>>(Channel.UNLIMITED)
    val active = MutableStateFlow<DlJob?>(null)
    val pending = MutableStateFlow(0)
    val done = MutableStateFlow<List<Downloaded>>(emptyList())
    val message = MutableStateFlow<String?>(null)

    private fun prefs() = app.getSharedPreferences("puretube", Context.MODE_PRIVATE)
    /** "ask", "2160", "1440", "1080", "720", "480", "360" or "audio" */
    var defaultQuality: String
        get() = prefs().getString("dl_quality", "ask")!!
        set(v) = prefs().edit().putString("dl_quality", v).apply()
    var wifiOnly: Boolean
        get() = prefs().getBoolean("dl_wifi", false)
        set(v) = prefs().edit().putBoolean("dl_wifi", v).apply()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        done.value = load()
        scope.launch { for ((v, o) in queue) { runJob(v, o); pending.value = (pending.value - 1).coerceAtLeast(0) } }
    }

    // ---------------------------------------------------------------- choices
    fun options(info: StreamInfo): List<DlOption> {
        val dur = info.duration.coerceAtLeast(1)
        val m4a = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && (it.codec ?: "").startsWith("mp4a") }
            .filter { it.audioTrackType == null || it.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL }
            .maxByOrNull { it.averageBitrate }
        val opus = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && (it.codec ?: "").startsWith("opus") }
            .filter { it.audioTrackType == null || it.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL }
            .maxByOrNull { it.averageBitrate }
        fun kb(a: AudioStream) = (if (a.averageBitrate > 0) a.averageBitrate else a.bitrate / 1000).coerceAtLeast(48)
        val out = ArrayList<DlOption>()
        // video: per height, prefer H.264 (plays everywhere), else VP9/AV1; paired with AAC audio in an MP4
        info.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .groupBy { PlayerHolder.tierOf(it) }.toSortedMap(compareByDescending { it }).forEach { (h, list) ->
                val v = list.sortedWith(compareBy<VideoStream> { if ((it.codec ?: "").startsWith("avc")) 0 else 1 }.thenByDescending { it.fps }).first()
                val a = m4a ?: return@forEach
                val bytes = (v.bitrate.toLong() * dur / 8) + (kb(a) * 1000L * dur / 8)
                val codec = when { (v.codec ?: "").startsWith("avc") -> "H.264"; (v.codec ?: "").startsWith("av01") -> "AV1"; else -> "VP9" }
                out += DlOption("${h}p" + if (v.fps > 30) "60" else "", "MP4 · $codec", h, v, a, bytes)
            }
        m4a?.let { out += DlOption("Audio · ${kb(it)} kbps", "M4A (AAC), plays anywhere", 0, null, it, kb(it) * 1000L * dur / 8) }
        opus?.let { out += DlOption("Best audio · ${kb(it)} kbps", "Opus in WebM, highest quality", 0, null, it, kb(it) * 1000L * dur / 8) }
        return out
    }

    /** Picks the option matching the default quality setting (closest height at or below), or null to ask. */
    fun preferred(opts: List<DlOption>): DlOption? = when (val q = defaultQuality) {
        "ask" -> null
        "audio" -> opts.firstOrNull { it.height == 0 }
        else -> q.toIntOrNull()?.let { h -> opts.filter { it.height in 1..h }.maxByOrNull { it.height } ?: opts.firstOrNull { it.height > 0 } }
    }

    fun enqueue(ctx: Context, v: VideoItem, o: DlOption) {
        if (wifiOnly && !onWifi(ctx)) { message.value = "Downloads are set to Wi-Fi only"; return }
        pending.value = pending.value + 1
        ctx.startForegroundService(Intent(ctx, DownloadService::class.java))
        queue.trySend(v to o)
        message.value = "Downloading ${o.label}: ${v.title}"
    }

    private fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    // ---------------------------------------------------------------- work
    private fun safe(n: String) = n.replace(Regex("[^\\p{L}0-9 _-]"), "").trim().take(70).ifEmpty { "video" }

    /** Downloads in 8 MB ranges (fast, and avoids YouTube throttling a single long request). */
    private fun userAgentFor(url: String): String =
        if (org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.isVisionOsStreamingUrl(url))
            org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getVisionOsUserAgent(null)
        else Downloader.USER_AGENT

    /** A request shaped like the player's: POST, byte range in the URL, web headers for web links. */
    private fun rangeRequest(url: String, from: Long, to: Long): Request {
        val rb = Request.Builder().url(url + (if ('?' in url) "&" else "?") + "range=$from-$to")
            .post(byteArrayOf(0x78, 0).toRequestBody(null))
            // the same identity the player uses: YouTube only serves a link to the kind of client it was made for
            .header("User-Agent", userAgentFor(url)).header("Accept-Encoding", "identity").header("TE", "trailers")
        if (org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.isWebStreamingUrl(url)) rb.header("Origin", "https://www.youtube.com").header("Referer", "https://www.youtube.com/")
            .header("Sec-Fetch-Dest", "empty").header("Sec-Fetch-Mode", "cors").header("Sec-Fetch-Site", "cross-site")
        return rb.build()
    }

    /** The player's own HTTP source (range in the URL, request numbers, matching client identity). */
    private fun playerSource() = YoutubeHttpDataSource.Factory()
        .setRangeParameterEnabled(true).setRnParameterEnabled(true).createDataSource()

    private fun readPiece(ds: androidx.media3.datasource.DataSource, url: String, from: Long, len: Long): ByteArray {
        val spec = androidx.media3.datasource.DataSpec.Builder().setUri(url).setPosition(from).setLength(len).build()
        try {
            ds.open(spec)
            val out = ByteArray(len.toInt()); var off = 0
            while (off < out.size) { val n = ds.read(out, off, out.size - off); if (n < 0) break; off += n }
            if (off != out.size) error("short piece")
            return out
        } finally { runCatching { ds.close() } }
    }

    /** Exact file size: YouTube puts it in the link (clen=…). */
    internal fun sizeOf(url: String): Long = Regex("[?&]clen=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull() ?: -1L

    /**
     * Fast download: the file is split into 2 MB pieces fetched 5 at a time and written in place.
     * Requests are shaped like the player's (a plain GET with a Range header gets "403 Forbidden").
     * On 403 the link is refreshed once for everyone and the piece is retried, up to 5 times per piece.
     * Falls back to one-piece-at-a-time when the size isn't known.
     */
    internal suspend fun fetch(firstUrl: String, to: File, refresh: () -> String?, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val size = sizeOf(firstUrl)
        if (size <= 0) { fetchSequential(firstUrl, to, refresh, onBytes); return@withContext }
        val piece = 2L * 1024 * 1024
        val count = ((size + piece - 1) / piece).toInt()
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val url = java.util.concurrent.atomic.AtomicReference(firstUrl)
        var urlGen = 0
        val lock = Any()
        @Suppress("VARIABLE_WITH_REDUNDANT_INITIALIZER") var lastError: Throwable? = null
        java.io.RandomAccessFile(to, "rw").use { raf ->
            raf.setLength(size)
            val ch = raf.channel
            coroutineScope {
                repeat(5) {
                    launch {
                        val ds = playerSource()     // one per worker: the same requests the player makes
                        while (true) {
                            val i = next.getAndIncrement(); if (i >= count) break
                            val from = i * piece; val until = minOf(size, from + piece) - 1
                            var tries = 0
                            while (true) {
                                ensureActive()
                                val gen = urlGen; val u = url.get()
                                val ok = runCatching {
                                    val bytes = readPiece(ds, u, from, until - from + 1)
                                    ch.write(java.nio.ByteBuffer.wrap(bytes), from)
                                    onBytes(done.addAndGet(bytes.size.toLong()))
                                }
                                if (ok.isFailure) lastError = ok.exceptionOrNull()
                                if (ok.isSuccess) break
                                if (++tries > 5) error("YouTube stopped the download (${lastError?.message?.take(60)}). Please try again in a minute.")
                                delay(600L * tries)
                                synchronized(lock) { if (urlGen == gen) { refresh()?.let { url.set(it) }; urlGen++ } }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Older one-piece-at-a-time path, for links without a known size. */
    private fun fetchSequential(firstUrl: String, to: File, refresh: () -> String?, onBytes: (Long) -> Unit) {
        var url = firstUrl; var failures = 0
        to.outputStream().use { out ->
            var pos = 0L; val chunk = 8L * 1024 * 1024
            while (true) {
                val got = runCatching {
                    val ds = playerSource()
                    try {
                        ds.open(androidx.media3.datasource.DataSpec.Builder().setUri(url).setPosition(pos).setLength(chunk).build())
                        val buf = ByteArray(64 * 1024); var n0 = 0L
                        while (true) { val n = ds.read(buf, 0, buf.size); if (n < 0) break; out.write(buf, 0, n); n0 += n; pos += n; onBytes(pos) }
                        n0
                    } finally { runCatching { ds.close() } }
                }.getOrElse { e ->
                    if (e is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException && e.responseCode == 416) return
                    if (++failures > 5) error("YouTube stopped the download. Please try again in a minute.")
                    Thread.sleep(800L * failures); refresh()?.let { url = it }; -1L
                }
                if (got < 0) continue
                failures = 0
                if (got < chunk) return
            }
        }
    }

    /** Asks YouTube for new stream links and picks the same option's URL. */
    private fun freshUrl(videoUrl: String, pick: (List<DlOption>) -> String?): String? =
        runCatching { kotlinx.coroutines.runBlocking { pick(options(Yt.stream(videoUrl, fresh = true))) } }.getOrNull()

    private suspend fun runJob(v: VideoItem, o: DlOption) {
        val tmp = File(app.cacheDir, "dl").apply { mkdirs() }
        try {
            val info = Yt.stream(v.url, fresh = true)   // fresh links: old ones expire
            val opts = options(info)
            val opt = opts.firstOrNull { it.label == o.label } ?: o
            val total = opt.bytes.coerceAtLeast(1)
            active.value = DlJob(v.title, opt.label, 0, "Downloading")
            if (opt.video == null) {
                val a = opt.audio!!
                val webm = (a.codec ?: "").startsWith("opus")
                val f = File(tmp, "a." + if (webm) "webm" else "m4a")
                val at = sizeOf(a.content).takeIf { it > 0 } ?: total
                fetch(a.content, f, { freshUrl(v.url) { o2 -> o2.firstOrNull { it.label == opt.label }?.audio?.content } }) { b -> active.value = DlJob(v.title, opt.label, (b * 100 / at).toInt().coerceAtMost(99), "Downloading") }
                val uri = publish(f, "${safe(v.title)}.${if (webm) "webm" else "m4a"}", if (webm) "audio/webm" else "audio/mp4", audio = true)
                record(v, uri, opt, f.length(), true, info.duration)
            } else {
                val vf = File(tmp, "v.mp4"); val af = File(tmp, "a.m4a")
                // video and audio download at the same time
                val all = (sizeOf(opt.video.content) + sizeOf(opt.audio!!.content)).takeIf { sizeOf(opt.video.content) > 0 && sizeOf(opt.audio.content) > 0 } ?: total
                val vDone = java.util.concurrent.atomic.AtomicLong(); val aDone = java.util.concurrent.atomic.AtomicLong()
                fun report() { active.value = DlJob(v.title, opt.label, ((vDone.get() + aDone.get()) * 90 / all).toInt().coerceIn(0, 90), "Downloading") }
                coroutineScope {
                    launch { fetch(opt.video.content, vf, { freshUrl(v.url) { o2 -> o2.firstOrNull { it.label == opt.label }?.video?.content } }) { b -> vDone.set(b); report() } }
                    launch { fetch(opt.audio.content, af, { freshUrl(v.url) { o2 -> o2.firstOrNull { it.label == opt.label }?.audio?.content } }) { b -> aDone.set(b); report() } }
                }
                active.value = DlJob(v.title, opt.label, 92, "Joining video and audio")
                val out = File(tmp, "out.mp4"); out.delete()
                // fast join: copy the tracks as they are; the slower editor is only a fallback
                val joined = runCatching {
                    withContext(Dispatchers.IO) { joinTracks(vf, af, out) { f -> active.value = DlJob(v.title, opt.label, 92 + (f * 7).toInt(), "Joining video and audio") } }
                }
                if (joined.isFailure) { out.delete(); mux(vf, af, out) }
                val uri = publish(out, "${safe(v.title)} (${opt.label}).mp4", "video/mp4", audio = false)
                record(v, uri, opt, out.length(), false, info.duration)
                vf.delete(); af.delete(); out.delete()
            }
            message.value = "Downloaded: ${v.title}"
        } catch (e: Exception) {
            message.value = "Couldn't download \"${v.title}\". " + (e.message?.takeIf { "YouTube" in it } ?: "Please check your connection and try again.")
        } finally {
            active.value = null
            tmp.listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * Joins the video-only and audio-only files into one MP4 by copying their samples straight
     * across (no decoding or re-encoding), interleaved by time. Takes seconds even for long videos.
     */
    internal fun joinTracks(video: File, audio: File, out: File, onProgress: (Float) -> Unit) {
        val ve = android.media.MediaExtractor().apply { setDataSource(video.absolutePath) }
        val ae = android.media.MediaExtractor().apply { setDataSource(audio.absolutePath) }
        val muxer = android.media.MediaMuxer(out.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            fun pick(e: android.media.MediaExtractor, prefix: String): Pair<Int, android.media.MediaFormat> {
                for (i in 0 until e.trackCount) {
                    val f = e.getTrackFormat(i)
                    if (f.getString(android.media.MediaFormat.KEY_MIME)?.startsWith(prefix) == true) { e.selectTrack(i); return i to f }
                }
                error("no $prefix track")
            }
            val (_, vf) = pick(ve, "video/"); val (_, af) = pick(ae, "audio/")
            val vt = muxer.addTrack(vf); val at = muxer.addTrack(af)
            val dur = (if (vf.containsKey(android.media.MediaFormat.KEY_DURATION)) vf.getLong(android.media.MediaFormat.KEY_DURATION) else 0L).coerceAtLeast(1)
            muxer.start()
            val cap = maxOf(
                if (vf.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE)) vf.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE) else 0,
                4 * 1024 * 1024)
            val buf = java.nio.ByteBuffer.allocateDirect(cap)
            val info = android.media.MediaCodec.BufferInfo()
            var vDone = false; var aDone = false; var lastReport = -1
            fun copy(e: android.media.MediaExtractor, track: Int): Boolean {
                buf.clear()
                val n = e.readSampleData(buf, 0)
                if (n < 0) return false
                info.set(0, n, e.sampleTime, if ((e.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC) != 0) android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(track, buf, info)
                e.advance(); return true
            }
            while (!vDone || !aDone) {
                // write whichever track is behind, so the file is interleaved
                val useVideo = !vDone && (aDone || ve.sampleTime <= ae.sampleTime)
                if (useVideo) { if (!copy(ve, vt)) vDone = true else {
                    val pct = (ve.sampleTime * 100 / dur).toInt()
                    if (pct != lastReport) { lastReport = pct; onProgress((pct / 100f).coerceIn(0f, 1f)) }
                } } else if (!copy(ae, at)) aDone = true
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }; ve.release(); ae.release()
        }
    }

    /** Puts the separate video and audio tracks into one MP4 using the media editor (slower fallback). */
    private suspend fun mux(video: File, audio: File, out: File) {
        val result = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            val comp = Composition.Builder(
                EditedMediaItemSequence(listOf(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(video))).setRemoveAudio(true).build())),
                EditedMediaItemSequence(listOf(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(audio))).setRemoveVideo(true).build())),
            ).build()
            Transformer.Builder(app).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { result.complete(Unit) }
                override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) { result.completeExceptionally(e) }
            }).build().start(comp, out.absolutePath)
        }
        result.await()
    }

    private fun publish(f: File, name: String, mime: String, audio: Boolean): String {
        val r = app.contentResolver
        val collection = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH,
                (if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES) + "/PureTube")
        }
        val uri = r.insert(collection, values) ?: error("couldn't create the file")
        r.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        return uri.toString()
    }

    // ---------------------------------------------------------------- library
    private fun record(v: VideoItem, uri: String, o: DlOption, bytes: Long, audio: Boolean, dur: Long) {
        val d = Downloaded(Yt.normalize(v.url), v.title, v.channel, v.thumbnail, uri, o.label, bytes, audio, dur)
        done.value = listOf(d) + done.value.filterNot { it.url == d.url && it.label == d.label }
        save()
    }

    fun remove(d: Downloaded) {
        runCatching { app.contentResolver.delete(Uri.parse(d.uri), null, null) }
        done.value = done.value - d; save()
    }

    fun forVideo(url: String) = done.value.firstOrNull { it.url == Yt.normalize(url) && !it.audioOnly } ?: done.value.firstOrNull { it.url == Yt.normalize(url) }

    private fun save() = prefs().edit().putString("downloads", JSONArray().apply {
        done.value.forEach { d -> put(JSONObject().put("url", d.url).put("t", d.title).put("c", d.channel).put("th", d.thumb ?: "")
            .put("u", d.uri).put("l", d.label).put("b", d.bytes).put("a", d.audioOnly).put("d", d.durationSec)) }
    }.toString()).apply()

    private fun load(): List<Downloaded> = runCatching {
        val a = JSONArray(prefs().getString("downloads", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Downloaded(it.getString("url"), it.getString("t"), it.getString("c"), it.optString("th").ifEmpty { null }, it.getString("u"),
                it.getString("l"), it.optLong("b"), it.optBoolean("a"), it.optLong("d"))
        }
    }.getOrDefault(emptyList())
}

/** Keeps downloads going with a progress notification while the app is in the background. */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, 91, build(null),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        handler.removeCallbacksAndMessages(null)
        handler.post(object : Runnable {
            override fun run() {
                val j = Downloads.active.value
                if (j == null && Downloads.pending.value == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
                nm.notify(91, build(j)); handler.postDelayed(this, 1000)
            }
        })
        return START_NOT_STICKY
    }

    private fun build(j: DlJob?): Notification = NotificationCompat.Builder(this, "dl")
        .setSmallIcon(R.drawable.ic_notif).setOngoing(true).setOnlyAlertOnce(true)
        .setContentTitle(j?.title ?: "Preparing download")
        .setContentText(j?.let { "${it.stage} · ${it.label}" + if (Downloads.pending.value > 1) " · ${Downloads.pending.value - 1} more queued" else "" })
        .setProgress(100, j?.percent ?: 0, j == null).build()

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); super.onDestroy() }
}
