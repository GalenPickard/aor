# Product scope

AoR supports complete asynchronous three-epoch Age of Renaissance games for 3–6 seats, all 64 cards
and final scoring. The visual table supports ordinary play; canonical commands support expert input,
reproducible reports and authorized history edits.

Acceptance requires deterministic replay, playable existing saves, atomic durable writes, audience-safe
views/history, explicit plan authorization and accessible desktop/phone play that preserves valid
work. Setup is protected; history edits are auditable. Cancellation/abandonment stop play and retain
permitted inspection; player abandonment requires unanimous consent and reveals no private values.
Detailed contracts belong to [engine](engine.md), [architecture](design.md), [UI](ui-design.md),
[rules](rules.md) and [commands](commands.md).

Hosted play uses Firebase and PostgreSQL, with a target of hundreds of games per month within
$25/month; production measurements must establish capacity. An existing Squarespace subdomain can
serve the app. [Deployment](deployment.md) owns operations; [follow-ups](follow-ups.md) owns launch checks.

New local and online games have 3–6 seats, with at least one human. Online human players
must register. The creator can add Hard or Expert opponents if enabled. Automated seats pause
when the creator is away. The creator’s browser can inspect bot hands and submit different legal
moves, so this mode is for solo or trusted casual play. Existing saves retain their controllers.
Purchase and Buy Card support private activity-scoped plans. Future-phase scripts, midgame controller
replacement, competitive bot hosting and fully offline authority remain deferred.
