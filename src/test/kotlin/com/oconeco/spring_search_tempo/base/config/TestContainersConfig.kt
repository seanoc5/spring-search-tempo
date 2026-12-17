package com.oconeco.spring_search_tempo.base.config

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.containers.PostgreSQLContainer

/**
 * Exposes [SharedPostgres] as a @ServiceConnection bean for tests that are not [BaseIT] subclasses.
 * It is the same container instance BaseIT uses (issue #174), not a second Postgres.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestContainersConfig {

    companion object {
        /**
         * Shared PostgreSQL container with pgvector extension.
         * Using companion object ensures single container instance across tests.
         */
        @JvmStatic
        @ServiceConnection
        @Bean
        fun postgresContainer(): PostgreSQLContainer<*> {
            return SharedPostgres.container
        }
    }
}
