package com.nexora.backend

import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HostedFlywayConfigTest {
    private val environment = mapOf(
        "FLYWAY_URL" to "jdbc:postgresql://db.example.test:5432/postgres",
        "FLYWAY_USER" to "app_migrator.testref",
        "FLYWAY_PASSWORD" to "test-password",
    )

    @Test
    fun `standard installs keep their existing location and cannot run hosted bootstrap`() {
        val config = FlywayConfig.fromEnv(environment)
        assertFalse(config.hosted)
        assertEquals(listOf("classpath:db/migration"), config.locations)
        assertFailsWith<IllegalArgumentException> { FlywayMigrator(config).bootstrapHosted() }
    }

    @Test
    fun `hosted installs require the migrator role and verified TLS`() {
        val hosted = environment + ("FLYWAY_MODE" to "hosted")
        val config = FlywayConfig.fromEnv(hosted)
        assertTrue(config.hosted)
        assertEquals("verify-full", config.sslMode)

        for ((key, value) in listOf(
            "FLYWAY_USER" to "postgres.testref",
            "FLYWAY_SSL_MODE" to "require",
            "FLYWAY_SCHEMA" to "public",
            "FLYWAY_LOCATIONS" to "classpath:unrelated",
        )) {
            assertFailsWith<IllegalArgumentException> { FlywayConfig.fromEnv(hosted + (key to value)) }
        }
    }

    @Test
    fun `unknown installation mode is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            FlywayConfig.fromEnv(environment + ("FLYWAY_MODE" to "other"))
        }
    }
}
