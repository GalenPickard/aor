package dev.aragos.aor

import com.fasterxml.jackson.databind.JsonNode
import dev.aragos.aor.ai.ExpertPolicy
import dev.aragos.aor.ai.PURCHASE_VERSION
import java.util.UUID

enum class PlaytestVersion {
    INCUMBENT,
    IMPROVED,
}

/** An acknowledged skip has neither rating nor comment. Difficulty runs from 1 (very easy) to 5. */
data class PlaytestResponse(
    val revision: Int,
    val skip: Boolean,
    val difficulty: Int?,
    val comment: String?,
) {
    init {
        require(revision > 0) { "A response requires the reviewed revision." }
        require(if (skip) difficulty == null && comment == null else difficulty in 1..5) {
            "Submit a difficulty from 1 to 5 or skip the whole survey."
        }
        require(
            comment == null ||
                (comment.length <= 2000 &&
                    '\u0000' !in comment &&
                    Charsets.UTF_8.newEncoder().canEncode(comment))
        ) {
            "Comments must be valid Unicode without nulls and at most 2,000 characters."
        }
    }
}

/**
 * Saved metadata for the retired purchase study. The successor ID allows rematch retries. Times are
 * Unix milliseconds except for the sum of client-reported worker durations.
 */
data class Playtest(
    val version: PlaytestVersion,
    val nextGameId: UUID,
    val rematchOf: UUID? = null,
    val response: PlaytestResponse? = null,
    val decisions: Int = 0,
    val thinkMillis: Long = 0,
    val finishedAt: Long? = null,
) {
    init {
        require(decisions >= 0 && thinkMillis in 0..decisions * 60_000L) {
            "Playtest timings require a count and at most one minute per decision."
        }
        require(finishedAt == null || finishedAt > 0) { "Expected a positive finish time." }
    }

    internal fun validate(game: StoredGame) {
        require(
            game.header.players.size in 3..4 && game.bots.size == game.header.players.size - 1
        ) {
            "Playtests require one human and two or three automated seats."
        }
        val policies = game.bots.values.map(AutomatedPlayer::policyVersion).distinct()
        require(
            policies.size == 1 &&
                !ExpertPolicy.supports(policies.single()) &&
                !StrategyQualification.usesStrategy(policies.single()) &&
                (policies.single() == PURCHASE_VERSION) == (version == PlaytestVersion.IMPROVED)
        ) {
            "Every opponent must use the assigned playtest version."
        }
        require(response == null || response.revision <= game.revision) {
            "A survey cannot reference a future revision."
        }
    }

    companion object {
        internal fun read(node: JsonNode): Playtest =
            Playtest(
                version = PlaytestVersion.valueOf(node.field("version").string()),
                nextGameId = GameDocuments.canonicalUuid(node.field("nextGameId").string()),
                rematchOf =
                    node["rematchOf"]?.takeUnless(JsonNode::isNull)?.let {
                        GameDocuments.canonicalUuid(it.string())
                    },
                response = node["response"]?.takeUnless(JsonNode::isNull)?.playtestResponse(),
                decisions = node.field("decisions").integer(),
                thinkMillis = node.field("thinkMillis").longInteger(),
                finishedAt = node["finishedAt"]?.takeUnless(JsonNode::isNull)?.longInteger(),
            )
    }
}

data class PlaytestView(val version: PlaytestVersion?)

internal fun StoredGame.playtestView(viewer: PlayerId?): PlaytestView? {
    if (viewer != header.creatorId || playtest == null) return null
    return PlaytestView(playtest.version.takeIf { playtestEnded() })
}

private fun StoredGame.playtestEnded(): Boolean =
    status == GameStatus.ABANDONED ||
        (status == GameStatus.ACTIVE && state().stage == Stage.FINISHED)

internal fun StoredGame.completedPlaytest(): Playtest {
    if (!playtestEnded()) throw ServiceFailure(409, "PLAYTEST_UNAVAILABLE")
    return playtest ?: throw ServiceFailure(409, "PLAYTEST_UNAVAILABLE")
}

/** A retry can acknowledge a stored response, but the study no longer accepts new answers. */
internal fun GameService.recoverPlaytestResponse(
    id: String,
    access: GameAccess,
    response: PlaytestResponse,
): PlaytestView {
    val game = store.read(id)
    authenticate(game, access)
    if (response.revision != game.revision) throw ServiceFailure(409, "STALE_REVISION")
    val study = game.completedPlaytest()
    if (study.response != response) throw ServiceFailure(409, "PLAYTEST_UNAVAILABLE")
    return PlaytestView(study.version)
}

internal fun GameService.withdrawPlaytest(id: String, access: GameAccess) {
    store.update(id) { game ->
        authenticate(game, access)
        game.copy(playtest = null)
    }
}

internal fun StoredGame.recordFinish(stage: Stage): StoredGame {
    if (playtest == null || stage != Stage.FINISHED) return this
    return copy(playtest = playtest.copy(finishedAt = System.currentTimeMillis()))
}
