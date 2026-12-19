package app.puretube.download

import app.puretube.player.PlayerHolder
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
    private fun fetch(url: String, to: File, total: Long, onBytes: (Long) -> Unit) {
        to.outputStream().use { out ->
            var pos = 0L; val chunk = 8L * 1024 * 1024
            while (true) {
                val req = Request.Builder().url(url).header("User-Agent", Downloader.USER_AGENT).header("Range", "bytes=$pos-${pos + chunk - 1}").build()
                Downloader.instance.client.newCall(req).execute().use { r ->
                    if (r.code == 416) return
                    if (!r.isSuccessful) error("server said ${r.code}")
                    val body = r.body!!.byteStream(); val buf = ByteArray(64 * 1024); var got = 0L
                    while (true) { val n = body.read(buf); if (n < 0) break; out.write(buf, 0, n); got += n; pos += n; onBytes(pos) }
                    val full = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: total
                    if (got == 0L || (full > 0 && pos >= full)) return
                }
            }
        }
    }

    private suspend fun runJob(v: VideoItem, o: DlOption) {
        val tmp = File(app.cacheDir, "dl").apply { mkdirs() }
        try {
            val info = Yt.stream(v.url, fresh = true)   // fresh links: old ones expire
            val opts = options(info)
            val opt = opts.firstOrNull { it.label == o.label } ?: o
            val total = opt.bytes.coerceAtLeast(1)
            var vBytes = 0L
            active.value = DlJob(v.title, opt.label, 0, "Downloading")
            if (opt.video == null) {
                val a = opt.audio!!
                val webm = (a.codec ?: "").startsWith("opus")
                val f = File(tmp, "a." + if (webm) "webm" else "m4a")
                fetch(a.content, f, total) { b -> active.value = DlJob(v.title, opt.label, (b * 100 / total).toInt().coerceAtMost(99), "Downloading") }
                val uri = publish(f, "${safe(v.title)}.${if (webm) "webm" else "m4a"}", if (webm) "audio/webm" else "audio/mp4", audio = true)
                record(v, uri, opt, f.length(), true, info.duration)
            } else {
                val vf = File(tmp, "v.mp4"); val af = File(tmp, "a.m4a")
                fetch(opt.video.content, vf, total) { b -> vBytes = b; active.value = DlJob(v.title, opt.label, (b * 90 / total).toInt().coerceAtMost(89), "Downloading video") }
                fetch(opt.audio!!.content, af, total) { b -> active.value = DlJob(v.title, opt.label, ((vBytes + b) * 90 / total).toInt().coerceAtMost(90), "Downloading audio") }
                active.value = DlJob(v.title, opt.label, 92, "Joining video and audio")
                val out = File(tmp, "out.mp4"); out.delete()
                mux(vf, af, out)
                val uri = publish(out, "${safe(v.title)} (${opt.label}).mp4", "video/mp4", audio = false)
                record(v, uri, opt, out.length(), false, info.duration)
                vf.delete(); af.delete(); out.delete()
            }
            message.value = "Downloaded: ${v.title}"
        } catch (e: Exception) {
            message.value = "Download failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            active.value = null
            tmp.listFiles()?.forEach { it.delete() }
        }
    }

    /** Puts the separate video and audio tracks into one MP4 without re-encoding. */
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
