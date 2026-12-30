#!/bin/sh
# Local human play in a dedicated checkout.
set -eu

cd "$(dirname "$0")/.."
umask 077
if ! node -e 'const [m,n]=process.versions.node.split(".").map(Number); process.exit(m>24 || (m===24 && n>=12) ? 0 : 1)' 2>/dev/null ||
   ! command -v npm >/dev/null; then
    echo 'Install Node 24.12 or later with npm and run this script again.' >&2
    exit 1
fi
if [ -z "${JAVA_HOME:-}" ] && ! command -v java >/dev/null; then
    echo 'Install JDK 21 and set JAVA_HOME or add its bin directory to PATH.' >&2
    exit 1
fi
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
printf '\nOpen http://127.0.0.1:%s/ and choose “Set up solo play against two Experts”.\n' "$AOR_HTTP_PORT"
printf 'Keep the game tab open. Press Control-C here to stop.\n'
exec ./server/build/install/server/bin/server
