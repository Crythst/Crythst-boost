#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
spv="${TMPDIR:-/tmp}/crythst-ar-transform.spv"
glslangValidator -V "$root/tools/ar-vulkan/transform.comp" -o "$spv" >/dev/null
cargo run --offline --manifest-path "$root/tools/ar-vulkan/Cargo.toml" --release -- \
    "${1:-256}" "${2:-32768}" "${3:-3}" "$spv"
