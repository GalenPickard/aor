package dev.aragos.aor.ai

import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardKind
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.MapRule
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PieceSide
import dev.aragos.aor.Stage

private const val RESPONSE_INPUTS = 112
private const val RESPONSE_CHOICES = 22
private val questions =
    listOf(
        "choose-turn-position",
        "renaissance",
        "cathedral",
        "windmill",
        "civil-war-loss",
        "purchase-relief",
    )

/** One policy for initiative, competitions and optional payments. */
internal object ExpertResponses {
    private val network =
        ExpertCheckpoint(
            "responses",
            "ef6299fef46a763f6d3729db3e69190c426b2b3722e7427878600c7caed28e25",
            "af99e4d69de4f2843909f5124cc85149e94018f9d6e3251588746d1f0fb7ccfa",
            RESPONSE_INPUTS,
            64,
            RESPONSE_CHOICES,
        )

    fun choose(
        view: GameView,
        observation: BotObservation,
        version: String = EXPERT_VERSION,
    ): String? {
        if (observation.decision !in questions) return null
        return observation.candidates.singleOrNull()?.command
            ?: Responses(view, observation).select(network[version])
    }
}

private class Responses(private val view: GameView, private val obs: BotObservation) {
    private val x = FloatArray(RESPONSE_INPUTS)
    private val bias = FloatArray(RESPONSE_CHOICES)
    private val commands = arrayOfNulls<String>(RESPONSE_CHOICES)

    private fun add(slot: Int, command: String, hint: Float) {
        if (slot !in commands.indices || commands[slot] != null) return
        commands[slot] = command
        bias[slot] = hint
    }

    private val me = view.players.single { it.id.value == obs.playerId }
    private val rivals = view.players.filter { it.id != me.id && it.misery != MiseryStep.CHAOS }
    private val n = view.players.size
    private val turn = view.turnNumber ?: 1
    private val order = view.orderBoxes[me.id] ?: 1
    private val scores = view.scores.associate { it.player to (it.total ?: -1200) }
    private val key = questions.indexOf(obs.decision)

    private fun menu() {
        for (a in obs.candidates) {
            val cmd = a.command
            when (obs.decision) {
                "choose-turn-position" -> {
                    val k = cmd.substringAfter(" ").toInt() - 1
                    add(k, cmd, -1.10f * k)
                }
                "renaissance" ->
                    when {
                        cmd == "pass" -> add(7, cmd, 0f)
                        (a.features["order"] ?: 0.0) > 0.0 -> add(6, cmd, 1.1f)
                        else -> add(8, cmd, -0.45f)
                    }
                "cathedral" -> if (cmd == "cathedral") add(9, cmd, 1.65f) else add(10, cmd, 0f)
                "windmill" -> if (cmd == "windmill") add(11, cmd, -1.2f) else add(12, cmd, 0f)
                "civil-war-loss" -> {
                    val loss = view.civilWarLoss ?: continue
                    val expected = ((loss.tokenCost * 3 - loss.cashCost) / 15f).coerceIn(-2f, 2f)
                    if (cmd.endsWith(" cash")) add(13, cmd, expected) else add(14, cmd, 0f)
                }
                "purchase-relief" -> {
                    if (cmd == "pass") {
                        add(15, cmd, 0f)
                        continue
                    }
                    val steps = cmd.substringAfter(' ').toInt()
                    val offer = view.reliefOffers.first { it.spaces == steps }
                    val saved = (offer.miseryBefore ?: 1000) - (offer.miseryAfter ?: 1000)
                    val profit = saved - offer.cashCost
                    add(15 + steps, cmd, (profit / 16f).coerceAtMost(2f) + 0.55f * steps)
                    if (steps <= 4) x[100 + steps] = profit / 50f
                }
            }
        }
    }

    private fun project() {
        x[key] = 1f
        x[6 + n - 3] = 1f
        x[10] = indicator(view.rules.map == MapRule.EUROPEAN)
        x[10 + view.currentEpoch] = 1f
        x[14] = indicator(view.endingTriggered)
        x[15] = view.deckRemaining / (n * 7f)
        x[16] = turn / 12f
        x[17] = indicator(turn == 1)
        x[18] = indicator(turn == 2)
        x[19] = me.misery.ordinal / 20f
        x[20] = (me.misery.value ?: 1000) / 500f
        x[21] = me.cash.coerceAtMost(150) / 80f
        x[22] = me.cash.coerceAtMost(600) / 280f
        x[23] = (me.income?.ordinary ?: 0) / 100f
        x[24] = me.poolTokens / 30f
        x[25] = me.stockTokens / 36f
        x[26] = me.boardMarkers / 20f
        x[27] = me.handCount * 0.2f
        x[28] = me.advances.size * 0.05f
        x[29] = me.ships.level.coerceAtMost(8) * 0.125f
        x[30] = order / 6f
        x[31] = me.overseasSlots * 0.25f
        val mine = scores.getValue(me.id)
        val leader = rivals.maxByOrNull { scores.getValue(it.id) + 10 * it.boardMarkers }
        x[32] = ((mine - (scores[leader?.id] ?: mine)) / (60f * turn)).coerceIn(-2f, 2f)
        x[33] = (me.boardMarkers - (leader?.boardMarkers ?: 0)) / 12f
        x[34] =
            rivals.count { scores.getValue(it.id) < mine } / rivals.size.coerceAtLeast(1).toFloat()
        x[35] = view.hand.count { it.definition.kind == CardKind.COMMODITY } / 3f
        x[36] = view.hand.count { it.definition.kind == CardKind.LEADER } / 3f
        x[37] = view.hand.count { it.definition.kind == CardKind.EVENT } / 3f
        x[38] = view.reliefRatingAvailable / 60f
        x[39] = view.provisionalTieOrder.size / 5f
        x[40] = view.capitalOrder.indexOf(me.id) / (n - 1f)
        x[41] = rivals.count { it.poolTokens < me.poolTokens } / 5f
        x[42] = rivals.count { it.poolTokens == me.poolTokens } / 5f
        x[43] = view.board.count { it.marker != null } / 72f
        x[44] = rivals.count { it.poolAvailable } * 0.2f
        x[45] = (rivals.maxOfOrNull { it.advances.size } ?: 0) * 0.05f
        x[46] = rivals.count { AdvanceId.CATHEDRAL in it.advances } * 0.2f
        x[47] = rivals.count { AdvanceId.HOLY_INDULGENCE in it.advances } * 0.2f
        for (a in me.advances) x[48 + a.ordinal] = 1f
        val phase = view.stage.ordinal - Stage.DRAW_CARD.ordinal
        if (phase in 0..6) x[74 + phase] = 1f
        val wind = view.windmillOffer
        val dest = view.activity?.competitionProvince ?: wind?.province
        if (dest != null) {
            val p = view.catalog!!.provinces.single { it.id == dest }
            val mark = view.board.firstOrNull { it.id == dest }?.marker
            val attacking = view.activity?.actor
            val adversary = wind?.victim ?: if (attacking == me.id) mark?.owner else attacking
            val foe = rivals.find { it.id == adversary }
            x[81] = indicator(attacking == me.id)
            x[82] = (view.orderBoxes[attacking] ?: 6) / 6f
            x[83] = indicator(p.isSatellite)
            x[84] = indicator(p.overseas != null)
            x[85] = indicator(p.capital != null)
            x[86] = p.marketNumber / 5f
            x[87] = indicator(mark != null)
            x[88] = indicator(mark?.side == PieceSide.WHITE)
            x[89] = indicator(foe != null && leader == foe)
            x[90] = (foe?.poolTokens ?: 0) / 32f
            x[91] = indicator(AdvanceId.PROSELYTISM in foe?.advances.orEmpty())
            x[92] = (foe?.handCount ?: 0) * 0.2f
            x[93] = indicator(me.poolTokens >= p.marketNumber * 2)
            x[94] = indicator((foe?.poolTokens ?: 0) >= p.marketNumber * 2)
            x[95] =
                indicator(
                    view.hand.any { h ->
                        (CardEffectData.forCard(h.definition.id)
                                as? CardEffectSpec.CommodityChoices)
                            ?.choices
                            ?.any { it in p.commodities } == true
                    }
                )
        }
        if (wind != null)
            x[96] =
                (obs.candidates.find { it.command == "windmill" }?.features?.get("cards") ?: 0.0)
                    .toFloat()
                    .coerceIn(-2f, 2f)
        view.civilWarLoss?.let {
            x[97] = it.tokenCost / 15f
            x[98] = it.cashCost.coerceAtMost(140) / 60f
            x[99] = it.cashAfter.coerceAtMost(120) / 75f
        }
        x[100] = ((me.cash - (me.income?.ordinary ?: 0)) / 60f).coerceIn(-2f, 2f)
        x[105] = indicator(view.currentEpoch == 3 && view.deckRemaining <= n)
        x[106] = view.reliefOffers.count { it.affordable } * 0.3333f
        x[107] = indicator(me.misery.ordinal <= 2)
        x[108] = indicator(rivals.any { it.advances.size >= 24 })
        x[109] = indicator(view.hand.any { it.definition.id == EventId.WAR.cardId })
        x[110] = indicator(view.hand.any { it.definition.id == EventId.ALCHEMISTS_GOLD.cardId })
        x[111] = indicator(view.hand.any { it.definition.id == EventId.CIVIL_WAR.cardId })
    }

    fun select(policy: ExpertNetwork): String? {
        menu()
        val legal = commands.indices.filter { commands[it] != null }
        if (legal.size < 2) return legal.firstOrNull()?.let { commands[it] }
        project()
        val scores = policy.evaluate(x)
        return commands[legal.maxBy { scores[it] + bias[it] }]
    }
}
