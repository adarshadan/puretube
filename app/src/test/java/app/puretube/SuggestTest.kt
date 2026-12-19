package app.puretube

import app.puretube.data.Yt
import app.puretube.net.Downloader
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class SuggestTest {
    @Test fun suggestions() = runBlocking {
        NewPipe.init(Downloader.instance)
        NewPipe.setupLocalization(Localization("en", "IN"), ContentCountry("IN"))
        val t = System.currentTimeMillis()
        val r = runCatching { ServiceList.YouTube.suggestionExtractor.suggestionList("lofi mu") }
        println("SUG ${System.currentTimeMillis() - t}ms -> ${r.getOrNull()?.take(5)} err=${r.exceptionOrNull()}")
        println("SUG via Yt -> ${Yt.suggestions("arijit")?.take(5)}")
    }
}
