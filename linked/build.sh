#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
prover=${1:?pass the 8.22.0-soro.3 JAR}
out=${2:?pass the output JAR path}
here=$(dirname "$0")
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
javac --release 21 -cp "$prover" -d "$classes" "$here"/{Frame,Ledger,Paths}.java
jar --create --date=2026-01-01T00:00:00Z --file "$out" -C "$classes" linked
