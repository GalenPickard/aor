package dev.aragos.aor

import dev.aragos.aor.ai.BotCandidate
import dev.aragos.aor.ai.BotObservations
import dev.aragos.aor.ai.EXPERT_VERSION
import dev.aragos.aor.ai.ExpertPolicy
import dev.aragos.aor.ai.PhaseInitiativePolicy
import dev.aragos.aor.ai.QUALIFIED_OPENING_AND_PATRONAGE_VERSION
import dev.aragos.aor.ai.hardCheckpointVersions

/** A creation choice. Only the resolved, versioned controller is saved with the seat. */
enum class BotStrategy {
    HARD,
    EXPERT;

    internal fun assign(count: Int, rules: RuleOptions): String =
        when (this) {
            HARD -> StrategyQualification.controllerVersion(count, rules)
            EXPERT -> expertVersion ?: throw ServiceFailure(400, "INVALID_BOT_POLICY")
        }

    companion object {
        internal val expertVersion = EXPERT_VERSION.takeIf {
            newAssignmentsEnabled("AOR_EXPERT_POLICY")
        }
    }
}

/** Shared by the leased runner and the offline match evaluator. */
fun GameState.botDecision(
    seat: PlayerId,
    choice: String,
    bot: AutomatedPlayer,
    decisionId: String,
    submissionVersion: String? = null,
    agreementSeat: BotAgreementSeat? = null,
    playtest: Boolean = false,
): BotDecisionWork {
    val view = viewForDecision(seat)
    val baseline = BotObservations.from(view, legalChoices(seat), seat, choice, header.rulesVersion)
    val seed = bot.seed xor decisionId.hashCode()
    val expert = ExpertPolicy.supports(bot.policyVersion)
    if (expert) {
        // A promised play can fall outside the bounded candidate list. A model choice cannot.
        val promised = agreementSeat?.let(BotAgreementDecisions::promisedPlay)
        val command =
            promised
                ?: ExpertPolicy.choose(
                    view,
                    baseline,
                    seed,
                    publiclyDiscardedCards,
                    bot.policyVersion,
                )
        val candidate =
            baseline.candidates.find { it.command == command }
                ?: promised?.let { BotCandidate(it, emptyMap()) }
        if (candidate != null) {
            // The worker needs no search tree for this resolved decision.
            val resolved =
                baseline.copy(
                    candidates = listOf(candidate),
                    expansionPlanning = null,
                    leaderPlanning = null,
                    advancePlanning = null,
                )
            return BotDecisionWork(
                seat,
                bot.difficulty,
                seed,
                decisionId,
                submissionVersion,
                resolved,
                bot.policyVersion,
            )
        }
    }
    val version =
        if (expert) ExpertPolicy.fallbackVersion(header.players.size) else bot.policyVersion
    val policy = ProjectedBotPolicy(version, this)
    val observation = policy.observation(baseline, view)
    val checkpoint = version in hardCheckpointVersions
    val initiative =
        if (checkpoint && observation.decision == "buy-tokens")
            PhaseInitiativePolicy.project(view, seat)
        else null
    val finish =
        if (checkpoint && observation.decision == "purchase-advances")
            FinalAdvancePlan.quote(this, view, seat)
        else null
    val responses = policy.responses(observation, view, agreementSeat, seed, initiative)
    return BotDecisionWork(
        seat = seat,
        difficulty = bot.difficulty,
        seed = seed,
        decisionId = decisionId,
        submissionVersion = submissionVersion,
        observation = observation,
        // Both playtest arms use the same worker checkpoint and their own server adjustments.
        policyVersion =
            if (playtest) QUALIFIED_OPENING_AND_PATRONAGE_VERSION else bot.policyVersion,
        initiative = initiative,
        finish = finish,
        commandResponses = responses.takeIf { it.isNotEmpty() },
    )
}
