#!/usr/bin/env bash
# =============================================================================
# verify-restore.sh - prove a restored (or live) tempo database is usable
# =============================================================================
# Usage:
#   scripts/db/verify-restore.sh [--source-counts FILE]
#
# Checks (all must pass, exit 1 otherwise):
#   1. Row counts of fs_file, fs_folder, content_chunks, email_message; with
#      --source-counts FILE (the <dump>.counts sidecar written by backup.sh)
#      each count must equal the recorded one.
#   2. fts_vector on fs_file/content_chunks is a GENERATED tsvector column
#      (a plain-JPA bytea column here means essential-postgres-features.sql
#      was lost), and one full-text query succeeds.
#   3. The search_stats materialized view exists and refresh_search_stats()
#      (REFRESH ... CONCURRENTLY) succeeds.
#   4. The pgvector HNSW index on content_chunks.embedding exists and is valid,
#      and one K-NN query (ORDER BY embedding <=> vector LIMIT 5) succeeds.
#
# Connection: PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD (defaults in lib.sh).
# Writes only to search_stats (a refresh).
# =============================================================================
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

SOURCE_COUNTS=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --source-counts) [[ $# -ge 2 ]] || die "--source-counts needs a file"; SOURCE_COUNTS="$2"; shift 2 ;;
        -h|--help) sed -n '2,/^# ====*$/p' "${BASH_SOURCE[0]}" | sed '1d;$d;s/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown argument: $1 (see --help)" ;;
    esac
done
[[ -z "$SOURCE_COUNTS" || -f "$SOURCE_COUNTS" ]] || die "counts file not found: $SOURCE_COUNTS"
require_cmd psql

FAILED=0
pass() { log "PASS  $*"; }
fail() { log "FAIL  $*"; FAILED=$((FAILED + 1)); }

# Run a check that must exit 0; capture a one-line detail from its output.
check() {
    local label="$1" out; shift
    if out="$("$@" 2>&1)"; then pass "$label${out:+ ($out)}"; else fail "$label: ${out//$'\n'/ | }"; fi
}

log "Verifying ${PGDATABASE}@${PGHOST}:${PGPORT} as ${PGUSER}"
q -c "SELECT 1" >/dev/null || die "cannot connect to ${PGDATABASE}@${PGHOST}:${PGPORT}" 2

# 1. row counts -----------------------------------------------------------------
while IFS='=' read -r table count; do
    if [[ "$count" == "missing" ]]; then
        fail "table $table is missing"
        continue
    fi
    expected=""
    if [[ -n "$SOURCE_COUNTS" ]]; then
        expected="$(sed -n "s/^${table}=//p" "$SOURCE_COUNTS")"
    fi
    if [[ -z "$expected" ]]; then
        pass "rows $table = $count"
    elif [[ "$expected" == "$count" ]]; then
        pass "rows $table = $count (matches source)"
    else
        fail "rows $table = $count, source had $expected"
    fi
done < <(key_counts)

# 2. generated FTS columns + one FTS query ----------------------------------------
fts_generated() {
    local t="$1" r
    r="$(q -c "SELECT format_type(a.atttypid, NULL) || '/' || a.attgenerated::text
               FROM pg_attribute a
               WHERE a.attrelid = to_regclass('public.${t}') AND a.attname = 'fts_vector' AND NOT a.attisdropped")"
    [[ "$r" == "tsvector/s" ]] || { echo "fts_vector on ${t} is '${r:-absent}', expected tsvector/s (generated)"; return 1; }
    echo "$t.fts_vector generated tsvector"
}
check "generated FTS column fs_file" fts_generated fs_file
check "generated FTS column content_chunks" fts_generated content_chunks
check "FTS query search_full_text('test')" \
    q -c "SELECT count(*) || ' hit(s)' FROM search_full_text('test', 5, 0)"

# 3. materialized view ---------------------------------------------------------------
refresh_stats() {
    q -c "SELECT refresh_search_stats()" >/dev/null || return 1
    q -c "SELECT count(*) || ' row(s) in search_stats' FROM search_stats"
}
check "search_stats refresh (refresh_search_stats())" refresh_stats

# 4. pgvector --------------------------------------------------------------------------
ext_vector() {
    local r
    r="$(q -c "SELECT extversion FROM pg_extension WHERE extname = 'vector'")"
    [[ -n "$r" ]] || { echo "extension vector is not installed"; return 1; }
    echo "vector $r"
}
check "pgvector extension installed" ext_vector
hnsw_valid() {
    local r
    r="$(q -c "SELECT i.indexrelid::regclass::text FROM pg_index i
               JOIN pg_class c ON c.oid = i.indexrelid JOIN pg_am am ON am.oid = c.relam
               WHERE i.indrelid = to_regclass('public.content_chunks') AND am.amname = 'hnsw' AND i.indisvalid
               LIMIT 1")"
    [[ -n "$r" ]] || { echo "no valid hnsw index on content_chunks"; return 1; }
    echo "$r"
}
check "HNSW index on content_chunks.embedding is valid" hnsw_valid
check "vector K-NN query (<=>, k=5)" \
    q -c "SELECT count(*) || ' neighbour(s), ' || (SELECT count(*) FROM content_chunks WHERE embedding IS NOT NULL) || ' embedded chunk(s)'
          FROM (SELECT id FROM content_chunks WHERE embedding IS NOT NULL
                ORDER BY embedding <=> array_fill(0.001::real, ARRAY[1024])::vector(1024) LIMIT 5) k"

if (( FAILED > 0 )); then
    log "RESULT: FAILED ($FAILED check(s))"
    exit 1
fi
log "RESULT: all checks passed"
