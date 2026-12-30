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
    fun aSavedPreviewSeatKeepsItsOpeningEvenWhenNewSeatsAlsoPlay() {
        // Recorded with the original preview runtime on this deal and decision seeds 0 through 5.
        val bids =
            listOf(
                listOf(21, 18, 22, 20, 12, 22),
                listOf(5, 4, 7, 5, 4, 5),
                listOf(22, 10, 22, 22, 5, 22),
                listOf(22, 20, 22, 22, 8, 22),
            )
        for (size in 3..6) {
            val state = deal(size)
            val view = state.viewForDecision(me)
            val observation = BotObservations.from(state, me)
            for ((seed, amount) in bids[size - 3].withIndex()) {
                val current = ExpertPolicy.choose(view, observation, seed)
                assertTrue(observation.candidates.any { it.command == current })
                assertEquals(
                    "bid-capital $amount",
                    ExpertPolicy.choose(view, observation, seed, version = EXPERT_PREVIEW_VERSION),
                )
            }
        }
    }

    @Test
    fun crowdedDraftUsesRevealedRivalOffersAndOnlyAvailablePorts() {
        val game = auction(deal(5))
        val view = game.viewForDecision(me)
        val obs = BotObservations.from(game, me)
        val barcelona = Command.ChooseCapital("barcelona").toText()
        val venice = Command.ChooseCapital("venice").toText()

        assertEquals(venice, ExpertPolicy.choose(view, obs, 17))
        val six = auction(deal(6))
        assertEquals(
            venice,
            ExpertPolicy.choose(six.viewForDecision(me), BotObservations.from(six, me), 17),
        )
        val expensiveSeat = view.copy(revealedBids = view.revealedBids + (me to 15))
        assertEquals(venice, ExpertOpening.draftCity(expensiveSeat, obs))
        assertEquals(
            barcelona,
            ExpertPolicy.finish(view, obs, emptySet(), barcelona, EXPERT_PREVIEW_VERSION),
        )

        val contested =
            view.copy(
                revealedBids = view.revealedBids + (PlayerId("p2") to 9) + (PlayerId("p3") to 5)
            )
        assertEquals(barcelona, ExpertOpening.draftCity(contested, obs))
        assertEquals(null, ExpertOpening.draftCity(view.copy(revealedBids = emptyMap()), obs))
        val restricted = obs.copy(candidates = obs.candidates.filter { it.command != venice })
        assertEquals(barcelona, ExpertOpening.draftCity(view, restricted))
    }

    @Test
    fun distinguishOneCompetingBidFromManyUsingOnlyRevealedPrices() {
        val venice = Command.ChooseCapital("venice").toText()
        val barcelona = Command.ChooseCapital("barcelona").toText()
        for (count in 4..6) for (map in MapRule.entries) {
            val game = auction(deal(count, map = map))
            val view = game.viewForDecision(me)
            val obs = BotObservations.from(game, me)
            fun price(low: Int, high: Int, own: Int = 18) =
                view.copy(
                    revealedBids =
                        view.revealedBids.mapValues { (id, _) ->
                            when (id) {
                                me -> own
                                PlayerId("p2") -> high
                                else -> low
                            }
                        }
                )
            val ceiling = if (count == 4) 3 else 4
            val other = if (count == 4) 6 else 12
            val rival = price(ceiling, other)
            assertEquals(venice, ExpertOpening.draftCity(rival, obs))
            assertEquals(venice, ExpertOpening.draftCity(price(ceiling, other, 1), obs))
            assertEquals(barcelona, ExpertOpening.draftCity(price(ceiling + 1, other), obs))
            if (count == 4) {
                assertEquals(venice, ExpertOpening.draftCity(price(3, 4), obs))
                assertEquals(barcelona, ExpertOpening.draftCity(price(2, 5), obs))
                assertEquals(barcelona, ExpertOpening.draftCity(price(3, 2), obs))
                assertEquals(barcelona, ExpertOpening.draftCity(price(3, 3), obs))
                assertEquals(barcelona, ExpertOpening.draftCity(price(3, 7), obs))
            }
            val left = obs.copy(candidates = obs.candidates.filter { it.command != venice })
            assertEquals(barcelona, ExpertOpening.draftCity(rival, left))
            assertEquals(
                barcelona,
                ExpertPolicy.finish(rival, obs, emptySet(), barcelona, EXPERT_PREVIEW_VERSION),
            )
        }
    }

    @Test
    fun europeanFourSeatDraftCanChooseParisWhenBarcelonaIsGone() {
        val game = auction(deal(4, map = MapRule.EUROPEAN))
        val view = game.viewForDecision(me)
        val obs = BotObservations.from(game, me)
        val barcelona = Command.ChooseCapital("barcelona").toText()
        val paris = Command.ChooseCapital("paris").toText()
        val contested = view.copy(revealedBids = view.revealedBids + (PlayerId("p2") to 13))
        assertEquals(barcelona, ExpertOpening.draftCity(contested, obs))
        val left = obs.copy(candidates = obs.candidates.filter { it.command != barcelona })
        assertEquals(paris, ExpertOpening.draftCity(contested, left))
        assertEquals(null, ExpertOpening.draftCity(view, left))
    }

    @Test
    fun laterPicksDependOnWhichPortsAreStillAvailable() {
        val paris = Command.ChooseCapital("paris").toText()
        val genoa = Command.ChooseCapital("genoa").toText()
        val hamburg = Command.ChooseCapital("hamburg").toText()
        for (count in 4..6) {
            val game = auction(deal(count))
            val view = game.viewForDecision(me)
            val menu = BotObservations.from(game, me)
            fun choose(vararg available: String): String? {
                val choices = menu.candidates.filter { it.command in available }
                assertEquals(available.size, choices.size)
                return ExpertOpening.draftCity(view, menu.copy(candidates = choices))
            }
            if (count == 6) {
                assertEquals(hamburg, choose(paris, hamburg))
                assertEquals(genoa, choose(paris, hamburg, genoa))
            } else {
                assertEquals(paris, choose(paris, genoa))
            }
            assertEquals(null, choose(paris))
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
