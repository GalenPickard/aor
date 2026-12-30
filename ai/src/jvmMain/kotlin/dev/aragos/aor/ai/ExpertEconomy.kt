package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceCategory
import dev.aragos.aor.AdvanceData
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardKind
import dev.aragos.aor.Commodity
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.LeaderData
import dev.aragos.aor.LeaderRules
import dev.aragos.aor.MapRule
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.ShippingCapability
import dev.aragos.aor.ShippingFleet
import kotlin.math.pow
import kotlin.math.sign

/**
 * Joint policy for a sealed expansion budget and the purchases it leaves affordable. Every output
 * slot names a live offer or is masked out. Re-evaluate after each purchase.
 */
internal object ExpertEconomy {
    private const val INPUTS = 400
    private const val OFFERS = 78
    private const val OUTPUTS = OFFERS + 5
    private const val ADVANCES = 24
    private const val SHIP = 50
    private const val END_ADVANCES = 51
    private const val KEEP_FLEET = 52
    private const val EXTRA_BIDS = 53
    private const val CLAIM = 67
    private const val LOW_BIDS = 68
    private const val PRIORITY = 160
    private const val BEFORE_RIVALS = 256
    private const val BEFORE_ALL = 300
    private const val BEFORE_LEADER = 344
    private const val PRIORITY_LOW = 388
    private val checkpoint =
        ExpertCheckpoint(
            "economy",
            "5c9c3f6e4489f8c5ae245349dfc2388aa4c324f626a586cb4495978af0e8fd8e",
            "e9530735d4dea36378ef843cec5fa0fea0d084e4f669da08f16270d1685c53d0",
            INPUTS,
            112,
            OUTPUTS,
        )

    fun choose(
        view: GameView,
        observation: BotObservation,
        publicDiscards: Set<String>,
        version: String = EXPERT_VERSION,
    ): String? =
        when (observation.decision) {
            "buy-tokens",
            "purchase-shipping",
            "purchase-advances",
            "purchase-stabilization",
            "buy-card" ->
                observation.candidates.singleOrNull()?.command
                    ?: Budget(view, observation, publicDiscards, version).best()
            else -> null
        }

    /** Preserve the option to spend cash when taking more misery is too costly. */
    internal fun adjustBudget(
        view: GameView,
        observation: BotObservation,
        proposed: String,
    ): String {
        if (
            view.endingTriggered ||
                proposed != "stabilize misery" ||
                observation.candidates.none { it.command == "stabilize cash" }
        )
            return proposed

        // Cheap rival capitals leave more cash for their expansion. Protect against
        // mounting debt earlier in those games. Only revealed bids count.
        val me = view.players.single { it.id.value == observation.playerId }
        val rivals = view.players.filter { it.id != me.id && it.misery != MiseryStep.CHAOS }
        if (rivals.isEmpty()) return proposed
        val prices = rivals.map { view.revealedBids[it.id] ?: return proposed }
        val cheapCapitals = prices.max() <= 6 && prices.average() <= 4.0
        val payFrom =
            when {
                cheapCapitals -> MiseryStep.FORTY
                view.players.size == 3 -> MiseryStep.FOUR_HUNDRED_FIFTY
                view.players.size == 4 -> MiseryStep.TWO_HUNDRED_FIFTY
                else -> MiseryStep.NINETY
            }
        return if (me.misery >= payFrom) "stabilize cash" else proposed
    }

    private class Budget(
        private val view: GameView,
        private val observation: BotObservation,
        private val publicDiscards: Set<String>,
        private val version: String,
    ) {
        private val me = view.players.single { it.id.value == observation.playerId }
        private val rivals = view.players.filter { it.id != me.id && it.misery != MiseryStep.CHAOS }
        private val divisor = rivals.size.coerceAtLeast(1)
        private val turn = checkNotNull(view.turnNumber)
        private val income = checkNotNull(me.income).ordinary
        private val priorBids = view.pastTokenPurchases.lastOrNull()
        private val bids =
            rivals.map { minOf(it.stockTokens, it.cash, priorBids?.get(it.id) ?: 27) }.sorted()
        private val offers = observation.candidates.associateBy { it.command }
        private val commands = arrayOfNulls<String>(OFFERS)
        private val hints = FloatArray(OFFERS)
        private val bidPrices = IntArray(OFFERS) { -1 }
        private var claimCost = 0
        private var claimSurplus = 0

        fun best(): String? {
            when (observation.decision) {
                "buy-tokens" -> priceOptions()
                "purchase-shipping" -> shipOptions()
                "buy-card" -> {
                    // Leave an optional Master Art discard to the card policy.
                    if ("buy-card" !in offers) return null
                    offer(63, "buy-card", 0.9)
                    offer(64, "pass", 0.0)
                }
                "purchase-stabilization" -> {
                    offer(65, "stabilize cash", 1.5)
                    if (view.stabilizationMisery != null || "stabilize cash" !in offers) {
                        offer(66, "stabilize misery", 0.0)
                    }
                }
                "purchase-advances" -> {
                    claim()?.let {
                        return it
                    }
                    advanceOptions()
                }
            }
            val available = commands.indices.filter { commands[it] != null }
            if (available.size < 2) return available.firstOrNull()?.let { commands[it] }
            val inputs = project()
            val scores = checkpoint[version].evaluate(inputs)
            // Five learned coefficients value acting early at each possible price.
            val winner = available.maxBy { slot ->
                val base = hints[slot] + scores[slot]
                if (bidPrices[slot] < 0) base
                else {
                    val i = bidIndex(slot)
                    val priority = inputs[prioritySlot(slot)]
                    val history =
                        scores[OFFERS] * priority +
                            scores[OFFERS + 1] * priority * priority * priority
                    val forecast =
                        scores[OFFERS + 2] * inputs[BEFORE_RIVALS + i] +
                            scores[OFFERS + 3] * inputs[BEFORE_ALL + i] +
                            scores[OFFERS + 4] * inputs[BEFORE_LEADER + i]
                    base + history + forecast
                }
            }
            return commands[winner]
        }

        private fun offer(slot: Int, command: String, hint: Double) {
            if (command !in offers) return
            commands[slot] = command
            hints[slot] = hint.toFloat()
        }

        /** Static prices plus bids linked to stock, ships, credits and earlier revealed prices. */
        private fun priceOptions() {
            val cap = minOf(me.stockTokens, me.cash)
            val free =
                if (AdvanceId.HOLY_INDULGENCE in me.advances)
                    2 * rivals.count { AdvanceId.HOLY_INDULGENCE !in it.advances }
                else 0
            val prices =
                intArrayOf(
                    0,
                    3,
                    9,
                    12,
                    14,
                    15,
                    16,
                    19,
                    21,
                    23,
                    25,
                    26,
                    27,
                    28,
                    29,
                    30,
                    32,
                    34,
                    cap - 1,
                    cap,
                    me.stockTokens - free,
                    me.cash - 10,
                    me.cash - 20,
                    (bids.getOrNull(divisor / 2) ?: 26) - 1,
                )
            val extra =
                intArrayOf(
                    17,
                    18,
                    20,
                    22,
                    24,
                    31,
                    33,
                    35,
                    (bids.firstOrNull() ?: 14) - 1,
                    (bids.lastOrNull() ?: 28) - 1,
                )
            val low = intArrayOf(1, 2, 4, 5, 6, 7, 8, 10, 11, 13)
            // When two slots mean the same bid, keep the slot used for that amount in training.
            val seen = BooleanArray(cap + 1)
            val target = minOf(cap, if (turn == 1) 21 else 29)
            val slots =
                intArrayOf(19, 20, 21, 22, 23, 18) +
                    IntArray(18) { it } +
                    IntArray(extra.size) { EXTRA_BIDS + it } +
                    IntArray(low.size) { LOW_BIDS + it }
            for (slot in slots) {
                val price =
                    when {
                        slot >= LOW_BIDS -> low[slot - LOW_BIDS]
                        slot >= EXTRA_BIDS -> extra[slot - EXTRA_BIDS]
                        else -> prices[slot]
                    }
                if (price !in 0..cap || seen[price]) continue
                seen[price] = true
                var hint = -0.004 * (price - target).toDouble().pow(2)
                if (turn == 1 && slot in 21..22) hint += 1.2
                if (turn > 1 && slot in 19..20) hint += 0.8
                offer(slot, "buy-tokens $price", hint)
                bidPrices[slot] = price
            }
        }

        private fun bidIndex(slot: Int): Int =
            when {
                slot < ADVANCES -> slot
                slot < LOW_BIDS -> ADVANCES + slot - EXTRA_BIDS
                else -> 34 + slot - LOW_BIDS
            }

        private fun prioritySlot(slot: Int): Int =
            if (slot < LOW_BIDS) PRIORITY + bidIndex(slot) else PRIORITY_LOW + slot - LOW_BIDS

        /** Bid ranking uses past reveals, publicly recorded cash and stock only. */
        private fun initiative(x: FloatArray) {
            if (rivals.isEmpty()) return
            val totals = view.scores.associate { it.player to (it.total ?: -1200) }
            val leader = rivals.maxBy { totals.getValue(it.id) + 16 * it.boardMarkers }
            for (slot in bidPrices.indices) if (bidPrices[slot] >= 0)
                x[BEFORE_ALL + bidIndex(slot)] = 1f
            for (rival in rivals) {
                val probabilities = ExpertForecast.prices(view, rival, version)
                // A late chooser of turn position can move in front of a tied rival.
                val tie =
                    if (view.capitalOrder.indexOf(me.id) > view.capitalOrder.indexOf(rival.id)) 0.9f
                    else 0.1f
                val before = FloatArray(probabilities.size)
                var higher = 0f
                for (k in probabilities.indices.reversed()) {
                    val p = probabilities[k]
                    before[k] = higher + p * tie
                    higher += p
                    x[398] += p * k / (36 * divisor)
                    x[399] += p * p / divisor
                }
                val recent = view.pastTokenPurchases.takeLast(3).mapNotNull { it[rival.id] }
                val baseline =
                    (if (turn == 1) minOf(23, rival.cash - 10) else 25).coerceIn(
                        0,
                        minOf(rival.cash, rival.stockTokens),
                    )
                val last = recent.lastOrNull()?.coerceIn(-rival.cash, rival.cash) ?: baseline
                val center =
                    if (recent.isEmpty()) baseline.toFloat()
                    else (recent.average().toFloat() + baseline) * 0.5f
                for (slot in bidPrices.indices) {
                    val price = bidPrices[slot]
                    if (price < 0) continue
                    val position =
                        if (price > rival.cash) -1f
                        else {
                            val gap = (last - price).toFloat()
                            0.32f * sign(gap) +
                                0.38f * (gap * 0.2f).coerceIn(-1f, 1f) +
                                0.30f * ((center - price) * 0.125f).coerceIn(-1f, 1f)
                        }
                    x[prioritySlot(slot)] += position / divisor
                    val i = bidIndex(slot)
                    val chance = before[price + 1]
                    x[BEFORE_RIVALS + i] += (2 * chance - 1) / divisor
                    x[BEFORE_ALL + i] *= chance
                    if (rival.id == leader.id) x[BEFORE_LEADER + i] = 2 * chance - 1
                }
            }
        }

        private fun shipOptions() {
            offer(KEEP_FLEET, "pass", 0.0)
            val hint =
                when (me.ships) {
                    ShippingCapability.NONE,
                    ShippingCapability.GALLEY_2,
                    ShippingCapability.OCEAN_1 -> 1.6
                    ShippingCapability.GALLEY_4,
                    ShippingCapability.OCEAN_2 -> 0.7
                    ShippingCapability.GALLEY_6,
                    ShippingCapability.OCEAN_3 -> 0.0
                    else -> -3.0
                }
            offer(SHIP, "upgrade-ships", hint)
        }

        private fun advanceOptions() {
            offer(END_ADVANCES, "pass", if (me.cash > income + 90) -2.0 else 0.0)
            val reserve =
                if (AdvanceId.INTEREST_PROFIT in me.advances) minOf(me.cash, income) else 0
            for (advance in view.advanceOffers) {
                val quote = advance.priceBreakdown ?: continue
                val after = quote.miseryAfter.value ?: continue
                val immediate = quote.effectiveDiscount + checkNotNull(me.misery.value) - after
                val lostInterest = (reserve - (me.cash - quote.price)).coerceAtLeast(0)
                val letter = advance.advance.letter
                val future =
                    when {
                        view.endingTriggered -> 0.0
                        letter in "EFHIKLMSTRVX" -> 0.9
                        letter in "ABGJNOU" -> 0.5
                        else -> 0.0
                    }
                val free = if (quote.price == 0) 2.0 else 0.0
                val hint = future + (immediate - lostInterest) * 0.02 + free
                offer(ADVANCES + advance.advance.ordinal, "buy-advance $letter", hint)
            }
        }

        private fun claim(): String? {
            var best: String? = null
            for (claim in view.patronageOffers) {
                if (claim.command !in offers) continue
                val leader =
                    view.effects.leaders.first { "patronize ${it.leader.cardId}" == claim.command }
                var value = 0
                for (credit in LeaderData.definition(leader.leader).discounts) {
                    val quote =
                        view.advanceOffers.firstOrNull { it.advance == credit.advance } ?: continue
                    val price = quote.price ?: continue
                    val definition = AdvanceData.definition(credit.advance)
                    if (definition.category == view.effects.papalCategory) continue
                    if (claim.cost > 0 && !me.advances.containsAll(definition.prerequisites))
                        continue
                    val discount =
                        credit.amountFor(view.effects.crusadesPlayed, leader.mongolEnhanced) +
                            LeaderRules.writtenRecordBonus(me.advances)
                    if (price - discount <= claim.payerCashAfter) value += minOf(price, discount)
                }
                // The fee comes out of our cash and goes to a rival.
                if (value > 0 && claim.cost == 0) return claim.command
                if (value - 2 * claim.cost > claimSurplus) {
                    best = claim.command
                    claimCost = claim.cost
                    claimSurplus = value - 2 * claim.cost
                }
            }
            if (best != null) offer(CLAIM, best, 1.4 + claimSurplus / 36.0)
            return null
        }

        /** Input indices and scales are part of the versioned checkpoint. */
        private fun project(): FloatArray {
            val x = FloatArray(INPUTS)
            val count = view.players.size
            // Decision, rules, remaining horizon and capital.
            x[
                when (observation.decision) {
                    "buy-tokens" -> 0
                    "purchase-shipping" -> 1
                    "buy-card" -> 230
                    "purchase-stabilization" -> 231
                    else -> 2
                }] = 1f
            x[count] = 1f
            if (view.rules.map == MapRule.EUROPEAN) x[7] = 1f
            if (view.rules.drawThreeKeepTwo) x[8] = 1f
            if (view.rules.deckModification) x[9] = 1f
            x[9 + view.currentEpoch] = 1f
            x[13] = (turn / 10f).coerceAtMost(2f)
            if (turn in 1..3) x[13 + turn] = 1f
            if (view.endingTriggered) x[17] = 1f
            x[18] = view.deckRemaining / (count * 7f)
            val city = capitalSlot(me.capital)
            if (city >= 0) x[19 + city] = 1f

            // Resources, position relative to the best rival and expansion opportunities.
            x[25] = minOf(1.5f, me.cash / 70f)
            x[26] = minOf(3f, me.cash / 250f)
            x[27] = me.stockTokens / 36f
            x[28] = me.poolTokens / 36f
            x[29] = me.misery.ordinal / 20f
            x[30] = income / 100f
            x[31] = minOf(2f, (me.cash - income) / 100f)
            x[32] = me.handCount / 5f
            x[33] = me.boardMarkers / 20f
            x[34] = rivals.size / 5f
            x[35] = minOf(2f, (view.expansionForecast?.peacefulMarkets?.size ?: 0) / 12f)
            x[36] = minOf(2f, (view.expansionForecast?.contestedMarkets?.size ?: 0) / 20f)
            val theirScores = view.scores.filter { it.player != me.id }.mapNotNull { it.total }
            val mine = checkNotNull(view.scores.first { it.player == me.id }.total)
            x[37] = (me.boardMarkers - (rivals.maxOfOrNull { it.boardMarkers } ?: 0)) / 12f
            x[38] = ((mine - (theirScores.maxOrNull() ?: mine)) / (40f * turn)).coerceIn(-2f, 2f)
            x[39] = theirScores.count { it <= mine } / divisor.toFloat()
            x[40] = (bids.getOrNull(divisor / 2) ?: 0) / 36f
            x[41] = view.hand.count { it.definition.kind == CardKind.LEADER } / 3f
            x[42] = view.hand.count { it.definition.kind == CardKind.COMMODITY } / 3f
            x[43] = view.capitalOrder.indexOf(me.id) / (count - 1f)
            x[44] =
                when (me.ships.fleet) {
                    ShippingFleet.NONE -> 0f
                    ShippingFleet.GALLEY -> me.ships.level / 8f
                    else -> 1.25f
                }
            if (me.ships.fleet == ShippingFleet.OCEAN) x[45] = me.ships.level / 4f
            x[46] = (view.orderBoxes[me.id] ?: 0) / 6f
            x[47] = minOf(1.5f, (view.stabilizationCost ?: 0L) / 30f)

            // Three A–Z arrays followed by two arrays in printed commodity order.
            for (a in me.advances) x[48 + a.ordinal] = 1f
            for (offer in view.advanceOffers) {
                val quote = offer.priceBreakdown ?: continue
                x[74 + offer.advance.ordinal] = quote.effectiveDiscount / 75f
            }
            for (rival in rivals) for (a in rival.advances) x[100 + a.ordinal] += 1f / divisor
            val provinces = checkNotNull(view.catalog).provinces.associateBy { it.id }
            for (province in view.board) if (province.marker?.owner == me.id) {
                for (item in provinces.getValue(province.id).commodities) x[126 + item.ordinal] +=
                    0.25f
            }
            for (card in view.hand) {
                val effect = CardEffectData.forCard(card.definition.id)
                if (effect is CardEffectSpec.Event) x[194 + effect.event.ordinal] = 1f
                if (effect is CardEffectSpec.CommodityChoices)
                    for (item in effect.choices) x[138 + item.ordinal] += 0.5f
            }

            x[150] = me.advances.size / 20f
            x[151] = (rivals.maxOfOrNull { it.advances.size } ?: 0) / 20f
            x[152] = (view.reliefRatingAvailable / 70f).coerceIn(0f, 2f)
            x[153] = view.board.count { it.marker != null } / 70f
            x[154] = publicDiscards.size / 60f
            x[155] = minOf(2f, checkNotNull(me.misery.value) / 500f)
            x[156] = minOf(2f, (rivals.minOfOrNull { it.misery.ordinal } ?: 0) / 12f)
            if (AdvanceId.INTEREST_PROFIT in me.advances)
                x[157] = ((me.cash - income) / 60f).coerceIn(-1f, 2f)
            if (view.currentEpoch == 3)
                x[158] = (1f - view.deckRemaining / (count * 5f)).coerceIn(0f, 1f)
            x[159] =
                AdvanceCategory.entries.minOf { category ->
                    me.advances.count { AdvanceData.definition(it).category == category }
                } / 2f
            if (observation.decision == "buy-tokens") initiative(x)
            // Event circulation, auction results, cash options and relief prerequisites.
            for (event in EventId.entries) if (event.cardId in publicDiscards)
                x[212 + event.ordinal] = 1f
            x[232] = claimCost / 30f
            x[233] = (claimSurplus / 60f).coerceAtMost(2f)
            x[234] = view.patronageOffers.size / 3f
            x[235] = (view.revealedBids[me.id] ?: 0) / 16f
            x[236] = (view.revealedBids.filterKeys { it != me.id }.values.maxOrNull() ?: 0) / 16f
            x[237] = rivals.sumOf { it.poolTokens } / (divisor * 30f)
            x[238] = (bids.firstOrNull() ?: 0) / 30f
            x[239] = (bids.lastOrNull() ?: 0) / 30f
            x[240] = rivals.sumOf { it.cash.coerceAtMost(70) } / (70f * divisor)
            x[241] = ((me.cash - (view.stabilizationCost ?: 0L)) / 50f).coerceIn(-1f, 2f)
            val before = checkNotNull(me.misery.value)
            x[242] = ((view.stabilizationMisery ?: before) - before) / 100f
            x[243] = me.overseasSlots * 0.25f
            x[244] = me.advances.count { it.letter in 'A'..'D' } * 0.25f
            x[245] = me.advances.count { it.letter in 'E'..'H' } * 0.25f
            x[246] = me.advances.count { it.letter in 'I'..'M' } * 0.2f
            x[247] = x[126 + Commodity.GRAIN.ordinal]
            view.effects.papalCategory?.let { x[248 + it.ordinal] = 1f }
            x[254] = minOf(1.5f, view.hand.count { it.definition.kind == CardKind.EVENT } * 0.25f)
            x[255] = ((priorBids?.get(me.id) ?: 0) / 30f).coerceIn(-1.5f, 1.5f)
            return x
        }
    }
}
