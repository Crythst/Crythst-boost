#!/usr/bin/env bash
#
# Builds the Crythst Boost JNI library for one or more platforms and copies
# the result into native/prebuilt/<os>/<arch>/ so Gradle can package it.
#
# Usage:
#   ./build-targets.sh                 # host only
#   ./build-targets.sh x86_64-unknown-linux-gnu
#   ./build-targets.sh --all           # every target available on this host
#
# Requirements:
#   - Rust (rustup) with the requested target installed
#   - Linux/Windows cross builds: `cross` (Docker) or a native toolchain
#   - Android: ANDROID_NDK_HOME (or ANDROID_HOME/ndk/<version>)
#   - macOS targets must be built on a macOS host with the Apple SDK
#
set -euo pipefail

cd "$(dirname "$0")"

CRATE="crythst-boost-jni"
OUT="prebuilt"

host_os() {
  case "$(uname -s)" in
    Linux*) echo linux ;;
    Darwin*) echo osx ;;
    MINGW*|MSYS*|CYGWIN*) echo windows ;;
    *) echo linux ;;
  esac
}

host_arch() {
  case "$(uname -m)" in
    x86_64|amd64) echo x86_64 ;;
    aarch64|arm64) echo arm64 ;;
    arm*) echo arm32 ;;
    i?86) echo x86 ;;
    *) echo x86_64 ;;
  esac
}

library_name() {
  case "$1" in
    windows) echo crythst_boost.dll ;;
    osx) echo libcrythst_boost.dylib ;;
    *) echo libcrythst_boost.so ;;
  esac
}

# target -> "os arch"
target_destination() {
  case "$1" in
    x86_64-unknown-linux-gnu) echo "linux x86_64" ;;
    aarch64-unknown-linux-gnu) echo "linux arm64" ;;
    armv7-unknown-linux-gnueabihf) echo "linux arm32" ;;
    x86_64-pc-windows-gnu|x86_64-pc-windows-msvc) echo "windows x86_64" ;;
    aarch64-pc-windows-msvc) echo "windows arm64" ;;
    x86_64-apple-darwin) echo "osx x86_64" ;;
    aarch64-apple-darwin) echo "osx arm64" ;;
    aarch64-linux-android) echo "android arm64-v8a" ;;
    armv7-linux-androideabi) echo "android armeabi-v7a" ;;
    i686-linux-android) echo "android x86" ;;
    x86_64-linux-android) echo "android x86_64" ;;
    *) return 1 ;;
  esac
}

android_ndk() {
  if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
    echo "$ANDROID_NDK_HOME"
    return
  fi
  if [[ -n "${ANDROID_HOME:-}" && -d "$ANDROID_HOME/ndk" ]]; then
    ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1
    return
  fi
  local sdk="$HOME/Android/Sdk/ndk"
  if [[ -d "$sdk" ]]; then
    ls -d "$sdk"/* 2>/dev/null | sort -V | tail -1
    return
  fi
}

configure_android() {
  local ndk
  ndk="$(android_ndk || true)"
  if [[ -z "$ndk" || ! -d "$ndk" ]]; then
    echo "Android NDK not found; skipping Android targets" >&2
    return 1
  fi
  local host_tag
  case "$(uname -s)-$(uname -m)" in
    Linux-x86_64) host_tag=linux-x86_64 ;;
    Linux-aarch64|Linux-arm64) host_tag=linux-x86_64 ;;
    Darwin-x86_64) host_tag=darwin-x86_64 ;;
    Darwin-arm64) host_tag=darwin-x86_64 ;;
    *) host_tag=linux-x86_64 ;;
  esac
  local bin="$ndk/toolchains/llvm/prebuilt/$host_tag/bin"
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android21-clang"
  export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$bin/armv7a-linux-androideabi21-clang"
  export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="$bin/i686-linux-android21-clang"
  export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android21-clang"
  return 0
}

ensure_target() {
  local target="$1"
  if ! rustup target list --installed | grep -qx "$target"; then
    echo "Installing Rust target $target"
    rustup target add "$target"
  fi
}

build_one() {
  local target="$1"
  local dest os arch
  dest="$(target_destination "$target")" || {
    echo "Unsupported target: $target" >&2
    return 1
  }
  read -r os arch <<<"$dest"

  if [[ "$target" == *android* ]]; then
    configure_android || return 0
  fi
  if [[ "$target" == *apple-darwin && "$(host_os)" != osx ]]; then
    echo "Skipping $target: macOS targets must be built on macOS" >&2
    return 0
  fi
  if [[ "$target" == *windows* && "$(host_os)" != windows && "$(host_os)" != linux ]]; then
    echo "Skipping $target on this host" >&2
    return 0
  fi

  ensure_target "$target"

  local runner=(cargo)
  if [[ "$target" != *android* ]]; then
    if [[ "$(host_os)-$(host_arch)" == "$os-$arch" ]]; then
      runner=(cargo)
    elif command -v cross >/dev/null 2>&1; then
      runner=(cross)
    fi
  fi

  echo "Building $target with ${runner[*]}"
  "${runner[@]}" build --release -p "$CRATE" --target "$target"

  local src="target/$target/release/$(library_name "$os")"
  if [[ ! -f "$src" ]]; then
    echo "Expected artifact not found: $src" >&2
    return 1
  fi
  local dst="$OUT/$os/$arch"
  mkdir -p "$dst"
  cp "$src" "$dst/"
  echo "  -> $dst/$(basename "$src")"
}

run_all() {
  local targets=(
    x86_64-unknown-linux-gnu
    aarch64-unknown-linux-gnu
    x86_64-pc-windows-gnu
    x86_64-apple-darwin
    aarch64-apple-darwin
    aarch64-linux-android
    armv7-linux-androideabi
    i686-linux-android
    x86_64-linux-android
  )
  for target in "${targets[@]}"; do
    build_one "$target" || true
  done
}

if [[ $# -eq 0 ]]; then
  # Host build. The exact triple avoids surprises with rustup default toolchains.
  case "$(host_os)-$(host_arch)" in
    linux-x86_64) build_one x86_64-unknown-linux-gnu ;;
    linux-arm64) build_one aarch64-unknown-linux-gnu ;;
    osx-x86_64) build_one x86_64-apple-darwin ;;
    osx-arm64) build_one aarch64-apple-darwin ;;
    windows-x86_64) build_one x86_64-pc-windows-msvc ;;
    *) build_one x86_64-unknown-linux-gnu ;;
  esac
elif [[ "$1" == "--all" ]]; then
  run_all
else
  for target in "$@"; do
    build_one "$target"
  done
fi
