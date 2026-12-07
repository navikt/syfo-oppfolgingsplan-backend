package no.nav.syfo.oppfolgingsplan.db

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Isolate
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils
import org.postgresql.util.PSQLException
import java.time.Instant
import java.util.UUID

@Isolate
class ForesporselOmPlanSchemaTest :
    DescribeSpec({
        describe("foresporsel_om_plan schema") {
            it("keeps the Exposed mapping aligned with the Flyway schema") {
                val drift = transaction(TestDB.database.exposedDatabase) {
                    MigrationUtils.statementsRequiredForDatabaseMigration(ForesporselOmPlanTable, withLogs = false)
                }

                withClue("Foresporsel om plan schema drift:\n${drift.joinToString("\n")}") {
                    drift.shouldBeEmpty()
                }
            }

            it("rejects a forespørsel for a sykmeldingsperiode that does not exist") {
                val error = shouldThrow<Exception> {
                    TestDB.database.persistForesporselOmPlanAndEnqueueVarsel(
                        sykmeldtFnr = "00000000000",
                        organisasjonsnummer = "999999999",
                        sykmeldingsperiodeId = UUID.randomUUID(),
                        sykefravaerStartedAt = Instant.now(),
                        varselAvailableAt = Instant.now(),
                    )
                }

                val postgresError = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<PSQLException>()
                    .first()
                postgresError.sqlState shouldBe "23503"
                postgresError.serverErrorMessage?.constraint shouldBe "fk_foresporsel_om_plan_sykmeldingsperiode"
            }
        }
    })
