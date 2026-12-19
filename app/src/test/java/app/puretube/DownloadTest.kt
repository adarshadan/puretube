package app.puretube

import app.puretube.data.Yt
import app.puretube.download.Downloads
import app.puretube.net.Downloader
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe

class DownloadTest {
    init { NewPipe.init(Downloader.instance) }
    @Test fun optionsAndRanges() = runBlocking {
        val info = Yt.stream("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        val opts = Downloads.options(info)
        opts.forEach { println("DL ${it.label} | ${it.detail} | ~${it.bytes / 1_000_000} MB") }
        val a = opts.first { it.height == 0 }.audio!!
        for (start in listOf(0L, 1_000_000L)) {
            val r = Downloader.instance.client.newCall(Request.Builder().url(a.content).header("Range", "bytes=$start-${start + 8 * 1024 * 1024 - 1}").build()).execute()
            println("DL range $start -> ${r.code} ${r.header("Content-Range")} len=${r.body?.bytes()?.size}"); r.close()
        }
    }
}
