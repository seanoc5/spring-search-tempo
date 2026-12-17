package com.oconeco.spring_search_tempo.base.config

import org.testcontainers.containers.PostgreSQLContainer

/**
 * The single Testcontainers PostgreSQL (pgvector) instance for the whole test JVM (issue #174).
 *
 * Both [BaseIT] and [TestContainersConfig] used to start their own container, so a full run had two
 * Postgres processes, each writing through to disk. Tests only need a throw-away database, so:
 *
 * - data directory lives on tmpfs (no NVMe writes at all),
 * - durability is switched off (`fsync`, `synchronous_commit`, `full_page_writes`); the per-method
 *   `TRUNCATE ... CASCADE` in `clearAll.sql` is otherwise fsync-heavy,
 * - `max_connections` is raised because every cached Spring context holds its own Hikari pool
 *   (the test profiles also cap that pool; see `application-it.yml`).
 *
 * `stop()` is a no-op: Spring's Testcontainers lifecycle stops `Startable` beans when a context
 * closes, which would pull the database out from under every other cached context. Ryuk (or reuse)
 * cleans the container up when the JVM exits.
 */
object SharedPostgres {

    class Container : PostgreSQLContainer<Container>("pgvector/pgvector:pg17") {
        override fun stop() {
            // intentionally shared for the lifetime of the JVM
        }
    }

    val container: Container by lazy {
        Container()
            .withTmpFs(mapOf("/var/lib/postgresql/data" to "rw"))
            .withCommand(
                "postgres",
                "-c", "fsync=off",
                "-c", "synchronous_commit=off",
                "-c", "full_page_writes=off",
                "-c", "max_connections=300",
            )
            .withReuse(true)
            .also { it.start() }
    }
}
