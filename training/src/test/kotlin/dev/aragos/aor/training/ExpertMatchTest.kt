package dev.aragos.aor.training

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.MapRule
import dev.aragos.aor.RuleOptions
import dev.aragos.aor.ai.BotModels
import dev.aragos.aor.ai.CheckpointPolicy
import dev.aragos.aor.ai.EXPERT_PREVIEW_VERSION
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
    fun duelsCoverEverySeatPairAndSwapBothExperts() {
        val duels = ExpertMatch.duels(allRules = true)
        assertThat(duels).hasSize(1832)
        assertThat(duels.toSet()).hasSize(1832)
        assertThat(duels.map { it.setup }.toSet()).hasSize(228)
        assertThat(ExpertMatch.duels(allRules = false)).hasSize(68)
        for (deal in duels) {
            val other = requireNotNull(deal.opponent)
            assertThat(deal.focal).isAtLeast(0)
            assertThat(other).isGreaterThan(deal.focal)
            assertThat(other).isLessThan(deal.setup.playerCount)
        }
        val sample = duels.first { it.setup.playerCount == 4 && it.focal == 1 && it.opponent == 3 }
        val policy = CheckpointPolicy(BotModels.default, 4, market = true)
        val hard = ExpertPolicy.fallbackVersion(4)
        for (phase in listOf("bid-capital", "expand")) {
            val first = ExpertMatch.seats(sample, policy, "duel", "expert")
            val second = ExpertMatch.seats(sample, policy, "duel", "preview")
            assertThat(first.map { it.versionFor(phase) })
                .containsExactly(hard, EXPERT_VERSION, hard, EXPERT_PREVIEW_VERSION)
                .inOrder()
            assertThat(second.map { it.versionFor(phase) })
                .containsExactly(hard, EXPERT_PREVIEW_VERSION, hard, EXPERT_VERSION)
                .inOrder()
        }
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
    fun choosingAPreviewBaselineLeavesEveryOtherSeatAlone() {
        val deal = ExpertMatch.Deal(TrainingConfiguration(5, RuleOptions()), 2)
        val policy = CheckpointPolicy(BotModels.default, 5, market = true)
        val hard = ExpertPolicy.fallbackVersion(5)
        for (rivals in listOf("hard", "mixed", "expert", "preview")) {
            val first = ExpertMatch.seats(deal, policy, rivals, "preview")
            val second = ExpertMatch.seats(deal, policy, rivals, "expert")
            for (phase in listOf("bid-capital", "expand")) {
                assertThat(first[2].versionFor(phase)).isEqualTo(EXPERT_PREVIEW_VERSION)
                assertThat(second[2].versionFor(phase)).isEqualTo(EXPERT_VERSION)
                for (i in listOf(0, 1, 3, 4)) {
                    val expected =
                        when {
                            rivals == "preview" -> EXPERT_PREVIEW_VERSION
                            rivals == "expert" -> EXPERT_VERSION
                            rivals == "mixed" && (i == 0 || i == 3) -> EXPERT_VERSION
                            else -> hard
                        }
                    assertThat(first[i].versionFor(phase)).isEqualTo(expected)
                    assertThat(second[i].versionFor(phase)).isEqualTo(expected)
                }
            }
        }
        for (seat in ExpertMatch.seats(deal, policy, "shared-opening", "hard")) {
            assertThat(seat.versionFor("bid-capital")).isEqualTo(EXPERT_VERSION)
            assertThat(seat.versionFor("expand")).isEqualTo(hard)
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
                        when (index % 3) {
                            0 -> EXPERT_VERSION
                            1 -> ExpertPolicy.fallbackVersion(count)
                            else -> EXPERT_PREVIEW_VERSION
                        }
                    PublishedSeat(version, checkpoint)
                }
            val first = Simulation().play(setup, 13066, seats, verifyReplay = true)
            val second = Simulation().play(setup, 13066, seats)
            assertThat(second.copy(elapsedMillis = first.elapsedMillis)).isEqualTo(first)
        }
    }
}
