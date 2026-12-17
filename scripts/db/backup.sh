#!/usr/bin/env bash
# =============================================================================
# backup.sh - timestamped pg_dump -Fc backup of the tempo database
# =============================================================================
# Usage:
#   scripts/db/backup.sh [--out-dir DIR] [--keep N]
#
# Options:
#   --out-dir DIR  Where to write dumps (default: $BACKUP_DIR or ./backups/db)
#   --keep N       After a successful backup, keep only the N newest dumps for
#                  this database in the output directory and delete the rest
#   -h, --help     Show this help
#
# Output: <out-dir>/<dbname>-YYYYMMDDTHHMMSSZ.dump (pg_dump custom format) plus
# a <dump>.counts sidecar with key-table row counts, which
# verify-restore.sh --source-counts can compare against after a restore.
#
# Connection: PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD (defaults in lib.sh).
# The dump is written to a .partial file first, checked with pg_restore --list,
# and only then renamed, so a failed run never leaves a plausible-looking dump.
# Stop crawls first for an exact counts sidecar; the dump itself is a
# consistent snapshot either way.
# =============================================================================
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

OUT_DIR="${BACKUP_DIR:-./backups/db}"
KEEP=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --out-dir) [[ $# -ge 2 ]] || die "--out-dir needs a value"; OUT_DIR="$2"; shift 2 ;;
        --keep)    [[ $# -ge 2 ]] || die "--keep needs a value"; KEEP="$2"; shift 2 ;;
        -h|--help) sed -n '2,/^# ====*$/p' "${BASH_SOURCE[0]}" | sed '1d;$d;s/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown argument: $1 (see --help)" ;;
    esac
done

if [[ -n "$KEEP" ]] && ! [[ "$KEEP" =~ ^[1-9][0-9]*$ ]]; then
    die "--keep must be a positive integer, got '$KEEP'"
fi

require_cmd pg_dump pg_restore psql date find sort

mkdir -p "$OUT_DIR"
TS="$(date -u +%Y%m%dT%H%M%SZ)"
FINAL="$OUT_DIR/${PGDATABASE}-${TS}.dump"
PARTIAL="$FINAL.partial"
trap 'rm -f "$PARTIAL" "$FINAL.counts.partial"' EXIT

log "Backing up ${PGDATABASE}@${PGHOST}:${PGPORT} as ${PGUSER} -> ${FINAL}"
pg_dump --format=custom --file="$PARTIAL"
pg_restore --list "$PARTIAL" >/dev/null || die "dump failed its pg_restore --list sanity check"

key_counts >"$FINAL.counts.partial"
mv "$PARTIAL" "$FINAL"
mv "$FINAL.counts.partial" "$FINAL.counts"

SIZE="$(du -h "$FINAL" | cut -f1)"
log "OK: $FINAL ($SIZE)"
sed 's/^/  /' "$FINAL.counts"

if [[ -n "$KEEP" ]]; then
    # Timestamps sort lexically, so reverse sort = newest first.
    mapfile -t ALL < <(find "$OUT_DIR" -maxdepth 1 -type f -name "${PGDATABASE}-????????T??????Z.dump" -print | sort -r)
    if (( ${#ALL[@]} > KEEP )); then
        for old in "${ALL[@]:KEEP}"; do
            rm -f -- "$old" "$old.counts"
            log "pruned: $old"
        done
    fi
    log "retention: kept newest $(( ${#ALL[@]} < KEEP ? ${#ALL[@]} : KEEP )) dump(s) for ${PGDATABASE}"
fi
