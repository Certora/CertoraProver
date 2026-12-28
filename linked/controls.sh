#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
here=$(dirname "$0")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
bash "$here/build.sh" "$1" "$tmp/linked.jar"
wasm-tools parse "$here/controls.wat" -o "$tmp/controls.wasm"
java -cp "$1:$tmp/linked.jar" "$here/Controls.java" "$tmp/controls.wasm"
