package app.puretube.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.puretube.BuildConfig
import app.puretube.net.Downloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Checks the private GitHub repository (releases/latest.json) for a newer version and installs it.
 * Android always shows its own "Install" confirmation for apps installed outside the Play Store.
 */
object Updater {
    /** Repository to update from ("owner/name"), entered in Settings; nothing personal is built into the app. */
    fun repo(ctx: Context) = prefs(ctx).getString("gh_repo", "") ?: ""
    fun setRepo(ctx: Context, r: String) = prefs(ctx).edit().putString("gh_repo", r.trim().removePrefix("https://github.com/").trim('/')).apply()
    data class Release(val version: String, val notes: String, val assetId: Long, val size: Long, val path: String = "releases/PureTube.apk")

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
        val tok = token(ctx); val REPO = repo(ctx)
        if (tok.isBlank() || REPO.isBlank()) { if (manual) message.value = "Add the update repository and access token first (Settings → Updates)."; return@withContext null }
        runCatching {
            // releases/latest.json in the repository: {"version":"2.8","notes":"…","apk":"releases/PureTube.apk","size":123}
            val req = Request.Builder().url("https://api.github.com/repos/$REPO/contents/releases/latest.json")
                .header("Authorization", "Bearer $tok").header("Accept", "application/vnd.github.raw+json").build()
            Downloader.instance.client.newCall(req).execute().use { r ->
                if (r.code == 404) { if (manual) message.value = "No published versions yet."; return@runCatching null }
                if (!r.isSuccessful) error("GitHub said ${r.code}" + if (r.code == 401) " (token is wrong or expired)" else "")
                val j = JSONObject(r.body!!.string())
                val ver = j.getString("version")
                p.edit().putLong("upd_checked", System.currentTimeMillis()).apply()
                if (newer(ver, BuildConfig.VERSION_NAME)) Release(ver, j.optString("notes"), 0, j.optLong("size"), j.optString("apk", "releases/PureTube.apk"))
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
            val req = Request.Builder().url("https://api.github.com/repos/${repo(ctx)}/contents/${rel.path}")
                .header("Authorization", "Bearer ${token(ctx)}").header("Accept", "application/vnd.github.raw+json").build()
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
