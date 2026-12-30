package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.AdvanceAcquisition
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardCommand
import dev.aragos.aor.CardData
import dev.aragos.aor.CardLeaderInPlay
import dev.aragos.aor.CardLeaderRole
import dev.aragos.aor.CardTurnEffects
import dev.aragos.aor.Epoch
import dev.aragos.aor.GameState
import dev.aragos.aor.GameView
import dev.aragos.aor.LeaderId
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerAdvances
import dev.aragos.aor.PlayerId
import dev.aragos.aor.TextCodec
import kotlin.test.Test

class ExpertPatronageTest {
    private val buyer = PlayerId("p1")
    private val rival = PlayerId("p2")

    private fun position(
        letters: String,
        cash: Int,
        fee: Int = 0,
        misery: MiseryStep = MiseryStep.ZERO,
        stack: Boolean = false,
    ): GameState {
        val state = purchaseFixture(4, cash, misery)
        val advances =
            PlayerAdvances(letters.map { AdvanceAcquisition(AdvanceId.fromLetter(it), 1) })
        val leaders = buildList {
            add(CardLeaderInPlay(LeaderId.CHARLEMAGNE, rival, CardLeaderRole.DISPLAY))
            add(CardLeaderInPlay(LeaderId.ANDREAS_VESALIUS, rival, CardLeaderRole.EXPOSED, fee))
            if (stack)
                add(CardLeaderInPlay(LeaderId.HENRY_OLDENBURG, rival, CardLeaderRole.EXPOSED))
        }
        return state.copy(
            players = state.players + (buyer to state.playerState(buyer).copy(advances = advances)),
            endingTriggered = true,
            currentEpoch = Epoch.THREE,
            effects = CardTurnEffects(leaders = leaders),
            publiclyDiscardedCards = CardData.all.map { it.id }.toSet(),
        )
    }

    private fun choose(
        state: GameState,
        ordinary: String = "pass",
        preview: Boolean = false,
        view: GameView = state.viewForDecision(buyer),
    ): String {
        val obs = BotObservations.from(state, buyer)
        val selected =
            ExpertFinalPurchases.choose(
                view,
                obs,
                state.publiclyDiscardedCards,
                ordinary,
                anticipateEnding = !preview,
            )
        assertThat(obs.candidates.map { it.command }).contains(selected)
        return checkNotNull(selected)
    }

    private fun buy(initial: GameState, vararg expected: String): GameState {
        var state = initial
        for (command in expected) {
            assertThat(choose(state)).isEqualTo(command)
            state = state.step(TextCodec.parseAction(command, state, actor = buyer))
        }
        return state
    }

    private val doctor = CardCommand.PatronizeLeader(LeaderId.ANDREAS_VESALIUS).toText()
    private val scholar = CardCommand.PatronizeLeader(LeaderId.HENRY_OLDENBURG).toText()

    @Test
    fun buysPatronageForTheCurrentLeadersOnlyOnceTheEndIsCertain() {
        val fresh = position("AF", 30, misery = MiseryStep.FIVE_HUNDRED)
        assertThat(choose(fresh, preview = true)).isEqualTo("pass")
        assertThat(choose(fresh.copy(endingTriggered = false))).isEqualTo("pass")
        val bought = buy(fresh, "buy-advance E", doctor, "buy-advance B")
        assertThat(bought.playerState(buyer).cash).isEqualTo(0)
        assertThat(bought.playerState(buyer).misery).isEqualTo(MiseryStep.FIVE_HUNDRED)
    }

    @Test
    fun avoidsCountingAnotherPlayersLeaderInTheDisplay() {
        val fresh = position("AF", 30, misery = MiseryStep.FIVE_HUNDRED)
        val displayed = CardLeaderInPlay(LeaderId.ANDREAS_VESALIUS, rival, CardLeaderRole.DISPLAY)
        assertThat(choose(fresh.copy(effects = CardTurnEffects(leaders = listOf(displayed)))))
            .isEqualTo("pass")
    }

    @Test
    fun stacksTwoLeadersAndWrittenRecordToAffordEnlightenment() {
        val state = position("ABEN", 10, stack = true)
        assertThat(choose(state, preview = true)).isEqualTo("pass")
        val first = choose(state)
        assertThat(first).isIn(listOf(doctor, scholar))
        val both = buy(state, first, if (first == doctor) scholar else doctor, "buy-advance D")
        assertThat(both.playerState(buyer).cash).isEqualTo(0)
    }

    @Test
    fun doesNotCountAnUnavailableClaimInAStack() {
        val state = position("ABEN", 10, stack = true)
        val legal = BotObservations.from(state, buyer)
        val partial =
            legal.copy(
                candidates = legal.candidates.filterNot { it.command == doctor },
                advancePlanning = null,
            )
        val selected =
            ExpertFinalPurchases.choose(
                state.viewForDecision(buyer),
                partial,
                state.publiclyDiscardedCards,
                "pass",
                anticipateEnding = true,
            )
        assertThat(selected).isEqualTo("pass")
    }

    @Test
    fun paysTheOwnerOnceForTwoCredits() {
        val initial = position("AEN", 90, 10, MiseryStep.HUNDRED_TWENTY_FIVE)
        val authorized = buy(initial, doctor)
        val next = choose(authorized)
        assertThat(next).isIn(listOf("buy-advance B", "buy-advance D"))
        val bought =
            buy(authorized, next, if (next.last() == 'B') "buy-advance D" else "buy-advance B")
        assertThat(bought.playerState(buyer).cash).isEqualTo(0)
        assertThat(bought.playerState(rival).cash).isEqualTo(100)
    }

    @Test
    fun skipsProtectedClaimsWithoutAnAffordableUse() {
        val state = position("AEN", 30, 25)
        assertThat(choose(state, doctor, preview = true)).isEqualTo(doctor)
        assertThat(choose(state.copy(endingTriggered = false), doctor)).isEqualTo(doctor)
        assertThat(choose(state, doctor)).isNotEqualTo(doctor)
        assertThat(choose(position("AEN", 30), doctor)).isEqualTo(doctor)
    }

    @Test
    fun anticipatesAnAdvanceLogFinishOnlyForTheCurrentPolicy() {
        val state = position("ABDEFGHIJKLMNOPQRSTUVWYZ", 20).copy(endingTriggered = false)
        val view = state.viewForDecision(buyer).copy(currentEpoch = 2, deckRemaining = 15)
        assertThat(choose(state, preview = true, view = view)).isEqualTo("pass")
        assertThat(choose(state, view = view)).isEqualTo("buy-advance X")
    }

    @Test
    fun countsOnlyActivePlayersAndOptionalCardBuyersInTheThirdEpoch() {
        val state = position("AF", 50).copy(endingTriggered = false)
        val view = state.viewForDecision(buyer).copy(deckRemaining = 6)
        assertThat(choose(state, view = view)).isEqualTo("pass")
        val optional =
            view.copy(
                players =
                    view.players.map {
                        if (it.id == rival) it.copy(advances = setOf(AdvanceId.URBAN_ASCENDANCY))
                        else it
                    }
            )
        assertThat(choose(state, view = optional)).isEqualTo("buy-advance E")
        assertThat(choose(state, preview = true, view = optional)).isEqualTo("pass")
        assertThat(choose(state, view = optional.copy(currentEpoch = 2))).isEqualTo("pass")
        val eliminated =
            optional.players.map {
                if (it.id == rival) it.copy(misery = MiseryStep.CHAOS) else it
            }
        assertThat(choose(state, view = optional.copy(players = eliminated))).isEqualTo("pass")
    }
}
