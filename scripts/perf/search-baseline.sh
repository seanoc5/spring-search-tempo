#!/usr/bin/env bash
# =============================================================================
# search-baseline.sh - repeatable p50/p95/p99 latency for the search endpoints
# =============================================================================
# Usage:
#   scripts/perf/search-baseline.sh [--requests N] [--warmup N] [--queries FILE]
#                                   [--require-semantic] [--tsv FILE]
#
# Measures wall-clock latency (curl time_total, includes JSON transfer) of
#   fts      GET /api/search?q=
#   semantic GET /api/search/semantic?q=
#   hybrid   GET /api/search/hybrid?q=
# sequentially (one request at a time; this is a latency baseline, not a load
# test). Each endpoint gets WARMUP untimed requests, then N timed requests
# cycling through the query set.
#
# Corpus size (fs_file, fs_folder, content_chunks, chunks with embedding) is
# read from the database via psql and printed with the results, so numbers
# stay comparable across runs. If the DB cannot be queried the run aborts
# (exit 2) unless ALLOW_NO_CORPUS=1.
#
# semantic and hybrid need the Ollama embedding service to embed the query.
# They are marked SKIPPED (not measured) when /api/search/semantic/stats says
# the service is down, no chunk has an embedding, or a warm-up request fails.
# A timed request that returns a non-200 status is an error; any error makes
# the endpoint FAIL (latencies are computed from 200 responses only).
#
# Exit codes: 0 all measured endpoints within budget; 1 a p95 exceeded its
# budget or an endpoint had errors (or --require-semantic and one was skipped);
# 2 setup problem (app unreachable, bad auth, no DB stats).
#
# Environment (defaults):
#   BASE_URL=http://localhost:8085   AUTH=user:password
#   REQUESTS=50   WARMUP=10          (same as --requests / --warmup)
#   FTS_BUDGET_MS=200  SEMANTIC_BUDGET_MS=500  HYBRID_BUDGET_MS=500   (p95)
#   PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD  (dev defaults in ../db/lib.sh)
# =============================================================================
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../db/lib.sh
source "$SCRIPT_DIR/../db/lib.sh"
# Setup problems exit 2 (lib.sh die takes the code as $2, but prints all args).
setup_die() { printf 'ERROR: %s\n' "$1" >&2; exit 2; }

BASE_URL="${BASE_URL:-http://localhost:8085}"
AUTH="${AUTH:-user:password}"
REQUESTS="${REQUESTS:-50}"
WARMUP="${WARMUP:-10}"
FTS_BUDGET_MS="${FTS_BUDGET_MS:-200}"
SEMANTIC_BUDGET_MS="${SEMANTIC_BUDGET_MS:-500}"
HYBRID_BUDGET_MS="${HYBRID_BUDGET_MS:-500}"
QUERY_FILE=""
TSV_OUT=""
REQUIRE_SEMANTIC=0

# Default query set: single common words, a two-word AND, a phrase-ish and a
# rare term. Override with --queries FILE (one query per line).
DEFAULT_QUERIES=("spring" "kotlin" "search index" "database configuration" "error" "meeting notes" "invoice" "zzzunlikelyterm")

while [[ $# -gt 0 ]]; do
    case "$1" in
        --requests) [[ $# -ge 2 ]] || setup_die "--requests needs a number"; REQUESTS="$2"; shift 2 ;;
        --warmup) [[ $# -ge 2 ]] || setup_die "--warmup needs a number"; WARMUP="$2"; shift 2 ;;
        --queries) [[ $# -ge 2 ]] || setup_die "--queries needs a file"; QUERY_FILE="$2"; shift 2 ;;
        --tsv) [[ $# -ge 2 ]] || setup_die "--tsv needs a file"; TSV_OUT="$2"; shift 2 ;;
        --require-semantic) REQUIRE_SEMANTIC=1; shift ;;
        -h|--help) sed -n '2,/^# ====*$/p' "${BASH_SOURCE[0]}" | sed '1d;$d;s/^# \{0,1\}//'; exit 0 ;;
        *) setup_die "unknown argument: $1 (see --help)" ;;
    esac
done
[[ "$REQUESTS" =~ ^[1-9][0-9]*$ ]] || setup_die "REQUESTS must be a positive integer"
[[ "$WARMUP" =~ ^[0-9]+$ ]] || setup_die "WARMUP must be a non-negative integer"
require_cmd curl jq sort awk

QUERIES=()
if [[ -n "$QUERY_FILE" ]]; then
    [[ -f "$QUERY_FILE" ]] || setup_die "query file not found: $QUERY_FILE"
    while IFS= read -r line; do [[ -n "$line" ]] && QUERIES+=("$line"); done < "$QUERY_FILE"
else
    QUERIES=("${DEFAULT_QUERIES[@]}")
fi
[[ ${#QUERIES[@]} -gt 0 ]] || setup_die "empty query set"

TMPDIR_RUN="$(mktemp -d)"
trap 'rm -rf "$TMPDIR_RUN"' EXIT

# --- corpus stats (from the DB, not hand-written) -----------------------------
CORPUS=""
if command -v psql >/dev/null 2>&1 && CORPUS="$(q -F ' ' -c "
    SELECT (SELECT count(*) FROM fs_file),
           (SELECT count(*) FROM fs_folder),
           (SELECT count(*) FROM content_chunks),
           (SELECT count(*) FROM content_chunks WHERE embedding IS NOT NULL)" 2>"$TMPDIR_RUN/psql.err")" \
   && [[ -n "$CORPUS" ]]; then
    read -r N_FILES N_FOLDERS N_CHUNKS N_EMB <<< "$CORPUS"
else
    if [[ "${ALLOW_NO_CORPUS:-0}" == "1" ]]; then
        N_FILES="unknown"; N_FOLDERS="unknown"; N_CHUNKS="unknown"; N_EMB="unknown"
    else
        setup_die "cannot read corpus stats via psql ($PGUSER@$PGHOST:$PGPORT/$PGDATABASE): $(head -c 300 "$TMPDIR_RUN/psql.err" 2>/dev/null). Set PG* vars, or ALLOW_NO_CORPUS=1 to measure anyway."
    fi
fi

# --- app reachability ---------------------------------------------------------
http_code() { curl -s -m 30 -o /dev/null -w '%{http_code}' -u "$AUTH" "$@" 2>/dev/null || true; }
CODE="$(http_code -G --data-urlencode "q=spring" "$BASE_URL/api/search")"
case "$CODE" in
    200) ;;
    000|"") setup_die "app not reachable at $BASE_URL (start it with ./gradlew bootRun)" ;;
    401|403) setup_die "auth rejected (HTTP $CODE) for AUTH=${AUTH%%:*}:***" ;;
    *) setup_die "GET /api/search?q=spring returned HTTP $CODE at $BASE_URL; is this the tempo app?" ;;
esac

# --- semantic availability ----------------------------------------------------
SEM_SKIP=""
SEM_JSON="$(curl -s -m 30 -u "$AUTH" "$BASE_URL/api/search/semantic/stats" 2>/dev/null || true)"
if ! jq -e . >/dev/null 2>&1 <<< "$SEM_JSON"; then
    SEM_SKIP="could not read /api/search/semantic/stats"
elif [[ "$(jq -r '.embeddingServiceAvailable' <<< "$SEM_JSON")" != "true" ]]; then
    SEM_SKIP="embedding service (Ollama) unavailable"
elif [[ "$(jq -r '.chunksWithEmbedding // 0' <<< "$SEM_JSON")" == "0" ]]; then
    SEM_SKIP="no chunks have embeddings"
fi
SEM_MODEL="$(jq -r '.modelName // "n/a"' <<< "$SEM_JSON" 2>/dev/null || echo n/a)"

# --- measurement --------------------------------------------------------------
# timed_get PATH QUERY -> prints "<http_code> <ms>"
timed_get() {
    local out
    out="$(curl -s -m 60 -o /dev/null -u "$AUTH" -G --data-urlencode "q=$2" \
        -w '%{http_code} %{time_total}' "$BASE_URL$1" 2>/dev/null || echo "000 0")"
    awk '{printf "%s %.1f\n", $1, $2 * 1000}' <<< "$out"
}

# percentile FILE P -> nearest-rank percentile of a sorted numeric file
percentile() {
    sort -n "$1" | awk -v p="$2" '{a[NR]=$1} END {r=int((p/100)*NR); if ((p/100)*NR>r) r++; if (r<1) r=1; print a[r]}'
}

FAILED=0
RESULT_LINES=()
TSV_LINES=("endpoint\tstatus\tn\terrors\tp50_ms\tp95_ms\tp99_ms\tmax_ms\tbudget_p95_ms")

measure() {
    local name="$1" path="$2" budget="$3" skip="$4"
    local f="$TMPDIR_RUN/$name.ms" errs=0 i code ms qn=${#QUERIES[@]}
    : > "$f"
    if [[ -n "$skip" ]]; then
        RESULT_LINES+=("$(printf '%-9s SKIPPED  (%s)' "$name" "$skip")")
        TSV_LINES+=("$name\tSKIPPED\t0\t0\t\t\t\t\t$budget")
        if [[ $REQUIRE_SEMANTIC -eq 1 ]]; then FAILED=1; fi
        return 0
    fi
    for ((i = 0; i < WARMUP; i++)); do
        read -r code ms < <(timed_get "$path" "${QUERIES[i % qn]}")
        if [[ "$code" != "200" ]]; then
            RESULT_LINES+=("$(printf '%-9s SKIPPED  (warm-up request got HTTP %s; not recording)' "$name" "$code")")
            TSV_LINES+=("$name\tSKIPPED\t0\t0\t\t\t\t\t$budget")
            if [[ "$name" == "fts" || $REQUIRE_SEMANTIC -eq 1 ]]; then FAILED=1; fi
            return 0
        fi
    done
    for ((i = 0; i < REQUESTS; i++)); do
        read -r code ms < <(timed_get "$path" "${QUERIES[i % qn]}")
        if [[ "$code" == "200" ]]; then echo "$ms" >> "$f"; else errs=$((errs + 1)); fi
    done
    local n=$((REQUESTS - errs))
    if [[ $n -eq 0 ]]; then
        RESULT_LINES+=("$(printf '%-9s FAIL     all %d requests errored' "$name" "$REQUESTS")")
        TSV_LINES+=("$name\tFAIL\t0\t$errs\t\t\t\t\t$budget")
        FAILED=1
        return 0
    fi
    local p50 p95 p99 max status=PASS
    p50="$(percentile "$f" 50)"; p95="$(percentile "$f" 95)"; p99="$(percentile "$f" 99)"
    max="$(sort -n "$f" | tail -1)"
    if [[ $errs -gt 0 ]] || awk -v a="$p95" -v b="$budget" 'BEGIN{exit !(a>b)}'; then
        status=FAIL; FAILED=1
    fi
    RESULT_LINES+=("$(printf '%-9s %-8s %5d %6d %9s %9s %9s %9s %10s' "$name" "$status" "$n" "$errs" "$p50" "$p95" "$p99" "$max" "$budget")")
    TSV_LINES+=("$name\t$status\t$n\t$errs\t$p50\t$p95\t$p99\t$max\t$budget")
}

measure fts      "/api/search"          "$FTS_BUDGET_MS"      ""
measure semantic "/api/search/semantic" "$SEMANTIC_BUDGET_MS" "$SEM_SKIP"
measure hybrid   "/api/search/hybrid"   "$HYBRID_BUDGET_MS"   "$SEM_SKIP"

# --- report -------------------------------------------------------------------
log "# Search latency baseline"
log "date:        $(date -u +%Y-%m-%dT%H:%M:%SZ)"
log "host:        $(hostname) ($(nproc) cpus, $(awk '/MemTotal/ {printf "%.0f GB RAM", $2/1048576}' /proc/meminfo 2>/dev/null))"
log "cpu:         $(awk -F': ' '/model name/ {print $2; exit}' /proc/cpuinfo 2>/dev/null)"
log "git:         $(git -C "$SCRIPT_DIR" rev-parse --short HEAD 2>/dev/null || echo unknown)"
log "target:      $BASE_URL (db $PGHOST:$PGPORT/$PGDATABASE)"
log "corpus:      fs_file=$N_FILES fs_folder=$N_FOLDERS content_chunks=$N_CHUNKS chunks_with_embedding=$N_EMB"
log "embedding:   model=$SEM_MODEL"
log "method:      sequential, $WARMUP warm-up + $REQUESTS timed requests per endpoint, ${#QUERIES[@]} queries cycled"
log "queries:     $(printf '%s | ' "${QUERIES[@]}" | sed 's/ | $//')"
log ""
printf '%-9s %-8s %5s %6s %9s %9s %9s %9s %10s\n' endpoint status n errors p50_ms p95_ms p99_ms max_ms budget_p95
for l in "${RESULT_LINES[@]}"; do log "$l"; done

if [[ -n "$TSV_OUT" ]]; then
    printf '%b\n' "${TSV_LINES[@]}" > "$TSV_OUT"
    log ""; log "wrote $TSV_OUT"
fi

if [[ $FAILED -ne 0 ]]; then
    log ""; log "RESULT: FAIL (p95 over budget, request errors, or required endpoint skipped)"
    exit 1
fi
log ""; log "RESULT: PASS"
