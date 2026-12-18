package com.adarsha.puretube

import com.adarsha.puretube.data.Yt
import com.adarsha.puretube.net.Downloader
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class MomentsTest {
    @Test fun moments() = runBlocking {
        NewPipe.init(Downloader.instance)
        com.adarsha.puretube.data.Store.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        for (u in listOf("https://www.youtube.com/watch?v=GVsUOuSjvcg", "https://www.youtube.com/watch?v=3u-mP3C26mg")) {
            val info = Yt.stream(u)
            val (label, lines) = Yt.transcript(info)
            println("MOM ${info.name.take(50)} | captions=$label | first='${lines.firstOrNull()?.text}'")
            Yt.keyMoments(info, lines).forEach { println("MOM   ${it.startSec}s [${it.source}] ${it.title}") }
        }
    }
}
