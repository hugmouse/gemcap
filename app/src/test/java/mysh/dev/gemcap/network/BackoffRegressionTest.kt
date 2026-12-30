package mysh.dev.gemcap.network

import mysh.dev.gemcap.domain.BackoffState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffRegressionTest {

    private data class Recorded(val state: BackoffState, val delaySeconds: Long)

    /**
     * Effective delay derived from retryAtMillis against a timestamp taken
     * immediately before the call: the manager stamps retryAt from its own
     * now()+delay, so this is the expected delay (within a 1s tolerance
     * for a scheduling stall between the two adjacent statements).
     */
    private fun record(manager: BackoffManager, url: String, meta: String): Recorded {
        val before = System.currentTimeMillis()
        val state = manager.recordBackoff(url, meta)
        return Recorded(state, (state.retryAtMillis - before) / 1000L)
    }

    private fun assertDelayIn(recorded: Recorded, expectedSeconds: Long) {
        assertTrue(
            "delay ${recorded.delaySeconds}s should be ${expectedSeconds}s (+" +
                "1s tolerance), retryCount=${recorded.state.retryCount}",
            recorded.delaySeconds in expectedSeconds..(expectedSeconds + 1)
        )
    }

    // Defect B: repeated numeric-meta 44s must back off exponentially
    // (server delay is a floor), not reuse the server delay forever.
    @Test
    fun numericServerDelayIsFlooredByExponentialBackoff() {
        val manager = BackoffManager()
        val url = "gemini://example.com/slow"
        val expected = listOf(1L, 2L, 4L, 8L, 16L)
        val delays = mutableListOf<Long>()

        expected.forEachIndexed { index, expectedDelay ->
            val recorded = record(manager, url, "1")
            assertEquals(index + 1, recorded.state.retryCount)
            // The server's own suggestion is still carried unchanged.
            assertEquals(1, recorded.state.serverSuggestedDelay)
            assertDelayIn(recorded, expectedDelay)
            delays += recorded.delaySeconds
        }

        assertTrue(
            "delays should be non-decreasing: $delays",
            delays.zipWithNext().all { (a, b) -> b >= a }
        )
    }

    @Test
    fun largerServerDelayWinsUntilExponentialExceedsIt() {
        val manager = BackoffManager()
        val url = "gemini://example.com/slow"
        // Server floor 5s; exponential 1, 2, 4 stays below it, then 8 wins.
        val expected = listOf(5L, 5L, 5L, 8L)

        expected.forEach { expectedDelay ->
            val recorded = record(manager, url, "5")
            assertEquals(5, recorded.state.serverSuggestedDelay)
            assertDelayIn(recorded, expectedDelay)
        }
    }

    @Test
    fun nonNumericMetaDoublingIsUnchanged() {
        val manager = BackoffManager()
        val url = "gemini://example.com/slow"
        val expected = listOf(1L, 2L, 4L, 8L)

        expected.forEachIndexed { index, expectedDelay ->
            val recorded = record(manager, url, "slow down")
            assertEquals(index + 1, recorded.state.retryCount)
            assertNull(recorded.state.serverSuggestedDelay)
            assertDelayIn(recorded, expectedDelay)
        }
    }

    @Test
    fun exponentialDelayCapsAndClearBackoffResetsCount() {
        val manager = BackoffManager()
        val url = "gemini://example.com/slow"
        val expected = listOf(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L)

        expected.forEach { expectedDelay ->
            assertDelayIn(record(manager, url, "1"), expectedDelay)
        }

        // clearBackoff is the reset-on-success path: counting restarts.
        manager.clearBackoff(url)
        val afterReset = record(manager, url, "1")
        assertEquals(1, afterReset.state.retryCount)
        assertDelayIn(afterReset, 1L)
    }
}
