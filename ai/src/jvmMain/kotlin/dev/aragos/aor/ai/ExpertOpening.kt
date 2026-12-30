package dev.aragos.aor.ai

import dev.aragos.aor.CardEffectData
import dev.aragos.aor.CardEffectSpec
import dev.aragos.aor.CardKind
import dev.aragos.aor.Command
import dev.aragos.aor.EventId
import dev.aragos.aor.GameView
import dev.aragos.aor.HandCard
import dev.aragos.aor.MapRule
import dev.aragos.aor.PlayerId
import kotlin.math.exp
import kotlin.random.Random

private const val SETUP_INPUTS = 80
private const val SETUP_CHOICES = 84
private const val BID_TEMPERATURE = 0.65

/** Joint draw-three return, auction and starting city policy. */
internal object ExpertOpening {
    private val network by lazy {
        ExpertNetwork.load(
            "opening",
            "280729c5baff6efcc0fcacb62be76ab15fa4f03e2c1fbd007c706f65ccc8526d",
            SETUP_INPUTS,
            64,
            SETUP_CHOICES,
        )
    }

    fun choose(view: GameView, observation: BotObservation, seed: Int): String? =
        when (observation.decision) {
            "bid-capital",
            "choose-capital",
            "return-card" ->
                observation.candidates.singleOrNull()?.command
                    ?: StartingHand(view, observation).select(network, seed)
            else -> null
        }
}

private class StartingHand(private val view: GameView, private val obs: BotObservation) {
    private val x = FloatArray(SETUP_INPUTS)
    private val hints = FloatArray(SETUP_CHOICES)
    private val commands = arrayOfNulls<String>(SETUP_CHOICES)

    private fun add(slot: Int, command: String, value: Float) {
        if (commands[slot] != null) return
        commands[slot] = command
        hints[slot] = value
    }

    // Shared channels for return choices and cards held at auction time.
    private fun identity(card: HandCard): Int =
        when (val spec = CardEffectData.forCard(card.definition.id)) {
            is CardEffectSpec.Event -> spec.event.ordinal
            is CardEffectSpec.Leader -> 18 + spec.leader.ordinal
            is CardEffectSpec.CommodityChoices -> 37 + spec.choices.first().ordinal
        }

    private fun returnBias(card: HandCard): Float =
        when (val spec = CardEffectData.forCard(card.definition.id)) {
            is CardEffectSpec.Event ->
                when (spec.event) {
                    EventId.THE_CRUSADES,
                    EventId.CIVIL_WAR -> -2.5f
                    EventId.ARMOR,
                    EventId.STIRRUPS,
                    EventId.ENLIGHTENED_RULER -> -0.9f
                    else -> 0.35f
                }
            is CardEffectSpec.Leader -> -0.6f
            is CardEffectSpec.CommodityChoices -> if (spec.choices.size > 1) -0.3f else 0f
        }

    private fun build() {
        val n = view.players.size
        val id = PlayerId(obs.playerId)
        val myBid = view.revealedBids[id] ?: 0
        x[n - 3] = 1f
        x[4] = if (view.rules.map == MapRule.EUROPEAN) 1f else 0f
        x[5 + view.rules.initialCard.ordinal] = 1f
        x[9] = if (view.rules.deckModification) 1f else 0f
        x[10] = if (view.rules.drawThreeKeepTwo) 1f else 0f
        x[11] = if (view.rules.immediateMasterArtDiscard) 1f else 0f
        x[12] = myBid / 14f
        x[13] = (view.revealedBids.values.maxOrNull() ?: 0) / 14f
        x[14] = view.revealedBids.values.sum() / (12f * n)
        x[15] = view.capitalOrder.indexOf(id) / (n - 1f)
        for (p in view.players) {
            val k = capitalSlot(p.capital)
            if (k >= 0) x[16 + k] = 0.7f + (view.revealedBids[p.id] ?: 0) / 26f
        }
        for (card in view.hand) x[22 + identity(card)] += 1f
        x[71] = view.hand.size / 3f
        x[72] = view.hand.count { it.definition.kind == CardKind.LEADER } * 0.5f
        x[73] = view.hand.count { it.definition.kind == CardKind.EVENT } * 0.5f
        x[74] = view.hand.count { it.definition.kind == CardKind.COMMODITY } * 0.5f
        when (obs.decision) {
            "bid-capital" -> {
                x[75] = 1f
                for (a in obs.candidates) {
                    val q = a.command.substringAfter(' ').toInt()
                    if (q in 0..20) add(q, a.command, -0.022f * (q - 8) * (q - 8))
                    // The eight later-trained prices follow the city and card slots.
                    if (q in 21..28) add(q + 55, a.command, -0.022f * 12 * 12 - 0.26f * (q - 20))
                }
            }
            "choose-capital" -> {
                x[76] = 1f
                val cityBias =
                    floatArrayOf(
                        if (n == 3) 1.9f else 0.9f,
                        if (n == 3) 0.3f else 1.5f,
                        0f,
                        if (n == 4) 0.2f else -0.4f,
                        0f,
                        -0.15f,
                    )
                for (a in obs.candidates) {
                    val k = capitalSlot(a.command.substringAfter(' '))
                    if (k >= 0) add(21 + k, a.command, cityBias[k])
                }
            }
            "return-card" -> {
                x[77] = 1f
                for (card in view.hand) {
                    val cmd = Command.ReturnCard(card.reference).toText()
                    if (obs.candidates.any { it.command == cmd })
                        add(27 + identity(card), cmd, returnBias(card))
                }
            }
        }
    }

    fun select(policy: ExpertNetwork, seed: Int): String? {
        build()
        val legal = commands.indices.filter { commands[it] != null }
        if (legal.size < 2) return legal.firstOrNull()?.let { commands[it] }
        val scores = policy.evaluate(x)
        for (i in legal) scores[i] += hints[i]
        val best = legal.maxBy { scores[it] }
        if (obs.decision != "bid-capital" || BID_TEMPERATURE == 0.0) return commands[best]
        // A mixed sealed bid is reproducible from the seat's persisted seed and decision ID.
        val mass = legal.map { exp((scores[it] - scores[best]) / BID_TEMPERATURE) }
        var target = Random(seed).nextDouble() * mass.sum()
        for ((i, slot) in legal.withIndex()) {
            target -= mass[i]
            if (target < 0.0) return commands[slot]
        }
        return commands[best]
    }
}
