#!/bin/sh
# Local human play in a dedicated preview checkout.
set -eu

cd "$(dirname "$0")/.."
umask 077
if [ ! -d node_modules ]; then
    npm ci --ignore-scripts --no-audit --no-fund
fi
./gradlew :ai:jsBrowserProductionLibraryDistribution :server:installDist
npm run build

export AOR_HTTP_HOST=127.0.0.1
export AOR_HTTP_PORT=${AOR_HTTP_PORT:-19876}
export AOR_WEB_DIR="$PWD/web/dist"
export AOR_DATA_DIR="$PWD/.aor-data/expert-preview"
export AOR_STORAGE=file
export AOR_AUTH_MODE=local
export AOR_EXPERT_POLICY=true
printf '\nOpen http://127.0.0.1:%s/ and choose Expert for each automated opponent.\n' "$AOR_HTTP_PORT"
printf 'Keep the game tab open. Press Control-C here to stop.\n'
exec ./server/build/install/server/bin/server
