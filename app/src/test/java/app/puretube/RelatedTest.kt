package app.puretube

import app.puretube.data.Yt
import app.puretube.net.Downloader
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe

class RelatedTest {
    init { NewPipe.init(Downloader.instance) }
    @Test fun related() = runBlocking {
        for (u in listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://www.youtube.com/watch?v=GVsUOuSjvcg")) {
            val info = Yt.stream(u)
            println("REL ${info.name}: raw=${info.relatedItems.size} kept=${Yt.related(info).size} types=${info.relatedItems.groupingBy { it.javaClass.simpleName }.eachCount()}")
        }
    }
}
