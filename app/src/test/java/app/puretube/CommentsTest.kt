package app.puretube

import app.puretube.data.Comments
import app.puretube.data.Text
import app.puretube.net.Downloader
import app.puretube.ui.timestampMs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class CommentsTest {
    init { NewPipe.init(Downloader.instance) }

    @Test fun decodesHtmlEntities() {
        assertEquals("Founder & CEO : Anshul Garg", Text.fromHtml("Founder &amp; CEO : Anshul Garg &nbsp;"))
        assertEquals("Legal & Digital\nIt's \"great\" <3", Text.fromHtml("Legal &amp; Digital<br>It&#39;s &quot;great&quot; &lt;3"))
    }
    @Test fun parsesTimestamps() {
        assertEquals(83_000L, timestampMs("1:23")); assertEquals(3_723_000L, timestampMs("1:02:03"))
    }
    @Test fun loadsCommentsAndReplies(): Unit = runBlocking {
        val url = System.getenv("CM_URL") ?: "https://www.youtube.com/watch?v=jNQXAC9IVRw"
        // skipped when YouTube is blocking this machine ("Sorry… unusual traffic"), as build servers often are
        val first = runCatching { Comments.first(url) }.getOrElse { org.junit.Assume.assumeNoException(it); return@runBlocking }
        println("COMMENTS total=${first.total} page=${first.items.size} next=${first.next != null}")
        first.items.take(3).forEach { println("COMMENT ${it.author} · ${it.time} · ${it.likes} likes · ${it.replyCount} replies: ${it.text.take(80)}") }
        assertTrue(first.items.isNotEmpty())
        assertTrue(first.items.none { "&amp;" in it.text || "&#39;" in it.text })
        val second = Comments.more(url, first.next!!)
        println("COMMENTS page2=${second.items.size}")
        assertTrue(second.items.isNotEmpty())
        val withReplies = (first.items + second.items).first { it.replyCount > 0 && it.replies != null }
        val r = Comments.more(url, withReplies.replies!!)
        println("REPLIES for ${withReplies.author}: ${r.items.size}, first: ${r.items.firstOrNull()?.text?.take(60)}")
        assertTrue(r.items.isNotEmpty())
    }
}
