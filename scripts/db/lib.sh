#!/usr/bin/env bash
# Shared helpers for the scripts/db/* backup, restore and verify scripts.
# Sourced, not executed. Connection comes from the standard libpq environment
# variables; the defaults below are the dev defaults from CLAUDE.md
# ("Configuration > Database"). Override any of them in the environment.

export PGHOST="${PGHOST:-minti9}"
export PGPORT="${PGPORT:-5432}"
export PGUSER="${PGUSER:-tempo}"
export PGDATABASE="${PGDATABASE:-tempo}"
# Dev default password only when the caller has no other credential source.
if [[ -z "${PGPASSWORD:-}" && -z "${PGPASSFILE:-}" && ! -f "${HOME:-/nonexistent}/.pgpass" ]]; then
    export PGPASSWORD="password"
fi
# Database used for "does the target exist / create it" checks.
PGMAINTDB="${PGMAINTDB:-postgres}"

# Tables whose row counts prove a restore is not silently empty.
# (The issue text calls these fsobject/content_chunk; the real JPA table names
# are fs_file, fs_folder, content_chunks and email_message.)
KEY_TABLES=(fs_file fs_folder content_chunks email_message)

log() { printf '%s\n' "$*"; }
die() { printf 'ERROR: %s\n' "$*" >&2; exit "${2:-1}"; }

require_cmd() {
    local c
    for c in "$@"; do
        command -v "$c" >/dev/null 2>&1 || die "required command not found: $c"
    done
}

# psql wrapper: no psqlrc, stop on error, unaligned tuples-only output.
q() { psql -X -v ON_ERROR_STOP=1 -qAt "$@"; }

# Print "<table>=<count>" (or "<table>=missing") for each key table in the
# current $PGDATABASE.
key_counts() {
    local t n
    for t in "${KEY_TABLES[@]}"; do
        if [[ "$(q -c "SELECT to_regclass('public.${t}') IS NOT NULL")" == "t" ]]; then
            n="$(q -c "SELECT count(*) FROM public.${t}")"
            printf '%s=%s\n' "$t" "$n"
        else
            printf '%s=missing\n' "$t"
        fi
    done
}
