#!/usr/bin/env bash
set -euo pipefail

log="$(mktemp)"
trap 'rm -f -- "$log"' EXIT

for delay_seconds in 30 60 0; do
    if bash ./gradlew --no-daemon --max-workers=2 --console=plain --info "$@" 2>&1 | tee "$log"; then
        exit 0
    else
        status=${PIPESTATUS[0]}
    fi

    if (( status == 0 )); then
        exit 1
    fi
    if (( delay_seconds == 0 )) || ! grep -Eq 'Received status code 429 from server' "$log"; then
        exit "$status"
    fi
    echo "Dependency repository returned HTTP 429. Retrying in $delay_seconds seconds."
    sleep "$delay_seconds"
done
