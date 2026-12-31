package dev.aragos.aor.training

import com.fasterxml.jackson.databind.ObjectMapper
import dev.aragos.aor.DATA_VERSION
import dev.aragos.aor.MapRule
import dev.aragos.aor.RULES_VERSION
import dev.aragos.aor.RuleOptions
import dev.aragos.aor.ai.BotModels
import dev.aragos.aor.ai.CheckpointPolicy
import dev.aragos.aor.ai.EXPERT_PREVIEW_VERSION
import dev.aragos.aor.ai.EXPERT_VERSION
import dev.aragos.aor.ai.ExpertPolicy
import dev.aragos.aor.ai.MarketProfile
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.Executors
import kotlin.math.sqrt

/**
 * Paired matches against the December Hard controllers or the original Expert preview. Each seed
 * yields two complete games. Change one seat, or swap the two Experts in a duel. No private cards
 * enter the report.
 */
object ExpertMatch {
    internal data class Deal(
        val setup: TrainingConfiguration,
        val focal: Int,
        val opponent: Int? = null,
    )

    internal fun deals(allRules: Boolean): List<Deal> {
        val options =
            if (allRules)
                TrainingMatrix.stratified.flatMap { cfg ->
                    listOf(cfg, cfg.copy(rules = cfg.rules.copy(drawThreeKeepTwo = true))).filter {
                        it.rules.supportsInitialDeal(it.playerCount)
                    }
                }
            else
                MapRule.entries.flatMap { map ->
                    (3..6).map { count -> TrainingConfiguration(count, RuleOptions(map = map)) }
                }
        // One pass reaches every setup. One cycle visits every seat of every setup once.
        return buildList {
            for (rotation in 0..5) {
                for ((index, setup) in options.withIndex()) {
                    if (rotation < setup.playerCount) {
                        add(Deal(setup, (rotation + index / 8) % setup.playerCount))
                    }
                }
            }
        }
    }

    /** One deal per unordered pair of seats. Play both assignments from the same shuffle. */
    internal fun duels(allRules: Boolean): List<Deal> {
        val setups = deals(allRules).map { it.setup }.distinct()
        return buildList {
            for (left in 0..4) {
                for (right in (left + 1)..5) {
                    for (setup in setups) {
                        if (right < setup.playerCount) add(Deal(setup, left, right))
                    }
                }
            }
        }
    }

    internal fun checkpoint(count: Int): CheckpointPolicy {
        val (path, digest) =
            when (count) {
                3 ->
                    "aor-hard-2026-11-22-2/three-player-model.json" to
                        "353af76e3c9207ca7a93297189d3ea9d4be5c6e547cce657ef07215e3c9bb821"
                4 ->
                    "aor-hard-2026-11-30-1/four-player-model.json" to
                        "12b7cef88c5e98b7b55c7feb0d306f69070b8864f52d8c717166329b1778ed2e"
                5 ->
                    "aor-hard-2026-11-30-1/five-player-model.json" to
                        "0e69700e94e04036eddef447bb4b309ad8cdecdf085c89c1a5796afe004cb73e"
                6 ->
                    "aor-hard-2026-12-01-1/six-player-model.json" to
                        "c8cc0e77b70105d3e2c5fc892e6fcfd1692cda48c6dadbc6e0f389b596d49c64"
                else -> error("Unsupported player count $count")
            }
        val bytes = Files.readAllBytes(Path.of("web/public/assets/automata", path))
        check(
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) == digest
        )
        val item = ObjectMapper().readTree(bytes)
        require(item.required("dataVersion").textValue() == DATA_VERSION)
        require(item.required("rulesVersion").textValue() == RULES_VERSION)
        val weights =
            item.required("weights").properties().associate { it.key to it.value.doubleValue() }
        val model =
            BotModels.fromSerializedWeights(weights, item.required("schemaVersion").intValue())
        val profile =
            item
                .get("marketProfile")
                ?.takeUnless { it.isNull }
                ?.let {
                    MarketProfile(
                        it.required("markerScale").doubleValue(),
                        it.required("commodityScale").doubleValue(),
                        it.required("earlyShift").doubleValue(),
                        it.required("expansion").map { x -> x.doubleValue() },
                    )
                } ?: MarketProfile()
        return CheckpointPolicy(
            model,
            count,
            true,
            profile,
            item.path("lateTokenFloor").asBoolean(false),
        )
    }

    private data class Result(val control: Double, val expert: Double, val row: String)

    private fun SimulatedGame.seatScores(separator: String = "/"): String =
        scores.joinToString(separator) { it.total?.toString() ?: "CHAOS" }

    /** Duels swap the two Experts. All other comparisons change only the focal seat. */
    internal fun seats(
        deal: Deal,
        policy: CheckpointPolicy,
        rivals: String,
        focal: String,
    ): List<PublishedSeat> {
        val count = deal.setup.playerCount
        val hardVersion = ExpertPolicy.fallbackVersion(count)
        // In shared-opening games all seats use Expert to return, bid and choose capitals.
        val opening = if (rivals == "shared-opening") EXPERT_VERSION else hardVersion
        val hard = PublishedSeat(hardVersion, policy, opening)
        val expert = PublishedSeat(EXPERT_VERSION, policy)
        val preview = PublishedSeat(EXPERT_PREVIEW_VERSION, policy)
        val own =
            when (focal) {
                "hard" -> hard
                "preview" -> preview
                "expert" -> expert
                else -> error("Unknown focal policy $focal")
            }
        return List(count) { seat ->
            when {
                seat == deal.focal -> own
                seat == deal.opponent -> if (focal == "expert") preview else expert
                rivals == "preview" -> preview
                rivals == "expert" -> expert
                rivals == "mixed" && (seat - deal.focal + count) % count % 2 == 1 -> expert
                else -> hard
            }
        }
    }

    private fun match(
        deal: Deal,
        seed: Int,
        rivals: String,
        baseline: String,
        policy: CheckpointPolicy,
    ): Result {
        val count = deal.setup.playerCount
        val focal = deal.focal
        fun play(own: String): SimulatedGame =
            Simulation().play(deal.setup, seed, seats(deal, policy, rivals, own))
        val control = play(baseline)
        val candidate = play("expert")
        val other = deal.opponent
        if (other != null) {
            fun SimulatedGame.duelRow(expert: Int, preview: Int): String =
                listOf(
                        seed,
                        count,
                        deal.setup.id,
                        deal.setup.rules.drawThreeKeepTwo,
                        expert + 1,
                        preview + 1,
                        ExpertPolicy.fallbackVersion(count),
                        seatScores(","),
                        scores.indices.joinToString(",") { winShare(it).toString() },
                        scores.indices.joinToString(",") { rankReward(it).toString() },
                    )
                    .joinToString("\t")
            // Average each policy's two outcomes before computing the interval across deals.
            return Result(
                (control.winShare(focal) + candidate.winShare(other)) / 2,
                (candidate.winShare(focal) + control.winShare(other)) / 2,
                candidate.duelRow(focal, other) + "\n" + control.duelRow(other, focal),
            )
        }
        val row =
            listOf(
                    seed,
                    count,
                    deal.setup.id,
                    deal.setup.rules.drawThreeKeepTwo,
                    focal + 1,
                    rivals,
                    control.winShare(focal),
                    candidate.winShare(focal),
                    control.rankReward(focal),
                    candidate.rankReward(focal),
                    control.scores[focal].total ?: "CHAOS",
                    candidate.scores[focal].total ?: "CHAOS",
                    control.seatScores(),
                    candidate.seatScores(),
                )
                .joinToString("\t")
        return Result(control.winShare(focal), candidate.winShare(focal), row)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size <= 6) {
            "Arguments are firstSeed pairs workers [hard|mixed|expert|shared-opening|preview|duel] [all|basic] [hard|preview]"
        }
        val first = args.getOrNull(0)?.toInt() ?: 10_000_000
        val n = args.getOrNull(1)?.toInt() ?: 16
        val workers = args.getOrNull(2)?.toInt() ?: 2
        val rivals = args.getOrNull(3) ?: "hard"
        val rules = args.getOrNull(4) ?: "all"
        require(n > 0 && workers in 1..64 && first >= 0 && first <= Int.MAX_VALUE - n)
        require(
            rivals in setOf("hard", "mixed", "expert", "shared-opening", "preview", "duel") &&
                rules in setOf("all", "basic")
        )
        val duel = rivals == "duel"
        val baseline = args.getOrNull(5) ?: if (rivals == "preview" || duel) "preview" else "hard"
        require(!duel || baseline == "preview") { "Duels compare the two Experts" }
        require(baseline in setOf("hard", "preview"))
        require(rivals != "shared-opening" || baseline == "hard") {
            "Shared openings compare Expert against Hard"
        }
        val schedule = if (duel) duels(rules == "all") else deals(rules == "all")
        val checkpoints = (3..6).associateWith(::checkpoint)
        println(
            if (duel)
                "seed\tplayers\tsetup\tdrawThree\texpertSeat\tpreviewSeat\thardVersion\tscores\twins\tranks"
            else
                "seed\tplayers\tsetup\tdrawThree\tseat\trivals\t${baseline}Win\texpertWin\t${baseline}Rank\texpertRank\t${baseline}Score\texpertScore\t${baseline}Scores\texpertScores"
        )
        var referenceWins = 0.0
        var expert = 0.0
        var squared = 0.0
        val pool = Executors.newFixedThreadPool(workers)
        try {
            for (chunk in 0 until n step workers * 8) {
                (chunk until minOf(chunk + workers * 8, n))
                    .map { index ->
                        pool.submit<Result> {
                            val deal = schedule[index % schedule.size]
                            match(
                                deal,
                                first + index,
                                rivals,
                                baseline,
                                checkpoints.getValue(deal.setup.playerCount),
                            )
                        }
                    }
                    .forEach {
                        val result = it.get()
                        println(result.row)
                        referenceWins += result.control
                        expert += result.expert
                        val delta = result.expert - result.control
                        squared += delta * delta
                    }
            }
        } finally {
            pool.shutdownNow()
        }
        val delta = (expert - referenceWins) / n
        val error =
            if (n > 1) 1.96 * sqrt(((squared / n - delta * delta) / (n - 1)).coerceAtLeast(0.0))
            else Double.NaN
        System.err.printf(
            java.util.Locale.ROOT,
            "%d pairs %s. %s %.2f%%, Expert %.2f%%, change %+.2f percentage points.%n",
            n,
            if (duel) "with both Experts" else "versus $rivals",
            if (baseline == "preview") "Preview" else "Hard",
            100 * referenceWins / n,
            100 * expert / n,
            100 * delta,
        )
        if (n >= 100)
            System.err.printf(
                java.util.Locale.ROOT,
                "Approximate 95%% interval for the paired change [%.2f, %.2f] points.%n",
                100 * (delta - error),
                100 * (delta + error),
            )
    }
}
