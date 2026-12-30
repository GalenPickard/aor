package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.AdvanceAcquisition
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.BoardState
import dev.aragos.aor.CardData
import dev.aragos.aor.Commodity
import dev.aragos.aor.EventId
import dev.aragos.aor.GameState
import dev.aragos.aor.GameView
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerAdvances
import dev.aragos.aor.PlayerId
import dev.aragos.aor.WarState
import kotlin.test.Test

class ExpertCalamityTest {
    private val seat = PlayerId("p1")
    private val all = CardData.all.map { it.id }.toSet()

    private fun position(owned: String, misery: MiseryStep): GameState {
        val state = purchaseFixture(4, 40, misery)
        val advances = PlayerAdvances(owned.map { AdvanceAcquisition(AdvanceId.fromLetter(it), 1) })
        return state.copy(
            players = state.players + (seat to state.playerState(seat).copy(advances = advances)),
            board = BoardState(),
        )
    }

    private fun choose(
        state: GameState,
        threat: EventId? = null,
        view: GameView = state.viewForDecision(seat),
        active: Boolean = true,
        preview: Boolean = false,
        proposal: String = "pass",
    ): String? =
        ExpertFinalPurchases.choose(
            view,
            BotObservations.from(state, seat),
            if (threat == null) all else all - threat.cardId,
            proposal,
            anticipateEnding = !preview,
            anticipateEvents = active,
        )

    @Test
    fun plansOnlyIfFamineIsOutstandingAndSevereEnough() {
        val state = position("A", MiseryStep.SEVEN_HUNDRED)
        val threat = EventId.FAMINE
        assertThat(choose(state, threat)).isEqualTo("buy-advance B")
        assertThat(choose(state)).isEqualTo("pass")
        assertThat(choose(state, threat, preview = true)).isEqualTo("pass")
        assertThat(choose(state, threat, active = false)).isEqualTo("pass")
        val grain =
            state.viewForDecision(seat).catalog!!.provinces.first {
                Commodity.GRAIN in it.commodities
            }
        val fed = state.copy(board = state.board.placeMarker(grain.id, seat).board)
        assertThat(choose(fed, threat)).isEqualTo("pass")
        assertThat(choose(position("AIJK", MiseryStep.SEVEN_HUNDRED), threat)).isEqualTo("pass")
    }

    @Test
    fun countsAffordableTierReliefAndNewWorldBeforeTheNextEvent() {
        val state = position("AFINRV", MiseryStep.SEVEN_HUNDRED)
        val view = state.viewForDecision(seat)
        val threat = EventId.FAMINE
        assertThat(choose(state, threat, view.copy(reliefRatingAvailable = 59)))
            .isEqualTo("buy-advance B")
        assertThat(choose(state, threat, view.copy(reliefRatingAvailable = 60))).isEqualTo("pass")
        val annual = position("ARSTU", MiseryStep.SEVEN_HUNDRED)
        assertThat(choose(annual, threat)).isEqualTo("pass")
    }

    @Test
    fun includesOngoingWarAndAllowsCurrentRulerProtectionToExpire() {
        val state = position("A", MiseryStep.SIX_HUNDRED)
        val view = state.viewForDecision(seat)
        val threat = EventId.MYSTICISM_ABOUNDS
        assertThat(choose(state, threat)).isEqualTo("pass")
        val fighting =
            view.copy(
                activeWar = WarState(seat, PlayerId("p2"), 1),
                effects = view.effects.copy(enlightenedRulers = setOf(seat)),
            )
        assertThat(choose(state, threat, fighting)).isEqualTo("buy-advance B")
        for (end in
            listOf(
                fighting.copy(endingTriggered = true),
                fighting.copy(currentEpoch = 3, deckRemaining = 1),
            )) {
            assertThat(choose(state, threat, end))
                .isEqualTo(choose(state, threat, end, active = false))
        }
    }

    @Test
    fun countsNewReligionAndChecksWhenTheDeckIntroducesStrife() {
        val state = position("AF", MiseryStep.EIGHT_HUNDRED)
        val view = state.viewForDecision(seat)
        val offer = "buy-advance E"
        val threat = EventId.RELIGIOUS_STRIFE
        assertThat(choose(state, threat, view.copy(currentEpoch = 1), proposal = offer))
            .isEqualTo(offer)
        assertThat(choose(state, threat, view.copy(currentEpoch = 2), proposal = offer))
            .isNotEqualTo(offer)
    }

    @Test
    fun coversAllFiveCommerceAdvancesAndMovesWarWithTheDeck() {
        val trade = position("AIJKLM", MiseryStep.SIX_HUNDRED)
        assertThat(choose(trade, EventId.REVOLUTIONARY_UPRISINGS)).isEqualTo("buy-advance B")
        val war = position("A", MiseryStep.NINE_HUNDRED)
        val view = war.viewForDecision(seat).copy(currentEpoch = 1)
        val modified = view.copy(rules = view.rules.copy(deckModification = true))
        assertThat(choose(war, EventId.WAR, view)).isEqualTo("buy-advance B")
        assertThat(choose(war, EventId.WAR, modified)).isEqualTo("pass")
    }
}
