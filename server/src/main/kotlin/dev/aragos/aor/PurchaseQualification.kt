package dev.aragos.aor

import dev.aragos.aor.ai.MARKET_BID_VERSION
import dev.aragos.aor.ai.PURCHASE_VERSION

/** The frozen purchase-v1 selection, restricted to the two independently qualified table sizes. */
internal object PurchaseQualification {
    private val setups = QualifiedSetups("advance-purchases-2026-12-19.json")
    private val enabled = newAssignmentsEnabled("AOR_PURCHASE_POLICY")

    val latestVersion: String = if (enabled) PURCHASE_VERSION else MARKET_BID_VERSION

    /** Fallback when strategy assignments are disabled or the setup is outside their selection. */
    fun controllerVersion(playerCount: Int, rules: RuleOptions): String =
        if (enabled && setups.includes(playerCount, rules)) PURCHASE_VERSION
        else MarketBidQualification.controllerVersion(playerCount, rules)

    /** Recheck edited rules for an existing purchase seat, independently of new-game routing. */
    fun appliesTo(state: GameState): Boolean = setups.includes(state)
}
