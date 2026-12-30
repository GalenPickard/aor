package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.CardData
import dev.aragos.aor.GameState
import dev.aragos.aor.HandCard
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerId
import dev.aragos.aor.Stage
import dev.aragos.aor.TextCodec
import kotlin.test.Test

class ExpertEconomyTest {
    private val me = PlayerId("p1")

    @Test
    fun sealedBidsPrivateHandsAndDeckOrderCannotChangeTheTokenBudget() {
        val base = purchaseFixture(5, 50).copy(stage = Stage.TOKEN_PURCHASE)
        val rival = PlayerId("p2")
        fun hidden(held: String, deck: List<String>, bid: Int): GameState {
            val other =
                base
                    .playerState(rival)
                    .copy(
                        hand = listOf(HandCard("rival", CardData.definition(held))),
                        tokenPurchase = bid,
                    )
            return base.copy(deck = deck, players = base.players + (rival to other))
        }
        val first = hidden("timber", listOf("armor", "stirrups"), 4)
        val second = hidden("armor", listOf("stirrups", "timber"), 15)
        assertThat(move(first)).isEqualTo(move(second))
    }

    @Test
    fun neverBuysUnavailableTokensOrSpendsForAnOverbid() {
        for (cash in listOf(0, 1, 5, 21, 10000)) {
            val base = purchaseFixture(3, cash).copy(stage = Stage.TOKEN_PURCHASE)
            val limit = minOf(cash, base.playerState(me).stockTokens)
            val amount = move(base).removePrefix("buy-tokens ").toInt()
            assertThat(amount).isAtLeast(0)
            assertThat(amount).isAtMost(limit)
        }
    }

    @Test
    fun avoidsPurchasesThatCauseImmediateElimination() {
        val state = purchaseFixture(4, 500, MiseryStep.THOUSAND)
        val next = state.step(TextCodec.parseAction(move(state), state, actor = me))
        assertThat(next.playerState(me).misery).isNotEqualTo(MiseryStep.CHAOS)
    }

    @Test
    fun forecastUsesRevealsAndPublicBudgetsOnly() {
        val base = purchaseFixture(3, cash = 30).copy(stage = Stage.TOKEN_PURCHASE)
        val rival = PlayerId("p2")
        fun predict(card: String, amount: Int): FloatArray {
            val other =
                base
                    .playerState(rival)
                    .copy(
                        hand = listOf(HandCard("r", CardData.definition(card))),
                        cash = 5,
                        tokenPurchase = amount,
                    )
            val view = base.copy(players = base.players + (rival to other)).viewForDecision(me)
            return ExpertForecast.prices(view, view.players.single { it.id == rival })
        }
        val distribution = predict("timber", 1)
        kotlin.test.assertContentEquals(distribution, predict("armor", 5))
        // The two tails encode amounts below zero and above 36.
        assertThat(distribution).hasLength(39)
        assertThat(distribution.sum()).isWithin(0.00001f).of(1f)
        assertThat(distribution.drop(7).all { it == 0f }).isTrue()
    }

    private fun move(state: GameState): String {
        val observation = BotObservations.from(state, me)
        val picked =
            checkNotNull(
                ExpertPolicy.choose(
                    state.viewForDecision(me),
                    observation,
                    42,
                    state.publiclyDiscardedCards,
                )
            )
        assertThat(observation.candidates.map { it.command }).contains(picked)
        return picked
    }
}
