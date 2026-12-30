package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.AdvanceAcquisition
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardData
import dev.aragos.aor.GameState
import dev.aragos.aor.HandCard
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerAdvances
import dev.aragos.aor.PlayerId
import dev.aragos.aor.TextCodec
import kotlin.test.Test

class ExpertEmergencyTest {
    private val seat = PlayerId("p1")

    private fun purchase(cash: Int, size: Int = 8, owned: String = "RFHWVAST"): GameState {
        val state = purchaseFixture(4, cash, MiseryStep.THOUSAND)
        val buyer =
            state
                .playerState(seat)
                .copy(
                    advances =
                        PlayerAdvances(
                            owned.map { AdvanceAcquisition(AdvanceId.fromLetter(it), 1) }
                        ),
                    hand =
                        CardData.all.take(size).mapIndexed { i, card -> HandCard("held-$i", card) },
                )
        return state.copy(players = state.players + (seat to buyer))
    }

    private fun choose(state: GameState, proposal: String, preview: Boolean = false): String {
        val obs = BotObservations.from(state, seat)
        val action =
            ExpertFinalPurchases.choose(
                state.viewForDecision(seat),
                obs,
                state.publiclyDiscardedCards,
                proposal,
                anticipateEnding = !preview,
            )
        assertThat(obs.candidates.map { it.command }).contains(action)
        return checkNotNull(action)
    }

    @Test
    fun annualReliefCannotPreventChaosAtStabilization() {
        val state = purchase(118)
        val proposal = "buy-advance U"
        assertThat(choose(state, proposal, preview = true)).isEqualTo(proposal)
        assertThat(choose(purchase(136), proposal)).isEqualTo(proposal)
        val action = choose(state, proposal)
        assertThat(action).isEqualTo("buy-advance B")
        val bought =
            state.step(TextCodec.parseAction(action, state, actor = seat)).playerState(seat)
        assertThat(bought.misery).isEqualTo(MiseryStep.NINE_HUNDRED)
        assertThat(bought.cash).isAtLeast(36)
    }

    @Test
    fun passingCanForfeitTheLastChanceToReduceMisery() {
        assertThat(choose(purchase(40, size = 10), "pass")).isEqualTo("buy-advance B")
    }

    @Test
    fun rejectsImmediateChaosEvenWithNoCardsToStabilize() {
        val state = purchase(50, size = 0)
        val action = choose(state, "buy-advance E")
        assertThat(
                state
                    .step(TextCodec.parseAction(action, state, actor = seat))
                    .playerState(seat)
                    .misery
            )
            .isNotEqualTo(MiseryStep.CHAOS)
    }

    @Test
    fun middleClassHalvesTheBillImmediately() {
        val state = purchase(158, owned = "RFHWVASTIJK")
        assertThat(choose(state, "buy-advance Z")).isEqualTo("buy-advance Z")
    }
}
