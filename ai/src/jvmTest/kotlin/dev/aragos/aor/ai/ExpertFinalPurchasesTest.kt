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
import dev.aragos.aor.PurchaseStep
import dev.aragos.aor.TextCodec
import kotlin.test.Test

class ExpertFinalPurchasesTest {
    private val seat = PlayerId("p1")

    @Test
    fun buysResearchFirstToRepriceTheOtherAdvance() {
        val state = position("ABDEFGHIJKLMNOPQRSTUVWYZ", 20)
        assertThat(choose(state)).isEqualTo("buy-advance X")
        assertThat(choose(apply(state))).isEqualTo("buy-advance C")
    }

    @Test
    fun keepsTheOrdinaryDecisionUntilTheLastTurnIsCertain() {
        val state = position("ABDEFGHIJKLMNOPQRSTUVWYZ", 20).copy(endingTriggered = false)
        assertThat(choose(state)).isEqualTo("pass")
    }

    @Test
    fun appliesUnusedRatingAfterStabilizing() {
        val base = purchaseFixture(count = 4, cash = 30)
        val buyer =
            base
                .playerState(seat)
                .copy(
                    advances =
                        PlayerAdvances(
                            "AFINRV".map { AdvanceAcquisition(AdvanceId.fromLetter(it), 2) }
                        ),
                    hand = listOf(HandCard("held", CardData.definition("timber"))),
                )
        val state =
            base.copy(
                players = base.players + (seat to buyer),
                endingTriggered = true,
                flow = base.flow.copy(purchaseStep = PurchaseStep.STABILIZATION),
            )
        assertThat(choose(state, "stabilize cash")).isEqualTo("stabilize misery")
        val relief = state.step(TextCodec.parseAction("stabilize misery", state, actor = seat))
        assertThat(choose(relief)).isEqualTo("relieve-misery 1")
        assertThat(apply(relief).playerState(seat).cash).isEqualTo(30)
    }

    @Test
    fun leavesEnoughCashToAvoidCertainChaos() {
        val base = purchaseFixture(count = 4, cash = 40, misery = MiseryStep.THOUSAND)
        val buyer =
            base
                .playerState(seat)
                .copy(hand = listOf(HandCard("held", CardData.definition("timber"))))
        val state = base.copy(players = base.players + (seat to buyer), endingTriggered = true)
        assertThat(choose(state, "buy-advance R")).isNotEqualTo("buy-advance R")
    }

    @Test
    fun ignoresHypotheticalOffersThatAreMissingFromTheLiveMenu() {
        val state = position("ABDEFGHIJKLMNOPQRSTUVWYZ", 20)
        val obs = BotObservations.from(state, seat)
        val reduced =
            obs.copy(
                candidates = obs.candidates.filter { it.command == "pass" },
                advancePlanning = null,
            )
        assertThat(
                ExpertFinalPurchases.choose(
                    state.viewForDecision(seat),
                    reduced,
                    emptySet(),
                    "pass",
                )
            )
            .isEqualTo("pass")
    }

    @Test
    fun choosesScienceOrAgricultureForTheRemainingPublicDanger() {
        val famine = pending("famine")
        val mysticism = pending("mysticism-abounds")
        assertThat(choose(famine, "buy-advance B")).isEqualTo("buy-advance K")
        assertThat(choose(mysticism, "buy-advance K")).isEqualTo("buy-advance B")
    }

    @Test
    fun hiddenLocationsDoNotChangeThePlan() {
        val open = setOf("famine", "mysticism-abounds")
        val first = pending("famine", open)
        val second = pending("mysticism-abounds", open)
        assertThat(first.viewForDecision(seat)).isEqualTo(second.viewForDecision(seat))
        assertThat(choose(first)).isEqualTo(choose(second))
    }

    @Test
    fun postponesMedicalReliefUntilAfterTheReligiousAdvanceAtZeroMisery() {
        val state = position("AF", 50)
        assertThat(choose(state, "buy-advance B")).isEqualTo("buy-advance E")
        assertThat(choose(apply(state))).isEqualTo("buy-advance B")
    }

    @Test
    fun keepsCashForTheHolyIndulgenceShortfall() {
        val base = position("", 30)
        val rival = PlayerId("p2")
        val players =
            base.players +
                (seat to
                    base
                        .playerState(seat)
                        .copy(poolTokens = 0, stockTokens = 36, misery = MiseryStep.THOUSAND)) +
                (rival to
                    base
                        .playerState(rival)
                        .copy(
                            advances =
                                PlayerAdvances(
                                    listOf(AdvanceAcquisition(AdvanceId.HOLY_INDULGENCE, 1))
                                )
                        ))
        val state = base.copy(players = players)
        val ordinary = "buy-advance N"
        val legal = BotObservations.from(state, seat)
        val limited =
            legal.copy(
                candidates =
                    legal.candidates.filter { it.command == ordinary || it.command == "pass" },
                advancePlanning = null,
            )
        val action =
            ExpertFinalPurchases.choose(state.viewForDecision(seat), limited, emptySet(), ordinary)
        assertThat(action).isEqualTo("pass")
    }

    @Test
    fun theSearchCanOnlyStartWithAnOfferedAction() {
        val state = position("ABDEFGHIJKLMNOPQRSTUVWYZ", 30)
        val legal = BotObservations.from(state, seat)
        val limited =
            legal.copy(
                candidates =
                    legal.candidates.filter {
                        it.command == "buy-advance C" || it.command == "pass"
                    },
                advancePlanning = null,
            )
        val action =
            ExpertFinalPurchases.choose(state.viewForDecision(seat), limited, emptySet(), "pass")
        assertThat(action).isEqualTo("buy-advance C")
    }

    @Test
    fun currentPolicyCanStartSearchingOnTheLikelyLastRound() {
        val state = position("ABDEFGHIJKLMNOPQRSTUVWYZ", 20).copy(endingTriggered = false)
        val view = state.viewForDecision(seat)
        val observation = BotObservations.from(state, seat)
        val action =
            ExpertFinalPurchases.choose(
                view,
                observation,
                emptySet(),
                "pass",
                anticipateEnding = true,
            )
        assertThat(action).isEqualTo("buy-advance X")

        val open = purchaseFixture(4, 50).viewForDecision(seat)
        assertThat(
                ExpertFinalPurchases.likelyLastRound(open.copy(currentEpoch = 2, deckRemaining = 1))
            )
            .isFalse()
        assertThat(
                ExpertFinalPurchases.likelyLastRound(open.copy(currentEpoch = 3, deckRemaining = 5))
            )
            .isTrue()
        assertThat(
                ExpertFinalPurchases.likelyLastRound(open.copy(currentEpoch = 3, deckRemaining = 7))
            )
            .isFalse()
    }

    private fun pending(card: String, unplayed: Set<String> = setOf(card)): GameState {
        val base = position("AIJ", 40)
        val other = PlayerId("p2")
        val players =
            base.players +
                (seat to base.playerState(seat).copy(misery = MiseryStep.TWO_HUNDRED_FIFTY)) +
                (other to
                    base
                        .playerState(other)
                        .copy(hand = listOf(HandCard("hidden", CardData.definition(card)))))
        val visible = CardData.all.map { it.id }.toSet() - unplayed
        return base.copy(
            players = players,
            currentEpoch = dev.aragos.aor.Epoch.THREE,
            publiclyDiscardedCards = visible,
        )
    }

    private fun position(letters: String, cash: Int): GameState {
        val base = purchaseFixture(count = 4, cash = cash)
        val advances =
            PlayerAdvances(letters.map { AdvanceAcquisition(AdvanceId.fromLetter(it), 1) })
        return base.copy(
            players = base.players + (seat to base.playerState(seat).copy(advances = advances)),
            endingTriggered = true,
        )
    }

    private fun choose(state: GameState, ordinary: String = "pass"): String {
        val observation = BotObservations.from(state, seat)
        val action =
            ExpertFinalPurchases.choose(
                state.viewForDecision(seat),
                observation,
                state.publiclyDiscardedCards,
                ordinary,
            )
        assertThat(observation.candidates.map { it.command }).contains(action)
        return checkNotNull(action)
    }

    private fun apply(state: GameState) =
        state.step(TextCodec.parseAction(choose(state), state, actor = seat))
}
