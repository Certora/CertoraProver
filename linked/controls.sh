#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
here=$(dirname "$0")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
if [[ $# == 1 ]]; then
    bash "$here/build.sh" "$1" "$tmp/linked.jar"
    set -- "$1" "$tmp/linked.jar"
fi
timeout -k 5 90 java -cp "$1:$2" linked.Controls
