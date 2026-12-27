package dev.aragos.aor

import dev.aragos.aor.ai.STRATEGY_VERSION
import dev.aragos.aor.ai.TACTICS_VERSION

/** Assignment uses the effective setup. The opt-in purchase study retains its two original arms. */
internal object StrategyQualification {
    private val setups = QualifiedSetups("strategy-2026-12-23.json", RebuiltMarkerBonus.INCLUDE)
    private val enabled = newAssignmentsEnabled("AOR_STRATEGY_POLICY")
    private val tacticsEnabled = enabled && newAssignmentsEnabled("AOR_TACTICS_POLICY")

    val latestVersion: String =
        when {
            tacticsEnabled -> TACTICS_VERSION
            enabled -> STRATEGY_VERSION
            else -> PurchaseQualification.latestVersion
        }

    fun usesStrategy(version: String): Boolean =
        version == STRATEGY_VERSION || version == TACTICS_VERSION

    fun controllerVersion(
        playerCount: Int,
        rules: RuleOptions,
        study: PlaytestVersion? = null,
    ): String {
        if (study == null && enabled && setups.includes(playerCount, rules)) {
            // All 64 three-player and 48 six-player setups in this selection qualified.
            if (tacticsEnabled && (playerCount == 3 || playerCount == 6)) return TACTICS_VERSION
            return STRATEGY_VERSION
        }
        return PurchaseQualification.controllerVersion(
            playerCount,
            rules,
            incumbent = study == PlaytestVersion.INCUMBENT,
        )
    }

    /**
     * A saved seat follows edits to the effective rules, independently of the assignment switch.
     */
    fun appliesTo(state: GameState): Boolean =
        state.rebuiltMarkerBonus == RebuiltMarkerBonus.INCLUDE && setups.includes(state)
}
