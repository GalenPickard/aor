package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceData
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardChoiceView
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardOfferView
import dev.aragos.aor.CardRules
import dev.aragos.aor.Commodity
import dev.aragos.aor.CommodityAdjustment
import dev.aragos.aor.CommodityData
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.LeaderRules
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerId
import dev.aragos.aor.PlayerView
import dev.aragos.aor.ProvinceId
import dev.aragos.aor.Stage
import kotlin.math.exp

/** Suggest a command after any binding card promise has been honored. */
internal object ExpertCards {
    fun choose(view: GameView, observation: BotObservation): String? =
        when (observation.decision) {
            "buy-card",
            "play-cards",
            "cancel-adjustment",
            "immediate-master-art-discard",
            "offer-card",
            "war-surrender",
            "prepare-war" ->
                observation.candidates.singleOrNull()?.command
                    ?: CardPlan(view, observation).choose()
            else -> null
        }
}

/** All ownership, payouts and possible future discounts come from the acting seat's view. */
internal class CardPlan(
    private val view: GameView,
    private val obs: BotObservation,
) {
    private companion object {
        val prices = CommodityData.definitions.associate { it.id to it.baseValue }
        val militaryCards =
            setOf(EventId.ARMOR, EventId.STIRRUPS, EventId.LONG_BOW, EventId.GUNPOWDER)
                .map { it.cardId }
                .toSet()
    }

    private val actor = PlayerId(obs.playerId)
    private val players = view.players.associateBy { it.id }
    private val self = players.getValue(actor)
    private val finalPlay = view.stage == Stage.FINAL_CARD_PLAY
    private val industry = AdvanceId.INDUSTRY in self.advances
    private val catalog =
        checkNotNull(view.catalog) { "Card planning needs the seat's public catalog." }
    private val marker by
        lazy(LazyThreadSafetyMode.NONE) { view.board.associate { it.id to it.marker?.owner } }
    private val provinces by
        lazy(LazyThreadSafetyMode.NONE) { catalog.provinces.associateBy { it.id } }
    private val marketCounts by
        lazy(LazyThreadSafetyMode.NONE) {
            val counts = hashMapOf<PlayerId, IntArray>()
            for ((id, owner) in marker) {
                if (owner == null) continue
                val owned = counts.getOrPut(owner) { IntArray(Commodity.entries.size) }
                for (item in provinces.getValue(id).commodities) owned[item.ordinal]++
            }
            counts
        }
    private val goods by
        lazy(LazyThreadSafetyMode.NONE) {
            view.hand
                .flatMap { item ->
                    (CardEffectData.forCard(item.definition.id) as? CardEffectSpec.CommodityChoices)
                        ?.choices
                        .orEmpty()
                }
                .toSet()
        }
    // Estimated remaining ordinary income rounds.
    private val horizon =
        when {
            finalPlay -> 0.0
            view.endingTriggered -> 1.0
            view.currentEpoch == 3 -> 1.0 + view.deckRemaining.toDouble() / (2 * view.players.size)
            view.currentEpoch == 2 -> 4.0
            else -> 6.0
        }
    // Approximate the marginal cost of retaining one card through stabilization.
    private val handCost =
        if (finalPlay) 0.0
        else self.handCount * if (AdvanceId.MIDDLE_CLASS in self.advances) 0.5 else 1.0

    // Estimate which rival is likely to set the score needed to win. Ordinary
    // income is also a proxy for the size of a rival's commodity portfolio.
    private val rivals by
        lazy(LazyThreadSafetyMode.NONE) {
            view.scores
                .filter { it.player != actor && it.total != null }
                .associate { score ->
                    val p = players.getValue(score.player)
                    val engine =
                        when {
                            AdvanceId.INDUSTRY in p.advances -> 180.0
                            AdvanceId.INTEREST_PROFIT in p.advances -> 80.0
                            else -> 0.0
                        }
                    val outlook =
                        if (finalPlay) 0.0
                        else
                            (4.0 + 1.5 * horizon) * checkNotNull(p.income).ordinary +
                                engine +
                                14.0 * p.handCount +
                                0.5 * horizon * p.poolTokens
                    p.id to (checkNotNull(score.total) + outlook)
                }
        }
    private val weights by
        lazy(LazyThreadSafetyMode.NONE) {
            val high = rivals.values.maxOrNull() ?: 0.0
            val scale = if (finalPlay) 70.0 else 150.0 + 25.0 * horizon
            val relative = rivals.mapValues { (_, score) -> exp((score - high) / scale) }
            val total = relative.values.sum()
            relative.mapValues { (_, weight) -> weight / total }
        }

    /** A rival whose forecast score is high receives greater weight. */
    private fun lossWeight(player: PlayerId?): Double =
        if (player == actor) -1.0 else weights[player] ?: 0.0

    // Passing costs zero. If a play is mandatory, select the least harmful
    // legal command even if every score is negative.
    fun choose(): String {
        val menu = obs.candidates
        if (obs.decision == "buy-card" && menu.any { it.command == "buy-card" }) {
            return "buy-card"
        }
        val best = menu.maxBy { option ->
            val cmd = option.command
            when {
                cmd == "pass" -> 0.0
                cmd.startsWith("play ") -> play(option)
                cmd.startsWith("discard-card ") || cmd.startsWith("offer-card ") ->
                    discard(cmd.substringAfter(' '))
                cmd.startsWith("cede-war ") ->
                    -cmd.substringAfter(' ').split(' ').sumOf {
                        provinceValue(ProvinceId(it), actor)
                    }
                cmd.startsWith("cancel-adjustment ") -> cancel(cmd)
                else -> -1.0
            }
        }
        return best.command
    }

    fun play(option: BotCandidate): Double {
        val ref = option.group.removePrefix("card.")
        val definition = view.hand.single { it.reference == ref }.definition
        val spec = CardEffectData.forCard(definition.id)
        val offer = view.cardOffers.single { it.reference == ref }
        val choice = offer.choices.find { it.command == option.command }
        return when (spec) {
            is CardEffectSpec.CommodityChoices -> {
                val item = choice?.value?.let(Commodity::valueOf) ?: spec.choices.first()
                sale(item, option)
            }
            is CardEffectSpec.Leader -> leader(offer, option.cashCost)
            is CardEffectSpec.Event -> event(spec.event, choice, option)
        }
    }

    // Compare selling now with acquiring another market or Industry. Use the
    // peaceful expansion forecast, capping its potential since rivals can compete.
    private fun sale(item: Commodity, option: BotCandidate): Double {
        val quote = view.commodityPayouts.single { it.commodity == item }
        val owners = quote.owners
        val own = owners.find { it.player == actor }
        val cash = own?.payout ?: 0
        if (finalPlay) {
            // A large payout can change who leads. Recompute the score to beat.
            val before = rivals.values.maxOrNull() ?: return cash.toDouble()
            val after = rivals.maxOf { (player, score) ->
                score + (owners.firstOrNull { it.player == player }?.payout ?: 0)
            }
            return cash + before - after
        }
        val payoff = -owners.sumOf { lossWeight(it.player) * it.payout }
        val base = prices.getValue(item)
        val markets = own?.marketCount ?: 0
        val oneMore =
            ordinaryPayout(item, actor, markets + 1) - ordinaryPayout(item, actor, markets)
        val growth = -(option.features[BotEconomicFeature.REACHABLE_RETENTION.key] ?: 0.0)
        val scarce = quote.adjustments.firstOrNull() == CommodityAdjustment.SHORTAGE
        val reserve =
            when {
                view.endingTriggered && self.poolTokens == 0 -> 0.0
                markets <= 1 && view.currentEpoch == 1 -> 1.8 * base
                !industry && AdvanceId.INTEREST_PROFIT in self.advances -> oneMore * 0.8
                markets <= 1 && !scarce -> 0.9 * base
                else -> 0.0
            }
        val gain = growth.coerceAtMost(oneMore * 2.5)
        val hold = maxOf(reserve, gain)
        val value = payoff + handCost + 0.10 * cash - hold
        return if (value > 0) 150.0 + value else value
    }

    // Use immediate rebates and affordable discounts. An unspent credit can be
    // much more valuable later, especially with Printed Word.
    private fun leader(offer: CardOfferView, protection: Int): Double {
        // Cap the amount at risk if no other player claims the credit.
        if (protection > 10) return Double.NEGATIVE_INFINITY
        val rebate = offer.leaderDiscounts.sumOf { it.rebate }
        if (finalPlay) return 200.0 + rebate - protection
        var current = rebate.toDouble()
        var later = 0.0
        val budget = self.cash + rebate - protection
        for (discount in offer.leaderDiscounts) {
            later += discount.conditionalAmount
            val quote = view.advanceOffers.find { it.advance == discount.advance } ?: continue
            if (AdvanceData.definition(quote.advance).category == view.effects.papalCategory)
                continue
            val cost = quote.price ?: continue
            val saving = minOf(cost, discount.effectiveDiscount)
            val needed = AdvanceData.definition(quote.advance).prerequisites - self.advances
            val chain = needed.sumOf { required ->
                view.advanceOffers.find { it.advance == required }?.price ?: 1000
            }
            if (cost - saving + chain <= budget) current += saving
        }
        val future = if (view.endingTriggered) 0.0 else 0.40 * later
        return current + handCost - future + patronage(offer, protection)
    }

    // A protected leader costs us its fee up front. Each rival who claims
    // the credit through Patronage pays that same fee to us.
    private fun patronage(offer: CardOfferView, fee: Int): Double {
        if (fee == 0) return 0.0
        val benefits =
            rivals.keys.sumOf { id ->
                val player = players.getValue(id)
                if (player.cash < fee || AdvanceId.PATRONAGE !in player.advances) return@sumOf 0.0
                val bonus = LeaderRules.writtenRecordBonus(player.advances)
                val worthwhile =
                    offer.leaderDiscounts.any { discount ->
                        discount.advance !in player.advances &&
                            discount.conditionalAmount + bonus >= 2 * fee
                    }
                // Allow for claims that never materialize. In either case the
                // opponent also loses access to a free discount.
                if (worthwhile) 0.72 + lossWeight(id) else 0.0
            }
        return fee * (benefits - 1.0)
    }

    // Priority bonuses play protection and military cards before dependent events,
    // and reshape markets before cashing in commodities or leaders.
    private fun event(id: EventId, choice: CardChoiceView?, option: BotCandidate): Double {
        if (choice?.noEffect == true) return if (finalPlay) 1.0 else -1.0
        if (choice?.miseryChanges.orEmpty().any { it.player == actor && it.toValue == null })
            return Double.NEGATIVE_INFINITY
        val harm =
            choice?.miseryChanges.orEmpty().sumOf { change ->
                lossWeight(change.player) * ((change.toValue ?: 5000) - (change.fromValue ?: 1000))
            }
        val target = option.playerTarget
        return when (id) {
            EventId.ENLIGHTENED_RULER -> 2000.0
            // Use old arms before newer ones turn those cards into misery burdens.
            EventId.ARMOR,
            EventId.STIRRUPS -> 1900.0
            EventId.GUNPOWDER,
            EventId.LONG_BOW -> 1800.0
            EventId.MONGOL_ARMIES -> 400.0
            EventId.THE_CRUSADES -> {
                val destination = ProvinceId(choice?.value ?: return -1.0)
                val owner = marker[destination]
                val captured =
                    if (owner == actor) 0.0 else provinceValue(destination, actor, gained = true)
                val denied =
                    if (owner == null) 0.0
                    else lossWeight(owner) * provinceValue(destination, owner)
                1200.0 + captured + denied
            }
            EventId.ALCHEMISTS_GOLD -> {
                val cash =
                    choice?.cashChanges.orEmpty().sumOf { (player, before, after) ->
                        lossWeight(player) * (before - after)
                    }
                val delay = if (view.currentEpoch == 1) 9.0 else 3.0
                cash + handCost - delay
            }
            EventId.CIVIL_WAR -> {
                val victim = players[target] ?: return -1.0
                val capital = victim.capital?.let(::ProvinceId) ?: return -1.0
                val owner = marker[capital]
                val denied =
                    if (owner == null) 0.0 else lossWeight(owner) * provinceValue(capital, owner)
                // Victims can choose the smaller loss, and on the final play they
                // owe neither. Value an expansion token at roughly four dollars.
                val cash = minOf(victim.cash, (victim.writtenCash + 1) / 2)
                val tokens = (victim.poolTokens + 1) / 2
                val order = view.turnOrder.lastIndex - view.turnOrder.indexOf(victim.id)
                val loss = if (finalPlay) 0 else minOf(cash, 4 * tokens) + 4 * order
                val value = harm + denied + lossWeight(target) * loss + handCost
                if (value > 0) 350.0 + value else value
            }
            EventId.WAR -> {
                // Even a victory inflicts at least one misery step.
                if (self.misery == MiseryStep.THOUSAND) return Double.NEGATIVE_INFINITY
                val rival = players[target] ?: return -1.0
                fun bonus(a: PlayerView, b: PlayerView): Int =
                    view.effects.militaryBonus(a.id, b.id) +
                        if (AdvanceId.NATIONALISM in a.advances) 1 else 0
                val edge = bonus(self, rival) - bonus(rival, self)
                if (!finalPlay && edge <= 0) -30.0 + edge
                else (if (finalPlay) 0.0 else 600.0) + 25 * edge + 15 * lossWeight(target)
            }
            EventId.PIRATES_VIKINGS,
            EventId.REBELLION -> {
                val loss =
                    option.command.split(' ').drop(3).sumOf { raw ->
                        val province = ProvinceId(raw)
                        val owner = marker[province] ?: return@sumOf 0.0
                        lossWeight(owner) * provinceValue(province, owner)
                    }
                if (loss > 0) 550.0 + loss else loss - 1.0
            }
            EventId.BLACK_DEATH -> {
                val loss =
                    choice?.boardLosses.orEmpty().sumOf { row ->
                        lossWeight(row.owner) *
                            if (row.markerControlLost) provinceValue(row.province, row.owner)
                            else row.tokensRemoved.toDouble()
                    }
                if (loss > 0) 500.0 + loss else loss - 1.0
            }
            EventId.PAPAL_DECREE ->
                when {
                    choice?.value == "RELIGION" && AdvanceId.CATHEDRAL in self.advances -> 3.0
                    choice?.value == "EXPLORATION" && AdvanceId.OCEAN_NAVIGATION in self.advances ->
                        2.0
                    choice?.value == "SCIENCE" && AdvanceId.THE_HEAVENS in self.advances -> 1.5
                    choice?.value == null -> 1.0
                    else -> -1.0
                }
            EventId.FAMINE,
            EventId.MYSTICISM_ABOUNDS,
            EventId.REVOLUTIONARY_UPRISINGS,
            EventId.RELIGIOUS_STRIFE -> harm + handCost
        }
    }

    private fun ordinaryPayout(item: Commodity, owner: PlayerId, markets: Int): Int {
        val industrial = AdvanceId.INDUSTRY in players.getValue(owner).advances
        val box = CardRules.commodityPayoutBox(markets, industrial, adjustmentOffset = 0)
        return prices.getValue(item) * box * box
    }

    private fun provinceValue(id: ProvinceId, owner: PlayerId, gained: Boolean = false): Double {
        val province = provinces.getValue(id)
        val replacementCost = if (finalPlay) 0.0 else 3.0 * province.marketNumber
        return replacementCost +
            province.commodities.sumOf { item ->
                val markets = marketCounts[owner]?.get(item.ordinal) ?: 0
                val after = if (gained) markets + 1 else markets
                val delta =
                    ordinaryPayout(item, owner, after) - ordinaryPayout(item, owner, after - 1)
                delta * if (item in goods) 1.2 else 0.35
            }
    }

    private fun discard(reference: String): Double {
        if (reference in view.burdenReferences) return 12.0
        val id = view.hand.single { it.reference == reference }.definition.id
        return when (val spec = CardEffectData.forCard(id)) {
            is CardEffectSpec.CommodityChoices ->
                -spec.choices.maxOf { item ->
                    val payout =
                        view.players.sumOf { p ->
                            val markets = marketCounts[p.id]?.get(item.ordinal) ?: 0
                            -lossWeight(p.id) * ordinaryPayout(item, p.id, markets)
                        }
                    payout + if (view.endingTriggered) 0 else 6
                }
            is CardEffectSpec.Leader -> -30.0
            is CardEffectSpec.Event ->
                when (spec.event) {
                    EventId.WAR -> if (hasArms()) -10.0 else 4.0
                    EventId.FAMINE,
                    EventId.REVOLUTIONARY_UPRISINGS,
                    EventId.MYSTICISM_ABOUNDS,
                    EventId.RELIGIOUS_STRIFE -> if (self.misery.ordinal >= 10) 2.0 else -2.0
                    else -> -5.0
                }
        }
    }

    private fun hasArms(): Boolean =
        AdvanceId.NATIONALISM in self.advances ||
            view.hand.any {
                it.reference !in view.burdenReferences && it.definition.id in militaryCards
            } ||
            view.effects.military.any { it.player == actor }

    private fun cancel(command: String): Double {
        val quote = view.adjustmentOffers.single { it.command == command }
        return quote.commodities.maxOf { item ->
            if (item !in goods) return@maxOf -1.0
            val payout = view.commodityPayouts.single { it.commodity == item }
            if (payout.adjustments.firstOrNull() != CommodityAdjustment.SURPLUS) return@maxOf -1.0
            if (self.cash < quote.cost * payout.adjustments.size) return@maxOf -1.0
            // Divide through by the common commodity price. Each marker removed
            // costs one unit and reaching the next box pays 2n + 1 more units.
            val gain =
                -payout.owners.sumOf { owner ->
                    lossWeight(owner.player) * (2 * owner.effectiveBox + 1)
                }
            gain - payout.adjustments.size
        }
    }
}
