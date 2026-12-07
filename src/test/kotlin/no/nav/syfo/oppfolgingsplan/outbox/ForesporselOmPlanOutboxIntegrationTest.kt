package no.nav.syfo.oppfolgingsplan.outbox

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.slot
import no.nav.syfo.TestDB
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.database.exposedTransaction
import no.nav.syfo.application.outbox.MutableClock
import no.nav.syfo.application.outbox.OutboxWorker
import no.nav.syfo.application.outbox.db.deleteTerminalOutboxMessages
import no.nav.syfo.application.outbox.db.findOutboxMessage
import no.nav.syfo.defaultOppfolgingsplan
import no.nav.syfo.defaultSykmeldt
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.narmesteleder.client.Narmesteleder
import no.nav.syfo.oppfolgingsplan.db.OppfolgingsplanFinalizationCommand
import no.nav.syfo.oppfolgingsplan.db.OppfolgingsplanFinalizationRepository
import no.nav.syfo.oppfolgingsplan.db.findForesporslerOmPlanBy
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.db.domain.SykmeldingsperiodeToStore
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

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

        fun minSideArbeidsgiverHandler(publisher: BudstikkaPublisher) = ForesporselOmPlanMinSideArbeidsgiverOutboxHandler(
            database = TestDB.database,
            narmestelederClient = narmestelederClient,
            publisher = publisher,
        )

        /** Only the Min side – arbeidsgiver channel, whose leder lookup some tests change. */
        fun worker(publisher: BudstikkaPublisher) = OutboxWorker(
            database = TestDB.database,
            handlers = listOf(minSideArbeidsgiverHandler(publisher)),
        )

        fun workerForBothChannels(publisher: BudstikkaPublisher) = OutboxWorker(
            database = TestDB.database,
            handlers = listOf(
                minSideArbeidsgiverHandler(publisher),
                ForesporselOmPlanDineSykmeldteOutboxHandler(database = TestDB.database, publisher = publisher),
            ),
        )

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
        suspend fun clockAtClosingsDue(foresporselUuid: UUID): MutableClock {
            val dueAt = OppfolgingsplanOutboxMessageType.foresporselOmPlanInactivationTypes.maxOf { messageType ->
                TestDB.database.findOutboxMessage(messageType, foresporselUuid.toString()).shouldNotBeNull().availableAt
            }
            return MutableClock(dueAt, ZoneId.of("Europe/Oslo"))
        }

        suspend fun closingEventId(messageType: OppfolgingsplanOutboxMessageType, dedupKey: String): UUID = TestDB.database.findOutboxMessage(messageType, dedupKey).shouldNotBeNull().uuid

        it("sends both varsler when the leder makes a plan before delivery, and closes each one after it is sent") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            finalizePlan()

            workerForBothChannels(publisher).runOnce().sent shouldBe 2
            closingWorker(publisher, clockAtClosingsDue(foresporsel.uuid)).runOnce().sent shouldBe 2

            val dedupKey = foresporsel.uuid.toString()
            coVerifyOrder {
                publisher.publishForesporselOmPlan(foresporsel.uuid, sykmeldtFnr, organisasjonsnummer, any(), narmestelederId)
                publisher.publishForesporselOmPlanInactivation(
                    foresporsel.uuid,
                    organisasjonsnummer,
                    closingEventId(OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER_INACTIVATION, dedupKey),
                )
            }
            coVerifyOrder {
                publisher.publishForesporselOmPlanToDineSykmeldte(foresporsel.uuid, sykmeldtFnr, organisasjonsnummer, any())
                publisher.publishForesporselOmPlanInactivationToDineSykmeldte(
                    foresporsel.uuid,
                    sykmeldtFnr,
                    closingEventId(OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE_INACTIVATION, dedupKey),
                )
            }
            coVerify(exactly = 1) { publisher.publishForesporselOmPlanInactivation(foresporsel.uuid, organisasjonsnummer, any()) }
            coVerify(exactly = 1) { publisher.publishForesporselOmPlanInactivationToDineSykmeldte(foresporsel.uuid, sykmeldtFnr, any()) }
        }

        it("sends the varsler when the leder answers before delivery, and closes them once their creation is settled, also a cancelled one") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            val foresporsel = TestDB.database.findForesporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)).single()
            finalizePlan()
            val clock = clockAtClosingsDue(foresporsel.uuid)

            closingWorker(publisher, clock).runOnce().deferred shouldBe 2
            coVerify(exactly = 0) { publisher.publishForesporselOmPlanInactivation(any(), any(), any()) }
            // The leder is gone at delivery, so only the Dine sykmeldte varsel is sent. A cancelled creation may
            // still have reached Kafka if its SENT status was lost, so it is closed too.
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } returns null
            val delivery = workerForBothChannels(publisher).runOnce()
            delivery.sent shouldBe 1
            delivery.cancelled shouldBe 1
            clock.advance(Duration.ofMinutes(1))
            closingWorker(publisher, clock).runOnce().sent shouldBe 2

            coVerify(exactly = 1) { publisher.publishForesporselOmPlanToDineSykmeldte(foresporsel.uuid, sykmeldtFnr, organisasjonsnummer, any()) }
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

        it("cancels both varsler when the forespørsel is hidden before delivery, without looking up the leder") {
            val publisher = mockk<BudstikkaPublisher>(relaxed = true)
            service.createForesporselOmPlan(sykmeldtFnr, organisasjonsnummer)
            TestDB.database.hideForesporslerOmPlan(sykmeldtFnr)
            // A failing lookup would make the worker retry instead of cancelling.
            coEvery { narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } throws
                IllegalStateException("Narmesteleder returned an invalid response")

            workerForBothChannels(publisher).runOnce().cancelled shouldBe 2

            coVerify(exactly = 0) { publisher.publishForesporselOmPlan(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { publisher.publishForesporselOmPlanToDineSykmeldte(any(), any(), any(), any()) }
        }

        it("cancels the oppgave when the forespørsel is hidden during the leder lookup") {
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
