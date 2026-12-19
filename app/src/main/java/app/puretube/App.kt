package app.puretube

import android.app.Application
import app.puretube.data.Store
import app.puretube.mcp.McpService
import app.puretube.net.Downloader
import app.puretube.player.PlayerHolder
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class App : Application() {
    companion object {
        /** Applies the chosen region/language (or the phone's) to search, feeds and dates. */
        fun applyRegion() {
            val loc = java.util.Locale.getDefault()
            val country = Store.region ?: loc.country.ifEmpty { "US" }
            val lang = Store.language ?: loc.language.ifEmpty { "en" }
            NewPipe.setupLocalization(Localization(lang, country), ContentCountry(country))
        }
        fun crashFile(ctx: android.content.Context) = java.io.File(ctx.filesDir, "last_crash.txt")
    }

    /** Saves the details of a crash so the app can show them (and let you share them) next time it opens. */
    private fun installCrashReporter() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                crashFile(this).writeText("PureTube ${packageManager.getPackageInfo(packageName, 0).versionName} · " +
                    "Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}\nThread: ${t.name}\n\n$sw")
            }
            previous?.uncaughtException(t, e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        installCrashReporter()
        app.puretube.net.Connectivity.init(this)
        Store.init(this)
        NewPipe.init(Downloader.instance)
        applyRegion()
        PlayerHolder.init(this)
        app.puretube.download.Downloads.init(this)
        if (Store.mcpEnabled) runCatching { McpService.start(this) }
        runCatching { app.puretube.notify.NewVideos.schedule(this) }
    }
}
