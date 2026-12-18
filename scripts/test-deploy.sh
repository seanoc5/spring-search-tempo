#!/usr/bin/env bash
# Exercises scripts/deploy.sh without a database, service or sudo: a fake
# systemctl "starts" the app by writing a health document (file:// URL, which
# curl reads like an HTTP endpoint) that says UP for a good jar and DOWN for a
# jar whose content is "bad". Covers dry-run, good deploy, and rollback.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

mkdir -p "$T/bin" "$T/root"
cat >"$T/bin/fake-systemctl" <<FAKE
#!/usr/bin/env bash
# fake-systemctl restart <svc>: health follows whatever "current" points at.
echo "restart \$2" >>"$T/systemctl.log"
if grep -q broken "$T/root/current/spring-search-tempo.jar"; then exit 1; fi
if grep -q bad "$T/root/current/spring-search-tempo.jar"; then s=DOWN; else s=UP; fi
printf '{"status":"%s"}' "\$s" >"$T/health.json"
FAKE
chmod +x "$T/bin/fake-systemctl"
echo '#!/bin/sh' >"$T/bin/fake-backup"; echo 'echo backup >>'"$T/backup.log" >>"$T/bin/fake-backup"; chmod +x "$T/bin/fake-backup"

export DEPLOY_ROOT="$T/root" ENV_FILE="$T/none" SERVICE=fake SYSTEMCTL="$T/bin/fake-systemctl" \
       BACKUP_CMD="$T/bin/fake-backup" HEALTH_URL="file://$T/health.json" HEALTH_TIMEOUT=2 HEALTH_INTERVAL=1
echo good >"$T/good.jar"; echo bad >"$T/bad.jar"
deploy() { "$HERE/deploy.sh" --skip-build "$@"; }

# 1. dry run changes nothing and prints the steps
out="$(deploy --dry-run --jar "$T/good.jar")"
[[ ! -e "$T/root/releases" && ! -e "$T/systemctl.log" && ! -e "$T/backup.log" ]] || fail "dry-run changed state"
for s in "Database backup" "Stage release" "restart fake" "Wait for health" "Prune"; do
    grep -q "$s" <<<"$out" || fail "dry-run output lacks '$s'"
done
echo "ok: dry-run"

# 2. first good deploy
deploy --jar "$T/good.jar" >/dev/null
first="$(readlink "$T/root/current")"
grep -q good "$first/spring-search-tempo.jar" || fail "first release not current"
[[ "$(wc -l <"$T/backup.log")" == 1 ]] || fail "backup not taken once"
echo "ok: good deploy"

# 3. bad deploy rolls back and exits non-zero
sleep 1  # distinct release timestamp
if deploy --jar "$T/bad.jar" >"$T/bad.out" 2>&1; then fail "bad deploy exited 0"; fi
[[ "$(readlink "$T/root/current")" == "$first" ]] || fail "current not rolled back"
grep -q '"UP"' "$T/health.json" || fail "service not restarted on previous release"
grep -q "rolling back" "$T/bad.out" || fail "no rollback message"
[[ "$(grep -c restart "$T/systemctl.log")" == 3 ]] || fail "expected 3 restarts (deploy, bad, rollback)"
echo "ok: rollback"
# 4. restart itself failing also rolls back
echo broken >"$T/broken.jar"; sleep 1
if deploy --jar "$T/broken.jar" >"$T/broken.out" 2>&1; then fail "broken deploy exited 0"; fi
[[ "$(readlink "$T/root/current")" == "$first" ]] || fail "current not rolled back after failed restart"
grep -q "restart command failed" "$T/broken.out" || fail "no restart-failure message"
grep -q "UNHEALTHY" "$T/broken.out" && fail "UNHEALTHY logged although the restart command failed"
grep -q "rolling back" "$T/broken.out" || fail "no rollback message after failed restart"
grep -q "did not report UP" "$T/broken.out" && fail "health wait ran after failed restart"
echo "ok: rollback on failed restart"
echo "ALL PASSED"
