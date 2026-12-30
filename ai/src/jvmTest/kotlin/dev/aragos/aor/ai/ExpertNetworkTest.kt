package dev.aragos.aor.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExpertNetworkTest {
    @Test
    fun wrongShapeOrDigestCannotReplaceARecordedPolicy() {
        val wrongHash = "0".repeat(64)
        val shape =
            assertFailsWith<IllegalStateException> {
                ExpertNetwork.load("timing", wrongHash, 65, 64, 80)
            }
        assertTrue(checkNotNull(shape.message).contains("size"))
        val digest =
            assertFailsWith<IllegalStateException> {
                ExpertNetwork.load("timing", wrongHash, 64, 64, 80)
            }
        assertTrue(checkNotNull(digest.message).contains("Invalid Expert model"))
    }

    @Test
    fun pinsTheFallbackForEverySupportedTableSize() {
        val expected = listOf(TACTICS_VERSION, STRATEGY_VERSION, STRATEGY_VERSION, TACTICS_VERSION)
        assertEquals(expected, (3..6).map(ExpertPolicy::fallbackVersion))
    }
}
