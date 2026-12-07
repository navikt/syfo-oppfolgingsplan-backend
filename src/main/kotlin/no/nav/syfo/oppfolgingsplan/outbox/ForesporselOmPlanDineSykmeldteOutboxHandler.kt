package no.nav.syfo.oppfolgingsplan.outbox

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.outbox.OutboxMessageHandler
import no.nav.syfo.application.outbox.OutboxResult
import no.nav.syfo.application.outbox.domain.OutboxCancellationReason
import no.nav.syfo.application.outbox.domain.OutboxMessage
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Shows the nærmeste leder in Dine sykmeldte that the sykmeldt asked for a plan. Like the påminnelse, the
 * varsel is addressed to the sykmeldt at the virksomhet, so it needs no leder lookup.
 */
class ForesporselOmPlanDineSykmeldteOutboxHandler(
    private val database: DatabaseInterface,
    private val foresporselOmPlanService: ForesporselOmPlanService,
    private val publisher: BudstikkaPublisher,
    private val clock: Clock = Clock.system(ZoneId.of("Europe/Oslo")),
) : OutboxMessageHandler {
    override val messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE

    override suspend fun handle(
        message: OutboxMessage,
        now: Instant,
    ): OutboxResult {
        val foresporselOmPlan = database.findForesporselOmPlanFor(message)
            ?: return cancelMissingForesporselOmPlan(message)
        if (!foresporselOmPlanService.isGjeldende(foresporselOmPlan, LocalDate.now(clock))) {
            return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NO_LONGER_ELIGIBLE)
        }

        publisher.publishForesporselOmPlanToDineSykmeldte(
            foresporselUuid = foresporselOmPlan.uuid,
            sykmeldtFnr = foresporselOmPlan.sykmeldtFnr,
            orgnummer = foresporselOmPlan.organisasjonsnummer,
            eventId = message.uuid,
        )
        return OutboxResult.Sent
    }
}
