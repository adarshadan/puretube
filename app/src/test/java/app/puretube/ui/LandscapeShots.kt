package app.puretube.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.puretube.data.Quality
import app.puretube.data.Store
import app.puretube.data.VideoItem
import app.puretube.player.PlayerHolder
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w891dp-h411dp-land-night-xxhdpi", application = android.app.Application::class)
class LandscapeShots {
    private fun setup() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        Store.init(app)
        PlayerHolder.current.value = VideoItem("https://www.youtube.com/watch?v=x", "Casually Explained: Our Tech Overlords", "Casually Explained", "c", null, 541, 1_400_000, "2026-07-01")
        PlayerHolder.qualities.value = listOf(Quality("1080p", 1080, 30, "H.264", 600_000, 0), Quality("720p", 720, 30, "H.264", 200_000, 1),
            Quality("480p", 480, 30, "H.264", 120_000, 2), Quality("360p", 360, 30, "H.264", 80_000, 3), Quality("240p", 240, 30, "H.264", 50_000, 4))
        PlayerHolder.selected.value = PlayerHolder.qualities.value.first()
    }
    private fun shot(name: String, content: @Composable () -> Unit) {
        setup()
        captureRoboImage("/home/claude/shots/land_$name.png") { PureTheme { Surface(Modifier.fillMaxSize(), color = Bg) { content() } } }
    }
    @Test fun quality() = shot("quality") { Column(Modifier.width(640.dp).background(Surface1)) { QualitySheet {} } }
    @Test fun home() = shot("home") { Column(Modifier.fillMaxSize()) { Box(Modifier.weight(1f)) { ProfileFrame(onSearch = {}) { HomeScreen({}, {}, {}, {}) } }; PreviewBottomBar() } }
    @Test fun settings() = shot("settings") { SettingsScreen() }
}


