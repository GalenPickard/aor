package dev.aragos.aor

import dev.aragos.aor.ai.BotObservation
import dev.aragos.aor.ai.PhaseInitiativeInput
import kotlin.math.pow

/**
 * Three-player token bids. Compare prices for the same number of tokens after the incumbent has
 * chosen its market plan. Use the worker's timing projection when enough history exists.
 */
internal fun initiativePrices(
    observation: BotObservation,
    view: GameView,
    timing: PhaseInitiativeInput?,
): Map<String, String> {
    val self = view.players.single { it.id.value == observation.playerId }
    val pricing = BidValue(self, view, timing, observation.context["endgame"] ?: 0.0)
    return view.tokenPurchaseOffers
        .groupBy(TokenPurchaseOfferView::tokensReceived)
        .values
        .filter { it.size > 1 }
        .flatMap { offers ->
            val scores = offers.associateWith(pricing::value)
            // The first highest quote wins in offer order. Keep any incumbent tied with it.
            val best = scores.maxBy { it.value }
            val choice = Command.BuyTokens(best.key.amount).toText()
            scores
                .filterValues { it < best.value }
                .keys
                .map {
                    Command.BuyTokens(it.amount).toText() to choice
                }
        }
        .toMap()
}

private class BidValue(
    private val self: PlayerView,
    private val view: GameView,
    timing: PhaseInitiativeInput?,
    private val late: Double,
) {
    private val reserve =
        Math.toIntExact(
            checkNotNull(view.stabilizationCost) { "A bid needs a stabilization quote." }
        )
    private val debt =
        view.stabilizationMisery?.minus(
            checkNotNull(self.misery.value) { "An active bidder needs a numeric misery box." }
        ) ?: 1200
    private val credits =
        self.advances.map(AdvanceData::definition).groupBy(AdvanceDefinition::category).mapValues {
            (_, advances) ->
            advances.sumOf(AdvanceDefinition::credit)
        }
    private val relief =
        if (self.misery != MiseryStep.ZERO && credits.size == AdvanceCategory.entries.size) {
            PlayerEconomy.reliefStep(
                    self.misery,
                    view.reliefRatingAvailable,
                    enlightened = AdvanceId.ENLIGHTENMENT in self.advances,
                )
                .cashCost
        } else 0
    private val advance = nextPrice()
    private val boxes = OrderBoxes.forPlayers(view.players.size)
    private val early = timing?.let { it.earlyPayout + it.buyingCard + it.earlyCompetition } ?: 0.0
    private val defend = timing?.let { it.secureMarkets + it.exposedMarkerIncome } ?: 0.0
    private val forecasts = scenarios()

    /** Cheapest positive price before this turn's leader plays and advance purchases. */
    private fun nextPrice(): Int =
        AdvanceData.definitions
            .filter { item ->
                item.id !in self.advances &&
                    self.advances.containsAll(item.prerequisites) &&
                    item.category != view.effects.papalCategory
            }
            .map { item ->
                val research =
                    AdvancePurchases.institutionalResearchCredit(
                        item.id,
                        owned = AdvanceId.INSTITUTIONAL_RESEARCH in self.advances,
                    )
                item.cost - (credits[item.category] ?: 0) - research
            }
            .filter { it > 0 }
            .minOrNull() ?: 0

    /** Dollar value after paying for order, including relief and purchase thresholds. */
    fun value(offer: TokenPurchaseOfferView): Double {
        val cash = offer.cashAfter
        val stabilize = cash >= reserve
        val free = if (stabilize) cash - reserve else cash
        val price = if (stabilize) 0 else debt
        val reliefValue =
            when {
                relief == 0 || free < relief -> 0
                late > 0 && self.handCount > 0 -> 24
                else -> 8
            }
        val funded = if (advance > 0 && free >= advance) 5 else 0
        val interest =
            if (AdvanceId.INTEREST_PROFIT in self.advances) minOf(self.income?.ordinary ?: 0, free)
            else 0
        val exposure = if (AdvanceId.LAWS_OF_MATTER in self.advances) 0.0 else .08 * cash
        return orderValue(offer.amount) + free + interest - price + reliefValue + funded - exposure
    }

    /** Score both acting first and retaining the last opportunity to defend exposed markets. */
    private fun orderValue(amount: Int): Double {
        val bid = ForecastBid(view, self, amount)
        var first = 0.0
        var last = 0.0
        var earlier = 0.0
        var total = 0.0
        for (scenario in forecasts) {
            val rank = scenario.position(bid)
            if (rank == 0) first += scenario.weight
            if (rank == boxes.lastIndex) last += scenario.weight
            earlier += scenario.weight * (boxes.last() - boxes[rank])
            total += scenario.weight
        }
        return (first * (5 + 12 * early + 16 * late) +
            last * (5 + 9 * defend) +
            earlier * (1 + 4 * early + 4 * late - 3 * defend)) / total
    }

    /**
     * Each scenario keeps both rivals' revealed bids together. Late in the game give more weight to
     * an all-in race and discount old rounds with no negative bid.
     */
    private fun scenarios(): List<BidScenario> {
        val race =
            when {
                late >= 1.0 / 3 - 1e-9 -> .85
                late > 0 -> .45
                else -> 0.0
            }
        val rivals = view.players.filter { it.id != self.id }
        fun usual(rival: PlayerView) =
            minOf(if (late > 0) 13 else 25, rival.stockTokens, rival.cash)
        fun forecast(amount: (PlayerView) -> Int) = rivals.map { rival ->
            val bid =
                if (rival.misery == MiseryStep.CHAOS) 0
                else amount(rival).coerceIn(-rival.cash, rival.cash)
            ForecastBid(view, rival, bid)
        }
        return buildList {
            add(BidScenario(forecast(::usual), 2 * (1 - race)))
            add(BidScenario(forecast { -it.cash }, 2 * race))
            view.pastTokenPurchases.takeLast(4).asReversed().forEachIndexed { age, row ->
                val bids = forecast { row[it.id] ?: usual(it) }
                val weight = if (bids.any { it.amount < 0 }) 1.0 else 1 - race
                add(BidScenario(bids, weight * .55.pow(age)))
            }
        }
    }
}

private class ForecastBid(view: GameView, player: PlayerView, val amount: Int) {
    val capitalIndex = view.capitalOrder.indexOf(player.id)
    val eliminated = player.misery == MiseryStep.CHAOS
    val renaissance = AdvanceId.RENAISSANCE in player.advances
}

private class BidScenario(bids: List<ForecastBid>, val weight: Double) {
    private val rivals = bids.sortedWith(order)

    /** Estimate one Renaissance swap with the immediately preceding or following rival. */
    fun position(bid: ForecastBid): Int {
        val rank = rivals.count { order.compare(it, bid) < 0 }
        val adjacent = rivals.getOrNull(if (bid.renaissance) rank - 1 else rank) ?: return rank
        if (adjacent.eliminated || adjacent.renaissance == bid.renaissance) return rank
        return if (bid.renaissance) rank - 1 else rank + 1
    }

    private companion object {
        // In a tie, active seats precede Chaos and later capital choosers insert first.
        val order =
            compareBy<ForecastBid> { it.amount }
                .thenBy { it.eliminated }
                .thenByDescending { it.capitalIndex }
    }
}
