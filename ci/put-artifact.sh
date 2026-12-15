#!/bin/bash
# Uploads one file to s3://prover-artifacts/<key>.
# Usage: ci/put-artifact.sh <file> <key>
# A tag or master build tags the object delete=false, so it stays for good.
# Any other branch tags it delete=true, so a lifecycle rule removes it.
# The object carries the commit as metadata and a SHA256 checksum.
# If the key exists, S3 refuses the write (412 PreconditionFailed). The script logs it and continues.
set -euo pipefail

if [ -n "${CIRCLE_TAG:-}" ] || [ "$CIRCLE_BRANCH" = master ]; then
    delete=false
else
    delete=true
fi

if err="$(aws s3api put-object --bucket prover-artifacts --key "$2" --body "$1" \
    --tagging "delete=$delete" --metadata "commit=$CIRCLE_SHA1" \
    --checksum-algorithm SHA256 --if-none-match '*' 2>&1 >/dev/null)"; then
    echo "uploaded s3://prover-artifacts/$2"
elif [[ "$err" == *PreconditionFailed* ]]; then
    echo "already there, not replaced (412 PreconditionFailed): s3://prover-artifacts/$2"
else
    echo "$err" >&2
    exit 1
fi
