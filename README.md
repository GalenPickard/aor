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
