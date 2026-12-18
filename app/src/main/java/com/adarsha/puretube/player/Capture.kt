package com.adarsha.puretube.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.adarsha.puretube.data.formatDuration
import kotlinx.coroutines.flow.MutableStateFlow
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File

/** Frame screenshots and clip export. Files go to Pictures/PureTube and Movies/PureTube. */
object Capture {

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().take(60).ifEmpty { "video" }

    /** Grabs the exact frame on screen (full video resolution) and saves it to the gallery. */
    fun screenshot(ctx: Context, view: SurfaceView, title: String, posMs: Long, done: (Uri?) -> Unit) {
        val vs = PlayerHolder.player.videoSize
        val w = if (vs.width > 0) vs.width else view.width
        val h = if (vs.height > 0) vs.height else view.height
        if (w <= 0 || h <= 0) { done(null); return }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        PixelCopy.request(view, bmp, { result ->
            if (result != PixelCopy.SUCCESS) { done(null); return@request }
            val name = "${safe(title)} ${formatDuration(posMs / 1000).replace(':', '-')}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (android.os.Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/PureTube")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            uri?.let { u -> ctx.contentResolver.openOutputStream(u)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
            done(uri)
        }, Handler(Looper.getMainLooper()))
    }

    // ---------------------------------------------------------------- clips
    val clipProgress = MutableStateFlow<Int?>(null)     // 0..100 while exporting, null when idle
    val clipResult = MutableStateFlow<String?>(null)
    private var transformer: Transformer? = null

    /** Cuts [startMs, endMs) out of the video (720p H.264 + AAC) and saves an MP4 to Movies/PureTube. */
    fun exportClip(ctx: Context, info: StreamInfo, startMs: Long, endMs: Long) {
        if (clipProgress.value != null) return
        val video = info.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && (it.codec ?: "").startsWith("avc") }
            .filter { it.height <= 720 }.maxByOrNull { it.height }
            ?: info.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }.minByOrNull { kotlin.math.abs(it.height - 720) }
        val audio = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && (it.codec ?: "").startsWith("mp4a") }
            .maxByOrNull { it.averageBitrate }
            ?: info.audioStreams.filter { it.isUrl }.maxByOrNull { it.averageBitrate }
        if (video == null) { clipResult.value = "No downloadable video stream for this one"; return }

        fun clipped(url: String) = MediaItem.Builder().setUri(url).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()).build()

        val videoItem = EditedMediaItem.Builder(clipped(video.content)).setRemoveAudio(true).build()
        val sequences = mutableListOf(EditedMediaItemSequence(listOf(videoItem)))
        if (audio != null) sequences += EditedMediaItemSequence(listOf(EditedMediaItem.Builder(clipped(audio.content)).setRemoveVideo(true).build()))
        val composition = Composition.Builder(sequences).build()

        val out = File(ctx.cacheDir, "clip_${System.currentTimeMillis()}.mp4")
        val name = "${safe(info.name)} ${formatDuration(startMs / 1000).replace(':', '-')}.mp4"
        clipProgress.value = 0; clipResult.value = null
        val t = Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, name)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        if (android.os.Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/PureTube")
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    uri?.let { u -> ctx.contentResolver.openOutputStream(u)?.use { o -> out.inputStream().use { it.copyTo(o) } } }
                    out.delete()
                    clipProgress.value = null; transformer = null
                    clipResult.value = if (uri != null) "Clip saved to Movies/PureTube" else "Couldn't save the clip"
                }
                override fun onError(composition: Composition, exportResult: ExportResult, e: ExportException) {
                    out.delete(); clipProgress.value = null; transformer = null
                    clipResult.value = "Clip failed: ${e.errorCodeName}"
                }
            }).build()
        transformer = t
        t.start(composition, out.absolutePath)
        // progress polling on the main thread
        val handler = Handler(Looper.getMainLooper())
        val holder = ProgressHolder()
        handler.post(object : Runnable {
            override fun run() {
                val tr = transformer ?: return
                if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) clipProgress.value = holder.progress
                handler.postDelayed(this, 500)
            }
        })
    }

    fun cancelClip() { transformer?.cancel(); transformer = null; clipProgress.value = null }
}
