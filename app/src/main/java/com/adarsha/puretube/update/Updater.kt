package com.adarsha.puretube.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.adarsha.puretube.BuildConfig
import com.adarsha.puretube.net.Downloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Checks the private GitHub repository for a newer release and installs it.
 * Android always shows its own "Install" confirmation for apps installed outside the Play Store.
 */
object Updater {
    const val REPO = "adarshadan/puretube"
    data class Release(val version: String, val notes: String, val assetId: Long, val size: Long)

    val available = MutableStateFlow<Release?>(null)
    val progress = MutableStateFlow<Int?>(null)      // 0..100 while downloading
    val message = MutableStateFlow<String?>(null)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("puretube", Context.MODE_PRIVATE)
    fun token(ctx: Context) = prefs(ctx).getString("gh_token", "") ?: ""
    fun setToken(ctx: Context, t: String) = prefs(ctx).edit().putString("gh_token", t.trim()).apply()

    private fun newer(a: String, b: String): Boolean {
        val x = a.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** @param manual true when the user pressed "Check for updates" (always reports a result). */
    suspend fun check(ctx: Context, manual: Boolean = false): Release? = withContext(Dispatchers.IO) {
        val p = prefs(ctx)
        if (!manual && System.currentTimeMillis() - p.getLong("upd_checked", 0) < 6 * 3600_000L) return@withContext available.value
        val tok = token(ctx)
        if (tok.isBlank()) { if (manual) message.value = "Add your GitHub access token first (Settings → Updates)."; return@withContext null }
        runCatching {
            val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
                .header("Authorization", "Bearer $tok").header("Accept", "application/vnd.github+json").build()
            Downloader.instance.client.newCall(req).execute().use { r ->
                if (r.code == 404) { if (manual) message.value = "No releases yet."; return@runCatching null }
                if (!r.isSuccessful) error("GitHub said ${r.code}" + if (r.code == 401) " (token is wrong or expired)" else "")
                val j = JSONObject(r.body!!.string())
                val tag = j.getString("tag_name")
                val assets = j.getJSONArray("assets")
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") }
                    ?: error("The release has no APK attached")
                p.edit().putLong("upd_checked", System.currentTimeMillis()).apply()
                if (newer(tag, BuildConfig.VERSION_NAME)) Release(tag.trimStart('v'), j.optString("body"), apk.getLong("id"), apk.optLong("size"))
                else { if (manual) message.value = "PureTube ${BuildConfig.VERSION_NAME} is the latest version."; null }
            }
        }.onFailure { if (manual) message.value = "Couldn't check: ${it.message}" }
            .getOrNull().also { available.value = it }
    }

    /** Downloads the release APK and hands it to Android's installer. */
    suspend fun install(ctx: Context, rel: Release) = withContext(Dispatchers.IO) {
        progress.value = 0
        runCatching {
            val file = File(ctx.cacheDir, "update.apk")
            val req = Request.Builder().url("https://api.github.com/repos/$REPO/releases/assets/${rel.assetId}")
                .header("Authorization", "Bearer ${token(ctx)}").header("Accept", "application/octet-stream").build()
            // GitHub redirects to a signed download link; OkHttp drops the token on that other host, as it should
            Downloader.instance.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("download failed (${r.code})")
                val total = r.body!!.contentLength().takeIf { it > 0 } ?: rel.size
                r.body!!.byteStream().use { input -> file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L
                    while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n
                        if (total > 0) progress.value = (done * 100 / total).toInt() }
                } }
            }
            val pi = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                s.openWrite("puretube.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                val intent = Intent(ctx, InstallReceiver::class.java)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
            }
            progress.value = null
        }.onFailure { progress.value = null; message.value = "Update failed: ${it.message}" }
    }
}

/** Receives the installer's answer; shows Android's confirmation screen when it asks for one. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Updater.message.value = "Update not installed: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled")
        }
    }
}
