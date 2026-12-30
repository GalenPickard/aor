package dev.aragos.aor.ai

import com.google.common.truth.Truth.assertThat
import dev.aragos.aor.AdvanceAcquisition
import dev.aragos.aor.AdvanceId
import dev.aragos.aor.BoardState
import dev.aragos.aor.CardData
import dev.aragos.aor.CardLeaderInPlay
import dev.aragos.aor.CardLeaderRole
import dev.aragos.aor.CardTurnEffects
import dev.aragos.aor.CardVoids
import dev.aragos.aor.Commodity
import dev.aragos.aor.CommodityAdjustment
import dev.aragos.aor.GameState
import dev.aragos.aor.HandCard
import dev.aragos.aor.LeaderId
import dev.aragos.aor.MiseryStep
import dev.aragos.aor.PlayerAdvances
import dev.aragos.aor.PlayerId
import dev.aragos.aor.ProvinceId
import dev.aragos.aor.Stage
import dev.aragos.aor.TextCodec
import dev.aragos.aor.TurnFlow
import kotlin.test.Test

class ExpertCardsTest {
    private val actor = PlayerId("p1")

    @Test
    fun playsProtectionBeforeMassMiseryAndArmsBeforeWar() {
        assertThat(command(position("mysticism-abounds", "enlightened-ruler")))
            .isEqualTo("play held-enlightened-ruler")
        assertThat(command(position("war", "armor"))).isEqualTo("play held-armor")
        assertThat(command(position("war"))).isEqualTo("pass")
        assertThat(command(position("long-bow", "armor"))).isEqualTo("play held-armor")
    }

    @Test
    fun holdsSpiceForAStrongerMarketAndNeverPassesAMandatoryFinalPlay() {
        assertThat(command(position("spice", turn = 1))).isEqualTo("pass")
        val board =
            BoardState()
                .placeMarker(ProvinceId("acre"), actor)
                .board
                .placeMarker(ProvinceId("alexandria"), actor)
                .board
        assertThat(command(position("spice", board = board)))
            .isEqualTo("play held-spice commodity spice")
        assertThat(command(position("cloth-wine", stage = Stage.FINAL_CARD_PLAY)))
            .startsWith("play held-cloth-wine")
    }

    @Test
    fun sellsBeforeAnAttackThatMustRemoveItsOnlyMarket() {
        val board = BoardState().placeMarker(ProvinceId("acre"), actor).board
        val game =
            position("spice", "pirates-vikings", board = board, stage = Stage.FINAL_CARD_PLAY)
        assertThat(command(game)).isEqualTo("play held-spice commodity spice")
    }

    @Test
    fun comparesFinalSalesAgainstTheNewLeadingScore() {
        val buyer = PlayerId("p2")
        val board =
            BoardState()
                .placeMarker(ProvinceId("florence"), actor)
                .board
                .placeMarker(ProvinceId("genoa"), buyer)
                .board
                .placeMarker(ProvinceId("venice"), buyer)
                .board
        val game = position("cloth-wine", board = board, cash = 30, stage = Stage.FINAL_CARD_PLAY)
        val finalRound =
            game.copy(
                adjustments = mapOf(Commodity.CLOTH to listOf(CommodityAdjustment.SHORTAGE)),
                players =
                    game.players +
                        mapOf(
                            actor to game.playerState(actor).copy(cash = 33),
                            buyer to game.playerState(buyer).copy(cash = 10),
                        ),
            )
        // Cloth would give us 53 but also lift the trailing rival to 55.
        assertThat(command(finalRound)).isEqualTo("play held-cloth-wine commodity wine")
    }

    @Test
    fun usesLeaderCreditWhenTheReducedPriceIsAffordable() {
        assertThat(command(position("dionysus-exiguus", cash = 1))).isEqualTo("pass")
        assertThat(command(position("dionysus-exiguus", cash = 25)))
            .isEqualTo("play held-dionysus-exiguus")
    }

    @Test
    fun chargesForAnExposedLeaderWhenBothRivalsCouldClaimIt() {
        val base = position("dionysus-exiguus", cash = 40)
        val display = CardLeaderInPlay(LeaderId.CHARLEMAGNE, PlayerId("p2"), CardLeaderRole.DISPLAY)
        val patrons = PlayerAdvances(listOf(AdvanceAcquisition(AdvanceId.PATRONAGE, 1)))
        val game =
            base.copy(
                effects = CardTurnEffects(leaders = listOf(display)),
                players =
                    base.players.mapValues { (id, player) ->
                        if (id == actor) player else player.copy(advances = patrons)
                    },
            )
        assertThat(command(game)).isEqualTo("play held-dionysus-exiguus protect 10")
    }

    @Test
    fun takesTheExtraCardWhenOffered() {
        val state =
            position(
                "timber",
                stage = Stage.BUY_CARD,
                advances =
                    PlayerAdvances(listOf(AdvanceAcquisition(AdvanceId.URBAN_ASCENDANCY, 1))),
            )
        assertThat(command(state)).isEqualTo("buy-card")
    }

    @Test
    fun discardsObsoleteArmsBeforeGivingUpALeader() {
        val game =
            position(
                    "armor",
                    "dionysus-exiguus",
                    stage = Stage.BUY_CARD,
                    advances = PlayerAdvances(listOf(AdvanceAcquisition(AdvanceId.MASTER_ART, 1))),
                )
                .copy(voids = CardVoids(armorAndStirrups = true))
        assertThat(command(game)).isEqualTo("discard-card held-armor")
    }

    @Test
    fun cancelsASurplusForAPlannedSaleAndKeepsTheShortageBonus() {
        val board =
            BoardState()
                .placeMarker(ProvinceId("acre"), actor)
                .board
                .placeMarker(ProvinceId("alexandria"), actor)
                .board
        val game = position("spice", stage = Stage.DRAW_CARD, board = board)
        fun adjustment(kind: CommodityAdjustment) =
            game.copy(adjustments = mapOf(Commodity.SPICE to listOf(kind)))
        assertThat(command(adjustment(CommodityAdjustment.SHORTAGE))).isEqualTo("pass")
        assertThat(command(adjustment(CommodityAdjustment.SURPLUS)))
            .isEqualTo("cancel-adjustment spice surplus")
    }

    @Test
    fun avoidsCertainChaosEvenWhenEveryRivalWouldBeEliminated() {
        val game = position("famine")
        val doomed =
            game.players.mapValues { (_, player) ->
                player.copy(misery = MiseryStep.THOUSAND)
            }
        assertThat(command(game.copy(players = doomed))).isEqualTo("pass")
    }

    @Test
    fun changingARivalsHiddenCardCannotChangeTheDecision() {
        val game = position("alchemists-gold")
        val rival = game.playerIds[1]
        fun withHidden(card: String): GameState {
            val other =
                game
                    .playerState(rival)
                    .copy(hand = listOf(HandCard("other", CardData.definition(card))))
            return game.copy(players = game.players + (rival to other))
        }
        assertThat(command(withHidden("timber"))).isEqualTo(command(withHidden("war")))
    }

    @Test
    fun reservesProtectionWithoutBlockingUnrelatedCards() {
        val game = position("religious-strife", "enlightened-ruler", "stirrups", "famine")
        val obs = BotObservations.from(game, actor)
        val view = game.viewForDecision(actor)
        val play = "play held-enlightened-ruler"
        val menu = checkNotNull(RulerTiming.options(view, obs, play))
        val actions = menu.candidates.map { it.command }
        assertThat(actions).containsExactly("pass", "play held-stirrups", "play held-famine")
        assertThat(actions).contains(ExpertPolicy.finish(view, obs, emptySet(), play))
        assertThat(ExpertPolicy.finish(view, obs, emptySet(), play, EXPERT_PREVIEW_VERSION))
            .isEqualTo(play)
    }

    @Test
    fun protectionCanBeUsedIfTheGameMightEndThisTurn() {
        val game = position("enlightened-ruler", "religious-strife")
        val obs = BotObservations.from(game, actor)
        val view = game.viewForDecision(actor)
        val play = "play held-enlightened-ruler"
        assertThat(ExpertPolicy.finish(view, obs, emptySet(), play)).isEqualTo("pass")

        val advanced =
            view.players.map {
                if (it.id == actor) it else it.copy(advances = AdvanceId.entries.take(23).toSet())
            }
        val lastTurns =
            listOf(
                view.copy(endingTriggered = true),
                view.copy(stage = Stage.FINAL_CARD_PLAY),
                view.copy(currentEpoch = 3, deckRemaining = 1),
                view.copy(players = advanced),
            )
        for (last in lastTurns) {
            assertThat(ExpertPolicy.finish(last, obs, emptySet(), play)).isEqualTo(play)
        }
        val forced = obs.copy(candidates = obs.candidates.filter { it.command != "pass" })
        assertThat(ExpertPolicy.finish(view, forced, emptySet(), play)).isEqualTo(play)
    }

    @Test
    fun usesProtectionForAHarmfulEventInTheLastEpoch() {
        val game = position("mysticism-abounds", "enlightened-ruler")
        val view = game.viewForDecision(actor)
        val obs = BotObservations.from(game, actor)
        val play = "play held-enlightened-ruler"
        assertThat(ExpertPolicy.finish(view, obs, emptySet(), play)).isEqualTo("pass")
        val late = view.copy(currentEpoch = 3, deckRemaining = 12)
        assertThat(ExpertPolicy.finish(late, obs, emptySet(), play)).isEqualTo(play)
    }

    @Test
    fun keepsEarlyArmsForContestedExpansionUnlessTheyAreUsefulNow() {
        fun select(vararg cards: String, turn: Int = 1): String {
            val game = position(*cards, turn = turn)
            val obs = BotObservations.from(game, actor)
            val view = game.viewForDecision(actor)
            val proposed = "play held-${cards.first()}"
            val action = checkNotNull(ExpertPolicy.finish(view, obs, emptySet(), proposed))
            game.step(TextCodec.parseAction(action, game, actor))
            return action
        }

        assertThat(select("armor")).isEqualTo("pass")
        assertThat(select("stirrups", "armor", turn = 2)).isEqualTo("pass")
        assertThat(select("armor", "war")).isEqualTo("play held-armor")
        assertThat(select("armor", "long-bow")).isEqualTo("play held-armor")
        assertThat(select("armor", turn = 3)).isEqualTo("play held-armor")
    }

    @Test
    fun militaryHoldLeavesRulerDecisionsForcedCommandsAndThePreviewAlone() {
        val game = position("armor", turn = 2)
        val proposed = "play held-armor"
        val view = game.viewForDecision(actor)
        val obs = BotObservations.from(game, actor)
        val forced = obs.copy(candidates = obs.candidates.filter { it.command != "pass" })
        assertThat(ExpertPolicy.finish(view, forced, emptySet(), proposed)).isEqualTo(proposed)
        assertThat(ExpertPolicy.finish(view, obs, emptySet(), proposed, EXPERT_PREVIEW_VERSION))
            .isEqualTo(proposed)

        val protected = position("armor", "enlightened-ruler", turn = 2)
        val other = BotObservations.from(protected, actor)
        assertThat(
                ExpertPolicy.finish(protected.viewForDecision(actor), other, emptySet(), proposed)
            )
            .isEqualTo(proposed)
    }

    private fun command(game: GameState): String {
        val input = BotObservations.from(game, actor)
        val selected = checkNotNull(ExpertCards.choose(game.viewForDecision(actor), input))
        assertThat(input.candidates.map { it.command }).contains(selected)
        game.step(TextCodec.parseAction(selected, game, actor))
        return selected
    }

    private fun position(
        vararg cards: String,
        turn: Int = 2,
        cash: Int = 25,
        board: BoardState = BoardState(),
        advances: PlayerAdvances = PlayerAdvances(),
        stage: Stage = Stage.PLAY_CARDS,
    ): GameState {
        val base = purchaseFixture(3, cash)
        val player =
            base
                .playerState(actor)
                .copy(
                    hand = cards.map { HandCard("held-$it", CardData.definition(it)) },
                    poolTokens = 0,
                    stockTokens = 36,
                    advances = advances,
                )
        return base.copy(
            stage = stage,
            turnNumber = turn,
            board = board,
            flow = TurnFlow(actor = actor, phaseStarted = true),
            players = base.players + (actor to player),
        )
    }
}
