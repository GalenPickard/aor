package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardData
import dev.aragos.aor.Epoch
import dev.aragos.aor.GameState
import dev.aragos.aor.HandCard
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerId
import dev.aragos.aor.ProvinceId
import dev.aragos.aor.ShippingCapability
import dev.aragos.aor.Stage
import dev.aragos.aor.TextCodec
import kotlin.test.Test

class ExpertFinalMarketsTest {
    private val seat = PlayerId("p1")
    private val rival = PlayerId("p2")
    private val silk = "place 2 valencia"
    private val grain = "place 2 sicily"

    @Test
    fun takesGrainToSurviveFamineDespitePressureFromLaterPlayers() {
        val game = expansion("silk", "famine", misery = MiseryStep.SEVEN_HUNDRED)
        assertThat(choose(game, silk, grain)).isEqualTo(grain)
        assertThat(choose(game.copy(endingTriggered = false), silk, grain)).isEqualTo(silk)
    }

    @Test
    fun waitsUntilOpposingPoolsAreSmallToOptimizeFinalProceeds() {
        val metal = "place 2 granada"
        val crowded = expansion("silk")
        assertThat(choose(crowded, metal, silk)).isEqualTo(metal)
        assertThat(choose(expansion("silk", opposingPool = 5), metal, silk)).isEqualTo(silk)
    }

    @Test
    fun excludesAGrainAttackThatAnUnusedCathedralCanDefeat() {
        val base = expansion("silk", "famine", misery = MiseryStep.SEVEN_HUNDRED)
        val defender = base.playerState(rival)
        val game =
            base.copy(
                board = base.board.placeMarker(ProvinceId("sicily"), rival).board,
                players =
                    base.players +
                        (rival to
                            defender.copy(
                                advances = defender.advances.acquire(AdvanceId.CATHEDRAL, 1)
                            )),
            )
        assertThat(choose(game, silk, "attack sicily")).isEqualTo(silk)
        val used = game.copy(flow = game.flow.copy(cathedralUses = setOf(rival to seat)))
        assertThat(choose(used, silk, "attack sicily")).isEqualTo("attack sicily")
    }

    @Test
    fun swappingUnseenCardsCannotChangeTheDecision() {
        val base = expansion("silk", misery = MiseryStep.FIVE_HUNDRED)
        val unseen = setOf("silk", "timber", "famine")
        fun hidden(id: String): GameState =
            base.copy(
                publiclyDiscardedCards = CardData.all.map { it.id }.toSet() - unseen,
                players =
                    base.players +
                        (rival to
                            base
                                .playerState(rival)
                                .copy(hand = listOf(HandCard("other", CardData.definition(id))))),
            )
        assertThat(choose(hidden("famine"), silk, grain)).isEqualTo(grain)
        assertThat(choose(hidden("timber"), silk, grain)).isEqualTo(grain)
    }

    private fun expansion(
        vararg hand: String,
        opposingPool: Int = 24,
        misery: MiseryStep = MiseryStep.ZERO,
    ): GameState {
        val base = purchaseFixture(3, 80, misery)
        return base.copy(
            stage = Stage.EXPANSION,
            currentEpoch = Epoch.THREE,
            endingTriggered = true,
            players =
                base.players.mapValues { (id, player) ->
                    if (id != seat)
                        player.copy(stockTokens = 36 - opposingPool, poolTokens = opposingPool)
                    else
                        player.copy(
                            ships = ShippingCapability.SEAWORTHY_10,
                            advances = player.advances.acquire(AdvanceId.SEAWORTHY_VESSELS, 1),
                            hand = hand.map { HandCard("held-$it", CardData.definition(it)) },
                        )
                },
        )
    }

    private fun choose(game: GameState, incumbent: String, alternative: String): String {
        val offered = setOf(incumbent, alternative)
        val obs = BotObservations.from(game, seat)
        val plan = checkNotNull(obs.expansionPlanning)
        val menu =
            obs.copy(
                candidates = obs.candidates.filter { it.command in offered },
                expansionPlanning = plan.copy(steps = plan.steps.filterKeys { it in offered }),
            )
        assertThat(menu.candidates.map { it.command }.toSet()).isEqualTo(offered)
        val choice =
            ExpertFinalMarkets.choose(
                game.viewForDecision(seat),
                menu,
                game.publiclyDiscardedCards,
                incumbent,
            )
        game.step(TextCodec.parseAction(choice, game, seat))
        return choice
    }
}
