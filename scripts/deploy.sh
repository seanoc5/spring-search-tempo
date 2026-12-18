#!/usr/bin/env bash
# =============================================================================
# deploy.sh - build, back up, release, restart and health-check the app
# =============================================================================
# Usage:
#   scripts/deploy.sh [--dry-run] [--skip-build] [--skip-backup] [--jar FILE]
#
# Steps: (1) ./gradlew bootJar  (2) scripts/db/backup.sh  (3) copy the jar to
# $DEPLOY_ROOT/releases/<UTC timestamp>-<git sha>/  (4) atomically repoint
# $DEPLOY_ROOT/current  (5) systemctl restart  (6) wait for the health URL to
# report UP  (7) if it never does, repoint "current" at the previous release,
# restart again and exit 1.
#
# Options:
#   --dry-run      Print every step, change nothing (no build, backup, copy,
#                  symlink change or restart)
#   --skip-build   Do not run gradle; use --jar or build/libs/*.jar as it is
#   --skip-backup  Do not take a DB backup (not recommended)
#   --jar FILE     Deploy this jar instead of the one bootJar produces
#   -h, --help     Show this help
#
# Environment (all optional):
#   DEPLOY_ROOT      /opt/spring-search-tempo
#   ENV_FILE         /etc/spring-search-tempo/env (sourced if readable, so the
#                    backup gets PGHOST/PGUSER/PGPASSWORD; simple KEY=value only)
#   SERVICE          spring-search-tempo
#   SYSTEMCTL        "systemctl"; use e.g. "sudo systemctl" if the deploy user
#                    has a sudoers rule for restarting this one service
#   HEALTH_URL       http://127.0.0.1:9086/actuator/health
#   HEALTH_TIMEOUT   120 (seconds to wait for UP)   HEALTH_INTERVAL  2
#   KEEP_RELEASES    5 (older releases are pruned after a good deploy)
#   BACKUP_CMD       scripts/db/backup.sh --keep 14 --out-dir $BACKUP_DIR
#   GRADLE_CMD       ./gradlew bootJar
# =============================================================================
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEPLOY_ROOT="${DEPLOY_ROOT:-/opt/spring-search-tempo}"
ENV_FILE="${ENV_FILE:-/etc/spring-search-tempo/env}"
SERVICE="${SERVICE:-spring-search-tempo}"
SYSTEMCTL="${SYSTEMCTL:-systemctl}"
HEALTH_URL="${HEALTH_URL:-http://127.0.0.1:9086/actuator/health}"
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-120}"
HEALTH_INTERVAL="${HEALTH_INTERVAL:-2}"
KEEP_RELEASES="${KEEP_RELEASES:-5}"
BACKUP_DIR="${BACKUP_DIR:-$DEPLOY_ROOT/backups}"
BACKUP_CMD="${BACKUP_CMD:-$REPO_DIR/scripts/db/backup.sh --keep 14 --out-dir $BACKUP_DIR}"
GRADLE_CMD="${GRADLE_CMD:-./gradlew bootJar}"
JAR_NAME="spring-search-tempo.jar"

DRY_RUN=0; SKIP_BUILD=0; SKIP_BACKUP=0; JAR=""

log()  { printf '%s\n' "$*"; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit "${2:-1}"; }
step() { printf '\n== %s\n' "$*"; }
# run CMD...: print it; execute unless --dry-run.
run() {
    if (( DRY_RUN )); then log "[dry-run] $*"; else log "+ $*"; "$@"; fi
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --dry-run)     DRY_RUN=1; shift ;;
        --skip-build)  SKIP_BUILD=1; shift ;;
        --skip-backup) SKIP_BACKUP=1; shift ;;
        --jar)         [[ $# -ge 2 ]] || die "--jar needs a value"; JAR="$2"; shift 2 ;;
        -h|--help)     sed -n '2,/^# ====*$/p' "${BASH_SOURCE[0]}" | sed '1d;$d;s/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown argument: $1 (see --help)" ;;
    esac
done

read -ra SYSTEMCTL_ARR <<<"$SYSTEMCTL"
read -ra BACKUP_ARR <<<"$BACKUP_CMD"
read -ra GRADLE_ARR <<<"$GRADLE_CMD"

RELEASES="$DEPLOY_ROOT/releases"
CURRENT="$DEPLOY_ROOT/current"
SHA="$(git -C "$REPO_DIR" rev-parse --short HEAD 2>/dev/null || echo nogit)"
VERSION="$(date -u +%Y%m%dT%H%M%SZ)-$SHA"
NEW_RELEASE="$RELEASES/$VERSION"

# Point "current" at a release dir atomically (rename over the old symlink).
set_current() {
    local target="$1" tmp="$DEPLOY_ROOT/.current.$$"
    ln -sfn "$target" "$tmp"
    mv -T "$tmp" "$CURRENT"
}

# Succeeds once the health URL answers with status UP within HEALTH_TIMEOUT.
wait_healthy() {
    local waited=0 body
    while :; do
        if body="$(curl -fsS --max-time 5 "$HEALTH_URL" 2>/dev/null)" \
            && grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' <<<"$body"; then
            log "healthy after ${waited}s: $HEALTH_URL"
            return 0
        fi
        (( waited >= HEALTH_TIMEOUT )) && return 1
        sleep "$HEALTH_INTERVAL"
        waited=$(( waited + HEALTH_INTERVAL ))
    done
}

(( DRY_RUN )) && log "DRY RUN: nothing below is executed."
log "deploy root: $DEPLOY_ROOT   service: $SERVICE   release: $VERSION"

# --- 0. env file (DB credentials for the backup step) ------------------------
if [[ -r "$ENV_FILE" ]]; then
    step "Load $ENV_FILE"
    # shellcheck source=/dev/null
    if (( DRY_RUN )); then log "[dry-run] source $ENV_FILE"; else set -a; source "$ENV_FILE"; set +a; fi
else
    log "note: $ENV_FILE not readable; backup uses the PG* environment / lib.sh defaults"
fi

# --- 1. build ----------------------------------------------------------------
if [[ -z "$JAR" ]]; then
    step "Build jar"
    if (( SKIP_BUILD )); then
        log "skipped (--skip-build)"
    else
        if (( DRY_RUN )); then log "[dry-run] (cd $REPO_DIR && ${GRADLE_ARR[*]})"
        else log "+ ${GRADLE_ARR[*]}"; (cd "$REPO_DIR" && "${GRADLE_ARR[@]}"); fi
    fi
    # bootJar writes exactly one non-plain jar; -plain.jar is the unusable one.
    mapfile -t JARS < <(find "$REPO_DIR/build/libs" -maxdepth 1 -name '*.jar' ! -name '*-plain.jar' 2>/dev/null | sort)
    if (( ${#JARS[@]} == 1 )); then JAR="${JARS[0]}"
    elif (( DRY_RUN )); then JAR="$REPO_DIR/build/libs/<built>.jar"
    else die "expected exactly one boot jar in build/libs, found ${#JARS[@]}"; fi
fi
if (( ! DRY_RUN )); then [[ -f "$JAR" ]] || die "jar not found: $JAR"; fi
log "jar: $JAR"

# --- 2. DB backup ------------------------------------------------------------
step "Database backup"
if (( SKIP_BACKUP )); then log "skipped (--skip-backup)"; else run "${BACKUP_ARR[@]}"; fi

# --- 3. stage release --------------------------------------------------------
step "Stage release $VERSION"
PREVIOUS=""
if [[ -L "$CURRENT" ]]; then PREVIOUS="$(readlink "$CURRENT")"; fi
log "previous release: ${PREVIOUS:-<none, first deploy>}"
run mkdir -p "$NEW_RELEASE"
run cp -- "$JAR" "$NEW_RELEASE/$JAR_NAME"

# --- 4. switch + restart -----------------------------------------------------
step "Switch current -> $NEW_RELEASE and restart $SERVICE"
if (( DRY_RUN )); then
    log "[dry-run] ln -sfn $NEW_RELEASE <tmp> && mv -T <tmp> $CURRENT"
else
    log "+ set current -> $NEW_RELEASE"; set_current "$NEW_RELEASE"
fi
RESTART_OK=1
if (( DRY_RUN )); then run "${SYSTEMCTL_ARR[@]}" restart "$SERVICE"
elif ! run "${SYSTEMCTL_ARR[@]}" restart "$SERVICE"; then RESTART_OK=0; log "restart command failed" >&2; fi

# --- 5. health check, rollback ----------------------------------------------
step "Wait for health (${HEALTH_TIMEOUT}s max): $HEALTH_URL"
if (( DRY_RUN )); then
    log "[dry-run] poll $HEALTH_URL every ${HEALTH_INTERVAL}s until status is UP"
    log "[dry-run] on failure: current -> ${PREVIOUS:-<nothing to roll back to>}, restart $SERVICE, exit 1"
else
    # A failed restart skips the health wait: the app never started, so
    # "UNHEALTHY" would point at the app instead of systemd.
    if (( ! RESTART_OK )) || ! wait_healthy; then
        if (( RESTART_OK )); then
            log "UNHEALTHY: $HEALTH_URL did not report UP within ${HEALTH_TIMEOUT}s" >&2
        fi
        if [[ -z "$PREVIOUS" ]]; then
            die "no previous release to roll back to; $VERSION is still current. Inspect: journalctl -u $SERVICE" 1
        fi
        log "rolling back: current -> $PREVIOUS"
        set_current "$PREVIOUS"
        "${SYSTEMCTL_ARR[@]}" restart "$SERVICE" || log "WARNING: restart after rollback failed" >&2
        if wait_healthy; then log "rollback healthy; the failed release is kept at $NEW_RELEASE"
        else log "WARNING: previous release is not healthy either; inspect journalctl -u $SERVICE" >&2; fi
        exit 1
    fi
fi

# --- 6. prune ----------------------------------------------------------------
step "Prune old releases (keep $KEEP_RELEASES)"
if (( DRY_RUN )); then
    log "[dry-run] remove all but the newest $KEEP_RELEASES dirs in $RELEASES (never the current or previous one)"
else
    mapfile -t ALL < <(find "$RELEASES" -mindepth 1 -maxdepth 1 -type d | sort -r)
    for old in "${ALL[@]:KEEP_RELEASES}"; do
        [[ "$old" == "$NEW_RELEASE" || "$old" == "$PREVIOUS" ]] && continue
        log "pruned: $old"; rm -rf -- "$old"
    done
fi
log; if (( DRY_RUN )); then log "DRY RUN complete: nothing was changed"; else log "OK: deployed $VERSION"; fi
