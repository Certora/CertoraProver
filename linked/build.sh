#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
prover=${1:?pass the 8.22.0-soro.4 JAR}
out=${2:?pass the output JAR path}
here=$(dirname "$0")
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
echo "8e686250de44327aa69e519b00b99c029f113bf4e5710b922d945efb8f154da7  $prover" | sha256sum -c
javac --release 21 -cp "$prover" -d "$classes" "$here"/{Frame,Ledger,Paths,Controls}.java
wasm-tools parse "$here/controls.wat" -o "$classes/linked/controls.wasm"
wasm-tools parse "$here/private.wat" -o "$classes/linked/private.wasm"
jar --create --no-manifest --date=2026-01-01T00:00:00Z --file "$out" -C "$classes" linked
{
    java -version 2>&1
    javac -version
    wasm-tools --version
    git -C "$here" rev-parse HEAD
    sha256sum "$prover" "$out"
} > "$out.provenance"
