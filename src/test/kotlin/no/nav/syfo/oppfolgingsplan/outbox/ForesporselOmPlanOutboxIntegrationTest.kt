package no.nav.syfo.oppfolgingsplan.outbox

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import no.nav.syfo.TestDB
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.database.exposedTransaction
import no.nav.syfo.application.outbox.MutableClock
import no.nav.syfo.application.outbox.OutboxWorker
import no.nav.syfo.application.outbox.db.deleteTerminalOutboxMessages
import no.nav.syfo.application.outbox.db.findOutboxMessage
import no.nav.syfo.countWaitingForLock
import no.nav.syfo.defaultOppfolgingsplan
import no.nav.syfo.defaultPersistedOppfolgingsplan
import no.nav.syfo.defaultSykmeldt
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.narmesteleder.client.Narmesteleder
import no.nav.syfo.oppfolgingsplan.db.ForesporselOmPlanTable
import no.nav.syfo.oppfolgingsplan.db.OppfolgingsplanFinalizationCommand
import no.nav.syfo.oppfolgingsplan.db.OppfolgingsplanFinalizationRepository
import no.nav.syfo.oppfolgingsplan.db.UnntaksvurderingTable
import no.nav.syfo.oppfolgingsplan.db.findForesporslerOmPlanBy
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.persistAllowedUnntaksvurdering
import no.nav.syfo.persistOppfolgingsplan
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.db.domain.SykmeldingsperiodeToStore
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class ForesporselOmPlanOutboxIntegrationTest :
    DescribeSpec({
        val sykmeldtFnr = "00000000000"
        val organisasjonsnummer = "999999999"
        val narmestelederId = UUID.fromString("9e629cad-a60c-464c-98ef-f30dd33f2da6")
        val repository = SykmeldingsperiodeRepository(TestDB.database)
        val narmestelederClient = mockk<INarmestelederClient>()
        val service = ForesporselOmPlanService(
            database = TestDB.database,
            sykmeldingsperiodeRepository = repository,
            narmestelederClient = narmestelederClient,
        )

        beforeTest {
            TestDB.clearAllData()
            val today = LocalDate.now(ZoneId.of("Europe/Oslo"))
            repository.storeSykmeldingsperioder(
                listOf(
                    SykmeldingsperiodeToStore(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                        sykmeldingId = "sykmelding",
                        fom = today.minusDays(7),
                        tom = today.plusDays(7),
                    ),
                ),
            )
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } returns Narmesteleder(
                id = narmestelederId,
                nationalIdentificationNumber = "10987654321",
                emailAddresses = emptyList(),
            )
        }

        fun minSideArbeidsgiverHandler(
            publisher: BudstikkaPublisher,
            clock: Clock,
            foresporselOmPlanService: ForesporselOmPlanService,
        ) = ForesporselOmPlanMinSideArbeidsgiverOutboxHandler(
            database = TestDB.database,
            foresporselOmPlanService = foresporselOmPlanService,
            narmestelederClient = narmestelederClient,
            publisher = publisher,
            clock = clock,
        )

        /** Only the Min side – arbeidsgiver channel, whose leder lookup several tests interrupt. */
        fun worker(
            publisher: BudstikkaPublisher,
            clock: Clock = Clock.system(ZoneId.of("Europe/Oslo")),
            foresporselOmPlanService: ForesporselOmPlanService = service,
        ) = OutboxWorker(
            database = TestDB.database,
            handlers = listOf(minSideArbeidsgiverHandler(publisher, clock, foresporselOmPlanService)),
            clock = clock,
        )

        fun workerForBothChannels(publisher: BudstikkaPublisher): OutboxWorker {
            val clock = Clock.system(ZoneId.of("Europe/Oslo"))
            return OutboxWorker(
                database = TestDB.database,
                handlers = listOf(
                    minSideArbeidsgiverHandler(publisher, clock, service),
                    ForesporselOmPlanDineSykmeldteOutboxHandler(
                        database = TestDB.database,
                        foresporselOmPlanService = service,
                        publisher = publisher,
                        clock = clock,
                    ),
                ),
                clock = clock,
            )
        }

        fun closingWorker(
            publisher: BudstikkaPublisher,
            clock: Clock = Clock.system(ZoneId.of("Europe/Oslo")),
        ) = OutboxWorker(
            database = TestDB.database,
            handlers = listOf(
                ForesporselOmPlanMinSideArbeidsgiverInactivationOutboxHandler(TestDB.database, publisher),
                ForesporselOmPlanDineSykmeldteInactivationOutboxHandler(TestDB.database, publisher),
            ),
            clock = clock,
        )

        suspend fun finalizePlan() = OppfolgingsplanFinalizationRepository(TestDB.database).finalize(
            OppfolgingsplanFinalizationCommand(
                narmesteLederFnr = "10987654321",
                sykmeldt = defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer),
                createOppfolgingsplanRequest = defaultOppfolgingsplan(),
                stillingstittel = null,
                stillingsprosent = null,
                reminderDefinitions = emptyList(),
            ),
        )

        /** The closings are stamped with the database clock, so the test runs them by their own due time. */
        suspend fun clockAtClosingsDue(foresporselUuid: UUID, dedupKey: String = foresporselUuid.toString()): MutableClock {
            val dueAt = OppfolgingsplanOutboxMessageType.foresporselOmPlanInactivationTypes.maxOf { messageType ->
                TestDB.database.findOutboxMessage(messageType, dedupKey).shouldNotBeNull().availableAt
            }
            return MutableClock(dueAt, ZoneId.of("Europe/Oslo"))
        }

        suspend fun closingEventId(messageType: OppfolgingsplanOutboxMessageType, dedupKey: String): UUID = TestDB.database.findOutboxMessage(messageType, dedupKey).shouldNotBeNull().uuid

        it("closes the oppgave and the Dine sykmeldte activity after they are sent, when the leder makes a plan") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            workerForBothChannels(publisher).runOnce().sent shouldBe 2

            finalizePlan()

            closingWorker(publisher, clockAtClosingsDue(foresporsel.uuid)).runOnce().sent shouldBe 2
            val dedupKey = foresporsel.uuid.toString()
            coVerify(exactly = 1) {
                publisher.publishForesporselOmPlanInactivation(
                    foresporsel.uuid,
                    organisasjonsnummer,
                    closingEventId(OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER_INACTIVATION, dedupKey),
                )
            }
            coVerify(exactly = 1) {
                publisher.publishForesporselOmPlanInactivationToDineSykmeldte(
                    foresporsel.uuid,
                    sykmeldtFnr,
                    closingEventId(OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE_INACTIVATION, dedupKey),
                )
            }
        }

        it("closes both varsler again a week after the answer, in case Budstikka delivered them after the first closing") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            workerForBothChannels(publisher).runOnce().sent shouldBe 2
            finalizePlan()
            val clock = clockAtClosingsDue(foresporsel.uuid)
            closingWorker(publisher, clock).runOnce().sent shouldBe 2

            clock.advance(Duration.ofDays(7).minusMinutes(1))
            closingWorker(publisher, clock).runOnce().sent shouldBe 0
            clock.advance(Duration.ofMinutes(1))
            closingWorker(publisher, clock).runOnce().sent shouldBe 2

            coVerify(exactly = 2) { publisher.publishForesporselOmPlanInactivation(foresporsel.uuid, organisasjonsnummer, any()) }
            coVerify(exactly = 2) { publisher.publishForesporselOmPlanInactivationToDineSykmeldte(foresporsel.uuid, sykmeldtFnr, any()) }
        }

        it("waits with the closing while the varsler are queued, and closes them once their creation was cancelled") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            finalizePlan()
            val clock = clockAtClosingsDue(foresporsel.uuid)

            closingWorker(publisher, clock).runOnce().deferred shouldBe 2
            coVerify(exactly = 0) { publisher.publishForesporselOmPlanInactivation(any(), any(), any()) }
            // A cancelled creation may still have reached Kafka if its SENT status was lost, so it is closed too.
            workerForBothChannels(publisher).runOnce().cancelled shouldBe 2
            clock.advance(Duration.ofMinutes(1))
            closingWorker(publisher, clock).runOnce().sent shouldBe 2

            coVerify(exactly = 1) { publisher.publishForesporselOmPlanInactivation(foresporsel.uuid, organisasjonsnummer, any()) }
            coVerify(exactly = 1) { publisher.publishForesporselOmPlanInactivationToDineSykmeldte(foresporsel.uuid, sykmeldtFnr, any()) }
        }

        it("closes the varsler when outbox retention has removed their creation before the leder answers") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            workerForBothChannels(publisher).runOnce().sent shouldBe 2
            TestDB.database.deleteSentCreationsLikeRetention()
            OppfolgingsplanOutboxMessageType.foresporselOmPlanTypes.forEach { creationType ->
                TestDB.database.findOutboxMessage(creationType, foresporsel.uuid.toString()) shouldBe null
            }

            finalizePlan()

            closingWorker(publisher, clockAtClosingsDue(foresporsel.uuid)).runOnce().sent shouldBe 2
            coVerify(exactly = 1) { publisher.publishForesporselOmPlanInactivation(foresporsel.uuid, organisasjonsnummer, any()) }
            coVerify(exactly = 1) { publisher.publishForesporselOmPlanInactivationToDineSykmeldte(foresporsel.uuid, sykmeldtFnr, any()) }
        }

        it("sends one varsel per channel with the outbox UUID as event id when the sykmeldt asks twice for the same sykefravær") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)

            workerForBothChannels(publisher).runOnce().sent shouldBe 2

            val foresporselUuid = slot<UUID>()
            val minSideArbeidsgiverEventId = slot<UUID>()
            val dineSykmeldteEventId = slot<UUID>()
            coVerify(exactly = 1) {
                publisher.publishForesporselOmPlan(
                    foresporselUuid = capture(foresporselUuid),
                    sykmeldtFnr = sykmeldtFnr,
                    orgnummer = organisasjonsnummer,
                    eventId = capture(minSideArbeidsgiverEventId),
                    narmestelederId = narmestelederId,
                )
            }
            coVerify(exactly = 1) {
                publisher.publishForesporselOmPlanToDineSykmeldte(
                    foresporselUuid = foresporselUuid.captured,
                    sykmeldtFnr = sykmeldtFnr,
                    orgnummer = organisasjonsnummer,
                    eventId = capture(dineSykmeldteEventId),
                )
            }
            TestDB.database.findOutboxMessage(
                OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER,
                foresporselUuid.captured.toString(),
            )?.uuid shouldBe minSideArbeidsgiverEventId.captured
            TestDB.database.findOutboxMessage(
                OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE,
                foresporselUuid.captured.toString(),
            )?.uuid shouldBe dineSykmeldteEventId.captured
        }

        it("cancels both varsler when the leder reports a new unntak before delivery, because it answers the forespørsel") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            TestDB.database.persistAllowedUnntaksvurdering(
                "10987654321",
                defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer),
                "Nytt unntak",
            )

            workerForBothChannels(publisher).runOnce().cancelled shouldBe 2

            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { publisher.publishForesporselOmPlanToDineSykmeldte(any(), any(), any(), any()) }
        }

        it("cancels the varsel when an unntak commits while delivery reads the state of a forespørsel that a plan answered") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            TestDB.database.persistOppfolgingsplan(
                defaultPersistedOppfolgingsplan().copy(
                    sykmeldtFnr = sykmeldtFnr,
                    organisasjonsnummer = organisasjonsnummer,
                    createdAt = foresporsel.createdAt.plusSeconds(60),
                ),
            )

            val result = whileReadingUnntakIsBlocked(
                storeUnntak = {
                    val unntakUuid = UnntaksvurderingTable.insertReturning(listOf(UnntaksvurderingTable.uuid)) {
                        it[UnntaksvurderingTable.sykmeldtFnr] = sykmeldtFnr
                        it[UnntaksvurderingTable.organisasjonsnummer] = organisasjonsnummer
                        it[UnntaksvurderingTable.narmesteLederFnr] = "10987654321"
                    }.single()[UnntaksvurderingTable.uuid]
                    UnntaksvurderingTable.update({ UnntaksvurderingTable.uuid eq unntakUuid }) {
                        it[UnntaksvurderingTable.createdAt] = foresporsel.createdAt.plusSeconds(120).atOffset(ZoneOffset.UTC)
                    }
                },
            ) { worker(publisher).runOnce() }

            result.cancelled shouldBe 1
            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
        }

        it("keeps the forespørsel and its single varsel when the first sykmelding is replaced without a gap") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            val today = LocalDate.now(ZoneId.of("Europe/Oslo"))
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val original = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            repository.storeSykmeldingsperioder(
                listOf(
                    SykmeldingsperiodeToStore(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                        sykmeldingId = "erstattende-sykmelding",
                        fom = today.minusDays(7),
                        tom = today.plusDays(7),
                    ),
                ),
            )
            repository.invalidateSykmelding("sykmelding")

            service.findGjeldendeSykefravaer(sykmeldtFnr, listOf(organisasjonsnummer), emptyMap(), today)[organisasjonsnummer]
                ?.foresporselOmPlan?.uuid shouldBe original.uuid
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            worker(publisher).runOnce().sent shouldBe 1

            TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single().uuid shouldBe original.uuid
            coVerify(exactly = 1) {
                publisher.publishForesporselOmPlan(original.uuid, sykmeldtFnr, organisasjonsnummer, any(), narmestelederId)
            }
        }

        it("cancels the varsel when the narmeste leder is gone at delivery") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } returns null

            worker(publisher).runOnce().cancelled shouldBe 1

            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
        }

        it("cancels the varsel when the forespørsel is hidden during delivery, even though its sykefravær is active") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } coAnswers {
                TestDB.database.hideForesporslerOmPlan(sykmeldtFnr)
                Narmesteleder(
                    id = narmestelederId,
                    nationalIdentificationNumber = "10987654321",
                    emailAddresses = emptyList(),
                )
            }

            worker(publisher).runOnce().cancelled shouldBe 1

            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
        }

        it("cancels the varsel when the leder lookup ends after midnight and the sykmelding ended the day before") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            val clock = MutableClock(Instant.parse("2025-01-31T22:59:59Z"), ZoneId.of("Europe/Oslo"))
            val lastSykmeldingsdag = LocalDate.now(clock)
            val clockedService = ForesporselOmPlanService(
                database = TestDB.database,
                sykmeldingsperiodeRepository = repository,
                narmestelederClient = narmestelederClient,
                clock = clock,
            )
            repository.invalidateSykmelding("sykmelding")
            repository.storeSykmeldingsperioder(
                listOf(
                    SykmeldingsperiodeToStore(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                        sykmeldingId = "sykmelding-som-slutter-ved-midnatt",
                        fom = lastSykmeldingsdag.minusDays(7),
                        tom = lastSykmeldingsdag,
                    ),
                ),
            )
            clockedService.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            TestDB.database.setForesporslerOmPlanCreatedAt(sykmeldtFnr, clock.instant())
            TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single().createdAt shouldBe clock.instant()
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } coAnswers {
                clock.advance(Duration.ofSeconds(2))
                Narmesteleder(
                    id = narmestelederId,
                    nationalIdentificationNumber = "10987654321",
                    emailAddresses = emptyList(),
                )
            }

            worker(publisher, clock, clockedService).runOnce().cancelled shouldBe 1

            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
        }

        it("cancels the varsel when the leder finalizes a plan during the leder lookup") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } coAnswers {
                TestDB.database.persistOppfolgingsplan(
                    defaultPersistedOppfolgingsplan().copy(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                    ),
                )
                Narmesteleder(
                    id = narmestelederId,
                    nationalIdentificationNumber = "10987654321",
                    emailAddresses = emptyList(),
                )
            }

            worker(publisher).runOnce().cancelled shouldBe 1

            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
        }
    })

/** Outbox retention as it runs 90 days after the creations were sent. */
private suspend fun DatabaseInterface.deleteSentCreationsLikeRetention() = exposedTransaction {
    OppfolgingsplanOutboxMessageType.foresporselOmPlanTypes.forEach { creationType ->
        deleteTerminalOutboxMessages(messageType = creationType, completedBefore = Instant.now(), batchSize = 100)
    }
}

private fun DatabaseInterface.hideForesporslerOmPlan(sykmeldtFnr: String) = connection.use { connection ->
    connection.prepareStatement("UPDATE foresporsel_om_plan SET skjult_fra = NOW() WHERE sykmeldt_fnr = ?").use { statement ->
        statement.setString(1, sykmeldtFnr)
        statement.executeUpdate()
    }
    connection.commit()
}

/** The database sets created_at with its own clock, so tests that simulate time pin it to the test clock. */
private suspend fun DatabaseInterface.setForesporslerOmPlanCreatedAt(
    sykmeldtFnr: String,
    createdAt: Instant,
) = exposedTransaction {
    ForesporselOmPlanTable.update({ ForesporselOmPlanTable.sykmeldtFnr eq sykmeldtFnr }) {
        it[ForesporselOmPlanTable.createdAt] = createdAt.atOffset(ZoneOffset.UTC)
    }
}

/**
 * Runs [delivery] while another transaction locks the unntak table and stores an unntak with
 * [storeUnntak]. The unntak commits once [delivery] waits to read unntak, so that read keeps its
 * snapshot from before the unntak, while any later transaction sees it.
 */
private suspend fun <T> whileReadingUnntakIsBlocked(
    storeUnntak: JdbcTransaction.() -> Unit,
    delivery: suspend () -> T,
): T {
    val unntakStored = CountDownLatch(1)
    val commitUnntak = CountDownLatch(1)
    return coroutineScope {
        val unntak = async(Dispatchers.IO) {
            TestDB.database.exposedTransaction {
                exec("LOCK TABLE unntaksvurdering IN ACCESS EXCLUSIVE MODE")
                storeUnntak()
                unntakStored.countDown()
                check(commitUnntak.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "The unntak was never committed" }
            }
        }
        try {
            unntakStored.await(LATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS) shouldBe true
            val running = async(Dispatchers.IO) { delivery() }
            withTimeout(LATCH_TIMEOUT_SECONDS.seconds) {
                while (TestDB.database.countWaitingForLock("%FROM unntaksvurdering WHERE%") < 1) {
                    check(!running.isCompleted) { "The delivery finished without reading unntak" }
                    delay(20)
                }
            }
            commitUnntak.countDown()
            unntak.await()
            running.await()
        } finally {
            commitUnntak.countDown()
        }
    }
}

private const val LATCH_TIMEOUT_SECONDS = 10L
