package app.puretube.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class EndlessTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun keepsLoadingWhileScrolling() {
        var items by mutableStateOf((0 until 20).toList())
        var loading by mutableStateOf(false)
        var loads = 0
        rule.setContent {
            val st = rememberLazyListState()
            LoadMoreWhenNearEnd(st, enabled = !loading) {
                loading = true; delay(300); loads++; items = items + (items.size until items.size + 20); loading = false
            }
            LazyColumn(state = st, modifier = Modifier.testTag("list")) { items(items) { Text("row $it", Modifier.height(60.dp)) } }
        }
        repeat(4) { i ->
            rule.onNodeWithTag("list").performScrollToIndex(items.size - 1)
            rule.mainClock.advanceTimeBy(1000); rule.waitForIdle()
            println("ENDLESS after scroll ${i + 1}: items=${items.size} loads=$loads")
        }
        assertTrue(loads >= 3)
    }
}
