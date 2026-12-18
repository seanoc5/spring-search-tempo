package com.oconeco.spring_search_tempo.base.config

import java.sql.DriverManager
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import javax.sql.DataSource

/**
 * Applies every Flyway migration in `db/migration` to a freshly created database (issue #202).
 *
 * The main test suite builds its schema with Hibernate (`ddl-auto: update`) and has Flyway disabled,
 * so no other test ever executes a `V*.sql` file. Migration bugs (a duplicate V11, bad V9/V11 SQL)
 * reached master before this existed.
 *
 * Starting point: the migrations are *incremental* on top of a Hibernate-built schema (V1 alters
 * `email_account`, which no migration creates), so they cannot run on a truly empty database. This
 * mirrors how Flyway is used for real: `baseline-on-migrate` over a database Hibernate has already
 * populated (see `application.yml`). V11-V14 also predate V15's table rename (`fsfile` -> `fs_file`),
 * so they only run on the old names. So: new empty database in the shared container -> Hibernate
 * builds the schema (context start) -> rename the two tables back to their pre-V15 names -> Flyway
 * `migrate` with the production baseline settings.
 *
 * Own database (not the shared `test` one) so the Flyway history table never touches other cached
 * contexts. Flyway stays disabled in the Spring context; the test drives it directly.
 */
@SpringBootTest
@ActiveProfiles("it")
class FlywayMigrationIT {

    @Autowired
    lateinit var dataSource: DataSource

    @Test
    fun `every migration applies to a fresh database and reaches the latest version`() {
        val expectedLatest = latestMigrationVersion()

        // Hibernate already built the post-V15 table names; V11-V14 were written against the old
        // ones (V15 renames them). Put the database back in the pre-V15 shape so the whole chain
        // runs the way it does on an existing install.
        dataSource.connection.use { c ->
            c.createStatement().use {
                it.execute("ALTER TABLE fs_file RENAME TO fsfile")
                it.execute("ALTER TABLE fs_folder RENAME TO fsfolder")
                // Hibernate-made secondary indexes already carry the post-V15 names, which would make
                // V15's renames collide. Drop them (not PK/unique-constraint indexes); V11-V14 recreate
                // the pre-V15 ones with IF NOT EXISTS.
                it.execute(DROP_NEW_STYLE_INDEXES)
            }
        }

        val flyway = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            // Same settings as application.yml, so this exercises the real upgrade path.
            .baselineOnMigrate(true)
            .baselineVersion("0")
            .outOfOrder(true)
            .load()

        val result = flyway.migrate()

        assertThat(result.success).isTrue()
        assertThat(flyway.info().current().version.version).isEqualTo(expectedLatest.toString())
        assertThat(flyway.info().pending()).isEmpty()
        flyway.validate()
    }

    private fun latestMigrationVersion(): Int =
        PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*__*.sql")
            .mapNotNull { Regex("^V(\\d+)__").find(it.filename ?: "")?.groupValues?.get(1)?.toInt() }
            .also { assertThat(it).isNotEmpty() }
            .max()

    companion object {
        private val DROP_NEW_STYLE_INDEXES = """
            DO ${'$'}${'$'}
            DECLARE r record;
            BEGIN
                FOR r IN SELECT indexname FROM pg_indexes
                         WHERE schemaname = 'public'
                           AND (indexname LIKE 'idx\_fs\_file\_%' OR indexname LIKE 'idx\_fs\_folder\_%')
                LOOP
                    EXECUTE format('DROP INDEX %I', r.indexname);
                END LOOP;
            END ${'$'}${'$'}
        """.trimIndent()

        @JvmStatic
        @DynamicPropertySource
        fun freshDatabase(registry: DynamicPropertyRegistry) {
            val pg = SharedPostgres.container
            val dbName = "flyway_it_" + UUID.randomUUID().toString().replace("-", "")
            DriverManager.getConnection(pg.jdbcUrl, pg.username, pg.password).use { c ->
                c.createStatement().use { it.execute("CREATE DATABASE $dbName") }
            }
            registry.add("spring.datasource.url") { pg.jdbcUrl.replaceAfterLast('/', dbName) }
            registry.add("spring.datasource.username") { pg.username }
            registry.add("spring.datasource.password") { pg.password }
            registry.add("spring.flyway.enabled") { "false" }
        }
    }
}
