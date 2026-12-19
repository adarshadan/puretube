package app.puretube.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import app.puretube.R
import app.puretube.data.Store
import app.puretube.data.VideoItem
import app.puretube.data.Yt
import app.puretube.ui.MainActivity
import java.util.concurrent.TimeUnit

/** Checks channels with the bell on for new uploads every ~30 minutes and posts a notification for each. */
class NewVideosWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val bells = Store.notifyChannels()
        val channels = Store.subscriptions.value.filter { it.url.trimEnd('/') in bells }
        if (channels.isEmpty()) return Result.success()
        val feed = runCatching { Yt.feed(channels) { _, _ -> } }.getOrElse { return Result.retry() }
        NewVideos.check(applicationContext, channels.map { it.url }, feed)
        return Result.success()
    }
}

object NewVideos {
    private const val CHANNEL = "new_videos"
    private const val WORK = "new-videos"

    /** Turns the periodic check on while any channel has the bell on. */
    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        if (Store.notifyChannels().isEmpty()) { wm.cancelUniqueWork(WORK); return }
        val req = PeriodicWorkRequestBuilder<NewVideosWorker>(30, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Compares the feed with what each channel last showed; the first check only records, it doesn't notify. */
    fun check(ctx: Context, channelUrls: List<String>, feed: List<VideoItem>) {
        for (url in channelUrls) {
            val mine = feed.filter { it.channelUrl?.trimEnd('/') == url.trimEnd('/') && it.uploadedMillis > 0 }
            val newest = mine.maxOfOrNull { it.uploadedMillis } ?: continue
            val seen = Store.lastSeen(url)
            if (seen > 0) mine.filter { it.uploadedMillis > seen }.sortedBy { it.uploadedMillis }.takeLast(3).forEach { post(ctx, it) }
            if (newest > seen) Store.setLastSeen(url, newest)
        }
    }

    private fun post(ctx: Context, v: VideoItem) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "New videos", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "New uploads from channels you turned the bell on for"
        })
        val open = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(v.url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(ctx, v.url.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(v.channel.ifBlank { "New video" }).setContentText(v.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(v.title))
            .setContentIntent(pi).setAutoCancel(true).setGroup(CHANNEL).build()
        runCatching { NotificationManagerCompat.from(ctx).notify(v.url.hashCode(), n) }   // no-op without permission
    }
}
