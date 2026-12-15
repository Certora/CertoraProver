#!/bin/bash
# Uploads the static tool binaries that ci/static-tool.sh built.
# Usage: ci/upload-static-tools.sh <dir>
# <dir> holds one folder <arch> per arch, with the files <tool> and <tool>.sha256.
# A tag or master build writes s3://prover-artifacts/static/<tool>/<arch>/<sha256>.
# Containers pins these files.
# Any other branch writes <branch>/static/<tool>/<arch>/<sha256>.
# ci/put-artifact.sh sets the delete tag, the metadata and the checksum.
# The key holds the sha256, so a 412 PreconditionFailed means that the same bytes are already there.
# The commit metadata is the first commit that built these bytes.
set -euo pipefail

if [ -n "${CIRCLE_TAG:-}" ] || [ "$CIRCLE_BRANCH" = master ]; then
    prefix=static
else
    prefix="$CIRCLE_BRANCH/static"
fi

for sha_file in "$1"/*/*.sha256; do
    folder="$(dirname "$sha_file")"
    tool="$(basename "$sha_file" .sha256)"
    "$(dirname "$0")/put-artifact.sh" "$folder/$tool" \
        "${prefix}/${tool}/$(basename "$folder")/$(cut -d ' ' -f 1 "$sha_file")"
done
