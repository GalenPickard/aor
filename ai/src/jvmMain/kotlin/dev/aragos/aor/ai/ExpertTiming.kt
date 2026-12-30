package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceData
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardKind
import dev.aragos.aor.Commodity
import dev.aragos.aor.CommodityAdjustment
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.MapRule
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.Stage
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

private const val HAND_INPUTS = 64
private const val PLAY_FEATURES = 80

/** Choose when to play each card. The compulsory final round has its own scoring. */
internal object ExpertTiming {
    private val policy =
        ExpertCheckpoint(
            "timing",
            "96d527e7385ade80dfcbd803ffe19614cdb56726f843a75bbd73db41fa393396",
            "e5c92a9e86654a237bbfc49198e69f678099ab0e3eeeab0fa8553f6f394a339e",
            HAND_INPUTS,
            64,
            PLAY_FEATURES,
        )

    /**
     * Reconsider the other cards when saving protection or military advantages for a later turn.
     */
    internal fun reserve(
        view: GameView,
        observation: BotObservation,
        proposed: String,
    ): String {
        val options =
            RulerTiming.options(view, observation, proposed)
                ?: reserveArms(view, observation, proposed)
                ?: return proposed
        return choose(view, options) ?: "pass"
    }

    // Fewer markets are contested in the first two turns. Wait so the extra
    // military strength and the advantage on tied rolls can affect more attacks.
    private fun reserveArms(
        view: GameView,
        obs: BotObservation,
        proposed: String,
    ): BotObservation? {
        if (
            view.stage != Stage.PLAY_CARDS ||
                obs.decision != "play-cards" ||
                view.currentEpoch != 1 ||
                (view.turnNumber ?: 0) !in 1..2 ||
                view.endingTriggered ||
                view.activeWar != null
        )
            return null
        val retained = mutableSetOf<String>()
        for (card in view.hand) {
            when (card.definition.id) {
                // Use the bonus for War and before new weapons make the old ones obsolete.
                // Leave any simultaneous ruler decision to the protection policy.
                EventId.WAR.cardId,
                EventId.LONG_BOW.cardId,
                EventId.GUNPOWDER.cardId,
                EventId.ENLIGHTENED_RULER.cardId -> return null
                EventId.ARMOR.cardId,
                EventId.STIRRUPS.cardId -> retained.add("play ${card.reference}")
            }
        }
        if (proposed !in retained || obs.candidates.none { it.command == "pass" }) return null
        return obs.copy(candidates = obs.candidates.filterNot { it.command in retained })
    }

    fun choose(
        view: GameView,
        observation: BotObservation,
        version: String = EXPERT_VERSION,
    ): String? {
        if (observation.decision != "play-cards" || view.stage != Stage.PLAY_CARDS) return null
        return observation.candidates.singleOrNull()?.command
            ?: CardTiming(view, observation).select(policy[version])
    }
}

/** Save protection against compulsory events during Final Card Play. */
internal object RulerTiming {
    private val reserved =
        setOf(
            EventId.ENLIGHTENED_RULER.cardId,
            EventId.MYSTICISM_ABOUNDS.cardId,
            EventId.RELIGIOUS_STRIFE.cardId,
            EventId.REVOLUTIONARY_UPRISINGS.cardId,
        )

    fun options(view: GameView, obs: BotObservation, ordinary: String?): BotObservation? {
        if (view.stage != Stage.PLAY_CARDS || obs.decision != "play-cards" || view.endingTriggered)
            return null
        val ruler =
            view.hand.firstOrNull { it.definition.id == EventId.ENLIGHTENED_RULER.cardId }
                ?: return null
        if (ordinary != "play ${ruler.reference}" || obs.candidates.none { it.command == "pass" })
            return null

        // Protection lasts through income and final card play. Optional draws can empty
        // the last deck, and an opponent near 26 advances can end the game at purchase.
        if (view.currentEpoch == 3 && view.deckRemaining <= (view.players.size + 1) / 2) return null
        if (view.players.any { it.advances.size >= 23 }) return null

        if (view.currentEpoch == 3) {
            // Play the ruler with a damaging mass event while rivals can still lose ground.
            val events = view.hand.filter { it.definition.id in reserved && it != ruler }
            val attack =
                view.cardOffers.any { offer ->
                    events.any { it.reference == offer.reference } &&
                        offer.choices.any { choice ->
                            choice.miseryChanges.any {
                                it.player.value != obs.playerId && it.fromValue != it.toValue
                            }
                        }
                }
            if (attack) return null
        }

        // Famine bypasses this protection. Leave it and all other tactical choices available.
        val held =
            view.hand.filter { it.definition.id in reserved }.map { "card.${it.reference}" }.toSet()
        return obs.copy(candidates = obs.candidates.filterNot { it.group in held })
    }
}

private class CardTiming(private val view: GameView, private val observation: BotObservation) {
    private val self = view.players.single { it.id.value == observation.playerId }
    private val rivals = view.players.filter { it.id != self.id && it.misery != MiseryStep.CHAOS }
    private val count = view.players.size
    private val turn = view.turnNumber ?: 1
    private val scores =
        view.scores.filter { it.total != null }.associate { it.player to it.total!! }
    private val leadingRival =
        view.players.singleOrNull {
            it.id ==
                rivals.maxByOrNull { (scores[it.id] ?: 0) + 3 * (it.income?.ordinary ?: 0) }?.id
        }
    private val mine = scores[self.id] ?: 0
    private val hands = view.hand.associateBy { it.reference }
    private val options = view.cardOffers.associateBy { it.reference }

    private fun context(): FloatArray {
        val f = FloatArray(HAND_INPUTS)
        f[count - 3] = 1f
        f[4] = indicator(view.rules.map == MapRule.EUROPEAN)
        f[4 + view.currentEpoch] = 1f
        f[8] = indicator(view.endingTriggered)
        f[9] = turn / 12f
        f[10] = indicator(turn == 1)
        f[11] = indicator(turn == 2)
        f[12] = view.deckRemaining / (6f * count)
        f[13] = self.poolTokens / 30f
        f[14] = self.stockTokens / 36f
        f[15] = self.boardMarkers / 24f
        f[16] = self.handCount / 6f
        f[17] = self.cash.coerceAtMost(200) / 80f
        f[18] = self.cash.coerceAtMost(600) / 400f
        f[19] = self.misery.ordinal / 20f
        f[20] = (self.income?.ordinary ?: 0) / 100f
        f[21] = min(2f, (view.stabilizationCost ?: 0) / 32f)
        f[22] = (view.orderBoxes[self.id] ?: 0) / 6f
        f[23] = self.ships.level.coerceAtMost(8) * 0.125f
        f[24] = ((mine - (scores[leadingRival?.id] ?: mine)) / (turn * 50f)).coerceIn(-2f, 2f)
        f[25] = (self.boardMarkers - (leadingRival?.boardMarkers ?: 0)) / 12f
        f[26] = rivals.count { (scores[it.id] ?: 0) < mine } / max(1f, rivals.size.toFloat())
        f[27] = min(2f, (view.expansionForecast?.peacefulMarkets?.size ?: 0) / 12f)
        f[28] = min(2f, (view.expansionForecast?.contestedMarkets?.size ?: 0) / 18f)
        f[29] = view.burdenReferences.size / 3f
        f[30] = view.hand.count { it.definition.kind == CardKind.LEADER } / 3f
        f[31] = view.hand.count { it.definition.kind == CardKind.COMMODITY } / 3f
        f[32] = view.hand.count { it.definition.kind == CardKind.EVENT } / 3f
        f[33] = self.advances.size / 24f
        f[34] = (rivals.maxOfOrNull { it.advances.size } ?: 0) / 24f
        f[35] = indicator(AdvanceId.INDUSTRY in leadingRival?.advances.orEmpty())
        f[36] = rivals.count { AdvanceId.PATRONAGE in it.advances } * 0.25f
        f[37] = view.effects.leaders.size * 0.2f
        for (a in self.advances) f[38 + a.ordinal] = 1f
        return f
    }

    /** Immediate effect and costs, then type-specific payout, event or discount terms. */
    private fun detail(opt: BotCandidate, score: Double, priority: Double): FloatArray {
        val vec = FloatArray(PLAY_FEATURES)
        val ref = opt.group.removePrefix("card.")
        val card = hands.getValue(ref).definition
        val offer = options.getValue(ref)
        val choice = offer.choices.firstOrNull { it.command == opt.command }
        val scaled = score.toFloat()
        fun signal(key: String, scale: Float) = (opt.features[key] ?: 0.0).toFloat() / scale

        vec[0] = 1f
        vec[1] = priority.toFloat() / 3
        vec[2] = indicator(score >= 0)
        vec[3] = indicator(choice?.noEffect == true)
        vec[4] = signal("cash", 80f)
        vec[5] = signal("opponentCash", 90f)
        vec[6] = signal("misery", 70f)
        vec[7] = signal("opponentMisery", 90f)
        vec[8] = signal("commodity", 35f)
        vec[9] = signal("planning.reachableRetention", 70f)
        vec[10] = signal("planning.retainedCommodity", 70f)
        vec[11] = signal("planning.commodityOption", 1f)
        vec[12] = signal("planning.areaOwnLoss", 4f)
        vec[13] = signal("planning.areaOpponentLoss", 5f)
        vec[14] = indicator(leadingRival != null && leadingRival.id == opt.playerTarget)
        vec[15] = opt.cashCost / 15f
        when (val spec = CardEffectData.forCard(card.id)) {
            is CardEffectSpec.Event -> {
                vec[16] = 1f
                vec[19 + spec.event.ordinal] = 1f
                vec[37] = scaled / 90f
                vec[38] = indicator(scaled < 0f)
            }
            is CardEffectSpec.CommodityChoices -> {
                val k = choice?.value?.let(Commodity::valueOf) ?: spec.choices.first()
                val quote = view.commodityPayouts.single { it.commodity == k }
                val mine = quote.owners.firstOrNull { it.player == self.id }
                val other = quote.owners.filter { it.player != self.id }
                val own = mine?.payout ?: 0
                val large = other.maxOfOrNull { it.payout } ?: 0
                vec[17] = 1f
                vec[39 + k.ordinal] = 1f
                vec[51] = own / 80f
                vec[52] = large / 80f
                vec[53] = (other.firstOrNull { it.player == leadingRival?.id }?.payout ?: 0) / 80f
                vec[54] = (mine?.marketCount ?: 0) * 0.25f
                vec[55] = (other.maxOfOrNull { it.marketCount } ?: 0) * 0.25f
                vec[56] = indicator(own == 0)
                vec[57] = indicator(own > large)
                vec[58] = indicator(quote.adjustments.firstOrNull() == CommodityAdjustment.SHORTAGE)
                vec[59] = indicator(quote.adjustments.firstOrNull() == CommodityAdjustment.SURPLUS)
                vec[60] = (if (scaled > 0f) scaled - 150f else scaled) / 80f
                vec[61] = (view.commodityCards.find { it.commodity == k }?.unplayed ?: 0) * 0.25f
                vec[62] = indicator(spec.choices.size > 1)
                vec[63] =
                    view.hand.count { x ->
                        x.reference != ref &&
                            k in
                                (CardEffectData.forCard(x.definition.id)
                                        as? CardEffectSpec.CommodityChoices)
                                    ?.choices
                                    .orEmpty()
                    } * 0.5f
            }
            is CardEffectSpec.Leader -> {
                vec[18] = 1f
                vec[64] = scaled / 60f
                val items = offer.leaderDiscounts
                vec[65] = items.size * 0.5f
                vec[66] = items.sumOf { it.rebate } / 60f
                vec[67] = items.sumOf { it.conditionalAmount } / 60f
                vec[68] = items.count { it.advance in self.advances } * 0.5f
                vec[69] = indicator(offer.protectionMax != null)
                for (item in items) {
                    val adv = item.advance
                    vec[70 + AdvanceData.definition(adv).category.ordinal] +=
                        item.effectiveDiscount / 40f
                    val deal = view.advanceOffers.firstOrNull { it.advance == adv } ?: continue
                    val remaining = (deal.price ?: 9999) - item.effectiveDiscount
                    if (
                        remaining <= self.cash &&
                            self.advances.containsAll(AdvanceData.definition(adv).prerequisites)
                    ) {
                        vec[76] += item.effectiveDiscount / 40f
                        if (remaining <= 0) vec[77] += 1f
                        if (
                            adv in
                                setOf(
                                    AdvanceId.HOLY_INDULGENCE,
                                    AdvanceId.CATHEDRAL,
                                    AdvanceId.OVERLAND_EAST,
                                    AdvanceId.URBAN_ASCENDANCY,
                                    AdvanceId.NATIONALISM,
                                    AdvanceId.INSTITUTIONAL_RESEARCH,
                                    AdvanceId.SEAWORTHY_VESSELS,
                                    AdvanceId.INDUSTRY,
                                )
                        )
                            vec[78] += 1f
                    }
                }
                vec[79] = indicator(items.any { it.advance == AdvanceId.PRINTED_WORD })
            }
        }
        return vec
    }

    fun select(policy: ExpertNetwork): String? {
        val plan = CardPlan(view, observation)
        val alternatives =
            observation.candidates
                .asSequence()
                .filter { it.command.startsWith("play ") }
                .map { it to plan.play(it) }
                .filter { it.second.isFinite() }
                .sortedByDescending { it.second }
                .distinctBy { (candidate, _) ->
                    val ref = candidate.group.removePrefix("card.")
                    // Keep both sides of a commodity choice. Take the best tactical use of each
                    // event.
                    if (hands[ref]?.definition?.kind == CardKind.COMMODITY) candidate.command
                    else ref
                }
                .take(9)
                .toList()
        val best = alternatives.firstOrNull() ?: return null
        if (best.second >= 1150.0) return best.first.command
        if (observation.candidates.none { it.command == "pass" }) return null
        val coefficients = policy.evaluate(context())
        var command = "pass"
        var score = 0f
        for ((option, value) in alternatives) {
            val priority = (sign(value) * ln(1 + abs(value) / 13)).coerceIn(-4.5, 5.0) * 0.65
            val played =
                priority.toFloat() + policy.score(coefficients, detail(option, value, priority))
            if (played > score) {
                command = option.command
                score = played
            }
        }
        return command
    }
}
