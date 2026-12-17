#!/usr/bin/env bash
# Scripted check: restore.sh --force must refuse an implicit target database.
# Needs no database and no PG client tools: the guard fires before any
# connection. Usage: scripts/db/test-restore-guard.sh   (exit 0 = all pass)
set -uo pipefail
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DUMP="$(mktemp)"; trap 'rm -f "$DUMP"' EXIT
fail=0
# Point at an unreachable host so a guard regression cannot touch a real DB.
run() { env -u PGDATABASE PGHOST=127.0.0.1 PGPORT=1 "$@"; }
check() { # name, expected-exit, must-match-stderr-regex, cmd...
    local name="$1" want="$2" re="$3"; shift 3
    local out rc; out="$("$@" 2>&1)"; rc=$?
    if [[ $rc -eq $want && $out =~ $re ]]; then echo "PASS: $name"
    else echo "FAIL: $name (exit $rc, wanted $want)"; echo "$out" | sed 's/^/    /'; fail=1; fi
}
check "--yes --force, no PGDATABASE -> refused (6)" 6 "explicitly named target" \
    run "$DIR/restore.sh" --yes --force "$DUMP"
check "--force alone, no PGDATABASE -> refused (6)" 6 "explicitly named target" \
    run "$DIR/restore.sh" --force "$DUMP"
check "--force with PGDATABASE set -> passes the guard" 1 "not a readable pg_dump|required command" \
    run PGDATABASE=scratch "$DIR/restore.sh" --yes --force "$DUMP"
check "--force with --database -> passes the guard" 1 "not a readable pg_dump|required command" \
    run "$DIR/restore.sh" --yes --force --database scratch "$DUMP"
check "no --force, no PGDATABASE -> guard not applied" 1 "not a readable pg_dump|required command" \
    run "$DIR/restore.sh" --yes "$DUMP"
exit $fail
