#!/usr/bin/env bash
# =============================================================================
# restore.sh - restore a backup.sh dump into a (fresh) tempo database
# =============================================================================
# Usage:
#   scripts/db/restore.sh [--yes] [--force] [--create] [--database NAME] <dumpfile>
#
# Options:
#   --yes      Skip the interactive confirmation (automation). Without it you
#              must type the target database name; non-interactive runs without
#              --yes are refused.
#   --force    Allow restoring over a NON-EMPTY database. Existing objects that
#              the dump also contains are dropped first (pg_restore --clean
#              --if-exists). Without --force a non-empty target is refused.
#              Requires an EXPLICIT target (PGDATABASE set in the environment, or
#              --database NAME); otherwise it is refused (exit 6) before any
#              database is touched, so --yes --force can never silently
#              overwrite the default live "tempo" database. Without --force the
#              typed-confirmation path is unchanged.
#   --database NAME  Target database (same as setting PGDATABASE).
#   --create   Create the target database first if it does not exist (needs the
#              CREATEDB privilege).
#   -h, --help Show this help
#
# Target: PGHOST/PGPORT/PGUSER/PGDATABASE/PGPASSWORD (defaults in lib.sh).
#
# IMPORTANT - a dump already contains the full schema (tables, generated FTS
# columns, GIN/HNSW indexes, functions, search_stats matview, extensions).
# After a restore do NOT run reset-database.sh (it DROPS the database) and do
# NOT run essential-postgres-features.sql (it drops/recreates search_stats and
# the HNSW index). Just run verify-restore.sh, then start the app; JPA
# ddl-auto: update (dev profile) only adds what is missing and the default
# profile's ddl-auto: validate only checks; Flyway resumes from the restored history.
# See docs/reference/backup-restore.md.
#
# The restore runs in one transaction and stops at the first error, so a failed
# restore leaves the target as it was. The server must have the pgvector and
# pg_trgm extensions installed. A non-superuser cannot CREATE EXTENSION vector,
# so an admin must create the (empty) database and both extensions first, as
# reset-database.sh does; then restore as the application role. A database
# that --create made is dropped again if the restore fails.
# =============================================================================
set -euo pipefail
# Remember whether the caller named the target database BEFORE lib.sh fills in the
# dev default (tempo); --force needs an explicit target.
DB_EXPLICIT=false
[[ -z "${PGDATABASE:-}" ]] || DB_EXPLICIT=true
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
source "$SCRIPT_DIR/lib.sh"

CREATED_DB=false
TOC=""
cleanup() {
    local rc=$?
    [[ -z "$TOC" ]] || rm -f "$TOC" "$TOC.full" "$TOC.next"
    if [[ "$CREATED_DB" == true && $rc -ne 0 ]]; then
        dropdb --if-exists "$PGDATABASE" && log "Dropped the database this run created (${PGDATABASE})."
    fi
}
trap cleanup EXIT

ASSUME_YES=false
FORCE=false
CREATE=false
DUMP=""

while [[ $# -gt 0 ]]; do
    case "$1" in
        --yes)     ASSUME_YES=true; shift ;;
        --force)   FORCE=true; shift ;;
        --create)  CREATE=true; shift ;;
        --database) [[ $# -ge 2 && -n "$2" ]] || die "--database needs a name"; export PGDATABASE="$2"; DB_EXPLICIT=true; shift 2 ;;
        -h|--help) sed -n '2,/^# ====*$/p' "${BASH_SOURCE[0]}" | sed '1d;$d;s/^# \{0,1\}//'; exit 0 ;;
        -*)        die "unknown option: $1 (see --help)" ;;
        *)         [[ -z "$DUMP" ]] || die "only one dump file allowed"; DUMP="$1"; shift ;;
    esac
done

# --force skips the "database is empty" safety net, so it must never act on the
# implicit dev default (the live tempo database on minti9).
if [[ "$FORCE" == true && "$DB_EXPLICIT" != true ]]; then
    die "--force requires an explicitly named target database: set PGDATABASE or pass --database NAME (the default '${PGDATABASE}' is the live dev database and is never overwritten implicitly)." 6
fi

[[ -n "$DUMP" ]] || die "usage: restore.sh [--yes] [--force] [--create] [--database NAME] <dumpfile>"
[[ -f "$DUMP" ]] || die "dump file not found: $DUMP"
require_cmd pg_restore psql createdb dropdb

pg_restore --list "$DUMP" >/dev/null 2>&1 || die "not a readable pg_dump custom-format archive: $DUMP"

# --- does the target database exist? -----------------------------------------
NEED_CREATE=false
NON_EMPTY=0
EXISTS="$(q -d "$PGMAINTDB" -c "SELECT 1 FROM pg_database WHERE datname = '${PGDATABASE//\'/\'\'}'")"
if [[ "$EXISTS" != "1" ]]; then
    [[ "$CREATE" == true ]] || die "database '${PGDATABASE}' does not exist on ${PGHOST}:${PGPORT}; create it or pass --create" 2
    NEED_CREATE=true   # created only after the confirmation below
else
    # Is it empty? (extension-owned objects such as vector's do not count.)
    NON_EMPTY="$(q -c "
    SELECT count(*) FROM pg_class c
    JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname NOT IN ('pg_catalog','information_schema','pg_toast')
      AND c.relkind IN ('r','p','v','m','S','f')
      AND NOT EXISTS (SELECT 1 FROM pg_depend d
                      WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')")"
fi

CLEAN_ARGS=()
if (( NON_EMPTY > 0 )); then
    if [[ "$FORCE" != true ]]; then
        die "refusing to restore: ${PGDATABASE}@${PGHOST} already holds ${NON_EMPTY} relation(s). Use a fresh database, or pass --force to overwrite." 3
    fi
    CLEAN_ARGS=(--clean --if-exists)
    log "WARNING: --force given; ${NON_EMPTY} existing relation(s) in ${PGDATABASE} may be dropped and replaced."
elif [[ "$FORCE" == true ]]; then
    log "Note: target is empty or new; --force has nothing to overwrite."
fi

# --- confirmation -------------------------------------------------------------
log "Restore: $DUMP"
log "   into: ${PGDATABASE}@${PGHOST}:${PGPORT} as ${PGUSER}$( [[ "$NEED_CREATE" == true ]] && printf ' (new database)' )"
if [[ "$ASSUME_YES" != true ]]; then
    [[ -t 0 ]] || die "no terminal for confirmation; pass --yes to run non-interactively" 4
    read -r -p "Type the database name (${PGDATABASE}) to continue: " ANSWER
    [[ "$ANSWER" == "$PGDATABASE" ]] || die "confirmation did not match; aborted, nothing changed" 4
fi

if [[ "$NEED_CREATE" == true ]]; then
    log "Creating database ${PGDATABASE}."
    createdb "$PGDATABASE"
    CREATED_DB=true
fi

# --- restore ------------------------------------------------------------------
# Skip the CREATE/DROP/COMMENT entries of extensions the target already has
# (pre-installed by an admin): a non-owner role is not allowed to touch them.
TOC="$(mktemp)"
pg_restore --list "$DUMP" >"$TOC.full"
cp "$TOC.full" "$TOC"
while IFS= read -r ext; do
    [[ -n "$ext" ]] || continue
    grep -v -E "^[0-9]+; [0-9]+ [0-9]+ (EXTENSION - ${ext}|COMMENT - EXTENSION ${ext})[[:space:]]*\$" "$TOC" >"$TOC.next" || true
    mv "$TOC.next" "$TOC"
    log "Keeping existing extension: ${ext}"
done < <(q -c "SELECT extname FROM pg_extension")

if ! pg_restore --use-list="$TOC" --dbname="$PGDATABASE" --no-owner --no-acl \
    --single-transaction --exit-on-error "${CLEAN_ARGS[@]}" "$DUMP"; then
    die "pg_restore failed; the restore was one transaction, so nothing was applied. If the error is 'Must be superuser to create this extension', have an admin run CREATE EXTENSION vector; and CREATE EXTENSION pg_trgm; in ${PGDATABASE} first (see docs/reference/backup-restore.md)." 5
fi

log "OK: restored $DUMP into ${PGDATABASE}."
log "Next: scripts/db/verify-restore.sh$( [[ -f "$DUMP.counts" ]] && printf ' --source-counts %q' "$DUMP.counts" )"
log "Do NOT run reset-database.sh or essential-postgres-features.sql on this database."
