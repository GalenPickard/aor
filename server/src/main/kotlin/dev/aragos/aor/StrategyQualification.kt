package dev.aragos.aor

import dev.aragos.aor.ai.STRATEGY_VERSION
import dev.aragos.aor.ai.TACTICS_VERSION

/** All new automated seats use the latest enabled controller qualified for the effective setup. */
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

    /** Only advertise a version when every supported setup at that count uses it. */
    val versionsByPlayerCount: Map<Int, String> =
        if (enabled) {
            (3..6).associateWith { count ->
                if (tacticsEnabled && (count == 3 || count == 6)) TACTICS_VERSION
                else STRATEGY_VERSION
            }
        } else {
            // Older rollback policies vary by rule options at the same table size.
            emptyMap()
        }

    fun usesStrategy(version: String): Boolean =
        version == STRATEGY_VERSION || version == TACTICS_VERSION

    fun controllerVersion(
        playerCount: Int,
        rules: RuleOptions,
    ): String {
        val version = versionsByPlayerCount[playerCount]
        if (version != null && setups.includes(playerCount, rules)) return version
        return PurchaseQualification.controllerVersion(playerCount, rules)
    }

    /**
     * A saved seat follows edits to the effective rules, independently of the assignment switch.
     */
    fun appliesTo(state: GameState): Boolean =
        state.rebuiltMarkerBonus == RebuiltMarkerBonus.INCLUDE && setups.includes(state)
}
