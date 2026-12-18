package com.adarsha.puretube

import com.adarsha.puretube.data.ChannelItem
import com.adarsha.puretube.data.Yt
import com.adarsha.puretube.net.Downloader
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class FeedTest {
    init { NewPipe.init(Downloader.instance, Localization("en", "IN"), ContentCountry("IN")) }
    @Test fun handles() = runBlocking {
        for (u in listOf("https://www.youtube.com/@AndrejKarpathy", "https://www.youtube.com/channel/UCHnyfMqiRRG1u-2MsSQLbXA")) {
            val r = runCatching { val ex = ServiceList.YouTube.getFeedExtractor(u); ex.fetchPage(); ex.initialPage.items.size }
            println("RSS $u -> $r")
        }
        val f = Yt.feed(listOf(ChannelItem("https://www.youtube.com/@AndrejKarpathy", "Andrej", null)))
        println("feed via Yt = ${f.size}")
    }
}
