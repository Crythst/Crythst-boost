#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
mkdir -p runs/server
if [[ ! -f runs/server/eula.txt ]]; then
  echo 'eula=true' > runs/server/eula.txt
fi
if [[ ! -f runs/server/server.properties ]]; then
  cat > runs/server/server.properties <<'EOF'
online-mode=false
server-port=0
level-type=minecraft\:flat
generate-structures=false
spawn-protection=0
view-distance=4
simulation-distance=4
max-tick-time=-1
sync-chunk-writes=false
EOF
fi
sed -i 's/^server-port=.*/server-port=0/' runs/server/server.properties

LOG="${1:-/tmp/opencode/crythst-boost-autotest.log}"
./gradlew runServer -PautoTest=true --console=plain 2>&1 | tee "$LOG"
if grep -q "CRYTHST_BOOST_AUTOTEST PASSED" "$LOG"; then
  exit 0
fi
echo "Crythst Boost auto-test did not pass" >&2
tail -n 120 "$LOG" >&2
exit 1
