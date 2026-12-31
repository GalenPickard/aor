# Age of Renaissance

Complete, replayable three-epoch games for 3–6 players: Kotlin Multiplatform rules, Ktor authority
and persistence, React table, and experimental automated opponents.

## Play the Expert preview

New games on this branch use `aor-expert-1` when you choose **Expert**.
It learned from complete games against Hard, previous Experts and other copies of itself.
You need Git, JDK 21 and Node 24.12 or later with npm on macOS or Linux.
The first build downloads dependencies. The game and its opponents run on your CPU.

```sh
git clone --single-branch --branch galen.pickard/expert-preview https://github.com/GalenPickard/aor.git aor-expert
cd aor-expert
./scripts/play-expert.sh
```

1. Open [the local table](http://127.0.0.1:19876/) and choose **Set up solo play against two Experts**.
2. Edit your name if you like. Choose **Create game**, then **Open seat**.
3. Bookmark the full private player link, including everything after `#`. Anyone with
   this link can take your seat.
4. Keep your seat tab and terminal open. When the table pauses for agreements, choose
   **Let opponents play** to continue. To skip these pauses in solo games, open
   **Game options** at the table and select **Always decline agreement offers**.

You can mix Hard, Expert and additional human players in the setup form. Use
automated opponents for trusted play. The creator can inspect their hands and
proposed moves, including sealed bids, and submit a different legal move. Expert
cannot see your private hand or unrevealed bids.

To study a move, select **Pause after each automated opponent’s phase** at the table.
Choose **Resume automated opponents** when you’re ready to continue.

The launcher builds the site and runs a single local game server. This address
works only on the computer running it. Use Control-C to stop. Run the script again
to resume and open your saved private player link. Preview saves
are isolated in `.aor-data/expert-preview`. You can change the port with
`AOR_HTTP_PORT=19877 ./scripts/play-expert.sh`.

If you already cloned this branch, stop the server, run `git pull --ff-only` from
`aor-expert` and restart `./scripts/play-expert.sh`. Reload the browser tab and
**start a new game** to use the new Expert. Games created with the original preview keep playing that version.

[How Expert plays](docs/design.md#expert-decisions) · [Compare Expert with Hard or the original preview](docs/contributing.md#expert-matches)

## Automated match results

One new Expert earned **93.55%** of the wins against Hard across 12,000 deals.

Each entry gives the win share of **one seat** against the rivals named in the column.
For example, in a six-player game, Expert vs Hard means one new Expert and five Hard
opponents. Tied winners split a win.

| Players | Hard vs Hard | New Expert vs Hard | New Expert vs original Expert |
|---:|---:|---:|---:|
| 3 | 34.03% | 98.09% | 50.00% |
| 4 | 23.56% | 95.23% | 37.60% |
| 5 | 19.97% | 94.20% | 24.55% |
| 6 | 17.00% | 88.48% | 26.52% |
| All | 22.68% | 93.55% | 33.14% |

For the table above, we also replayed each deal with the selected seat using its rivals’ policy.

- Against Hard on 12,000 deals, the upgrade from Hard gained 70.87 percentage points
  (95% interval 70.02 to 71.72).
  On the first 4,000 of these deals, the original Expert earned 92.01% and the
  new Expert earned 93.78%. The gain was 1.76 points (95% interval 0.73 to 2.80).
- At tables of original Experts on 4,000 different deals, the selected seat went from
  22.39% to 33.14%. The gain was 10.75 points (95% interval 8.87 to 12.63).
- Against a table of new Experts, Hard won just twice in 4,000 games. Comparing the
  two Experts in that same seat on those deals, the original earned 14.06% of wins
  and the new Expert earned 23.68%.
- On another 6,000 deals, every seat used the new Expert through capital selection.
  When all rivals switched to Hard, the seat that kept Expert earned 85.44% of the wins.

With both Experts at the same table, the new Expert earned **60.04%** of the wins and the
[original Expert](https://github.com/GalenPickard/aor/commit/f78de093ac28705f37a14fcc5d25782f62f73d39)
earned **39.19%**. Hard seats shared the rest. The Experts swapped seats and replayed
each of 3,664 deals, for 7,328 games. The gap was 20.85 percentage points
(approximate 95% interval 18.63 to 23.07). The new Expert entered Chaos in
3.82% of games, compared with 11.12% for the original.

The deals were held out of training and policy selection. Each comparison covers all 228
legal setups across both maps. In each setup the tests cover each seat equally often,
or each pair of seats for the same-table comparison. Larger tables contribute more
deals to the totals. Gains and intervals use unrounded paired differences by deal.
Both Hard and the original
Expert appeared during training. These results do not measure strength against humans.

<details>
<summary>Reproduce the scores</summary>

Each command reproduces one comparison. For a quick check with eight deals, change the
second number inside the quotes to 8. The third number is the parallel worker count.

```sh
./gradlew -q :training:expertMatch --args="150000000 3664 4 duel all" > duel.tsv
./gradlew -q :training:expertMatch --args="60000000 12000 4 hard all" > hard.tsv
./gradlew -q :training:expertMatch --args="140000000 4000 4 preview all" > preview.tsv
./gradlew -q :training:expertMatch --args="60000000 4000 4 hard all preview" > versions.tsv
./gradlew -q :training:expertMatch --args="70000000 4000 4 expert all" > hard-vs-experts.tsv
./gradlew -q :training:expertMatch --args="70000000 4000 4 expert all preview" > expert-rivals.tsv
./gradlew -q :training:expertMatch --args="80000000 6000 4 shared-opening all" > opening.tsv
```

</details>

## Run locally

Use JDK 21 and Node 26 LTS. From the repository root:

```sh
npm install
./gradlew :ai:jsBrowserProductionLibraryDistribution
./gradlew :server:run
```

In another terminal, `npm start`, then open <http://localhost:5173>. Vite proxies Ktor on
`127.0.0.1:8080`. The IDE's **web** configuration runs the same npm command.
File storage defaults to `.aor-data/`; use one server per directory. `AOR_DATA_DIR` selects an
absolute path; `AOR_HTTP_PORT` changes the port. Keep private player links: lost credentials
cannot be recovered. Hosted play uses Firebase accounts and PostgreSQL.

When creating a local or hosted game, add an automated opponent and choose **Hard** or
**Expert** for each seat. Keep the creator's table open to run them. Expert includes a
[policy trained in self-play](docs/design.md#expert-decisions) and needs no GPU or model service.
See [paired matches](docs/contributing.md#expert-matches) to measure it against Hard.

## Find the owner

Read only the guide relevant to the change; detailed rules and syntax are lookup references.

| Area | Code | Guide |
| --- | --- | --- |
| Setup, checks, training | Build files, `scripts/` | [Contributing](docs/contributing.md) |
| Rules, replay, catalogs (JVM/JS) | `core/` | [Engine](docs/engine.md), [rules](docs/rules.md), [commands](docs/commands.md) |
| Authority, privacy, storage, history | `server/` | [Architecture](docs/design.md) |
| Table and map | `web/` | [UI](docs/ui-design.md), [maps](docs/map-design.md) |
| Opponent policies / offline simulation | `ai/`, `training/` | [Engine](docs/engine.md#opponent-policies), [training](docs/contributing.md#opponent-training) |
| Hosting, release, recovery | `deployment/`, `render.yaml` | [Deployment](docs/deployment.md) |
| Goals / outstanding work | | [Scope](docs/requirements.md), [follow-ups](docs/follow-ups.md) |

[AGENTS.md](AGENTS.md) owns repository conventions. For quick feedback:

```sh
npm test --workspace web
./gradlew :core:jvmTest :server:fastTest checkKotlinFormat
```
