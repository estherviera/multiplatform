package com.nexora.backend.adapter.persistence.postgres

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationInfo
import org.flywaydb.core.api.output.MigrateResult
import org.flywaydb.core.api.output.ValidateResult
import org.postgresql.ds.PGSimpleDataSource

data class MigrationSummary(
    val schema: String,
    val migrationsExecuted: Int,
    val targetSchemaVersion: String?,
)

class FlywayMigrator(
    private val config: FlywayConfig,
) {
    internal fun dataSource() = PGSimpleDataSource().apply {
        setURL(config.jdbcUrl)
        user = config.username
        password = config.password
        sslMode = config.sslMode
        currentSchema = config.schema
        connectTimeout = config.connectTimeoutSeconds
        applicationName = "nexora-flyway-migrator"
    }

    private fun buildFlyway(bootstrap: Boolean = false): Flyway {
        val locations = if (config.hosted) config.locations + HOSTED_LOCATION else config.locations
        val builder = Flyway.configure()
            .dataSource(dataSource())
            .schemas(config.schema)
            .defaultSchema(config.schema)
            .createSchemas(false)
            .table(HISTORY_TABLE)
            .locations(*locations.toTypedArray())
            .cleanDisabled(true)
            .baselineOnMigrate(false)
            .validateOnMigrate(true)
        if (bootstrap) builder.target("2")
        return builder.load()
    }

    fun bootstrapHosted(): MigrationSummary {
        require(config.hosted) { "bootstrap-hosted requires FLYWAY_MODE=hosted" }
        return migrateToTarget(bootstrap = true)
    }

    fun migrate(): MigrationSummary {
        if (config.hosted) {
            check(hasHostedAuthLink()) {
                "Run bootstrap-hosted and infra/hosted/link-auth-profiles.sql before hosted migrate"
            }
        }
        return migrateToTarget()
    }

    private fun migrateToTarget(bootstrap: Boolean = false): MigrationSummary {
        val result: MigrateResult = buildFlyway(bootstrap).migrate()
        return MigrationSummary(
            schema = config.schema,
            migrationsExecuted = result.migrationsExecuted,
            targetSchemaVersion = result.targetSchemaVersion ?: result.initialSchemaVersion,
        )
    }

    private fun hasHostedAuthLink(): Boolean = dataSource().connection.use(::hasAuthProfileLink)

    fun validate(): ValidateResult = buildFlyway().validateWithResult()

    fun info(): List<MigrationInfo> = buildFlyway().info().all().toList()

    companion object {
        internal fun hasAuthProfileLink(connection: java.sql.Connection): Boolean =
            connection.createStatement().use { statement ->
                statement.executeQuery(HOSTED_AUTH_LINK_CHECK).use { rows -> rows.next() && rows.getBoolean(1) }
            }

        const val HISTORY_TABLE = "flyway_schema_history"
        private const val HOSTED_LOCATION = "classpath:db/migration-hosted"
        // Catalog lookup avoids requiring USAGE on the managed auth schema.
        private const val HOSTED_AUTH_LINK_CHECK = """
            SELECT EXISTS (
                SELECT 1
                FROM pg_catalog.pg_constraint fk
                JOIN pg_catalog.pg_class source ON source.oid = fk.conrelid
                JOIN pg_catalog.pg_namespace source_ns ON source_ns.oid = source.relnamespace
                JOIN pg_catalog.pg_class target ON target.oid = fk.confrelid
                JOIN pg_catalog.pg_namespace target_ns ON target_ns.oid = target.relnamespace
                JOIN pg_catalog.pg_attribute source_id ON source_id.attrelid = source.oid AND source_id.attname = 'id'
                JOIN pg_catalog.pg_attribute target_id ON target_id.attrelid = target.oid AND target_id.attname = 'id'
                WHERE source_ns.nspname = 'nexora' AND source.relname = 'profiles'
                  AND target_ns.nspname = 'auth' AND target.relname = 'users'
                  AND fk.contype = 'f' AND fk.convalidated AND fk.confdeltype = 'r'
                  AND fk.conkey = ARRAY[source_id.attnum] AND fk.confkey = ARRAY[target_id.attnum]
            )
        """
    }
}
