package no.nav.syfo.oppfolgingsplan.outbox

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.outbox.OutboxMessageHandler
import no.nav.syfo.application.outbox.OutboxResult
import no.nav.syfo.application.outbox.domain.OutboxCancellationReason
import no.nav.syfo.application.outbox.domain.OutboxMessage
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import java.time.Instant

/**
 * Gives the nærmeste leder an oppgave on Min side – arbeidsgiver and an email when the sykmeldt asks for a
 * plan. The outbox polls once a minute, and backlog or retries can delay delivery. The rule is not checked
 * again: when the leder answers first, [ForesporselOmPlanMinSideArbeidsgiverInactivationOutboxHandler]
 * closes the oppgave after it is sent, and a late delivery is sent also after the sykmelding has ended.
 */
class ForesporselOmPlanMinSideArbeidsgiverOutboxHandler(
    private val database: DatabaseInterface,
    private val narmestelederClient: INarmestelederClient,
    private val publisher: BudstikkaPublisher,
) : OutboxMessageHandler {
    override val messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER

    override suspend fun handle(
        message: OutboxMessage,
        now: Instant,
    ): OutboxResult {
        val foresporselOmPlan = database.findForesporselOmPlanFor(message)
            ?: return cancelMissingForesporselOmPlan(message)
        if (foresporselOmPlan.skjultFra != null) {
            return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NO_LONGER_ELIGIBLE)
        }
        val narmesteleder = narmestelederClient.findActiveNarmesteleder(
            sykmeldtFnr = foresporselOmPlan.sykmeldtFnr,
            organisasjonsnummer = foresporselOmPlan.organisasjonsnummer,
        ) ?: return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NO_LONGER_ELIGIBLE)
        // Read again after the network call, so a forespørsel hidden meanwhile is not sent.
        val current = database.findForesporselOmPlanFor(message)
            ?: return cancelMissingForesporselOmPlan(message)
        if (current.skjultFra != null) {
            return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NO_LONGER_ELIGIBLE)
        }

        publisher.publishForesporselOmPlan(
            foresporselUuid = current.uuid,
            sykmeldtFnr = current.sykmeldtFnr,
            orgnummer = current.organisasjonsnummer,
            eventId = message.uuid,
            narmestelederId = narmesteleder.id,
        )
        return OutboxResult.Sent
    }
}
