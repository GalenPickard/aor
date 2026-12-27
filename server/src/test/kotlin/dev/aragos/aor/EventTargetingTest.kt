package dev.aragos.aor

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.ai.BotObservations
import kotlin.test.Test

class EventTargetingTest {
    private val actor = PlayerId("p1")
    private val genoa = PlayerId("p2")
    private val barcelona = PlayerId("p3")

    @Test
    fun goldTargetsTheLargerCollectibleLoss() {
        val policy = policy(EventId.ALCHEMISTS_GOLD, genoaCash = 3)

        val action = policy.replacements["play event player p2"]

        assertThat(action).isEqualTo("play event player p3")
    }

    @Test
    fun civilWarProtectsTheActorsMarkerOnARivalsCapital() {
        val board = BoardState().placeMarker(ProvinceId("genoa"), actor).board
        val policy = policy(EventId.CIVIL_WAR, board = board)

        val action = policy.replacements["play event player p2"]

        assertThat(action).isEqualTo("play event player p3")
    }

    @Test
    fun warPrefersTheRivalWithoutNationalism() {
        val nationalism = PlayerAdvances(listOf(AdvanceAcquisition(AdvanceId.NATIONALISM, 1)))
        val policy = policy(EventId.WAR, genoaAdvances = nationalism)

        val action = policy.replacements["play event player p2"]

        assertThat(action).isEqualTo("play event player p3")
    }

    @Test
    fun tiedWarTargetsUsePublicTurnOrderWithTheWorkerSeed() {
        val policy = policy(EventId.WAR, turnOrder = listOf(actor, barcelona, genoa), seed = 0)

        val action = policy.replacements["play event player p3"]

        assertThat(action).isEqualTo("play event player p2")
    }

    @Test
    fun availableWarTargetsDoNotChangeAPass() {
        val policy = policy(EventId.WAR)

        assertThat(policy.replacements).doesNotContainKey("pass")
    }

    private fun policy(
        event: EventId,
        genoaCash: Int = 40,
        genoaAdvances: PlayerAdvances = PlayerAdvances(),
        board: BoardState = BoardState(),
        turnOrder: List<PlayerId> = listOf(actor, genoa, barcelona),
        // Break ties toward Genoa unless a test deliberately exercises a different order.
        seed: Int = 4096,
    ): EventTargeting {
        val first = Player(actor, "One")
        val second = Player(genoa, "Two")
        val third = Player(barcelona, "Three")
        val card = HandCard("event", CardData.definition(event.cardId))
        val game =
            GameState(
                header = GameHeader(listOf(first, second, third), actor),
                stage = Stage.PLAY_CARDS,
                turnNumber = 2,
                turnOrderSelection = TurnOrderSelection(turnOrder),
                flow = TurnFlow(actor = actor, phaseStarted = true),
                board = board,
                players =
                    mapOf(
                        actor to PlayerState(first, hand = listOf(card), capital = "venice"),
                        genoa to
                            PlayerState(
                                second,
                                capital = "genoa",
                                cash = genoaCash,
                                advances = genoaAdvances,
                            ),
                        barcelona to PlayerState(third, capital = "barcelona"),
                    ),
            )
        val observation = BotObservations.from(game, actor)
        return EventTargeting(observation, game.viewForDecision(actor), seed)
    }
}
