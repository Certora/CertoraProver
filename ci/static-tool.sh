#!/bin/sh
# Builds one static musl binary of a Rust tool for the arch of this machine.
# Usage: ci/static-tool.sh <tool>
#   tool: tac_optimizer or Gimli-DWARF-JSONDump
# Run it from the repository root. The binary and its sha256 go to out/<arch>/.
# The image rust:1.95.0-alpine (with the package git) is the build environment.
set -eu

tool="$1"
case "$tool" in
    tac_optimizer)        crate=fried-egg ;;
    Gimli-DWARF-JSONDump) crate=scripts/Gimli-DWARF-JSONDump ;;
    *) echo "unknown tool: $tool" >&2; exit 1 ;;
esac

target="$(uname -m)-unknown-linux-musl"
out="$PWD/out/$(uname -m)"
mkdir -p "$out"

cd "$crate"
# SOURCE_DATE_EPOCH fixes __DATE__ and __TIME__ in C code (mimalloc).
# The path remaps remove the build paths from the binary.
SOURCE_DATE_EPOCH=315532800 \
RUSTFLAGS="--remap-path-prefix=${CARGO_HOME}=/cargo --remap-path-prefix=${PWD}=/src" \
    cargo build --locked --release --target "$target"

cp "target/${target}/release/${tool}" "$out/$tool"
cd "$out"
sha256sum "$tool" > "$tool.sha256"
cat "$tool.sha256"
