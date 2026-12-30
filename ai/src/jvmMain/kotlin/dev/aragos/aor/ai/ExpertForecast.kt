package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceId
import dev.aragos.aor.GameView
import dev.aragos.aor.MapRule
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerView
import dev.aragos.aor.ShippingFleet
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Distribution of a rival's sealed token purchase, learned from bids revealed in simulations.
 * Buckets are all negative prices, 0 through 36, and all larger prices. The last 24 outputs add
 * weight to prices determined by the public position, such as last turn's low bid minus one.
 */
internal object ExpertForecast {
    private const val INPUTS = 112
    private const val PRICES = 39
    private const val REFERENCES = 24
    private val checkpoint =
        ExpertCheckpoint(
            "forecast",
            "4ae4cc52d4372ead1132981c347d47468f02ac5a2f6b3dd8256604b20bde9110",
            "267fb386b05595492ef94096325285625e5bf85156f52d4dcaa03c851ffbaea7",
            INPUTS,
            96,
            PRICES + REFERENCES,
        )

    fun prices(view: GameView, bidder: PlayerView, version: String = EXPERT_VERSION): FloatArray {
        val frame = PublicPosition(view, bidder)
        val scores = checkpoint[version].evaluate(frame.project())
        val logits = scores.copyOf(PRICES)
        for ((i, index) in frame.references.withIndex()) {
            if (index >= 0) logits[index] += scores[PRICES + i]
        }
        for (i in logits.indices) if (abs(i - 1) > bidder.cash) logits[i] = -10000f
        val maximum = logits.max()
        val probabilities = FloatArray(PRICES) { exp(logits[it] - maximum) }
        val total = probabilities.sum()
        for (i in probabilities.indices) probabilities[i] /= total
        return probabilities
    }

    /** The bidder is a public player summary. Never consult any hand or current commitment. */
    private class PublicPosition(private val view: GameView, private val bidder: PlayerView) {
        val references = IntArray(REFERENCES) { -1 }
        private val others =
            view.players.filter { it.id != bidder.id && it.misery != MiseryStep.CHAOS }
        private val n = view.players.size
        private val divisor = others.size.coerceAtLeast(1)
        private val turn = view.turnNumber ?: 1
        private val cap = minOf(bidder.stockTokens, bidder.cash)

        private fun reference(slot: Int, price: Int) {
            if (price in 0..36 && price <= bidder.cash) references[slot] = price + 1
        }

        fun project(): FloatArray {
            val x = FloatArray(INPUTS)
            x[n - 3] = 1f
            x[4] = indicator(view.rules.map == MapRule.EUROPEAN)
            x[4 + view.currentEpoch] = 1f
            x[8] = view.deckRemaining / (n * 7f)
            x[9] = turn * 0.10f
            if (turn <= 3) x[9 + turn] = 1f
            x[13] = indicator(view.rules.deckModification)
            x[14] = indicator(view.rules.drawThreeKeepTwo)
            x[15] = indicator(view.rules.immediateMasterArtDiscard)
            val city = capitalSlot(bidder.capital)
            if (city >= 0) x[16 + city] = 1f
            x[22] = (view.revealedBids[bidder.id] ?: 0) / 16f
            x[23] = view.capitalOrder.indexOf(bidder.id) / (n - 1f)
            x[24] = bidder.cash.coerceAtMost(88) / 32f
            x[25] = bidder.cash.coerceAtMost(480) / 160f
            x[26] = (bidder.income?.ordinary ?: 0) / 70f
            x[27] = bidder.stockTokens / 32f
            x[28] = bidder.boardMarkers / 20f
            x[29] = bidder.handCount * 0.2f
            x[30] = bidder.misery.ordinal / 20f
            x[31] = cap / 32f
            val transfer =
                if (AdvanceId.HOLY_INDULGENCE in bidder.advances) {
                    2 * others.count { AdvanceId.HOLY_INDULGENCE !in it.advances }
                } else -2 * others.count { AdvanceId.HOLY_INDULGENCE in it.advances }
            x[32] = transfer / 10f
            x[33] = bidder.ships.level / 8f
            x[34] = indicator(bidder.ships.fleet == ShippingFleet.OCEAN)
            x[35] = bidder.overseasSlots * 0.25f
            x[36] = (view.orderBoxes[bidder.id] ?: 0) / 6f
            x[37] = bidder.advances.size * 0.04f
            x[38] = (others.maxOfOrNull { it.advances.size } ?: 0) * 0.04f
            x[39] = others.size / 5f
            for (advance in bidder.advances) x[40 + advance.ordinal] = 1f
            val score = view.scores.find { it.player == bidder.id }?.total ?: -1200
            val totals = view.scores.filter { it.player != bidder.id }.mapNotNull { it.total }
            x[66] = (score - (totals.maxOrNull() ?: score)) / (60f * turn)
            x[67] = totals.count { it < score } / divisor.toFloat()
            x[68] = (bidder.boardMarkers - (others.maxOfOrNull { it.boardMarkers } ?: 0)) / 12f
            x[69] = view.board.count { it.marker != null } / 70f
            x[70] = others.sumOf { it.cash.coerceAtMost(96) } / (divisor * 48f)
            x[71] = others.sumOf { it.stockTokens } / (divisor * 32f)
            x[72] = others.count { AdvanceId.HOLY_INDULGENCE in it.advances } / divisor.toFloat()
            x[73] = others.count { AdvanceId.CATHEDRAL in it.advances } / divisor.toFloat()
            x[74] = others.count { AdvanceId.INDUSTRY in it.advances } / divisor.toFloat()
            x[75] = others.count { AdvanceId.RENAISSANCE in it.advances } / divisor.toFloat()
            reference(0, cap)
            reference(1, cap - 1)
            reference(2, minOf(cap, bidder.stockTokens - transfer))
            reference(3, bidder.cash - 10)
            reference(4, bidder.cash - 20)
            reference(5, bidder.cash - 30)
            history(x)
            for (i in x.indices) x[i] = (x[i] * 32).roundToInt().coerceIn(-127, 127) / 32f
            return x
        }

        /** Three previous reveals explain whether this player tends to match or undercut. */
        private fun history(x: FloatArray) {
            val turns = view.pastTokenPurchases.takeLast(3).asReversed()
            for ((age, prices) in turns.withIndex()) {
                val price = prices[bidder.id] ?: continue
                val competition = others.mapNotNull { prices[it.id] }.sorted()
                val low = competition.firstOrNull() ?: price
                val middle = competition.getOrNull(competition.size / 2) ?: price
                val high = competition.lastOrNull() ?: price
                val i = 76 + 12 * age
                x[i] = price / 32f
                x[i + 1] = low / 32f
                x[i + 2] = middle / 32f
                x[i + 3] = high / 32f
                x[i + 4] = competition.count { it > price } / divisor.toFloat()
                x[i + 5] = competition.count { it == price } / divisor.toFloat()
                x[i + 6] = indicator(price == cap)
                x[i + 7] = indicator(competition.any { it == price + 1 })
                val previous = turns.getOrNull(age + 1)
                if (previous != null) {
                    val delta = price - (previous[bidder.id] ?: price)
                    x[i + 8] = indicator(delta == 0)
                    x[i + 9] = delta / 8f
                    x[i + 10] = indicator(others.any { previous[it.id] == price + 1 })
                    x[i + 11] = indicator(delta > 0)
                }
                when (age) {
                    0 -> {
                        for (j in -2..2) reference(8 + j, price + j)
                        reference(11, low - 1)
                        reference(12, middle - 1)
                        reference(13, high - 1)
                        reference(14, low)
                        reference(15, middle)
                        reference(16, high)
                        reference(
                            17,
                            competition.firstOrNull { it in price - 3..price + 1 }?.minus(1) ?: -1,
                        )
                        if (previous != null)
                            reference(18, price + price - (previous[bidder.id] ?: price))
                    }
                    1 -> {
                        reference(19, price)
                        reference(20, low - 1)
                    }
                    2 -> reference(21, price)
                }
            }
            val caps = others.map { minOf(it.cash, it.stockTokens) }.sorted()
            reference(22, caps.firstOrNull()?.minus(1) ?: -1)
            reference(23, caps.getOrNull(divisor / 2)?.minus(1) ?: -1)
        }
    }
}
