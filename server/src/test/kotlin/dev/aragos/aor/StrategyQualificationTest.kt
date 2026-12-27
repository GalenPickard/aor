package dev.aragos.aor

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.ai.MARKET_BID_VERSION
import dev.aragos.aor.ai.PURCHASE_VERSION
import dev.aragos.aor.ai.STRATEGY_VERSION
import dev.aragos.aor.ai.TACTICS_VERSION
import kotlin.test.Test

class StrategyQualificationTest {
    @Test
    fun ordinaryGamesUseExactlyTheFrozenSelection() {
        val versions =
            studyInventory().map { (count, rules) ->
                StrategyQualification.controllerVersion(count, rules)
            }

        val expected =
            List(64) { TACTICS_VERSION } +
                List(116) { STRATEGY_VERSION } +
                List(48) { TACTICS_VERSION }
        assertThat(versions).containsExactlyElementsIn(expected).inOrder()
    }

    @Test
    fun threePlayerPurchaseStudyKeepsItsAssignedPolicy() {
        val version =
            StrategyQualification.controllerVersion(
                3,
                RuleOptions(),
                PlaytestVersion.IMPROVED,
            )

        assertThat(version).isEqualTo(PURCHASE_VERSION)
    }

    @Test
    fun improvedPlaytestArmKeepsThePurchaseStudyController() {
        val version =
            StrategyQualification.controllerVersion(
                4,
                RuleOptions(map = MapRule.EUROPEAN),
                PlaytestVersion.IMPROVED,
            )

        assertThat(version).isEqualTo(PURCHASE_VERSION)
    }

    @Test
    fun incumbentPlaytestArmKeepsTheMarketBidController() {
        val version =
            StrategyQualification.controllerVersion(
                4,
                RuleOptions(map = MapRule.EUROPEAN),
                PlaytestVersion.INCUMBENT,
            )

        assertThat(version).isEqualTo(MARKET_BID_VERSION)
    }
}
