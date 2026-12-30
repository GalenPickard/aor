package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardKind
import dev.aragos.aor.CatalogVersion
import dev.aragos.aor.Commodity
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.MapRule
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.OverseasGroup
import dev.aragos.aor.PieceSide
import dev.aragos.aor.PlayerId
import dev.aragos.aor.ProvinceDefinition
import dev.aragos.aor.ProvinceId
import dev.aragos.aor.ProvinceView
import dev.aragos.aor.ShippingFleet
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

private const val MAX_SITES = 20
private const val INPUTS = 320
private const val ATTRIBUTES = 112
private const val EMBEDDING = 32

/**
 * Shared coordinate system for both published maps. Zero represents commands without a destination.
 * The fingerprint protects the correspondence to the released embeddings.
 */
private object ProvinceIndex {
    const val SIZE = 110
    private val coords by lazy {
        val ids =
            MapRule.entries
                .flatMap { CatalogVersion.CATALOG_16.mapDefinition(it).provinces }
                .map { it.id.value }
                .distinct()
                .sorted()
        check(ids.size + 1 == SIZE && ids.joinToString("/").hashCode() == 544950090)
        ids.withIndex().associate { it.value to it.index + 1 }
    }

    fun slot(id: ProvinceId?): Int = if (id == null) 0 else coords[id.value] ?: 0
}

/** A defense can be spent even if the attacker would win the roll. */
internal class CathedralOdds(view: GameView, me: PlayerId) {
    private val rivals = view.players.filter { it.id != me && it.misery != MiseryStep.CHAOS }
    val canInvoke =
        view.cathedralPairs
            .filter { pair ->
                !pair.used && pair.owner == me && rivals.any { it.id == pair.opponent }
            }
            .map { it.opponent }
    val protectedOpponents =
        view.cathedralPairs
            .filter { pair ->
                !pair.used && pair.opponent == me && rivals.any { it.id == pair.owner }
            }
            .map { it.owner }

    fun chance(defenders: List<PlayerId>, rolled: Float): Float =
        when {
            defenders.any { it in protectedOpponents } -> 0f
            defenders.isNotEmpty() && defenders.all { it in canInvoke } -> 1f
            else -> rolled
        }
}

/** Reconsider landings, attacks and card purchases after each placement or roll. */
internal object ExpertExpansion {
    private val policy =
        ExpertCheckpoint(
            "expansion",
            "9797360faf65eb9ad5a49ece2c9d14728ae73db6e8803fca039c40c0e37cc2c2",
            "a010611fa5d1ca5ea53b93a7091449738254581261863a69d499bcd2f69576b4",
            INPUTS,
            112,
            ATTRIBUTES + EMBEDDING,
            EMBEDDING,
            ProvinceIndex.SIZE,
        )

    fun choose(
        view: GameView,
        observation: BotObservation,
        publicDiscards: Set<String>,
        version: String = EXPERT_VERSION,
    ): String? {
        if (observation.decision != "expand" || observation.expansionPlanning == null) return null
        return observation.candidates.singleOrNull()?.command
            ?: Destinations(view, observation, publicDiscards).select(policy[version])
    }
}

/**
 * The two encodings describe the table once, then the cost, odds and consequences of each offer.
 */
private class Destinations(
    private val view: GameView,
    private val obs: BotObservation,
    private val discarded: Set<String>,
) {
    private val self = view.players.single { it.id.value == obs.playerId }
    private val me = self.id
    private val rivals = view.players.filter { it.id != me && it.misery != MiseryStep.CHAOS }
    private val players = view.players.size
    private val turn = view.turnNumber ?: 1
    private val pool = self.poolTokens
    private val order = view.orderBoxes.getOrDefault(me, 1)
    private val horizon =
        when {
            view.endingTriggered -> 0f
            view.currentEpoch == 3 -> (view.deckRemaining / (6f * players)).coerceAtMost(1f)
            else -> 1f
        }
    private val planning = checkNotNull(obs.expansionPlanning)
    private val catalog = checkNotNull(view.catalog)
    private val provinces = catalog.provinces.associateBy { it.id }
    private val board = view.board.associateBy { it.id }
    private val offers = view.expansionOffers.associateBy { it.destination.value }
    private val scores = view.scores.associate { it.player to (it.total ?: -1200) }
    private val playersById = view.players.associateBy { it.id }
    private val white =
        view.board
            .filter { it.marker?.side == PieceSide.WHITE }
            .groupingBy { it.marker!!.owner }
            .eachCount()
    private val held =
        IntArray(Commodity.entries.size).also {
            for (card in planning.heldCards) for (k in card) it[k.ordinal]++
        }
    private val supply = planning.commodities.associateBy { it.commodity }
    private val ownership = view.commodityPayouts.associate { it.commodity to it.owners }
    private val dice = catalog.commodities.associate { it.id to (6 - abs(it.diceTotal - 7)) }
    private val marketValue = FloatArray(Commodity.entries.size)
    private val accessible = IntArray(Commodity.entries.size)
    private val competitors = IntArray(Commodity.entries.size)
    private val majority = IntArray(Commodity.entries.size)
    private val available = IntArray(Commodity.entries.size)
    private val cathedral = CathedralOdds(view, me)
    private val canInvoke = cathedral.canInvoke
    private val protectedOpponents = cathedral.protectedOpponents
    private val forecasts = rivals.associate { p ->
        p.id to
            scores.getValue(p.id) +
                (p.boardMarkers + p.poolTokens * 0.24f) * horizon * players * 3.7f
    }
    private val highest = forecasts.values.maxOrNull() ?: 0f

    private val supports = catalog.satelliteSupports.groupBy({ it.satellite }, { it.market })
    private val satellites = catalog.satelliteSupports.groupBy({ it.market }, { it.satellite })
    private val garrisons = satellites.mapValues { (_, ids) ->
        ids.count { board[it]?.tokens?.firstOrNull()?.owner == me }
    }
    private val waiting = rivals.filter { it.poolAvailable && it.poolTokens > 0 }
    private val nearby =
        catalog.landBorders
            .flatMap { listOf(it.first to it.second, it.second to it.first) }
            .groupBy({ it.first }, { it.second })
    private val home = provinces.values.firstOrNull { it.capital == self.capital }?.area
    private val regionOwned =
        view.board
            .filter { it.marker?.owner == me }
            .groupingBy { provinces[it.id]?.area }
            .eachCount()
    private var remaining: List<Site> = emptyList()

    private fun support(site: ProvinceId): Float {
        var total = 0f
        for (id in supports[site].orEmpty()) {
            val marker = board[id]?.marker
            total +=
                when {
                    marker?.owner == me || AdvanceId.COSMOPOLITAN in self.advances -> 1f
                    marker == null -> 0.7f
                    else -> 0.4f
                }
        }
        return total
    }

    // Marginal payout for one new market, including Industry, held cards and outside sales.
    private fun evaluateMarkets() {
        for (k in Commodity.entries) {
            val i = k.ordinal
            val own = supply.getValue(k)
            val leader =
                ownership[k].orEmpty().filter { it.player != me }.maxOfOrNull { it.marketCount }
                    ?: 0
            val gap = own.markets - leader
            majority[i] = gap
            val next =
                if (own.markets == 0 && planning.industry) 4
                else (2 * own.markets + if (planning.industry) 3 else 1)
            val exposure = held[i] + own.outsideCards * 0.65f + 0.5f * horizon
            val dividend = own.baseValue * (next + 0.4f * horizon) * exposure
            val prize = if (gap == 0) 1.4f * (dice[k] ?: 0) * horizon else 0f
            marketValue[i] = dividend + prize
        }
        for (a in view.expansionOffers) {
            if (!a.establishesMarker || a.blockers.isNotEmpty()) continue
            for (k in provinces.getValue(a.destination).commodities) {
                if (!a.uncertain) accessible[k.ordinal]++ else competitors[k.ordinal]++
            }
        }
        for (p in catalog.provinces) {
            if (board[p.id]?.marker == null) for (k in p.commodities) available[k.ordinal]++
        }
    }

    private class Site(
        val candidate: BotCandidate,
        val province: ProvinceDefinition?,
        val pos: ProvinceView?,
        val cost: Int,
        val kind: Int, // place, attack, outpost, satellite, card, pass
        val chance: Float,
        val value: Float,
        val priority: Float,
        val defender: PlayerId?,
        val threat: Float,
    )

    private fun sites(): List<Site> {
        val income = players * (1f + 4f * horizon)
        val sites = ArrayList<Site>()
        for (a in obs.candidates) {
            if (a.command == "pass" || a.command == "buy-expansion-card") {
                val buy = a.command != "pass"
                sites.add(
                    Site(
                        a,
                        null,
                        null,
                        a.tokenCost,
                        if (buy) 4 else 5,
                        1f,
                        0f,
                        if (buy) 1.1f else -0.4f,
                        null,
                        0f,
                    )
                )
                continue
            }
            if (a.family != "expansion") continue
            val offer = offers[a.command.substringAfterLast(' ')] ?: continue
            val p = provinces.getValue(offer.destination)
            val pos = board[p.id]
            val attack = a.command.startsWith("attack ")
            // A one-token competition may also be offered as "place 1". Keep the attack with its
            // dice odds.
            if (!attack && offer.uncertain && a.tokenCost == offer.requiredTokens) continue
            val full = attack || offer.requiredTokens == a.tokenCost && !offer.uncertain
            val kind =
                when {
                    p.isSatellite -> 3
                    attack -> 1
                    full -> 0
                    else -> 2
                }
            if (kind in 2..3 && view.endingTriggered) continue
            if (
                kind == 2 &&
                    a.tokenCost != 1 &&
                    a.tokenCost != offer.partialPlacements.maxOfOrNull { it.tokens }
            )
                continue
            val defenders =
                pos?.marker?.let { listOf(it.owner) }
                    ?: pos?.tokens.orEmpty().map { it.owner }.filter { it != me }
            val owner = defenders.firstOrNull()
            val odds =
                if (attack)
                    cathedral.chance(defenders, offer.competitionWinProbability?.toFloat() ?: 0.5f)
                else 1f
            val danger = forecasts[owner]?.let { exp((it - highest) / (110 + 100 * horizon)) } ?: 0f
            var payout = 0f
            for (k in p.commodities) payout += marketValue[k.ordinal]
            val potential = income + payout
            val denial = (a.features["planning.commodityDenial"] ?: 0.0).toFloat()
            val value =
                (potential * odds +
                    if (pos?.marker == null) 0f else danger * (income * odds + 0.55f * denial))
            val secure = (if (p.coastal) 0f else 0.17f) + (if (p.access.isNotEmpty()) 0.16f else 0f)
            val cost = max(1, a.tokenCost)
            val prior =
                when (kind) {
                    0,
                    1 ->
                        1.85f +
                            1.4f * ln((0.8f + value / cost) / 9) +
                            secure +
                            0.05f * (p.marketNumber - 3) +
                            0.16f * (garrisons[p.id] ?: 0)
                    2 ->
                        -0.1f + 0.5f * ln(max(potential / (12 * p.marketNumber), 0.2f)) + secure -
                            0.3f * indicator(pos != null)
                    else -> -0.75f + 0.48f * ln(0.18f + (1 + support(p.id)) * odds * odds / cost)
                }
            sites.add(Site(a, p, pos, cost, kind, odds, value, prior, owner, danger))
        }
        // Keep promising full markets and a distinct set of staging, attack, and card choices.
        val full = sites.count { it.kind < 2 && it.chance > 0 }
        val ordered = sites.filter { it.kind != 5 || full == 0 }.sortedByDescending { it.priority }
        remaining = ordered.filter { it.kind < 2 }
        val keep = linkedSetOf<Site>()
        if (ordered.size <= MAX_SITES) return ordered
        keep.addAll(ordered.take(MAX_SITES - 10))
        for (k in listOf(1, 2, 4, 5)) ordered.firstOrNull { it.kind == k }?.let { keep.add(it) }
        val outposts = ordered.filter { it.kind == 3 }
        keep.addAll(outposts.take(2))
        val contested = outposts.firstOrNull {
            it.defender != null && it.chance > 0f && it !in keep
        }
        (contested ?: outposts.getOrNull(2))?.let { keep.add(it) }
        remaining.maxByOrNull { it.value }?.let { keep.add(it) }
        remaining.filter { it.chance > 0 }.minByOrNull { it.cost }?.let { keep.add(it) }
        remaining.firstOrNull { it.province?.overseas != null }?.let { keep.add(it) }
        for (site in ordered) {
            if (keep.size >= MAX_SITES) break
            keep.add(site)
        }
        return keep.toList()
    }

    /** Two channels per province represent ownership and the cost of reaching the site. */
    private fun geography(s: FloatArray) {
        fun influence(id: PlayerId) =
            when {
                id == me -> 1f
                forecasts[id] == highest -> -1f
                id in forecasts -> -0.65f
                else -> -0.24f
            }
        for ((id, pos) in board) {
            val k = ProvinceIndex.slot(id)
            if (k == 0) continue
            val marker = pos.marker
            if (marker != null) {
                val side = if (marker.side == PieceSide.WHITE) 0.8f else 1f
                s[96 + k] = influence(marker.owner) * side
            } else if (pos.tokens.isNotEmpty()) {
                var value = 0f
                for (token in pos.tokens) value += 0.24f * influence(token.owner)
                s[96 + k] = value.coerceIn(-0.45f, 0.45f)
            }
        }
        for (offer in view.expansionOffers) {
            val k = ProvinceIndex.slot(offer.destination)
            if (k == 0) continue
            val cost = offer.requiredTokens
            val weight = if (cost <= pool) 4f / (4f + cost) else 0.12f
            s[208 + k] = if (offer.uncertain) -weight else weight
        }
    }

    private fun context(shortlist: List<Site>): FloatArray {
        val s = FloatArray(INPUTS)
        geography(s)
        s[players - 3] = 1f
        s[4] = indicator(view.rules.map == MapRule.EUROPEAN)
        s[5] = horizon
        s[6] = indicator(view.endingTriggered)
        s[6 + view.currentEpoch] = 1f
        s[10] = min(1.5f, turn * 0.1f)
        if (turn < 4) s[10 + turn] = 1f
        s[14] = order / 6f
        s[15] = pool / 28f
        s[16] = min(1f, pool / 8f)
        s[17] = self.boardMarkers / 20f
        s[18] = self.overseasSlots * 0.25f
        s[19] = self.misery.ordinal / 20f
        s[20] = self.handCount * 0.2f
        s[21] = min(1.5f, self.cash / 240f)
        s[22] = (self.ships.level.coerceAtMost(8)) * 0.125f
        s[23] = self.stockTokens / 36f
        val mine = scores.getValue(me)
        s[24] =
            ((mine - (rivals.maxOfOrNull { scores.getValue(it.id) } ?: mine)) / (50f * turn))
                .coerceIn(-2f, 2f)
        s[25] = rivals.count { scores.getValue(it.id) < mine } / max(1f, rivals.size.toFloat())
        s[26] = rivals.sumOf { it.poolTokens } / 100f
        s[27] = (rivals.maxOfOrNull { it.poolTokens } ?: 0) / 28f
        val ours = white[me] ?: 0
        val best = rivals.maxOfOrNull { white[it.id] ?: 0 } ?: 0
        s[28] = ours / 6f
        s[29] = best / 6f
        s[30] = ((ours - best) / 3f).coerceIn(-2f, 2f)
        s[31] = indicator(ours > best)
        s[32] = view.board.count { it.marker != null } / 68f
        s[33] = (view.expansionCardCost ?: 0) / 12f
        s[34] = min(1.5f, accessible.sum() / 10f)
        s[35] = min(1.5f, competitors.sum() / 16f)
        s[36] = shortlist.first().priority / 4f
        s[37] = min(2f, shortlist.maxOf { it.value } / 100f)
        s[38] = shortlist.count { it.kind < 2 && it.chance > 0 } * 0.0625f
        s[39] = min(2f, view.deckRemaining / (players * 5f))
        val city = capitalSlot(self.capital)
        if (city >= 0) s[40 + city] = 1f
        for (a in self.advances) s[46 + a.ordinal] = 1f
        // Opponents still able to expand, bonus race and public event history.
        s[72] = waiting.size * 0.25f
        s[73] = (pool + self.stockTokens) / 36f
        s[74] = self.stockMarkers / 25f
        s[75] = min(1f, discarded.size / 45f)
        s[76] = view.hand.count { it.definition.kind == CardKind.COMMODITY } / 3f
        s[77] = view.hand.count { it.definition.kind == CardKind.EVENT } / 3f
        s[78] = view.hand.count { it.definition.kind == CardKind.LEADER } / 3f
        s[79] = min(1.5f, (self.income?.ordinary ?: 0) / 100f)
        s[80] =
            indicator(
                AdvanceId.INTEREST_PROFIT in self.advances &&
                    self.cash > (self.income?.ordinary ?: 0)
            )
        s[81] = rivals.count { AdvanceId.INDUSTRY in it.advances } * 0.2f
        s[82] = rivals.count { AdvanceId.COSMOPOLITAN in it.advances } * 0.2f
        s[83] = rivals.count { AdvanceId.CATHEDRAL in it.advances } * 0.2f
        s[84] = shortlist.count { it.kind == 0 } * 0.1f
        s[85] = min(1f, remaining.count { it.cost <= 4 && it.chance > 0.1f } * 0.125f)
        s[86] = min(1f, remaining.count { it.province?.overseas != null } * 0.25f)
        s[87] = indicator(shortlist.any { it.kind == 4 })
        s[88] = min(1f, shortlist.count { it.kind == 3 } * 0.25f)
        s[89] = self.advances.size * 0.04f
        s[90] = (rivals.maxOfOrNull { it.advances.size } ?: 0) * 0.04f
        s[91] = indicator(ours == best)
        s[92] =
            indicator(
                rivals.any { (white[it.id] ?: 0) >= ours && (view.orderBoxes[it.id] ?: 0) < order }
            )
        s[93] = indicator(EventId.BLACK_DEATH.cardId in discarded)
        s[94] = indicator(EventId.PIRATES_VIKINGS.cardId in discarded)
        s[95] = indicator(EventId.FAMINE.cardId in discarded)
        return s
    }

    /** Economic and military features that depend jointly on the destination and its neighbors. */
    private fun strategicFeatures(z: FloatArray, site: Site) {
        val left = pool - site.cost
        val next = remaining.firstOrNull {
            it.province != site.province && it.cost <= left && it.chance > 0
        }
        z[72] = left / 20f
        z[73] = indicator(next != null)
        if (next != null) {
            z[74] = next.priority * 0.25f
            z[75] = next.value / 100f
            z[76] = indicator(next.kind == 0)
        }
        val p = site.province ?: return
        val mine = garrisons[p.id] ?: 0
        val footholds = satellites[p.id].orEmpty()
        z[77] = mine * 0.5f
        z[78] = footholds.size * 0.25f
        z[79] =
            footholds.count {
                board[it]?.tokens?.firstOrNull()?.owner?.let { t -> t != me } == true
            } * 0.5f
        z[80] = footholds.count { offers[it.value]?.uncertain == false } * 0.25f
        z[81] = support(p.id) * 0.33f
        var value = 0f
        for (id in supports[p.id].orEmpty()) {
            val target = board[id]?.marker
            if (target?.owner == me) {
                value +=
                    provinces[id]
                        ?.commodities
                        ?.sumOf { marketValue[it.ordinal].toDouble() }
                        ?.toFloat() ?: 0f
                if (target.side == PieceSide.WHITE) z[82] += 0.5f
            } else if (id.value in offers) z[83] += 0.5f
        }
        z[84] = value / 100f
        // Estimate how many later actors could contest the new holding by land or ship.
        val shield = (if (p.capital == self.capital) 3 else 2) * p.marketNumber + mine
        val neighbors = nearby[p.id].orEmpty()
        var challengers = 0
        for (r in rivals) {
            if (p.access.any { !it.isSatisfiedBy(r.advances) }) continue
            if (p.overseas != null && r.overseasSlots <= 0 && site.defender != r.id) continue
            val land = neighbors.any { t ->
                val loc = board[t]
                loc?.marker?.owner == r.id || loc?.tokens?.any { it.owner == r.id } == true
            }
            val ship =
                p.coastal && (r.ships.fleet == ShippingFleet.OCEAN || r.ships.level >= shield)
            if (!land && !ship) continue
            z[85] += 0.25f
            if (!r.poolAvailable || r.poolTokens < shield) continue
            val threat = (7 - (view.orderBoxes[r.id] ?: 6)) * 0.1667f
            z[86] += 0.25f
            z[87] = max(z[87], threat)
            if (site.defender == r.id) z[88] = 1f
            challengers++
        }
        z[89] = indicator(challengers == 0)
        z[90] = (regionOwned[p.area] ?: 0) * 0.2f
        z[91] = indicator(p.area == home)
        z[92] = indicator(p.coastal && p.marketNumber < 4)
        z[93] = indicator(p.overseas == OverseasGroup.NEW_WORLD)
        z[94] = indicator(p.overseas != null && self.overseasSlots <= 1)
        z[95] = indicator(site.kind == 1 && 2 * site.cost <= pool)
        val defender = site.defender?.let(playersById::get)
        if (defender != null) {
            z[96] = defender.advances.size * 0.04f
            z[97] = indicator(defender.misery == MiseryStep.CHAOS)
            z[98] = indicator(AdvanceId.INDUSTRY in defender.advances)
            z[99] = indicator(forecasts[defender.id] == highest)
            z[100] = (defender.income?.ordinary ?: 0) * 0.01f
            z[101] = indicator((white[defender.id] ?: 0) >= (white[me] ?: 0))
            z[102] = defender.handCount * 0.2f
        }
        for (k in p.commodities) {
            val i = k.ordinal
            val g = supply.getValue(k)
            if (held[i] > 0) {
                z[103] += marketValue[i] / 55f
                z[104] += (g.markets + 1) * 0.2f
                if (majority[i] >= 0) z[105] += 1f
                if (majority[i] == -1) z[106] += 1f
            }
            z[107] += (dice[k] ?: 0) / 6f
            val controlled =
                ownership[k].orEmpty().firstOrNull { it.player == site.defender }?.marketCount ?: 0
            if (controlled > 0)
                z[108] += controlled * (held[i] + g.outsideCards * 0.5f) * g.baseValue / 28f
            if (g.markets > 0 && g.outsideCards > 0) z[109] += (g.markets + 1) * g.baseValue / 20f
            if (majority[i] == 0 && g.markets > 0) z[110] += (dice[k] ?: 0) / 5f
            if (g.markets == 0 && majority[i] == 0) z[111] += (dice[k] ?: 0) / 5f
        }
    }

    private fun features(site: Site): FloatArray {
        val a = site.candidate
        val z = FloatArray(ATTRIBUTES)
        z[site.kind] = 1f
        z[6] = site.cost / 8f
        z[7] = 2f / max(site.cost, 1)
        z[8] = site.cost / pool.coerceAtLeast(1).toFloat()
        z[9] = site.value / 70f
        z[10] = site.value / (max(site.cost, 1) * 15f)
        z[11] = site.chance
        z[12] = indicator(site.cost == pool)
        z[13] = indicator(site.cost == pool - 1)
        z[14] = indicator((view.expansionCardCost ?: 999) <= pool - site.cost)
        z[15] = site.priority * 0.3f
        val p = site.province
        if (p != null) {
            val marker = site.pos?.marker
            val defender = site.defender?.let { playersById[it] }
            // Target and defender, marginal commodity interests, and neighboring markets.
            z[16] = p.marketNumber / 5f
            z[17] = site.cost.toFloat() / p.marketNumber
            z[18] = indicator(p.overseas != null)
            z[19] = indicator(p.coastal)
            z[20] = indicator(p.access.isNotEmpty())
            z[21] = indicator(p.capital == self.capital)
            z[22] = indicator(p.capital != null && p.capital != self.capital)
            z[23] = indicator(marker != null)
            z[24] = indicator(marker?.side == PieceSide.WHITE)
            z[25] = indicator(site.pos?.tokens?.any { it.owner == me } == true)
            z[26] = site.threat
            z[27] = (defender?.poolTokens ?: 0) / 27f
            z[28] = (defender?.boardMarkers ?: 0) / 18f
            z[29] = indicator(site.defender in canInvoke)
            z[30] = indicator(site.defender in protectedOpponents)
            z[31] = (a.features["planning.commodityDenial"] ?: 0.0).toFloat() / 60f
            z[32] = (a.features["planning.publicCommodity"] ?: 0.0).toFloat() / 60f
            z[33] = (a.features["planning.heldCommodity"] ?: 0.0).toFloat() / 40f
            z[34] = (a.features["commodity"] ?: 0.0).toFloat() / 13f
            z[35] = (a.features["planning.marketMarkerIncome"] ?: 0.0).toFloat() / players
            var best = 0f
            for (k in p.commodities) {
                val i = k.ordinal
                val g = supply.getValue(k)
                val owners = ownership[k].orEmpty()
                z[36 + i] = 1f
                z[48] += held[i].toFloat()
                z[49] += g.outsideCards * 0.4f
                z[50] += g.markets * 0.2f
                z[51] += indicator(g.markets == 0)
                z[52] += g.adjustmentOffset.toFloat()
                z[53] += g.baseValue / 7f
                z[54] += accessible[i] * 0.25f
                z[55] += competitors[i] * 0.25f
                z[56] += available[i] * 0.125f
                z[57] += majority[i] * 0.25f
                z[58] += indicator(majority[i] == 0)
                z[59] += indicator(majority[i] == -1)
                z[60] += indicator(majority[i] > 0)
                if (defender != null)
                    z[61] +=
                        (owners.firstOrNull { it.player == defender.id }?.marketCount ?: 0) * 0.25f
                z[62] += indicator(held[i] + g.outsideCards > 0)
                best = max(best, marketValue[i])
            }
            z[63] = best / 70f
            z[64] = (white[site.defender] ?: 0) * 0.25f
            z[65] =
                indicator(defender != null && scores.getValue(defender.id) >= scores.getValue(me))
            for (dest in nearby[p.id].orEmpty()) {
                val to = provinces[dest] ?: continue
                if (to.isSatellite) continue
                val other = board[dest]
                when {
                    other?.marker?.owner == me -> z[66] += 0.25f
                    other?.marker != null -> z[67] += 0.25f
                    dest.value !in offers -> z[68] += 0.25f
                    else -> z[69] += 0.25f
                }
            }
            for (id in supports[p.id].orEmpty()) {
                if (board[id]?.marker?.owner == me) z[70] += 0.5f else z[71] += 0.5f
            }
        }
        strategicFeatures(z, site)
        return z
    }

    fun select(policy: ExpertNetwork): String? {
        evaluateMarkets()
        val shortlist = sites()
        if (shortlist.size <= 1) return shortlist.firstOrNull()?.candidate?.command
        val coefficients = policy.evaluate(context(shortlist))
        return shortlist
            .maxBy { site ->
                val destination = ProvinceIndex.slot(site.province?.id)
                site.priority + policy.score(coefficients, features(site), destination)
            }
            .candidate
            .command
    }
}
