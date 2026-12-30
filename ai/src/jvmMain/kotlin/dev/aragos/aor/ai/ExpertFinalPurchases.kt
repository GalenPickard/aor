package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceCategory
import dev.aragos.aor.AdvanceData
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.AdvancePurchases
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.Commodity
import dev.aragos.aor.CommodityData
import dev.aragos.aor.Epoch
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.HolyIndulgence
import dev.aragos.aor.LeaderData
import dev.aragos.aor.LeaderRules
import dev.aragos.aor.MiseryRules
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerEconomy
import dev.aragos.aor.TurnCommand

/**
 * Once the ending is certain, compare advance purchases, stabilization and misery relief. Expansion
 * and compulsory Final Card Play still follow. Estimate their effects from the current board, the
 * buyer's hand and public discards. Replan after each accepted purchase.
 */
internal object ExpertFinalPurchases {
    fun choose(
        view: GameView,
        observation: BotObservation,
        publicDiscards: Set<String>,
        ordinary: String?,
    ): String? {
        if (!view.endingTriggered || ordinary?.startsWith("patronize ") == true) return ordinary
        return when (observation.decision) {
            "purchase-advances",
            "purchase-stabilization",
            "purchase-relief" ->
                observation.candidates.singleOrNull()?.command
                    ?: Plan(view, observation, publicDiscards).choose(ordinary)
            else -> ordinary
        }
    }

    private class Plan(
        private val view: GameView,
        private val obs: BotObservation,
        publicDiscards: Set<String>,
    ) {
        private val me = view.players.single { it.id.value == obs.playerId }
        private val rivals = view.players.filter { it.id != me.id && it.misery != MiseryStep.CHAOS }
        private val owners = rivals.count { AdvanceId.HOLY_INDULGENCE in it.advances }
        private val tax = maxOf(0, HolyIndulgence.TOKENS_PER_RIVAL * owners - me.poolTokens)
        private val award =
            maxOf(0, HolyIndulgence.TOKENS_PER_RIVAL * (rivals.size - owners) - me.stockTokens)
        private val held = view.hand.map { it.definition.id }.toSet()
        private val pending =
            Epoch.entries
                .take(view.currentEpoch)
                .flatMap { view.rules.cardsForEpoch(it) }
                .filterNot { it in publicDiscards }
        private val ruler =
            me.id in view.effects.enlightenedRulers || EventId.ENLIGHTENED_RULER.cardId in held

        // Other players must play their hands. Some unseen cards may be lost to Chaos, or
        // left in the deck if a player finished the advance log before it ran out.
        // When the last pile is empty and no hidden cards were lost, every unseen card is held.
        private val draws = minOf(view.deckRemaining, view.players.size + 2)
        private val unknown =
            minOf(
                1.0,
                (rivals.sumOf { it.handCount } + draws).toDouble() /
                    maxOf(1, pending.size - held.size),
            )

        private fun chance(event: EventId): Double =
            when {
                ruler && event != EventId.FAMINE && event != EventId.WAR -> 0.0
                event.cardId in held -> 1.0
                event.cardId in pending -> unknown
                else -> 0.0
            }

        private val markets =
            IntArray(Commodity.entries.size).also { counts ->
                val mine = view.board.filter { it.marker?.owner == me.id }.map { it.id }.toSet()
                for (plot in view.catalog?.provinces.orEmpty()) if (plot.id in mine) {
                    for (commodity in plot.commodities) counts[commodity.ordinal]++
                }
            }
        private val famine = chance(EventId.FAMINE)
        private val revolt = chance(EventId.REVOLUTIONARY_UPRISINGS)
        private val strife = chance(EventId.RELIGIOUS_STRIFE)
        private val mysticism = chance(EventId.MYSTICISM_ABOUNDS)
        // War and Alchemists' Gold need a target. Discount their potential damage.
        private val war = (chance(EventId.CIVIL_WAR) + chance(EventId.WAR)) * 0.5
        private val protection = chance(EventId.ALCHEMISTS_GOLD) * me.writtenCash * 0.3
        private val rebates =
            LeaderData.definitions.filter { it.id.cardId in held }.flatMap { it.discounts }

        // Industry adds one box to a quadratic payout if we own a market.
        private val industry = pending.sumOf { id ->
            val card =
                CardEffectData.forCard(id) as? CardEffectSpec.CommodityChoices ?: return@sumOf 0.0
            val gain =
                card.choices
                    .sumOf {
                        val count = markets[it.ordinal]
                        if (count == 0) 0
                        else (2 * count + 1) * CommodityData.definitions[it.ordinal].baseValue
                    }
                    .toDouble() / card.choices.size
            gain * if (id in held) 1.0 else unknown
        }

        /** Extra payouts and avoided losses during Final Card Play. */
        private fun bonus(owned: Set<AdvanceId>): Double {
            val print =
                if (AdvanceId.PRINTED_WORD in owned)
                    rebates
                        .filter { it.advance in owned }
                        .sumOf {
                            it.amountFor(view.effects.crusadesPlayed, view.voids.crusades)
                        }
                else 0
            val defense = if (AdvanceId.LAWS_OF_MATTER in owned) protection else 0.0
            val payouts = if (AdvanceId.INDUSTRY in owned) industry else 0.0
            return print + defense + payouts
        }

        private inner class Account(val owned: Set<AdvanceId>) {
            private val middle = AdvanceId.MIDDLE_CLASS in owned
            private val income =
                (me.income?.baseIncome ?: 0) + PlayerEconomy.middleClassIncomeBonus(middle)
            private val counts =
                IntArray(AdvanceCategory.entries.size).also { categories ->
                    for (id in owned) categories[AdvanceData.definition(id).category.ordinal]++
                }
            private val tiers = counts.min()
            private val abilities = bonus(owned)
            private val agriculture = if (AdvanceId.IMPROVED_AGRICULTURE in owned) 1 else 0
            private val events =
                maxOf(0, 4 - markets[Commodity.GRAIN.ordinal] - agriculture) * famine +
                    (4 - counts[AdvanceCategory.SCIENCE.ordinal]) * mysticism +
                    counts[AdvanceCategory.RELIGION.ordinal] * strife +
                    counts[AdvanceCategory.COMMERCE.ordinal] * revolt +
                    war

            /** Interpolate printed costs and add a safety margin near Chaos. */
            private fun loss(step: MiseryStep): Double {
                val expected = step.ordinal + events
                val index = minOf(expected.toInt(), MiseryStep.CHAOS.ordinal - 2)
                val low = checkNotNull(MiseryStep.entries[index].value)
                val high = checkNotNull(MiseryStep.entries[index + 1].value)
                val risk = 135 * maxOf(0.0, expected - (MiseryStep.CHAOS.ordinal - 2.5))
                return low + (expected - index) * (high - low) + risk
            }

            fun value(cash: Int, misery: MiseryStep): Double {
                val net = if (AdvanceId.HOLY_INDULGENCE in owned) cash + award else cash - tax
                val taxed = if (net < 0) MiseryRules.payDebt(misery, -net.toLong()) else misery
                val step = if (AdvanceId.NEW_WORLD in owned) MiseryRules.shift(taxed, -1) else taxed
                if (step == MiseryStep.CHAOS) return Double.NEGATIVE_INFINITY
                val treasury = maxOf(0, net)
                val interest =
                    if (AdvanceId.INTEREST_PROFIT in owned) minOf(treasury, income) else 0
                return treasury.toDouble() + income + interest - loss(step) + abilities
            }

            fun settle(cash: Int, misery: MiseryStep, rating: Int): Pair<String, Double> {
                fun recover(money: Int, from: MiseryStep): Double {
                    if (from == MiseryStep.CHAOS) return Double.NEGATIVE_INFINITY
                    var left = money
                    var credit = rating
                    var step = from
                    var best = value(left, step)
                    repeat(minOf(tiers, from.ordinal)) {
                        val next =
                            PlayerEconomy.reliefStep(step, credit, AdvanceId.ENLIGHTENMENT in owned)
                        left -= next.cashCost
                        if (left < 0) return best
                        step = next.to
                        credit -= next.ratingSpent
                        best = maxOf(best, value(left, step))
                    }
                    return best
                }
                val cost = PlayerEconomy.stabilizationCost(me.handCount, middle)
                val pay =
                    if (cash >= cost) recover(cash - cost.toInt(), misery)
                    else Double.NEGATIVE_INFINITY
                val debt = recover(cash, MiseryRules.payDebt(misery, cost))
                return if (pay >= debt) "stabilize cash" to pay else "stabilize misery" to debt
            }
        }

        fun choose(ordinary: String?): String? {
            val menu = obs.candidates.map { it.command }.toSet()
            val here = Account(me.advances)
            if (obs.decision == "purchase-relief") {
                val scores = linkedMapOf("pass" to here.value(me.cash, me.misery))
                for (offer in view.reliefOffers) if (offer.affordable) {
                    val cmd = TurnCommand.RelieveMisery(offer.spaces).toText()
                    scores[cmd] =
                        here.value(offer.cashAfter, MiseryRules.shift(me.misery, -offer.spaces))
                }
                return scores.filterKeys { it in menu }.maxByOrNull { it.value }?.key ?: ordinary
            }
            val payment = here.settle(me.cash, me.misery, view.reliefRatingAvailable)
            if (obs.decision == "purchase-stabilization")
                return payment.first.takeIf { it in menu } ?: ordinary
            return advances(ordinary, payment.second, menu)
        }

        private data class Path(
            val owned: Set<AdvanceId>,
            val cash: Int,
            val misery: MiseryStep,
            val rating: Int,
            val points: Int,
            val first: String,
            val score: Double,
        )

        /** Try every legal first purchase. Search up to five deep, keeping eight distinct sets. */
        private fun advances(ordinary: String?, stop: Double, menu: Set<String>): String? {
            val quotes = view.advanceOffers.mapNotNull { it.priceBreakdown }
            val start =
                Path(me.advances, me.cash, me.misery, view.reliefRatingAvailable, 0, "pass", stop)
            var frontier = listOf(start)
            var best = start
            repeat(5) { depth ->
                val next = mutableMapOf<Set<AdvanceId>, Path>()
                for (path in frontier) {
                    val research =
                        AdvanceId.INSTITUTIONAL_RESEARCH in path.owned &&
                            AdvanceId.INSTITUTIONAL_RESEARCH !in me.advances
                    val records =
                        LeaderRules.writtenRecordBonus(path.owned) -
                            LeaderRules.writtenRecordBonus(me.advances)
                    for (quote in quotes) {
                        val def = AdvanceData.definition(quote.advance)
                        if (
                            def.id in path.owned ||
                                def.category == view.effects.papalCategory ||
                                !path.owned.containsAll(def.prerequisites)
                        )
                            continue
                        val first =
                            if (depth == 0) TurnCommand.BuyAdvance(def.letter).toText()
                            else path.first
                        if (first !in menu) continue
                        // Category credits are frozen. Research and Written Record apply
                        // immediately.
                        val credit = AdvancePurchases.institutionalResearchCredit(def.id, research)
                        val left =
                            path.cash -
                                maxOf(0, quote.price - credit - records * quote.leaders.size)
                        val step = MiseryRules.shift(path.misery, def.purchaseMisery)
                        if (left < 0 || step == MiseryStep.CHAOS) continue
                        val owned = path.owned + def.id
                        val rating = path.rating + def.miseryRelief
                        val points = path.points + def.cost
                        val score = Account(owned).settle(left, step, rating).second + points
                        val option = Path(owned, left, step, rating, points, first, score)
                        val other = next[owned]
                        if (
                            other == null ||
                                score > other.score ||
                                score == other.score && first == ordinary
                        ) {
                            next[owned] = option
                        }
                        if (score > best.score || score == best.score && first == ordinary)
                            best = option
                    }
                }
                frontier =
                    next.values
                        .sortedByDescending { it.score }
                        .take(if (depth == 0) quotes.size else 8)
            }
            return best.first.takeIf { it in menu } ?: ordinary
        }
    }
}
