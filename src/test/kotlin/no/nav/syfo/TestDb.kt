package no.nav.syfo

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.dinesykmeldte.client.Sykmeldt
import no.nav.syfo.oppfolgingsplan.db.PersistUnntaksvurderingResult
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedOppfolgingsplan
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedOppfolgingsplanUtkast
import no.nav.syfo.oppfolgingsplan.db.persistUnntaksvurdering
import no.nav.syfo.oppfolgingsplan.db.toOppfolgingsplanUtkastDTO
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.toJsonString
import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.wait.strategy.HostPortWaitStrategy
import java.sql.Connection
import java.sql.Date
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

private val objectMapper = jacksonObjectMapper()

class PsqlContainer : PostgreSQLContainer<PsqlContainer>("postgres:17-alpine")

private val log = LoggerFactory.getLogger(TestDB::class.qualifiedName)

class TestDatabase(
    private val connectionName: String,
    private val dbUsername: String,
    private val dbPassword: String,
) : DatabaseInterface {
    private val dataSource: HikariDataSource =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = connectionName
                username = dbUsername
                password = dbPassword
                // Lock race tests hold one connection with the lock, three waiting requests and one poll.
                maximumPoolSize = 6
                minimumIdle = 1
                isAutoCommit = false
                connectionTimeout = 10_000
                transactionIsolation = "TRANSACTION_REPEATABLE_READ"
                validate()
            },
        )
    override val connection: Connection
        get() = dataSource.connection

    override val exposedDatabase: ExposedDatabase = ExposedDatabase.connect(dataSource)

    init {
        runFlywayMigrations()
    }

    private fun runFlywayMigrations() = Flyway.configure().run {
        locations("db")
        configuration(mapOf("flyway.postgresql.transactional.lock" to "false"))
        dataSource(connectionName, dbUsername, dbPassword)
        load().migrate()
    }
}

class TestDB private constructor() {
    companion object {
        val database: DatabaseInterface

        private val psqlContainer: PsqlContainer

        init {
            try {
                psqlContainer =
                    PsqlContainer()
                        .withExposedPorts(5432)
                        .withUsername("username")
                        .withPassword("password")
                        .withDatabaseName("database")

                psqlContainer.waitingFor(HostPortWaitStrategy())
                psqlContainer.start()
                val username = "username"
                val password = "password"
                val connectionName = psqlContainer.jdbcUrl

                database = TestDatabase(connectionName, username, password)
            } catch (ex: Exception) {
                log.error("Error", ex)
                throw ex
            }
        }

        fun clearAllData() = database.connection.use {
            it
                .prepareStatement(
                    """
                    DELETE FROM outbox;
                    DELETE FROM unntaksvurdering;
                    DELETE FROM paaminnelse;
                    DELETE FROM foresporsel_om_plan;
                    DELETE FROM sykmeldingsperiode;
                    DELETE FROM oppfolgingsplan_utkast;
                    DELETE FROM oppfolgingsplan;
                """,
                ).use { ps -> ps.executeUpdate() }
            it.commit()
        }

        fun createIsolatedDatabase(): TestDatabaseConnection {
            val databaseName = "test_${UUID.randomUUID().toString().replace("-", "")}"
            database.connection.use { connection ->
                connection.autoCommit = true
                connection.createStatement().use { statement ->
                    statement.execute("CREATE DATABASE $databaseName")
                }
            }
            return TestDatabaseConnection(
                jdbcUrl = psqlContainer.jdbcUrl.substringBeforeLast('/') + "/$databaseName",
                username = psqlContainer.username,
                password = psqlContainer.password,
            )
        }
    }
}

data class TestDatabaseConnection(
    val jdbcUrl: String,
    val username: String,
    val password: String,
)

fun DatabaseInterface.persistOppfolgingsplan(
    persistedOppfolgingsplan: PersistedOppfolgingsplan,
): UUID {
    val insertStatement = """
        INSERT INTO oppfolgingsplan (
            sykmeldt_fnr,
            sykmeldt_full_name,
            narmeste_leder_id,
            narmeste_leder_fnr,
            organisasjonsnummer,
            organisasjonsnavn,
            narmeste_leder_full_name,
            stillingstittel,
            stillingsprosent,
            content,
            evalueringsdato,
            evaluering_paaminnelse,
            skal_deles_med_lege,
            skal_deles_med_veileder,
            created_at,
            skjult_fra,
            feilregistrert,
            feilregistrert_aarsak
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        RETURNING uuid
    """.trimIndent()

    connection.use { connection ->
        connection.prepareStatement(insertStatement).use {
            it.setString(1, persistedOppfolgingsplan.sykmeldtFnr)
            it.setString(2, persistedOppfolgingsplan.sykmeldtFullName)
            it.setString(3, persistedOppfolgingsplan.narmesteLederId)
            it.setString(4, persistedOppfolgingsplan.narmesteLederFnr)
            it.setString(5, persistedOppfolgingsplan.organisasjonsnummer)
            it.setString(6, persistedOppfolgingsplan.organisasjonsnavn)
            it.setString(7, persistedOppfolgingsplan.narmesteLederFullName)
            it.setString(8, persistedOppfolgingsplan.stillingstittel)
            it.setBigDecimal(9, persistedOppfolgingsplan.stillingsprosent)
            it.setObject(10, persistedOppfolgingsplan.content.toJsonString(), Types.OTHER)
            it.setDate(11, Date.valueOf(persistedOppfolgingsplan.evalueringsdato.toString()))
            it.setBoolean(12, persistedOppfolgingsplan.evalueringPaaminnelse)
            it.setBoolean(13, persistedOppfolgingsplan.skalDelesMedLege)
            it.setBoolean(14, persistedOppfolgingsplan.skalDelesMedVeileder)
            it.setTimestamp(15, Timestamp.from(persistedOppfolgingsplan.createdAt))
            if (persistedOppfolgingsplan.skjultFra != null) {
                it.setTimestamp(16, Timestamp.from(persistedOppfolgingsplan.skjultFra))
            } else {
                it.setNull(16, Types.TIMESTAMP_WITH_TIMEZONE)
            }
            if (persistedOppfolgingsplan.feilregistrert != null) {
                it.setTimestamp(17, Timestamp.from(persistedOppfolgingsplan.feilregistrert))
            } else {
                it.setNull(17, Types.TIMESTAMP_WITH_TIMEZONE)
            }
            it.setString(18, persistedOppfolgingsplan.feilregistrertAarsak)
            val resultSet = it.executeQuery()
            connection.commit()
            resultSet.next()
            return resultSet.getObject("uuid", UUID::class.java)
        }
    }
}

fun DatabaseInterface.persistOppfolgingsplanUtkast(
    persistedOppfolgingsplanUtkast: PersistedOppfolgingsplanUtkast,
) {
    val insertStatement = """
        INSERT INTO oppfolgingsplan_utkast (
            uuid,
            sykmeldt_fnr,
            narmeste_leder_id,
            narmeste_leder_fnr,
            organisasjonsnummer,
            content,
            created_at,
            updated_at
        ) VALUES (?, ?, ?, ?, ?, ?, NOW(), NOW())
        ON CONFLICT (narmeste_leder_id) DO UPDATE SET
            sykmeldt_fnr = EXCLUDED.sykmeldt_fnr,
            narmeste_leder_fnr = EXCLUDED.narmeste_leder_fnr,
            organisasjonsnummer = EXCLUDED.organisasjonsnummer,
            content = EXCLUDED.content,
            updated_at = NOW()
    """.trimIndent()

    connection.use { connection ->
        connection.prepareStatement(insertStatement).use {
            it.setObject(1, persistedOppfolgingsplanUtkast.uuid)
            it.setString(2, persistedOppfolgingsplanUtkast.sykmeldtFnr)
            it.setString(3, persistedOppfolgingsplanUtkast.narmesteLederId)
            it.setString(4, persistedOppfolgingsplanUtkast.narmesteLederFnr)
            it.setString(5, persistedOppfolgingsplanUtkast.organisasjonsnummer)
            it.setObject(6, objectMapper.writeValueAsString(persistedOppfolgingsplanUtkast.content), Types.OTHER)
            it.executeUpdate()
        }
        connection.commit()
    }
}

fun DatabaseInterface.setOppfolgingsplanUtkastUpdatedAt(
    uuid: UUID,
    updatedAt: Instant,
) {
    connection.use { connection ->
        connection.prepareStatement(
            """
            UPDATE oppfolgingsplan_utkast
            SET updated_at = ?
            WHERE uuid = ?
            """.trimIndent(),
        ).use {
            it.setTimestamp(1, Timestamp.from(updatedAt))
            it.setObject(2, uuid)
            it.executeUpdate()
        }
        connection.commit()
    }
}

fun DatabaseInterface.findOppfolgingsplanUtkastByNarmesteLederId(
    narmesteLederId: String,
): PersistedOppfolgingsplanUtkast? = connection.use { connection ->
    connection.prepareStatement(
        """
        SELECT *
        FROM oppfolgingsplan_utkast
        WHERE narmeste_leder_id = ?
        """.trimIndent(),
    ).use {
        it.setString(1, narmesteLederId)
        val resultSet = it.executeQuery()
        if (resultSet.next()) {
            resultSet.toOppfolgingsplanUtkastDTO()
        } else {
            null
        }
    }
}

/** Stores an unntak through the production path and fails the test when a plan or an utkast blocks it. */
suspend fun DatabaseInterface.persistAllowedUnntaksvurdering(
    narmesteLederFnr: String,
    sykmeldt: Sykmeldt,
    narmesteLederFullName: String?,
): UUID = persistUnntaksvurdering(narmesteLederFnr, sykmeldt, narmesteLederFullName)
    .shouldBeInstanceOf<PersistUnntaksvurderingResult.Created>()
    .uuid

/** How many other backends run a statement matching [queryPattern] and wait for a lock held by a concurrent transaction. */
fun DatabaseInterface.countWaitingForLock(queryPattern: String): Int = connection.use { connection ->
    connection.prepareStatement(
        """
        SELECT COUNT(*)
        FROM pg_stat_activity
        WHERE pid <> pg_backend_pid()
          AND wait_event_type = 'Lock'
          AND query ILIKE ?
        """.trimIndent(),
    ).use { statement ->
        statement.setString(1, queryPattern)
        statement.executeQuery().use { resultSet ->
            resultSet.next()
            resultSet.getInt(1)
        }
    }
}
