package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceCategory
import dev.aragos.aor.AdvanceData
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardRules
import dev.aragos.aor.Commodity
import dev.aragos.aor.CommodityData
import dev.aragos.aor.Epoch
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.MiseryRules
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerId
import dev.aragos.aor.PlayerView
import kotlin.math.exp
import kotlin.math.ln

/** Refine the expansion policy when all remaining playable cards will settle this turn. */
internal object ExpertFinalMarkets {
    fun choose(
        view: GameView,
        obs: BotObservation,
        publicDiscards: Set<String>,
        incumbent: String,
    ): String {
        if (
            !view.endingTriggered ||
                obs.decision != "expand" ||
                obs.candidates.size < 2 ||
                view.catalog == null
        )
            return incumbent
        val plan = obs.expansionPlanning ?: return incumbent
        return FinalMarkets(view, PlayerId(obs.playerId), publicDiscards)
            .choose(obs, plan, incumbent)
    }
}

private class FinalMarkets(
    private val view: GameView,
    private val actor: PlayerId,
    publicDiscards: Set<String>,
) {
    private val players =
        view.players.filter { it.misery != MiseryStep.CHAOS }.associateBy { it.id }
    private val self = players.getValue(actor)
    private val later = view.turnOrder.drop(view.turnOrder.indexOf(actor) + 1)
    private val prices = CommodityData.definitions.associate { it.id to it.baseValue }
    private val counts = players.mapValues { IntArray(Commodity.entries.size) }
    private val sales = DoubleArray(Commodity.entries.size)
    private val famine: Double
    private val otherMisery: Map<PlayerId, Double>

    init {
        val held = view.hand.map { it.definition.id }.toSet()
        val available =
            Epoch.entries
                .take(view.currentEpoch)
                .flatMap { view.rules.cardsForEpoch(it) }
                .filterNot { it in publicDiscards }
                .toSet()
        // Private hand losses in Chaos and an unfinished deck can leave more public
        // identities than cards in play. Allow one more draw for the expansion bonus.
        val unseen = players.values.filter { it.id != actor }.sumOf { it.handCount }
        val fraction =
            ((unseen + minOf(1, view.deckRemaining)).toDouble() /
                    maxOf(1, available.size - held.size))
                .coerceAtMost(1.0)
        fun likelihood(id: String): Double =
            when (id) {
                in held -> 1.0
                in available -> fraction
                else -> 0.0
            }
        for (id in available) {
            val card = CardEffectData.forCard(id) as? CardEffectSpec.CommodityChoices ?: continue
            for (item in card.choices) sales[item.ordinal] += likelihood(id) / card.choices.size
        }
        for (quote in view.commodityPayouts) {
            for (owner in quote.owners) counts.getValue(owner.player)[quote.commodity.ordinal] =
                owner.marketCount
        }

        // Combine likely mass events in spaces before consulting the nonlinear misery track.
        famine = likelihood(EventId.FAMINE.cardId)
        val strife = likelihood(EventId.RELIGIOUS_STRIFE.cardId)
        val mysticism = likelihood(EventId.MYSTICISM_ABOUNDS.cardId)
        val uprisings = likelihood(EventId.REVOLUTIONARY_UPRISINGS.cardId)
        otherMisery = players.mapValues { (id, player) ->
            if (id in view.effects.enlightenedRulers) return@mapValues 0.0
            val categories = player.advances.map { AdvanceData.definition(it).category }
            strife * categories.count { it == AdvanceCategory.RELIGION } +
                mysticism * (4 - categories.count { it == AdvanceCategory.SCIENCE }) +
                uprisings * categories.count { it == AdvanceCategory.COMMERCE }
        }
    }

    private fun penalty(player: PlayerView, grain: Int): Double {
        val agriculture = if (AdvanceId.IMPROVED_AGRICULTURE in player.advances) 1 else 0
        val steps = famine * maxOf(0, 4 - grain - agriculture) + otherMisery.getValue(player.id)
        val start = MiseryRules.shift(player.misery, -checkNotNull(player.income).reliefSpaces)
        val whole = steps.toInt()
        // Give elimination a large finite cost so fractional exposure is still comparable.
        val low = MiseryRules.shift(start, whole).value ?: 3500
        val high = MiseryRules.shift(start, whole + 1).value ?: 3500
        return low + (high - low) * (steps - whole)
    }

    private fun proceeds(player: PlayerView, item: Commodity, markets: Int): Double {
        if (markets == 0) return 0.0
        fun payout(offset: Int): Int {
            val box =
                CardRules.commodityPayoutBox(markets, AdvanceId.INDUSTRY in player.advances, offset)
            return prices.getValue(item) * box * box
        }
        val expected = sales[item.ordinal]
        val ordinary = payout(0)
        var value = expected * ordinary
        for ((index, adjustment) in view.adjustments[item].orEmpty().withIndex()) {
            value +=
                (expected - index).coerceIn(0.0, 1.0) * (payout(adjustment.payoutOffset) - ordinary)
        }
        return value
    }

    // A rival with modest cash may lead after several matching commodities settle.
    private val rivals =
        view.scores
            .filter { it.player != actor && it.total != null }
            .associate { score ->
                val player = players.getValue(score.player)
                val income = checkNotNull(player.income)
                val owned = counts.getValue(player.id)
                val cash =
                    score.advancePoints + player.cash + income.ordinary + income.interestProfit
                val markets = Commodity.entries.sumOf { proceeds(player, it, owned[it.ordinal]) }
                val expansion = if (player.id in later) 4.0 * player.poolTokens else 0.0
                player.id to
                    (cash + markets - penalty(player, owned[Commodity.GRAIN.ordinal]) + expansion)
            }
    private val high = rivals.values.maxOrNull() ?: 0.0
    private val weights = rivals.mapValues { exp((it.value - high) / 140.0) }
    private val totalWeight = weights.values.sum().coerceAtLeast(1.0)

    private fun change(player: PlayerView, goods: Set<Commodity>, delta: Int): Double {
        val income = checkNotNull(player.income)
        val ordinary = view.players.size * delta
        val interest =
            if (AdvanceId.INTEREST_PROFIT in player.advances)
                minOf(income.ordinary + ordinary, player.cash) - income.interestProfit
            else 0
        return ordinary +
            interest +
            goods.sumOf { item ->
                val current = counts.getValue(player.id)[item.ordinal]
                val next = current + delta
                if (next < 0) return@sumOf 0.0
                val food =
                    if (item == Commodity.GRAIN) penalty(player, current) - penalty(player, next)
                    else 0.0
                proceeds(player, item, next) - proceeds(player, item, current) + food
            }
    }

    private data class Offer(val command: String, val perToken: Double, val grain: Boolean)

    fun choose(obs: BotObservation, plan: BotExpansionPlanning, incumbent: String): String {
        val provinces = checkNotNull(view.catalog).provinces.associateBy { it.id }
        val quotes = view.expansionOffers.associateBy { it.destination.value }
        val board = view.board.associateBy { it.id }
        val pairs = view.cathedralPairs.filterNot { it.used }
        val attacks = pairs.filter { it.owner == actor }.map { it.opponent }
        val defenses = pairs.filter { it.opponent == actor && it.owner in players }.map { it.owner }
        val offers =
            obs.candidates.mapNotNull { option ->
                val command = option.command
                if (plan.steps[command]?.markerCost != 1 || option.tokenCost < 1)
                    return@mapNotNull null
                val quote = quotes[command.substringAfterLast(' ')] ?: return@mapNotNull null
                if (!quote.establishesMarker || quote.requiredTokens != option.tokenCost)
                    return@mapNotNull null
                if (quote.uncertain && !command.startsWith("attack ")) return@mapNotNull null
                val goods = provinces.getValue(quote.destination).commodities
                val pieces = board[quote.destination]
                val victim = pieces?.marker?.owner
                val opponents =
                    victim?.let { listOf(it) }
                        ?: pieces?.tokens.orEmpty().map { it.owner }.filter { it != actor }
                if (opponents.any { it in defenses }) return@mapNotNull null
                val automatic =
                    !quote.uncertain || opponents.isNotEmpty() && opponents.all { it in attacks }
                val chance = if (automatic) 1.0 else quote.competitionWinProbability ?: 0.5
                val gain = change(self, goods, 1)
                val harm = players[victim]?.let { -change(it, goods, -1) } ?: 0.0
                val pressure = (weights[victim] ?: 0.0) / totalWeight
                // Recompute the soft maximum so a large loss can shift the lead to another rival.
                val denied =
                    if (pressure >= 0.999) harm
                    else -140.0 * ln(1.0 - pressure * (1.0 - exp(-harm / 140.0)))
                Offer(
                    command,
                    chance * (gain + denied) / option.tokenCost,
                    Commodity.GRAIN in goods,
                )
            }
        val best = offers.maxByOrNull { it.perToken } ?: return incumbent
        val grain = counts.getValue(actor)[Commodity.GRAIN.ordinal]
        if (best.grain && penalty(self, grain) - penalty(self, grain + 1) >= 25.0)
            return best.command

        // Earlier players can quickly lose their acquisitions. Preserve the learned
        // recommendation unless few opposing tokens remain and the margin is clear.
        val remaining = later.sumOf { players[it]?.poolTokens ?: 0 }
        val original = offers.find { it.command == incumbent }?.perToken ?: 0.0
        return if (remaining < 40 && best.perToken >= 1.2 * original) best.command else incumbent
    }
}
