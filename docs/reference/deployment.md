# Deployment (systemd on minti9)

`scripts/deploy.sh` builds the boot jar, backs up the database, publishes the jar as a
versioned release, restarts the service and rolls back if the app does not come up healthy.
The unit file is `ops/systemd/spring-search-tempo.service`.

## Layout on the host

```
/opt/spring-search-tempo/
  releases/<UTC timestamp>-<git sha>/spring-search-tempo.jar
  current -> releases/<newest good release>
  backups/                      # dumps from scripts/db/backup.sh (newest 14 kept)
/etc/spring-search-tempo/env    # DB credentials, mode 0640 root:<your group>
```

The service runs as **the account whose files you want indexed** (normally your login), not a dedicated
system user: the Linux crawl paths and the Firefox/Chrome profile lookups are relative to that account's home (`${user.home}`), which a separate user could not read. The install step below substitutes your account into the unit.

## One-time install (needs sudo; the agent does not run these)

Run on minti9, from a checkout of this repo. Edit the env file's values before the first start.

```bash
sudo install -d -o "$USER" -g "$(id -gn)" -m 0755 /opt/spring-search-tempo /opt/spring-search-tempo/releases
sudo install -d -m 0750 -o root -g "$(id -gn)" /etc/spring-search-tempo
sudo install -m 0640 -o root -g "$(id -gn)" /dev/stdin /etc/spring-search-tempo/env <<'ENV'
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/tempo
SPRING_DATASOURCE_USERNAME=tempo
SPRING_DATASOURCE_PASSWORD=change-me
# Used by scripts/db/backup.sh during deploys (libpq variables):
PGHOST=localhost
PGUSER=tempo
PGDATABASE=tempo
PGPASSWORD=change-me
ENV
sed -e "s/@APP_USER@/$USER/" -e "s/@APP_GROUP@/$(id -gn)/" ops/systemd/spring-search-tempo.service \
  | sudo tee /etc/systemd/system/spring-search-tempo.service >/dev/null
sudo systemctl daemon-reload
sudo systemctl enable spring-search-tempo
```

To let the deploy script restart the service without a password prompt, either run it with
`SYSTEMCTL="sudo systemctl"` and enter your password, or add a narrow sudoers rule:

```bash
echo "$USER ALL=(root) NOPASSWD: /usr/bin/systemctl restart spring-search-tempo" | sudo tee /etc/sudoers.d/spring-search-tempo
sudo chmod 0440 /etc/sudoers.d/spring-search-tempo && sudo visudo -c
```

(The deploy script's health check uses plain `curl` on loopback port 9086; the env file is read
by the script only if the deploying user can read it, otherwise the backup falls back to the
`PG*` variables in your shell.)

## Deploying

```bash
scripts/deploy.sh --dry-run     # print every step, change nothing
scripts/deploy.sh               # build, back up, release, restart, health-check
SYSTEMCTL="sudo systemctl" scripts/deploy.sh
```

Options: `--skip-build`, `--skip-backup`, `--jar FILE`; environment overrides are listed in
`scripts/deploy.sh --help` (`DEPLOY_ROOT`, `SERVICE`, `HEALTH_URL`, `HEALTH_TIMEOUT`, `KEEP_RELEASES`, ...).

Health means `GET http://127.0.0.1:9086/actuator/health` returns `"status":"UP"` within
`HEALTH_TIMEOUT` (default 120 s; the app can take a while to start with a large database).

## Rollback

- **Automatic:** if the health check never reports UP, `current` is repointed at the previous
  release, the service is restarted, and the script exits 1. The failed release stays on disk for inspection.
- **First deploy:** there is no previous release, so nothing is rolled back; the script says so and exits 1.
- **Manual:** `ln -sfn /opt/spring-search-tempo/releases/<older> /opt/spring-search-tempo/current && sudo systemctl restart spring-search-tempo`.
- **Database:** a rollback does not undo Flyway migrations the failed release applied. Restore
  the pre-deploy dump per [backup-restore.md](backup-restore.md) if a migration must be reverted.

## Testing the script

`scripts/test-deploy.sh` runs dry-run, a good deploy and a failing deploy against a fake
`systemctl` and a fake health document, and asserts the symlink is rolled back. It needs no
database, service or sudo, and runs in the `test` CI job together with `shellcheck`.
