package app.puretube

import app.puretube.download.Downloads
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Parallel download against a local server that behaves like YouTube's video servers:
 * byte range in the URL (&range=a-b), POST requests, and a few refused requests (403) to force
 * link refreshes. The file must come out byte-for-byte identical.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class FastDownloadTest {
    @Test fun piecesAssembleExactlyAndSurvive403s() = runBlocking {
        val data = ByteArray(9_437_000).also { java.util.Random(7).nextBytes(it) }   // ~9 MB, not a multiple of the piece size
        val hits = AtomicInteger(); val refused = AtomicInteger()
        val server = object : NanoHTTPD(18765) {
            override fun serve(s: IHTTPSession): Response {
                hits.incrementAndGet()
                if (s.parameters["gen"]?.firstOrNull() == "old" && refused.incrementAndGet() <= 3)
                    return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "no")
                val (a, b) = s.parameters["range"]!!.first().split("-").map { it.toLong() }
                val end = minOf(b, data.size - 1L)
                val part = data.copyOfRange(a.toInt(), end.toInt() + 1)
                return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", part.inputStream(), part.size.toLong())
            }
        }.apply { start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
        try {
            val f = java.io.File.createTempFile("fastdl", ".bin")
            val t = System.currentTimeMillis()
            var progress = 0L
            Downloads.fetch("http://127.0.0.1:18765/videoplayback?gen=old&clen=${data.size}", f,
                { "http://127.0.0.1:18765/videoplayback?gen=new&clen=${data.size}" }) { progress = it }
            println("FASTDL ms=${System.currentTimeMillis() - t} requests=${hits.get()} refused=${refused.get()} progress=$progress")
            assertArrayEquals(data, f.readBytes())
            assertTrue(progress == data.size.toLong())
        } finally { server.stop() }
    }
}
