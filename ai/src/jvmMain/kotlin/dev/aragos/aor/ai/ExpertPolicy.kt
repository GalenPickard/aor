package dev.aragos.aor.ai

import dev.aragos.aor.GameView

const val EXPERT_VERSION = "aor-expert-preview"

/** Use only facts visible to this seat. A null result delegates to the pinned Hard controller. */
object ExpertPolicy {
    /** Keep old Expert seats and offline matches on the same December Hard fallback. */
    fun fallbackVersion(playerCount: Int): String =
        when (playerCount) {
            3,
            6 -> TACTICS_VERSION
            4,
            5 -> STRATEGY_VERSION
            else -> error("Unsupported player count $playerCount")
        }

    fun choose(
        view: GameView,
        observation: BotObservation,
        seed: Int,
        publicDiscards: Set<String> = emptySet(),
    ): String? {
        val ordinary =
            ExpertOpening.choose(view, observation, seed)
                ?: ExpertEconomy.choose(view, observation, publicDiscards)
                ?: ExpertExpansion.choose(view, observation, publicDiscards)
                ?: ExpertResponses.choose(view, observation)
                ?: ExpertTiming.choose(view, observation)
                ?: ExpertCards.choose(view, observation)
        if (!view.endingTriggered) return ordinary
        if (observation.decision == "expand" && ordinary != null) {
            return ExpertFinalMarkets.choose(view, observation, publicDiscards, ordinary)
        }
        return ExpertFinalPurchases.choose(view, observation, publicDiscards, ordinary)
    }
}
