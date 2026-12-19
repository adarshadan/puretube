package app.puretube

import app.puretube.data.Ask
import app.puretube.data.TranscriptLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AskTest {
    private val lines = listOf(
        0L to "welcome back to the channel today we talk money",
        12_000L to "first let's look at your emergency savings account",
        40_000L to "an emergency fund should cover six months of expenses",
        75_000L to "now index funds are the simplest way to invest",
        90_000L to "investing in a low cost index fund beats most stock pickers",
        130_000L to "finally a word on credit card debt and interest rates",
    ).map { (t, s) -> TranscriptLine(t, t + 10_000, s) }

    @Test fun findsIndexFunds() {
        val h = Ask.answer("What does he say about index funds?", lines)
        assertTrue(h.isNotEmpty())
        assertEquals(75_000L, h.maxByOrNull { it.score }!!.startMs)   // the passage about index funds
    }
    @Test fun stemsWordForms() {
        val h = Ask.answer("how much emergency saving do I need", lines)
        assertTrue(h.maxByOrNull { it.score }!!.text.contains("emergency"))
    }
    @Test fun nothingForUnrelated() { assertTrue(Ask.answer("quantum physics", lines).isEmpty()) }
}
