package app.puretube.player

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Guards against the 3.8 launch crash: the player must build, prepare and release with our buffering rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartupTest {
    @Test fun playerStartsWithQuickResume() {
        var quick = false
        val p = ExoPlayer.Builder(ApplicationProvider.getApplicationContext())
            .setLoadControl(QuickResume(15_000, 60_000, 1_000, 2_500) { quick }).build()
        p.prepare(); p.stop(); quick = true; p.prepare(); p.release()
        assertTrue(true)
    }
}
