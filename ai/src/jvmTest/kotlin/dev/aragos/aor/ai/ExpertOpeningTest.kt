package dev.aragos.aor.ai

import dev.aragos.aor.Command
import dev.aragos.aor.Entry
import dev.aragos.aor.Epoch
import dev.aragos.aor.GameHeader
import dev.aragos.aor.GameOutcome
import dev.aragos.aor.GameState
import dev.aragos.aor.MapRule
import dev.aragos.aor.Player
import dev.aragos.aor.PlayerId
import dev.aragos.aor.Prompt
import dev.aragos.aor.RuleOptions
import dev.aragos.aor.SystemNeed
import dev.aragos.aor.TextCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExpertOpeningTest {
    private val me = PlayerId("p1")

    @Test
    fun capitalBidIsRepeatableAndIndependentOfRivalsSealedChoices() {
        val state = deal(6)
        val otherBid = state.step(Entry.Action(PlayerId("p2"), Command.BidCapital(35)))

        for (seed in listOf(Int.MIN_VALUE, -1, 0, 1, 315, Int.MAX_VALUE)) {
            val move = choose(state, seed)
            assertEquals(choose(otherBid, seed), move)
            assertTrue(move.substringAfter(" ").toInt() in 0..28)
            state.step(TextCodec.parseAction(move, state, actor = me))
        }
    }

    @Test
    fun everySeatCanDraftARemainingCapital() {
        for (map in MapRule.entries) for (count in 3..6) {
            var game = auction(deal(count, map = map))
            val drafted = mutableSetOf<String>()
            for (seat in game.playerIds) {
                val move = choose(game, seat = seat)
                assertTrue(drafted.add(move))
                game = game.step(TextCodec.parseAction(move, game, actor = seat))
            }
            assertEquals(count, drafted.size)
        }
    }

    @Test
    fun skipsAnyUnavailablePriceEvenIfTheNetworkPrefersIt() {
        val game = deal(6)
        val obs = BotObservations.from(game, me)
        val prices = listOf("bid-capital 3", "bid-capital 27")
        val restricted = obs.copy(candidates = obs.candidates.filter { it.command in prices })
        assertEquals(2, restricted.candidates.size)
        for (seed in 0 until 32) {
            assertTrue(ExpertOpening.choose(game.viewForDecision(me), restricted, seed) in prices)
        }
    }

    @Test
    fun bothMajorEventsSurviveTheOpeningReturn() {
        val state = deal(4, listOf("civil-war", "the-crusades", "famine"))
        val move = choose(state)
        val next = state.step(TextCodec.parseAction(move, state, actor = me))
        assertEquals(
            setOf("civil-war", "the-crusades"),
            next.playerState(me).hand.map { it.definition.id }.toSet(),
        )
    }

    @Test
    fun duplicateCommoditiesStillReturnAnOfferedPhysicalCard() {
        val game = deal(4, listOf("stone-1", "stone-2", "fur"))
        val view = game.viewForDecision(me)
        val obs = BotObservations.from(game, me)
        val stones =
            view.hand
                .filter { it.definition.id.startsWith("stone-") }
                .map { Command.ReturnCard(it.reference).toText() }
        val restricted = obs.copy(candidates = obs.candidates.filter { it.command in stones })
        assertEquals(2, restricted.candidates.size)
        val command = checkNotNull(ExpertOpening.choose(view, restricted, 0))
        val next = game.step(TextCodec.parseAction(command, game, actor = me))
        assertEquals(1, next.playerState(me).hand.count { it.definition.id.startsWith("stone-") })
    }

    private fun choose(state: GameState, seed: Int = 0, seat: PlayerId = me): String {
        val obs = BotObservations.from(state, seat)
        val move = checkNotNull(ExpertOpening.choose(state.viewForDecision(seat), obs, seed))
        assertTrue(obs.candidates.any { it.command == move })
        return move
    }

    private fun auction(deal: GameState): GameState =
        deal.playerIds.foldIndexed(deal) { position, state, id ->
            state.step(Entry.Action(id, Command.BidCapital(6 - position)))
        }

    private fun deal(
        count: Int,
        hand: List<String> = listOf("civil-war"),
        map: MapRule = MapRule.STANDARD,
    ): GameState {
        val players = (1..count).map { Player(PlayerId("p$it"), "Seat $it") }
        val rules = RuleOptions(drawThreeKeepTwo = hand.size == 3, map = map)
        val deck = hand + (rules.cardsForEpoch(Epoch.ONE) - hand.toSet())
        var state =
            GameState(GameHeader(players, me), rules = rules)
                .step(Entry.Action(me, Command.Start))
                .step(Entry.Shuffle(deck))
        repeat(count * hand.size) {
            val draw = (state.prompts().single() as Prompt.System).need as SystemNeed.Draw
            state = state.step(GameOutcome.Draw(draw.player, draw.reference, draw.card))
        }
        return state
    }
}
