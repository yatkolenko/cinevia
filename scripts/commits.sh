#!/usr/bin/env bash
set -euo pipefail
range=${1:-HEAD}
ok=1
pattern='^(feat|fix|docs|test|refactor|perf|build|ci|style|chore|revert)(\([a-z0-9._/-]+\))?!?: [a-zA-Z0-9].+$'
while IFS= read -r subject; do
    if ! [[ "$subject" =~ $pattern ]]; then
        printf 'Invalid commit subject: %s\n' "$subject" >&2
        ok=0
    fi
done < <(git log --no-merges --format=%s "$range")
test "$ok" = 1
