package no.nav.syfo.oppfolgingsplan.db

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import no.nav.syfo.TestDB
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.database.exposedTransaction
import no.nav.syfo.application.outbox.db.OutboxTable
import no.nav.syfo.countWaitingForLock
import no.nav.syfo.defaultOppfolgingsplan
import no.nav.syfo.defaultPersistedOppfolgingsplan
import no.nav.syfo.defaultSykmeldt
import no.nav.syfo.oppfolgingsplan.db.domain.toSykmeldtOppfolgingsplanOverviewResponse
import no.nav.syfo.oppfolgingsplan.db.domain.toUnntaksvurderingMetadata
import no.nav.syfo.oppfolgingsplan.dto.FerdigstiltPlanHendelse
import no.nav.syfo.oppfolgingsplan.outbox.OppfolgingsplanOutboxMessageType
import no.nav.syfo.persistAllowedUnntaksvurdering
import no.nav.syfo.persistOppfolgingsplan
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.db.domain.SykmeldingsperiodeToStore
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class ForesporselOmPlanDAOTest :
    DescribeSpec({
        val testDb = TestDB.database
        val sykmeldingsperiodeRepository = SykmeldingsperiodeRepository(testDb)
        val sykmeldtFnr = "00000000000"
        val organisasjonsnummer = "111111111"

        beforeTest {
            TestDB.clearAllData()
        }

        fun storeAnker(
            organisasjonsnummer: String,
            sykmeldingId: String,
            fom: LocalDate,
            tom: LocalDate,
        ): UUID {
            sykmeldingsperiodeRepository.storeSykmeldingsperioder(
                listOf(
                    SykmeldingsperiodeToStore(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                        sykmeldingId = sykmeldingId,
                        fom = fom,
                        tom = tom,
                    ),
                ),
            )
            return sykmeldingsperiodeRepository.findBySykmeldingId(sykmeldingId).single().id
        }

        fun JdbcTransaction.insertForesporsel(
            anker: UUID,
            fnr: String = sykmeldtFnr,
            orgnummer: String = organisasjonsnummer,
        ) {
            ForesporselOmPlanTable.insert {
                it[ForesporselOmPlanTable.sykmeldtFnr] = fnr
                it[ForesporselOmPlanTable.organisasjonsnummer] = orgnummer
                it[ForesporselOmPlanTable.sykmeldingsperiodeId] = anker
            }
        }

        fun storeActiveAnker(): UUID = LocalDate.now().let { today ->
            storeAnker(organisasjonsnummer, "aktiv-sykmelding", today.minusDays(7), today.plusDays(7))
        }

        val activeSykefravaerStartedAt = startOfDay(LocalDate.now().minusDays(7))

        /**
         * Runs [racingRequests] while another transaction holds [competingWrite] uncommitted. Each request
         * starts once the previous one waits, so they queue for the lock in list order. The poll proves
         * that every request waited for that transaction before it answered.
         */
        suspend fun <T> raceAgainstUncommitted(
            competingWrite: JdbcTransaction.() -> Unit,
            waitingQueryPattern: String,
            racingRequests: List<suspend () -> T>,
        ): List<T> {
            val competingWriteDone = CountDownLatch(1)
            val allowCompetingCommit = CountDownLatch(1)
            return coroutineScope {
                val competing = async(Dispatchers.IO) {
                    testDb.exposedTransaction {
                        competingWrite()
                        competingWriteDone.countDown()
                        check(allowCompetingCommit.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                            "The competing transaction was never released"
                        }
                    }
                }
                try {
                    competingWriteDone.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS) shouldBe true
                    val racing = mutableListOf<Deferred<T>>()
                    racingRequests.forEach { request ->
                        racing += async(Dispatchers.IO) { request() }
                        withTimeout(LATCH_TIMEOUT_SECONDS.seconds) {
                            while (testDb.countWaitingForLock(waitingQueryPattern) < racing.size) {
                                check(racing.none { it.isCompleted }) {
                                    "A request answered without waiting for the competing transaction"
                                }
                                delay(20)
                            }
                        }
                    }
                    allowCompetingCommit.countDown()
                    competing.await()
                    racing.awaitAll()
                } finally {
                    allowCompetingCommit.countDown()
                }
            }
        }

        describe("persistForesporselOmPlanAndEnqueueVarsel") {
            it("stores one forespørsel and one varsel command per sykefravær") {
                val anker = storeActiveAnker()

                testDb.persistForesporselOmPlanAndEnqueueVarsel(
                    sykmeldtFnr,
                    organisasjonsnummer,
                    anker,
                    activeSykefravaerStartedAt,
                    Instant.now(),
                ) shouldBe PersistForesporselOmPlanResult.CREATED
                testDb.persistForesporselOmPlanAndEnqueueVarsel(
                    sykmeldtFnr,
                    organisasjonsnummer,
                    anker,
                    activeSykefravaerStartedAt,
                    Instant.now(),
                ) shouldBe PersistForesporselOmPlanResult.ALREADY_ASKED

                testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).size shouldBe 1
                testDb.countVarselCommands() shouldBe 2
            }

            it("stores nothing when the database clock stamps the forespørsel before the cutoff the check used") {
                val anker = storeActiveAnker()
                val sykefravaerStartedAheadOfTheDatabaseClock = Instant.now().plusSeconds(3600)

                shouldThrow<IllegalStateException> {
                    testDb.persistForesporselOmPlanAndEnqueueVarsel(
                        sykmeldtFnr,
                        organisasjonsnummer,
                        anker,
                        sykefravaerStartedAheadOfTheDatabaseClock,
                        Instant.now(),
                    )
                }

                testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).shouldBeEmpty()
                testDb.countVarselCommands() shouldBe 0
            }

            it("stores nothing and enqueues no varsel when a ferdigstilt plan became the newest hendelse") {
                val anker = storeActiveAnker()
                testDb.persistOppfolgingsplan(
                    defaultPersistedOppfolgingsplan().copy(sykmeldtFnr = sykmeldtFnr, organisasjonsnummer = organisasjonsnummer),
                )

                testDb.persistForesporselOmPlanAndEnqueueVarsel(
                    sykmeldtFnr,
                    organisasjonsnummer,
                    anker,
                    activeSykefravaerStartedAt,
                    Instant.now(),
                ) shouldBe PersistForesporselOmPlanResult.NEWEST_HENDELSE_IS_FERDIGSTILT_PLAN

                testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).shouldBeEmpty()
                testDb.countVarselCommands() shouldBe 0
            }

            it("waits for a concurrent forespørsel in the same sykefravær with another anker and enqueues no varsel") {
                val anker = storeActiveAnker()
                val earlierAnker = storeAnker(
                    organisasjonsnummer,
                    "tidligere-overlappende-sykmelding",
                    LocalDate.now().minusDays(9),
                    LocalDate.now().plusDays(7),
                )

                raceAgainstUncommitted(
                    competingWrite = {
                        acquireSykmeldtVirksomhetLock(sykmeldtFnr, organisasjonsnummer)
                        insertForesporsel(anker)
                    },
                    waitingQueryPattern = "%pg_advisory_xact_lock%",
                    racingRequests = listOf {
                        testDb.persistForesporselOmPlanAndEnqueueVarsel(
                            sykmeldtFnr,
                            organisasjonsnummer,
                            earlierAnker,
                            startOfDay(LocalDate.now().minusDays(9)),
                            Instant.now(),
                        )
                    },
                ).single() shouldBe PersistForesporselOmPlanResult.ALREADY_ASKED

                testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).map { it.sykmeldingsperiodeId } shouldBe
                    listOf(anker)
                testDb.countVarselCommands() shouldBe 0
            }

            it("lets only one of two requests store a forespørsel when an unntak waits for the lock between them") {
                val anker = storeActiveAnker()
                val request: suspend () -> Any = {
                    testDb.persistForesporselOmPlanAndEnqueueVarsel(
                        sykmeldtFnr,
                        organisasjonsnummer,
                        anker,
                        activeSykefravaerStartedAt,
                        Instant.now(),
                    )
                }
                val unntak: suspend () -> Any = {
                    testDb.persistAllowedUnntaksvurdering(
                        "10987654321",
                        defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer),
                        "Unntak mellom forespørslene",
                    )
                }

                val results = raceAgainstUncommitted(
                    competingWrite = { acquireSykmeldtVirksomhetLock(sykmeldtFnr, organisasjonsnummer) },
                    waitingQueryPattern = "%pg_advisory_xact_lock%",
                    racingRequests = listOf(request, unntak, request),
                )

                results.count { it == PersistForesporselOmPlanResult.CREATED } shouldBe 1
                testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).size shouldBe 1
                testDb.countVarselCommands() shouldBe 2
            }
        }

        describe("closing the varsler when the leder makes a plan") {
            it("closes the varsler of every forespørsel from the sykmeldt at the virksomhet, and of no other") {
                val anker = storeActiveAnker()
                val annenVirksomhet = "222222222"
                val annenSykmeldt = "11111111111"
                testDb.exposedTransaction {
                    insertForesporsel(anker)
                    insertForesporsel(anker)
                    insertForesporsel(anker, orgnummer = annenVirksomhet)
                    insertForesporsel(anker, fnr = annenSykmeldt)
                }

                OppfolgingsplanFinalizationRepository(testDb).finalize(
                    OppfolgingsplanFinalizationCommand(
                        narmesteLederFnr = "10987654321",
                        sykmeldt = defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer),
                        createOppfolgingsplanRequest = defaultOppfolgingsplan(),
                        stillingstittel = null,
                        stillingsprosent = null,
                        reminderDefinitions = emptyList(),
                    ),
                )

                val answered = testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer))
                val untouched = testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(annenVirksomhet)) +
                    testDb.findForesporslerOmPlanBy(annenSykmeldt, listOf(organisasjonsnummer))
                answered.map { testDb.countInactivationCommands(it.uuid) } shouldBe listOf(4, 4)
                untouched.map { testDb.countInactivationCommands(it.uuid) } shouldBe listOf(0, 0)
            }
        }

        describe("closing the varsler when the leder reports an unntak") {
            val sykmeldt = defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer)

            it("closes the varsler of the forespørsler made before the unntak, and not of one made after it") {
                val anker = storeActiveAnker()
                testDb.exposedTransaction { insertForesporsel(anker) }
                val madeBefore = testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
                testDb.exposedTransaction { insertForesporsel(anker) }
                val madeAfter = testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer))
                    .single { it.uuid != madeBefore.uuid }
                testDb.setForesporselOmPlanCreatedAt(madeAfter.uuid, Instant.now().plusSeconds(3600))

                testDb.persistAllowedUnntaksvurdering("10987654321", sykmeldt, "Unntak")

                testDb.countInactivationCommands(madeBefore.uuid) shouldBe 4
                testDb.countInactivationCommands(madeAfter.uuid) shouldBe 0
            }

            it("waits for a forespørsel that is being stored, and closes its varsler when it was made first") {
                val anker = storeActiveAnker()

                raceAgainstUncommitted(
                    competingWrite = {
                        acquireSykmeldtVirksomhetLock(sykmeldtFnr, organisasjonsnummer)
                        insertForesporsel(anker)
                    },
                    waitingQueryPattern = "%pg_advisory_xact_lock%",
                    racingRequests = listOf { testDb.persistAllowedUnntaksvurdering("10987654321", sykmeldt, "Unntak") },
                )

                val foresporsel = testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
                testDb.countInactivationCommands(foresporsel.uuid) shouldBe 4
            }
        }

        describe("findForesporselOmPlanSnapshot") {
            it("agrees with the oversikt when a plan and an unntak have the same timestamp") {
                val tidspunkt = Instant.parse("2026-01-22T12:00:00Z")
                // The unntak is stored first because a plan blocks a new unntak.
                val unntakUuid = testDb.persistAllowedUnntaksvurdering(
                    "10987654321",
                    defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer),
                    null,
                )
                testDb.setUnntaksvurderingIdAndCreatedAt(
                    uuid = unntakUuid,
                    newUuid = UUID.fromString("00000000-0000-0000-0000-000000000000"),
                    createdAt = tidspunkt,
                )
                testDb.persistOppfolgingsplan(
                    defaultPersistedOppfolgingsplan().copy(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                        createdAt = tidspunkt,
                    ),
                )

                val oversikt = testDb.findAllOppfolgingsplanerBy(sykmeldtFnr).toSykmeldtOppfolgingsplanOverviewResponse(
                    unntaksvurderinger = testDb.findAllUnntaksvurderingerBy(sykmeldtFnr).map { it.toUnntaksvurderingMetadata() },
                    virksomhetsnumreMedAktivSykmelding = emptyList(),
                    gjeldendeSykefravaerByVirksomhet = emptyMap(),
                )

                oversikt.virksomheter.single().oppfolgingsplanhendelser.first().shouldBeInstanceOf<FerdigstiltPlanHendelse>()
                testDb.findForesporselOmPlanSnapshot(sykmeldtFnr, organisasjonsnummer).newestHendelseIsFerdigstiltPlan shouldBe true
            }
        }

        describe("softDeleteExpiredForesporslerOmPlan") {
            it("hides a forespørsel six months after the last valid sykmeldingsperiode and keeps current ones") {
                val today = LocalDate.now()
                val expiredAnker = storeAnker("111111111", "utlopt-sykmelding", today.minusMonths(9), today.minusMonths(7))
                storeAnker("111111111", "invalidert-sykmelding", today.minusDays(7), today.plusDays(7))
                sykmeldingsperiodeRepository.invalidateSykmelding("invalidert-sykmelding")
                val activeAnker = storeAnker("222222222", "aktiv-sykmelding", today.minusDays(7), today.plusDays(7))
                testDb.persistForesporselOmPlanAndEnqueueVarsel(
                    sykmeldtFnr,
                    "111111111",
                    expiredAnker,
                    startOfDay(today.minusMonths(9)),
                    Instant.now(),
                )
                testDb.persistForesporselOmPlanAndEnqueueVarsel(
                    sykmeldtFnr,
                    "222222222",
                    activeAnker,
                    startOfDay(today.minusDays(7)),
                    Instant.now(),
                )

                testDb.softDeleteExpiredForesporslerOmPlan() shouldBe 1

                testDb.findForesporslerOmPlanBy(sykmeldtFnr, listOf("111111111", "222222222"))
                    .associate { it.sykmeldingsperiodeId to (it.skjultFra != null) } shouldBe mapOf(
                    expiredAnker to true,
                    activeAnker to false,
                )
            }
        }
    })

/** The varsel commands for both channels. */
private fun DatabaseInterface.countVarselCommands(): Int = connection.use { connection ->
    connection.prepareStatement("SELECT COUNT(*) FROM outbox WHERE message_type IN (?, ?)").use { statement ->
        statement.setString(1, OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER.value)
        statement.setString(2, OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE.value)
        statement.executeQuery().use { resultSet ->
            resultSet.next()
            resultSet.getInt(1)
        }
    }
}

private fun DatabaseInterface.setUnntaksvurderingIdAndCreatedAt(
    uuid: UUID,
    newUuid: UUID,
    createdAt: Instant,
) = connection.use { connection ->
    connection.prepareStatement("UPDATE unntaksvurdering SET uuid = ?, created_at = ? WHERE uuid = ?").use { statement ->
        statement.setObject(1, newUuid)
        statement.setTimestamp(2, Timestamp.from(createdAt))
        statement.setObject(3, uuid)
        statement.executeUpdate()
    }
    connection.commit()
}

/** The closing commands of the forespørsel: both channels, now and a week later. */
private suspend fun DatabaseInterface.countInactivationCommands(foresporselUuid: UUID): Int = exposedTransaction {
    val inactivationTypes = OppfolgingsplanOutboxMessageType.foresporselOmPlanInactivationTypes.map { it.value }
    OutboxTable.selectAll()
        .where { (OutboxTable.messageType inList inactivationTypes) and (OutboxTable.externalRef eq foresporselUuid.toString()) }
        .count()
        .toInt()
}

/** The database sets created_at with its own clock, so a test that needs a later forespørsel moves it. */
private suspend fun DatabaseInterface.setForesporselOmPlanCreatedAt(
    uuid: UUID,
    createdAt: Instant,
) = exposedTransaction {
    ForesporselOmPlanTable.update({ ForesporselOmPlanTable.uuid eq uuid }) {
        it[ForesporselOmPlanTable.createdAt] = createdAt.atOffset(ZoneOffset.UTC)
    }
}

private const val LATCH_TIMEOUT_SECONDS = 10L

private fun startOfDay(date: LocalDate): Instant = date.atStartOfDay(ZoneId.of("Europe/Oslo")).toInstant()
