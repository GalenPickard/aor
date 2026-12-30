package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceCategory
import dev.aragos.aor.AdvanceData
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.AdvancePurchases
import dev.aragos.aor.CardCommand
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardLeaderRole
import dev.aragos.aor.Commodity
import dev.aragos.aor.CommodityData
import dev.aragos.aor.Epoch
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.HolyIndulgence
import dev.aragos.aor.LeaderData
import dev.aragos.aor.LeaderId
import dev.aragos.aor.LeaderRules
import dev.aragos.aor.MiseryRules
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerEconomy
import dev.aragos.aor.PlayerId
import dev.aragos.aor.TurnCommand
import java.util.EnumSet

/**
 * Near the end of the game, compare advance purchases, stabilization and misery relief. Expansion
 * and compulsory Final Card Play still follow. Estimate their effects from the current board, the
 * buyer's hand and public discards. Replan after each accepted purchase.
 */
internal object ExpertFinalPurchases {
    private val definitions = AdvanceId.entries.map(AdvanceData::definition)

    fun choose(
        view: GameView,
        observation: BotObservation,
        publicDiscards: Set<String>,
        ordinary: String?,
        anticipateEnding: Boolean = false,
        anticipateEvents: Boolean = false,
    ): String? {
        val planClaims = anticipateEnding && view.endingTriggered && view.effects.leaders.size >= 2
        if (
            ordinary?.startsWith("patronize ") == true &&
                (!planClaims || view.patronageOffers.any { it.command == ordinary && it.cost == 0 })
        )
            return ordinary
        if (!view.endingTriggered) {
            if (
                !anticipateEnding ||
                    !observation.decision.startsWith("purchase-") ||
                    observation.candidates.size < 2
            )
                return ordinary
            if (!likelyLastRound(view)) {
                if (
                    observation.decision != "purchase-advances" ||
                        !facesChaos(view, observation, ordinary, publicDiscards, anticipateEvents)
                )
                    return ordinary
                // Before Final Card Play, hands need not be emptied and Ruler expires.
                val forecast =
                    view.copy(
                        hand = emptyList(),
                        effects = view.effects.copy(enlightenedRulers = emptySet()),
                    )
                return Plan(forecast, observation, publicDiscards)
                    .choose(ordinary, planClaims = false)
            }
        }

        return when (observation.decision) {
            "purchase-advances",
            "purchase-stabilization",
            "purchase-relief" ->
                observation.candidates.singleOrNull()?.command
                    ?: Plan(view, observation, publicDiscards).choose(ordinary, planClaims)
            else -> ordinary
        }
    }

    /**
     * Stabilization can eliminate the buyer before tier or New World relief. Optionally plan for
     * one unresolved event after all affordable relief and a possible loss in an ongoing War.
     */
    private fun facesChaos(
        view: GameView,
        observation: BotObservation,
        ordinary: String?,
        publicDiscards: Set<String>,
        anticipateEvents: Boolean,
    ): Boolean {
        val me = view.players.single { it.id.value == observation.playerId }
        val buy =
            when {
                ordinary == "pass" -> null
                ordinary?.startsWith("buy-advance ") == true ->
                    view.advanceOffers
                        .firstOrNull { it.advance.letter == ordinary.last() }
                        ?.priceBreakdown ?: return false
                else -> return false
            }
        var step = buy?.miseryAfter ?: me.misery
        val middle = AdvanceId.MIDDLE_CLASS in me.advances || buy?.advance == AdvanceId.MIDDLE_CLASS
        val bill = PlayerEconomy.stabilizationCost(me.handCount, middle)
        var cash = me.cash - (buy?.price ?: 0)
        if (cash >= bill) cash -= bill.toInt() else step = MiseryRules.payDebt(step, bill)
        if (step == MiseryStep.CHAOS) return true
        if (!anticipateEvents) return false

        val fighting = view.activeWar?.let { me.id == it.initiator || me.id == it.opponent } == true
        val limit = MiseryStep.CHAOS.ordinal - if (fighting) 2 else 0
        // With all five Commerce advances, Uprisings has the largest single effect.
        if (step.ordinal + 5 < limit) return false

        val owned = if (buy == null) me.advances else me.advances + buy.advance
        val counts = categoryCounts(owned)
        var credit =
            view.reliefRatingAvailable +
                (buy?.let { definitions[it.advance.ordinal].miseryRelief } ?: 0)
        for (tier in 0 until counts.min()) {
            val next = PlayerEconomy.reliefStep(step, credit, AdvanceId.ENLIGHTENMENT in owned)
            if (next.cashCost > cash) break
            cash -= next.cashCost
            credit -= next.ratingSpent
            step = next.to
        }
        if (AdvanceId.NEW_WORLD in owned) step = MiseryRules.shift(step, -1)
        val margin = limit - step.ordinal
        if (margin <= 0) return true

        fun threatens(card: EventId, spaces: Int): Boolean =
            spaces >= margin &&
                card.cardId !in publicDiscards &&
                Epoch.entries.any {
                    it.ordinal < view.currentEpoch && card.cardId in view.rules.cardsForEpoch(it)
                }

        // Check the board only when grain could decide whether Famine reaches Chaos.
        return threatens(EventId.MYSTICISM_ABOUNDS, 4 - counts[AdvanceCategory.SCIENCE.ordinal]) ||
            threatens(EventId.REVOLUTIONARY_UPRISINGS, counts[AdvanceCategory.COMMERCE.ordinal]) ||
            threatens(EventId.RELIGIOUS_STRIFE, counts[AdvanceCategory.RELIGION.ordinal]) ||
            threatens(EventId.WAR, 2) ||
            threatens(EventId.CIVIL_WAR, 1) ||
            (threatens(EventId.FAMINE, 4) &&
                grainShortfall(owned, marketCounts(view, me.id)[Commodity.GRAIN.ordinal]) >= margin)
    }

    private fun categoryCounts(owned: Set<AdvanceId>) =
        IntArray(AdvanceCategory.entries.size).also { counts ->
            for (id in owned) counts[definitions[id.ordinal].category.ordinal]++
        }

    private fun marketCounts(view: GameView, player: PlayerId) =
        IntArray(Commodity.entries.size).also { counts ->
            val mine = view.board.filter { it.marker?.owner == player }.map { it.id }.toSet()
            for (plot in view.catalog?.provinces.orEmpty()) if (plot.id in mine) {
                for (commodity in plot.commodities) counts[commodity.ordinal]++
            }
        }

    private fun grainShortfall(owned: Set<AdvanceId>, grain: Int) =
        maxOf(0, 4 - grain - if (AdvanceId.IMPROVED_AGRICULTURE in owned) 1 else 0)

    /** Approximate one round of draws when the final deck or an advance track is nearly spent. */
    internal fun likelyLastRound(view: GameView): Boolean {
        val active = view.players.filter { it.misery != MiseryStep.CHAOS }
        if (active.any { it.advances.size >= 24 }) return true
        if (view.currentEpoch < 3) return false
        val extra = active.count { AdvanceId.URBAN_ASCENDANCY in it.advances }
        val draws = active.size + 1 + 0.67 * extra
        return view.deckRemaining <= 1.15 * draws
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

        private val markets = marketCounts(view, me.id)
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
            private val counts = categoryCounts(owned)
            private val tiers = counts.min()
            private val abilities = bonus(owned)
            private val events =
                grainShortfall(owned, markets[Commodity.GRAIN.ordinal]) * famine +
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

        fun choose(ordinary: String?, planClaims: Boolean): String? {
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
            // Retain the original purchase order for ties. Claims can change both the
            // optimum and which paths survive the beam, so prefer the old plan when equal.
            val preferred =
                if (ordinary?.startsWith("patronize ") == true) ordinary
                else advances(ordinary, payment.second, menu, emptyMap())
            if (!planClaims) return preferred
            val credits = claimCredits(menu) ?: return preferred
            return advances(preferred, payment.second, menu, credits)
        }

        private data class Path(
            val owned: Set<AdvanceId>,
            val cash: Int,
            val misery: MiseryStep,
            val rating: Int,
            val points: Int,
            val first: String,
            val score: Double,
            val claimed: Set<LeaderId> = emptySet(),
        )

        private data class Claim(val id: LeaderId, val amount: Int, val fee: Int)

        private fun claimCredits(menu: Set<String>): Map<AdvanceId, List<Claim>>? {
            // A newly acquired Patronage works immediately. An exposed leader's one claim
            // pays the owner once and authorizes every credit for the rest of Purchase.
            val unclaimed =
                view.effects.leaders.filter {
                    it.role == CardLeaderRole.EXPOSED &&
                        it.owner != me.id &&
                        me.id !in it.patronageClaimants
                }
            if (unclaimed.isEmpty()) return null
            return unclaimed
                .filter {
                    AdvanceId.PATRONAGE !in me.advances ||
                        CardCommand.PatronizeLeader(it.leader).toText() in menu
                }
                .flatMap { played ->
                    LeaderData.definition(played.leader).discounts.map { credit ->
                        val amount =
                            credit.amountFor(view.effects.crusadesPlayed, played.mongolEnhanced)
                        credit.advance to Claim(played.leader, amount, played.protectionCash)
                    }
                }
                .groupBy({ it.first }, { it.second })
        }

        /** Try every legal first purchase. Search up to five deep, keeping eight distinct sets. */
        private fun advances(
            ordinary: String?,
            stop: Double,
            menu: Set<String>,
            credits: Map<AdvanceId, List<Claim>>,
        ): String? {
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
                    val written = LeaderRules.writtenRecordBonus(path.owned)
                    val records = written - LeaderRules.writtenRecordBonus(me.advances)
                    for (quote in quotes) {
                        val def = definitions[quote.advance.ordinal]
                        if (
                            def.id in path.owned ||
                                def.category == view.effects.papalCategory ||
                                !path.owned.containsAll(def.prerequisites)
                        )
                            continue
                        val step = MiseryRules.shift(path.misery, def.purchaseMisery)
                        if (step == MiseryStep.CHAOS) continue
                        // Category credits are frozen. Research and Written Record apply now.
                        val credit = AdvancePurchases.institutionalResearchCredit(def.id, research)
                        val base = maxOf(0, quote.price - credit - records * quote.leaders.size)
                        val possible =
                            if (AdvanceId.PATRONAGE in path.owned && base > 0)
                                credits[def.id].orEmpty()
                            else emptyList()
                        // Each advance appears on at most three leaders. Bundle claims with
                        // their first use so they do not consume a level of purchase depth.
                        variants@ for (mask in 0 until (1 shl possible.size)) {
                            var first =
                                if (depth == 0) TurnCommand.BuyAdvance(def.letter).toText()
                                else path.first
                            var authorized = path.claimed
                            var fees = 0
                            var price = base
                            for (i in possible.indices) {
                                val claim = possible[i]
                                if (mask and (1 shl i) != 0) {
                                    if (claim.id in authorized || claim.fee > path.cash - fees)
                                        continue@variants
                                    authorized = authorized + claim.id
                                    fees += claim.fee
                                    if (depth == 0)
                                        first = CardCommand.PatronizeLeader(claim.id).toText()
                                }
                                if (claim.id in authorized) price -= claim.amount + written
                            }
                            if (first !in menu) continue
                            val left = path.cash - fees - maxOf(0, price)
                            if (left < 0) continue
                            val owned = EnumSet.of(def.id).apply { addAll(path.owned) }
                            val rating = path.rating + def.miseryRelief
                            // A protection payment also raises one opponent's score.
                            val points = path.points + def.cost - fees / maxOf(1, rivals.size)
                            val score = Account(owned).settle(left, step, rating).second + points
                            val option =
                                Path(owned, left, step, rating, points, first, score, authorized)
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
