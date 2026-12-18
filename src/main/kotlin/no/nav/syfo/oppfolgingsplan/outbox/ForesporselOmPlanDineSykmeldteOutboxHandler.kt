package no.nav.syfo.oppfolgingsplan.outbox

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.outbox.OutboxMessageHandler
import no.nav.syfo.application.outbox.OutboxResult
import no.nav.syfo.application.outbox.domain.OutboxCancellationReason
import no.nav.syfo.application.outbox.domain.OutboxMessage
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import java.time.Instant

/**
 * Shows the nærmeste leder in Dine sykmeldte that the sykmeldt asked for a plan. Like the påminnelse, the
 * varsel is addressed to the sykmeldt at the virksomhet, so it needs no leder lookup. The outbox polls once
 * a minute, and backlog or retries can delay delivery. The rule is not checked again: when the leder answers
 * first, [ForesporselOmPlanDineSykmeldteInactivationOutboxHandler] closes the activity after it is sent, and
 * a late delivery is sent also after the sykmelding has ended.
 */
class ForesporselOmPlanDineSykmeldteOutboxHandler(
    private val database: DatabaseInterface,
    private val publisher: BudstikkaPublisher,
) : OutboxMessageHandler {
    override val messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE

    override suspend fun handle(
        message: OutboxMessage,
        now: Instant,
    ): OutboxResult {
        val foresporselOmPlan = database.findForesporselOmPlanFor(message)
            ?: return cancelMissingForesporselOmPlan(message)
        if (foresporselOmPlan.skjultFra != null) {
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
