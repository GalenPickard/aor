package dev.aragos.aor.ai

import dev.aragos.aor.GameView

const val EXPERT_PREVIEW_VERSION = "aor-expert-preview"
const val EXPERT_VERSION = "aor-expert-1"

/** Use only facts visible to this seat. A null result delegates to the pinned Hard controller. */
object ExpertPolicy {
    fun supports(version: String): Boolean =
        version == EXPERT_VERSION || version == EXPERT_PREVIEW_VERSION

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
        version: String = EXPERT_VERSION,
    ): String? {
        require(supports(version)) { "Unsupported Expert version $version" }
        val ordinary =
            ExpertOpening.choose(view, observation, seed, version)
                ?: ExpertEconomy.choose(view, observation, publicDiscards, version)
                ?: ExpertExpansion.choose(view, observation, publicDiscards, version)
                ?: ExpertResponses.choose(view, observation, version)
                ?: ExpertTiming.choose(view, observation, version)
                ?: ExpertCards.choose(view, observation)
        return finish(view, observation, publicDiscards, ordinary, version)
    }

    /**
     * Apply the version's initiative, risk and endgame decisions to a proposed move. Training uses
     * this same step after sampling a candidate's networks, before the engine validates it.
     */
    fun finish(
        view: GameView,
        observation: BotObservation,
        publicDiscards: Set<String>,
        ordinary: String?,
        version: String = EXPERT_VERSION,
    ): String? {
        require(supports(version)) { "Unsupported Expert version $version" }
        if (view.endingTriggered && observation.decision == "expand" && ordinary != null) {
            return ExpertFinalMarkets.choose(view, observation, publicDiscards, ordinary)
        }
        val current = version == EXPERT_VERSION
        if (current && ordinary != null && observation.decision == "play-cards")
            return ExpertTiming.reserve(view, observation, ordinary)
        if (current && observation.decision == "choose-capital")
            ExpertOpening.draftCity(view, observation)?.let {
                return it
            }
        val proposed =
            if (current && ordinary != null) ExpertEconomy.adjustBudget(view, observation, ordinary)
            else ordinary
        return ExpertFinalPurchases.choose(
            view,
            observation,
            publicDiscards,
            proposed,
            anticipateEnding = current,
            anticipateEvents = current,
        )
    }
}
