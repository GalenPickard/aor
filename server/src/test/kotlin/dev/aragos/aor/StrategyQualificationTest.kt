package dev.aragos.aor

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.ai.STRATEGY_VERSION
import dev.aragos.aor.ai.TACTICS_VERSION
import kotlin.test.Test

class StrategyQualificationTest {
    @Test
    fun everyPlayableSetupUsesTheLatestQualifiedControllerForItsPlayerCount() {
        val versions =
            studyInventory().groupBy({ it.first }) { (count, rules) ->
                StrategyQualification.controllerVersion(count, rules)
            }

        assertThat(versions)
            .containsExactly(
                3,
                List(64) { TACTICS_VERSION },
                4,
                List(60) { STRATEGY_VERSION },
                5,
                List(56) { STRATEGY_VERSION },
                6,
                List(48) { TACTICS_VERSION },
            )
    }
}
