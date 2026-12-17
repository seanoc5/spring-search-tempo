# Backup and restore (PostgreSQL)

Scripts live in `scripts/db/`. They use `pg_dump -Fc` / `pg_restore`, need no sudo, and read the standard libpq environment variables. Defaults are the dev values from CLAUDE.md: `PGHOST=minti9 PGPORT=5432 PGUSER=tempo PGDATABASE=tempo`, with `PGPASSWORD=password` only if you have no `PGPASSWORD`, `PGPASSFILE` or `~/.pgpass`. Never hardcode beyond those defaults; export the variables for any other host.

| Script | Does |
|---|---|
| `backup.sh [--out-dir DIR] [--keep N]` | Writes `<db>-<UTC timestamp>.dump` plus a `.counts` sidecar (key-table row counts). `--keep N` deletes all but the N newest dumps of this database in the directory. Default directory: `$BACKUP_DIR` or `./backups/db` (git-ignored). |
| `restore.sh [--yes] [--force] [--create] [--database NAME] <dump>` | Restores into `$PGDATABASE` (or `--database NAME`). Asks you to type the database name unless `--yes`; refuses without a terminal and without `--yes`. Refuses a non-empty database unless `--force`; `--force` also requires an explicitly named target (`PGDATABASE` set, or `--database NAME`), so `--yes --force` can never overwrite the default live `tempo` database. `--create` makes the database (after confirmation). |
| `verify-restore.sh [--source-counts FILE]` | Row counts (`fs_file`, `fs_folder`, `content_chunks`, `email_message`), generated-FTS-column check, one FTS query, `search_stats` refresh, valid HNSW index, one vector K-NN query. Exit 1 on any failure. |

Table names are the real JPA names, not `fsobject`/`content_chunk`: `FSObject` is a mapped superclass, so there is no `fsobject` table.

## Procedure

```bash
# 1. Back up (stop crawls first if you want the .counts sidecar to be exact)
scripts/db/backup.sh --keep 14

# 2. Restore into a fresh database, then verify
export PGDATABASE=tempo_restored
scripts/db/restore.sh --create backups/db/tempo-20261216T120000Z.dump
scripts/db/verify-restore.sh --source-counts backups/db/tempo-20261216T120000Z.dump.counts
```

Exit codes of `restore.sh`: 2 database missing, 3 refused (non-empty, no `--force`), 4 confirmation failed, 5 `pg_restore` failed (one transaction, so nothing was applied, and a database that `--create` made is dropped again), 6 `--force` without an explicit target database (checked before any connection). `scripts/db/test-restore-guard.sh` demonstrates the refusal and needs no database.

### Restoring as the (non-superuser) application role

A plain role cannot `CREATE EXTENSION vector`. Have an admin prepare the empty database once, as `reset-database.sh` does, then restore as the application role; `restore.sh` leaves extensions that already exist alone:

```bash
psql -h "$PGHOST" -U postgres -c "CREATE DATABASE tempo OWNER tempo"
psql -h "$PGHOST" -U postgres -d tempo -c "CREATE EXTENSION vector" -c "CREATE EXTENSION pg_trgm"
scripts/db/restore.sh <dump>          # as PGUSER=tempo
```

The server needs the pgvector and pg_trgm packages installed (the `pgvector/pgvector:pg18` image has both). `restore.sh` uses `--no-owner --no-acl`, so everything ends up owned by the restoring role.

## ddl-auto, Flyway and `essential-postgres-features.sql`: what NOT to run

A dump is a complete database: tables, the `GENERATED ALWAYS` tsvector `fts_vector` columns, GIN and HNSW indexes, the `search_*` functions, the `search_stats` materialized view (restored populated), the extensions, and `flyway_schema_history`. Therefore, **after a restore**:

- **Do not run `docs/sql/reset-database.sh`.** It drops the database.
- **Do not run `docs/sql/essential-postgres-features.sql`.** It is for a schema JPA just created. On a restored database it needlessly drops and rebuilds `search_stats` and the HNSW index (slow on a big corpus).
- **Do not start the app on an empty database expecting a restore.** Restore first, start the app second.
- Starting the app afterwards should be safe, but that has not been exercised end to end (the round-trip test covered restore and verify only). Under the `dev` profile (`ddl-auto: update`) JPA only adds what is missing; under the default profile (`ddl-auto: validate`) it only checks. Flyway resumes from the restored `flyway_schema_history`, so the restored database is at exactly the migration level of the source. Restoring a dump taken at an older migration level into a newer app simply makes Flyway apply the newer migrations on first start.

Run the SQL/reset flow only for a **new, empty** database with no dump to restore from (order: create DB, `CREATE EXTENSION vector`, app boot to create the schema, then `essential-postgres-features.sql`).

## Why not a plain `pg_dump | psql`

The three things that go wrong are all checked by `verify-restore.sh`: the extension must exist before `vector(1024)` columns restore; generated tsvector columns must come back as generated columns (not `bytea` copies from a JPA-only schema); and the materialized view must be repopulated so `refresh_search_stats()` (`REFRESH ... CONCURRENTLY`) works.

## Out of scope

WAL archiving / point-in-time recovery, off-site upload, scheduling (wrap `backup.sh --keep N` in whatever scheduler you use), Kubernetes.
