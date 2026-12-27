package dev.aragos.aor

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.ai.BotObservations
import kotlin.test.Test
import kotlinx.collections.immutable.toPersistentList

class InitiativePricingTest {
    private val venice = PlayerId("p1")
    private val genoa = PlayerId("p2")
    private val barcelona = PlayerId("p3")
    private val seats = listOf(venice, genoa, barcelona)
    private val zeroBids = seats.associateWith { 0 }

    @Test
    fun avoidsSpendingTheTreasuryWhenZeroAlreadyGoesFirst() {
        val pricing = policy()

        val bid = pricing["buy-tokens -100"]

        assertThat(bid).isEqualTo("buy-tokens 0")
    }

    @Test
    fun retainsTheExpansionPoolWhenCuttingAnAboveStockBid() {
        val pricing = policy()

        val bid = pricing["buy-tokens 100"]

        assertThat(bid).isEqualTo("buy-tokens 36")
    }

    @Test
    fun paysForFirstPlaceWhenRivalsHaveRevealedZeroAndWinTheTie() {
        val pricing = policy(previous = zeroBids)

        val bid = pricing["buy-tokens 0"]

        assertThat(bid).isEqualTo("buy-tokens -1")
    }

    @Test
    fun keepsZeroWhenTheActorChoseCapitalLastAndWinsTies() {
        val pricing = policy(previous = zeroBids, capitalOrder = seats.reversed())

        assertThat(pricing).doesNotContainKey("buy-tokens 0")
    }

    @Test
    fun avoidsPayingForPriorityWhenTheNextRivalCanSwapForward() {
        val advances =
            listOf(
                AdvanceId.WRITTEN_RECORD,
                AdvanceId.PRINTED_WORD,
                AdvanceId.MASTER_ART,
                AdvanceId.RENAISSANCE,
            )
        val pricing =
            policy(
                previous = zeroBids,
                barcelonaAdvances = PlayerAdvances(advances.map { AdvanceAcquisition(it, 1) }),
            )

        assertThat(pricing).doesNotContainKey("buy-tokens 0")
    }

    private fun policy(
        previous: Map<PlayerId, Int>? = null,
        capitalOrder: List<PlayerId> = seats,
        barcelonaAdvances: PlayerAdvances = PlayerAdvances(),
    ): Map<String, String> {
        val players = seats.map { Player(it, it.value) }
        val capitals = listOf("venice", "genoa", "barcelona")
        val game =
            GameState(
                header = GameHeader(players, venice),
                stage = Stage.TOKEN_PURCHASE,
                turnNumber = 2,
                capitalSelection = CapitalSelection(capitalOrder.toPersistentList()),
                players =
                    players.zip(capitals).associate { (player, capital) ->
                        player.id to
                            PlayerState(
                                player = player,
                                cash = 100,
                                capitalBid = 0,
                                capital = capital,
                                advances =
                                    if (player.id == barcelona) barcelonaAdvances
                                    else PlayerAdvances(),
                            )
                    },
            )
        val view = game.viewForDecision(venice).copy(pastTokenPurchases = listOfNotNull(previous))
        val observation = BotObservations.from(view, LegalChoices(), venice, "buy-tokens")
        return initiativePrices(observation, view, timing = null)
    }
}
