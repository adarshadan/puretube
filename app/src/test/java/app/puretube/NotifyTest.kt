package app.puretube

import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import app.puretube.data.Store
import app.puretube.data.VideoItem
import app.puretube.notify.NewVideos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NotifyTest {
    private val ch = "https://www.youtube.com/channel/UCabc"
    private fun v(id: String, t: Long) = VideoItem("https://www.youtube.com/watch?v=$id", "Video $id", "Chan", ch, null, 600, 0, null, t)

    @Test fun firstCheckRecordsThenNewUploadNotifies() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        Store.init(ctx)
        shadowOf(ctx).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        Store.setNotify(ch, true); assertTrue(Store.isNotify(ch + "/"))
        val nm = shadowOf(ctx.getSystemService(NotificationManager::class.java))

        NewVideos.check(ctx, listOf(ch), listOf(v("a", 1_000), v("b", 2_000)))
        assertEquals(0, nm.allNotifications.size)            // first look: just remember the newest
        NewVideos.check(ctx, listOf(ch), listOf(v("a", 1_000), v("b", 2_000), v("c", 3_000)))
        assertEquals(1, nm.allNotifications.size)            // one new upload → one alert
        NewVideos.check(ctx, listOf(ch), listOf(v("c", 3_000)))
        assertEquals(1, nm.allNotifications.size)            // nothing new → no repeat

        Store.unsubscribe(ch); assertTrue(!Store.isNotify(ch))   // unsubscribing also turns the bell off
    }
}
