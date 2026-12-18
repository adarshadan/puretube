package com.adarsha.puretube.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.test.core.app.ApplicationProvider
import com.adarsha.puretube.data.Store
import com.adarsha.puretube.data.VideoItem
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-night-xxhdpi", application = android.app.Application::class)
class ShotTest {
    private fun shot(name: String, content: @Composable () -> Unit) {
        Store.init(ApplicationProvider.getApplicationContext())
        captureRoboImage("/home/claude/shots/$name.png") { PureTheme { Surface(Modifier.fillMaxSize(), color = Bg) { content() } } }
    }

    @Test fun home() = shot("home") {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { ProfileFrame(onSearch = {}) { HomeScreen({}, {}, {}, {}) } }
            PreviewBottomBar()
        }
    }

    @Test fun cards() = shot("cards") {
        Column {
            VideoCard(VideoItem("u", "The Most Underrated Algorithm Nobody Talks About", "Veritasium", "c", null, 1234, 4_300_000, "2 weeks ago"), {})
            VideoCard(VideoItem("u2", "Lo-fi beats to relax and study", "Chill Station", "c", null, 0, 120_000, "now", isLive = true), {})
        }
    }
}
