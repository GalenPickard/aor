package dev.aragos.aor.training

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.MapRule
import dev.aragos.aor.RuleOptions
import dev.aragos.aor.ai.BotModels
import dev.aragos.aor.ai.CheckpointPolicy
import dev.aragos.aor.ai.EXPERT_VERSION
import dev.aragos.aor.ai.ExpertPolicy
import kotlin.test.Test

class ExpertMatchTest {
    @Test
    fun fullCycleVisitsEveryLegalSetupAndSeatExactlyOnce() {
        val schedule = ExpertMatch.deals(allRules = true)
        assertThat(schedule).hasSize(1000)
        assertThat(schedule.toSet()).hasSize(1000)
        val setups = schedule.groupBy { it.setup }
        assertThat(setups).hasSize(228)
        setups.forEach { (setup, deals) ->
            assertThat(setup.rules.supportsInitialDeal(setup.playerCount)).isTrue()
            assertThat(deals.map { it.focal }).containsExactlyElementsIn(0 until setup.playerCount)
        }
        assertThat(ExpertMatch.deals(allRules = false)).hasSize(36)
    }

    @Test
    fun sealedAuctionSamplesAreIndependentAcrossSeatsAndFromTheDeal() {
        for (step in listOf(0, 6)) {
            val draws =
                Array(7) { seat ->
                    BooleanArray(4096) { index ->
                        val deal = 28343000 + index
                        val seed = if (seat == 6) deal else publishedDecisionSeed(deal, step, seat)
                        kotlin.random.Random(seed).nextDouble() < 0.5
                    }
                }
            for (a in draws.indices) for (b in 0 until a) {
                val matches = draws[a].indices.count { draws[a][it] == draws[b][it] }
                assertThat(matches).isAtLeast(1884)
                assertThat(matches).isAtMost(2212)
            }
        }
    }

    @Test
    fun mixedControllersRepeatDecisionsAndTheirFullGameReplays() {
        for (count in 3..6) {
            val rules = RuleOptions(map = MapRule.entries[count % 2], drawThreeKeepTwo = true)
            val setup = TrainingConfiguration(count, rules)
            val checkpoint = CheckpointPolicy(BotModels.default, count, market = true)
            val seats =
                List(count) { index ->
                    val version =
                        if (index % 2 == 0) EXPERT_VERSION else ExpertPolicy.fallbackVersion(count)
                    PublishedSeat(version, checkpoint)
                }
            val first = Simulation().play(setup, 13066, seats, verifyReplay = true)
            val second = Simulation().play(setup, 13066, seats)
            assertThat(second.copy(elapsedMillis = first.elapsedMillis)).isEqualTo(first)
        }
    }
}
