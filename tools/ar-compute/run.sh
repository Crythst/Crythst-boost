#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
binary="${TMPDIR:-/tmp}/crythst-ar-compute"

gcc -O3 -march=native -D_GNU_SOURCE \
    -o "$binary" \
    "$root/tools/ar-compute/main.c" \
    -lEGL -lGL -lm

"$binary" "${1:-256}" "${2:-32768}" "${3:-5}" \
    "$root/tools/ar-compute/transform.comp"
