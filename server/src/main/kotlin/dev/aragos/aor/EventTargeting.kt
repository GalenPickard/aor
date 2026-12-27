package dev.aragos.aor

import dev.aragos.aor.ai.BotCandidate
import dev.aragos.aor.ai.BotObservation
import java.util.Random

/**
 * Three-player responses for ordinary event plays. The worker chooses the card and timing. [seed]
 * is the worker's decision seed. Resolve each card's ties in public turn order so that candidate
 * enumeration and player identifiers cannot decide the target.
 */
internal class EventTargeting(
    observation: BotObservation,
    private val view: GameView,
    private val seed: Int,
) {
    private val actor = PlayerId(observation.playerId)
    val replacements =
        observation.candidates
            .filter { it.playerTarget != null }
            .groupBy(BotCandidate::group)
            .flatMap { (group, offers) ->
                val opponents = offers.filter { it.playerTarget != actor }
                val choice =
                    when (opponents.size) {
                        0 -> return@flatMap emptyList()
                        1 -> opponents.single().command
                        else -> choose(group, opponents)
                    }
                offers.filter { it.command != choice }.map { it.command to choice }
            }
            .toMap()

    private fun choose(group: String, opponents: List<BotCandidate>): String {
        val card = view.hand.single { group == "card.${it.reference}" }.definition.id
        val context = view.eventContext(actor, card)
        val scores = opponents.associateWith { candidate ->
            val id = checkNotNull(candidate.playerTarget) { "An event needs a rival." }
            val rival = view.players.single { it.id == id }
            val risk = threat(id)
            val play = CardPlay(card, CardChoice.PlayerChoice(id))
            when (val effect = CardRules.resolve(context, actor, play)) {
                is CardResolution.AlchemistLoss -> risk * effect.cash
                is CardResolution.CivilWar -> civilWar(context, effect, rival, risk)
                is CardResolution.WarBattle -> war(context, effect.war, rival, risk)
                else -> error("Unexpected player-targeted event $card.")
            }
        }
        val best = scores.values.max()
        val tied =
            scores
                .filterValues { it == best }
                .keys
                .sortedBy {
                    view.turnOrder.indexOf(it.playerTarget)
                }
        return tied[Random(seed.toLong()).nextInt(tied.size)].command
    }

    /** Discount damage against trailing rivals using their public score, income and hand size. */
    private fun threat(rival: PlayerId): Double {
        val horizon =
            when {
                view.stage == Stage.FINAL_CARD_PLAY -> 0
                view.endingTriggered -> 1
                else -> 5 - view.currentEpoch
            }
        var peak = Double.NEGATIVE_INFINITY
        var target = 0.0
        for (score in view.scores) {
            val total = score.total ?: continue
            if (score.player == actor) continue
            val player = view.players.single { it.id == score.player }
            val income = checkNotNull(player.income) { "An active rival needs an income quote." }
            val economy = horizon * income.ordinary + 10 * player.handCount
            val value = total + economy.toDouble()
            peak = maxOf(peak, value)
            if (player.id == rival) target = value
        }
        return 0.10 + 0.90 / (1 + (peak - target) / 120)
    }

    private fun civilWar(
        context: CardContext,
        civil: CardResolution.CivilWar,
        rival: PlayerView,
        risk: Double,
    ): Double {
        val losses = civil.losses
        val resources = minOf(losses.cash.toDouble(), 2.5 * losses.expansionTokens)
        val order =
            if (civil.moveLastAtExpansion && rival.id !in view.effects.civilWarVictims) {
                val places = view.turnOrder.lastIndex - view.turnOrder.indexOf(rival.id)
                minOf(5, rival.poolTokens) * places
            } else 0
        val owner = civil.capitalReduction?.owner
        val marker =
            when {
                owner == null -> 0.0
                owner == actor -> -15.0
                context.player(owner).isActive -> 15 * threat(owner)
                else -> 0.0
            }
        return risk * (resources + order + rival.miseryCost(1)) + marker
    }

    /**
     * Average all 36 dice pairs, including one possible reroll at unchanged military strength. The
     * loser chooses the provinces to cede, so only a generic marker value is credited.
     */
    private fun war(
        context: CardContext,
        battle: WarState,
        rival: PlayerView,
        risk: Double,
    ): Double {
        val self = view.players.single { it.id == actor }
        val canRepeat =
            (!context.finalCardPlay || view.turnOrder.last() != actor) &&
                MiseryRules.shift(self.misery, 1) != MiseryStep.CHAOS &&
                MiseryRules.shift(rival.misery, 1) != MiseryStep.CHAOS
        val marker =
            when {
                context.finalCardPlay -> 3.0
                context.epoch == Epoch.THREE -> 10.0
                else -> 16.0
            }
        var initial = 0.0
        var afterTie = 0.0
        var ties = 0
        for (dice in rolls) {
            var ownSteps = 1
            var otherSteps = 1
            var markets = 0.0
            when (val result = WarRules.roll(context, battle, dice)) {
                is WarResult.Tie -> ties++
                is WarResult.Victory -> {
                    val count = WarRules.requiredCessions(context, result)
                    val lostSteps = 2 + result.requiredTransfers - count
                    if (actor == result.winner) {
                        otherSteps = lostSteps
                        markets = marker * (minOf(self.stockMarkers, count) + risk * count)
                    } else {
                        ownSteps = lostSteps
                        markets = -marker * (count + risk * minOf(rival.stockMarkers, count))
                    }
                }
            }
            initial += markets + risk * rival.miseryCost(otherSteps) - self.miseryCost(ownSteps)
            if (canRepeat) {
                afterTie +=
                    markets + risk * rival.miseryCost(1 + otherSteps) -
                        self.miseryCost(1 + ownSteps)
            }
        }
        if (canRepeat) {
            initial +=
                ties * (afterTie / rolls.size - risk * rival.miseryCost(1) + self.miseryCost(1))
        }
        return initial / rolls.size
    }

    /** Dollar-equivalent loss, with a separate cost for elimination. */
    private fun PlayerView.miseryCost(spaces: Int): Double {
        val after = MiseryRules.shift(misery, spaces).value ?: return 800.0
        val before = checkNotNull(misery.value) { "An active player needs a misery value." }
        return (after - before).toDouble()
    }

    private companion object {
        val rolls = (1..6).flatMap { a -> (1..6).map { b -> WarDice(DieRoll(a), DieRoll(b)) } }
    }
}

/** Supply the engine with public facts and only the selected card from the acting seat's hand. */
private fun GameView.eventContext(actor: PlayerId, card: String): CardContext {
    val definitions = checkNotNull(catalog) { "An event requires the game catalog." }.provinces
    val provinces = definitions.associateBy(ProvinceDefinition::id)
    val overseas = board.filter { provinces[it.id]?.overseas != null }
    return CardContext(
        players =
            players.associate { player ->
                player.id to
                    CardPlayerContext(
                        cash = player.cash,
                        writtenCash = player.writtenCash,
                        poolTokens = player.poolTokens,
                        stockTokens = player.stockTokens,
                        advances = player.advances,
                        capital = definitions.single { it.capital == player.capital }.id,
                        misery = player.misery,
                        handCardIds = if (player.id == actor) setOf(card) else emptySet(),
                        ships = player.ships,
                        overseasPresence =
                            overseas
                                .filter { province ->
                                    province.marker?.owner == player.id ||
                                        province.tokens.any { it.owner == player.id }
                                }
                                .map(ProvinceView::id)
                                .toSet(),
                    )
            },
        markers =
            board
                .mapNotNull { province ->
                    province.marker?.let { marker ->
                        province.id to CardMarker(marker.owner, marker.side == PieceSide.COLOURED)
                    }
                }
                .toMap(),
        effects = effects,
        adjustments = adjustments,
        voids = voids,
        finalCardPlay = stage == Stage.FINAL_CARD_PLAY,
        turn = checkNotNull(turnNumber) { "An event requires an active turn." },
        epoch = Epoch.entries[currentEpoch - 1],
        tokenProvinces = board.filter { it.marker == null }.map(ProvinceView::id).toSet(),
        map = rules.map,
        provinces = provinces,
    )
}
