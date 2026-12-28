#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
prover=${1:?pass the 8.22.0-soro.3 JAR}
out=${2:?pass the output JAR path}
here=$(dirname "$0")
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
echo "2e1b48a010798d99f11dce939fec36764588e08b7ba31dadadbc4ee8de71cfe1  $prover" | sha256sum -c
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
