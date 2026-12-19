package app.puretube.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Dragging on the progress bar shows a preview, but the bar itself must not grow or move. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ScrubLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun previewDoesNotPushLayout() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            PureTheme {
                Column {
                    FancyProgressBar(60_000, 90_000, 600_000, emptyList(), emptyList(), Color.Cyan, Color.Magenta, null,
                        onScrubbing = {}, onSeek = {}, modifier = Modifier.fillMaxWidth().testTag("bar"))
                }
            }
        }
        rule.mainClock.advanceTimeBy(500)
        val before = rule.onNodeWithTag("bar").getBoundsInRoot()
        rule.onNodeWithTag("bar").performTouchInput { down(center); moveBy(Offset(80f, 0f)) }
        rule.mainClock.advanceTimeBy(500)
        val during = rule.onNodeWithTag("bar").getBoundsInRoot()
        println("SCRUB before=$before during=$during")
        assertEquals(before.top, during.top)
        assertEquals(before.bottom.value, during.bottom.value, 1f)
    }
}
