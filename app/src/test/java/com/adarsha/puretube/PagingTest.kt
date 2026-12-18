package com.adarsha.puretube

import com.adarsha.puretube.data.Yt
import com.adarsha.puretube.net.Downloader
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo

class PagingTest {
    init { NewPipe.init(Downloader.instance, Localization("en", "IN"), ContentCountry("IN")) }
    @Test fun paging() = runBlocking {
        for (q in listOf("arijit singh songs", "minecraft", "tom and jerry")) {
            val yt = ServiceList.YouTube
            val raw = SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(q, listOf("all"), ""))
            println("Q=$q raw=${raw.relatedItems.size} types=${raw.relatedItems.groupingBy { it.javaClass.simpleName }.eachCount()} next=${raw.nextPage != null} errors=${raw.errors.size}")
            var p = Yt.search(q)
            println("  page1 kept=${p.items.size}")
            for (i in 2..4) {
                val r = runCatching { Yt.searchMore(p) }
                r.onFailure { println("  page$i ERROR ${it.javaClass.simpleName}: ${it.message}") }
                p = r.getOrNull() ?: break
                println("  page$i kept=${p.items.size} next=${p.next != null}")
            }
        }
    }
}
