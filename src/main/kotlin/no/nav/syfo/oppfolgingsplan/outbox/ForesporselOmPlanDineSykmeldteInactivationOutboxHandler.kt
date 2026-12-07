package no.nav.syfo.oppfolgingsplan.outbox

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.outbox.OutboxMessageHandler
import no.nav.syfo.application.outbox.OutboxResult
import no.nav.syfo.application.outbox.domain.OutboxMessage
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import java.time.Instant

/** Closes the activity in Dine sykmeldte when the nærmeste leder has answered the forespørsel. */
class ForesporselOmPlanDineSykmeldteInactivationOutboxHandler(
    private val database: DatabaseInterface,
    private val publisher: BudstikkaPublisher,
) : OutboxMessageHandler {
    override val messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE_INACTIVATION

    override suspend fun handle(
        message: OutboxMessage,
        now: Instant,
    ): OutboxResult = database.closeOnceCreationIsSettled(
        message = message,
        creationType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE,
        now = now,
    ) { foresporselOmPlan ->
        publisher.publishForesporselOmPlanInactivationToDineSykmeldte(
            foresporselUuid = foresporselOmPlan.uuid,
            sykmeldtFnr = foresporselOmPlan.sykmeldtFnr,
            eventId = message.uuid,
        )
    }
}
