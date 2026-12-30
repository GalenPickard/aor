package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.CardData
import dev.aragos.aor.Epoch
import dev.aragos.aor.GameState
import dev.aragos.aor.HandCard
import dev.aragos.aor.MapRule
import dev.aragos.aor.PlayerId
import dev.aragos.aor.ProvinceId
import dev.aragos.aor.ShippingCapability
import dev.aragos.aor.Stage
import dev.aragos.aor.TextCodec
import kotlin.test.Test

class ExpertMarketsTest {
    private val seat = PlayerId("p1")
    private val rival = PlayerId("p2")

    @Test
    fun twoAffordableSilkMarketsBeatOneExpensiveMarket() {
        val base = position(4, "silk")
        val small = setOf("place 2 valencia", "place 2 salonika")
        val move = choose(base, "place 4 aleppo", "place 2 valencia", "place 2 salonika", "pass")
        assertThat(small).contains(move)
        val after = base.step(TextCodec.parseAction(move, base, actor = seat))
        val other = small.first { it != move }
        assertThat(choose(after, other, "pass")).isEqualTo(other)
    }

    @Test
    fun theOriginalPreviewKeepsItsChoiceOfCommodity() {
        val offers = arrayOf("place 2 granada", "place 2 valencia", "pass")
        assertThat(choose(position(2, "metal"), *offers, version = EXPERT_PREVIEW_VERSION))
            .isEqualTo("place 2 granada")
        assertThat(choose(position(2, "silk"), *offers, version = EXPERT_PREVIEW_VERSION))
            .isEqualTo("place 2 valencia")
    }

    @Test
    fun theCardInHandCanChangeTheDestination() {
        val offers = arrayOf("place 2 granada", "place 2 valencia", "pass")
        // Valencia would add to an existing Silk market. Only the card in hand changes.
        fun market(card: String): GameState {
            val state = position(2, card)
            return state.copy(board = state.board.placeMarker(ProvinceId("salonika"), seat).board)
        }
        assertThat(choose(market("metal"), *offers)).isEqualTo("place 2 granada")
        assertThat(choose(market("silk"), *offers)).isEqualTo("place 2 valencia")
    }

    @Test
    fun privateCardsOfAnotherSeatDoNotChangeTheChoice() {
        val base = position(4)
        fun hidden(id: String): GameState {
            val hand = listOf(HandCard("rival-card", CardData.definition(id)))
            val other = base.playerState(rival).copy(hand = hand)
            return base.copy(players = base.players + (rival to other))
        }
        val silk = hidden("silk")
        val metal = hidden("metal")
        val offers = arrayOf("place 2 valencia", "place 2 granada")
        assertThat(BotObservations.from(silk, seat)).isEqualTo(BotObservations.from(metal, seat))
        assertThat(choose(silk, *offers)).isEqualTo(choose(metal, *offers))
    }

    @Test
    fun spareTokensCanSeedAMarketBeforeTheLastTurn() {
        val base = position(1)
        val finalTurn = base.copy(endingTriggered = true, deck = emptyList())
        assertThat(choose(base, "place 1 valencia", "pass")).isEqualTo("place 1 valencia")
        assertThat(choose(finalTurn, "place 1 valencia", "pass")).isEqualTo("pass")
    }

    @Test
    fun aSpareTokenCanDefendAnOwnedMarket() {
        val base = position(1)
        fun defend(market: String) =
            base.copy(board = base.board.placeMarker(ProvinceId(market), seat).board)
        assertThat(choose(defend("valencia"), "place 1 palma", "pass")).isEqualTo("place 1 palma")
        assertThat(choose(defend("marseilles"), "place 1 cagliari", "pass"))
            .isEqualTo("place 1 cagliari")
    }

    @Test
    fun anUnusedCathedralChangesTheEstimatedChanceForThatRivalOnly() {
        val base = position(4)
        val third = PlayerId("p3")

        fun odds(id: PlayerId): CathedralOdds {
            val owner = base.playerState(id)
            val advances = owner.advances.acquire(AdvanceId.CATHEDRAL, 1)
            val state = base.copy(players = base.players + (id to owner.copy(advances = advances)))
            return CathedralOdds(state.viewForDecision(seat), seat)
        }

        val defense = odds(rival)
        assertThat(defense.chance(listOf(rival), 0.6f)).isEqualTo(0f)
        assertThat(defense.chance(listOf(third), 0.6f)).isEqualTo(0.6f)
        assertThat(odds(seat).chance(listOf(rival), 0.6f)).isEqualTo(1f)
    }

    @Test
    fun aOneTokenAttackIsScoredAsCompetitionEvenWhenPlacementIsAnAlias() {
        val base = position(1)
        val player = base.playerState(seat)
        val enemy = base.playerState(rival)
        val advances = player.advances.acquire(AdvanceId.NATIONALISM, 1)
        val state =
            base.copy(
                board = base.board.replaceWithToken(ProvinceId("cagliari"), rival).board,
                players =
                    base.players +
                        (seat to player.copy(advances = advances)) +
                        (rival to enemy.copy(stockTokens = enemy.stockTokens - 1)),
            )
        assertThat(choose(state, "place 1 cagliari", "attack cagliari"))
            .isEqualTo("attack cagliari")
    }

    @Test
    fun theFullExpansionMenuWorksOnBothMapsAtEveryTableSize() {
        for (count in 3..6) {
            for (map in MapRule.entries) {
                val base = position(12, "silk", count)
                val state = base.copy(rules = base.rules.copy(map = map))
                val offers =
                    BotObservations.from(state, seat).candidates.map { it.command }.toTypedArray()
                val move = choose(state, *offers)
                assertThat(choose(state, *offers)).isEqualTo(move)
            }
        }
    }

    private fun position(pool: Int, card: String? = null, count: Int = 3): GameState {
        val base = purchaseFixture(count, cash = 80)
        val buyer = base.playerState(seat)
        val trader =
            buyer.copy(
                stockTokens = 36 - pool,
                poolTokens = pool,
                ships = ShippingCapability.SEAWORTHY_10,
                advances = buyer.advances.acquire(AdvanceId.SEAWORTHY_VESSELS, 1),
                hand = listOfNotNull(card?.let { HandCard("held-$it", CardData.definition(it)) }),
            )
        val deck =
            (CardData.epochOne + CardData.epochTwo)
                .map { it.id }
                .filterNot { it.startsWith("metal") || it.startsWith("silk") }
                .take(12)
        return base.copy(
            stage = Stage.EXPANSION,
            currentEpoch = Epoch.THREE,
            deck = deck,
            players = base.players + (seat to trader),
        )
    }

    /** Restrict a real projection to the legal offers under comparison. */
    private fun choose(
        state: GameState,
        vararg offered: String,
        version: String = EXPERT_VERSION,
    ): String {
        val view = state.viewForDecision(seat)
        val obs = BotObservations.from(state, seat)
        val candidates = obs.candidates.filter { it.command in offered }
        assertThat(candidates.map { it.command }).containsExactlyElementsIn(offered.toList())
        val planning = checkNotNull(obs.expansionPlanning)
        val menu =
            obs.copy(
                candidates = candidates,
                expansionPlanning =
                    planning.copy(steps = planning.steps.filterKeys { it in offered }),
            )
        val move =
            checkNotNull(ExpertExpansion.choose(view, menu, state.publiclyDiscardedCards, version))
        assertThat(offered.toList()).contains(move)
        return move
    }
}
