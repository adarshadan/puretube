package app.puretube.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every panel must render inside the player's scrolling sheet host (nested scrolling crashed Ask in 4.1). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SheetHostTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun host(content: @Composable () -> Unit) = rule.setContent {
        PureTheme { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { content() } }
    }
    @Test fun askSheet() { host { AskSheet {} }; rule.onNodeWithText("Ask this video").assertExists() }
}
