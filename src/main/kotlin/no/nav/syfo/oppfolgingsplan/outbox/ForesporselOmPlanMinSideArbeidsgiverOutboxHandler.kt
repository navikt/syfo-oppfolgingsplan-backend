package no.nav.syfo.oppfolgingsplan.outbox

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.outbox.OutboxMessageHandler
import no.nav.syfo.application.outbox.OutboxResult
import no.nav.syfo.application.outbox.domain.OutboxCancellationReason
import no.nav.syfo.application.outbox.domain.OutboxMessage
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Gives the nærmeste leder an oppgave on Min side – arbeidsgiver and an email when the sykmeldt asks for a
 * plan. [ForesporselOmPlanMinSideArbeidsgiverInactivationOutboxHandler] closes the oppgave.
 */
class ForesporselOmPlanMinSideArbeidsgiverOutboxHandler(
    private val database: DatabaseInterface,
    private val foresporselOmPlanService: ForesporselOmPlanService,
    private val narmestelederClient: INarmestelederClient,
    private val publisher: BudstikkaPublisher,
    private val clock: Clock = Clock.system(ZoneId.of("Europe/Oslo")),
) : OutboxMessageHandler {
    override val messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER

    override suspend fun handle(
        message: OutboxMessage,
        now: Instant,
    ): OutboxResult {
        val foresporselOmPlan = database.findForesporselOmPlanFor(message)
            ?: return cancelMissingForesporselOmPlan(message)
        val narmesteleder = narmestelederClient.findActiveNarmesteleder(
            sykmeldtFnr = foresporselOmPlan.sykmeldtFnr,
            organisasjonsnummer = foresporselOmPlan.organisasjonsnummer,
        ) ?: return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NO_LONGER_ELIGIBLE)

        // Checked after the network lookup, so the varsel reflects the state right before publishing.
        if (!foresporselOmPlanService.isGjeldende(foresporselOmPlan, LocalDate.now(clock))) {
            return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NO_LONGER_ELIGIBLE)
        }

        publisher.publishForesporselOmPlan(
            foresporselUuid = foresporselOmPlan.uuid,
            sykmeldtFnr = foresporselOmPlan.sykmeldtFnr,
            orgnummer = foresporselOmPlan.organisasjonsnummer,
            eventId = message.uuid,
            narmestelederId = narmesteleder.id,
        )
        return OutboxResult.Sent
    }
}
