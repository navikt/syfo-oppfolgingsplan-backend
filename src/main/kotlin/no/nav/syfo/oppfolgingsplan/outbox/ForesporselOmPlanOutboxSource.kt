package no.nav.syfo.oppfolgingsplan.outbox

import net.logstash.logback.argument.StructuredArguments.kv
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.outbox.OutboxResult
import no.nav.syfo.application.outbox.db.findOutboxMessage
import no.nav.syfo.application.outbox.domain.OutboxCancellationReason
import no.nav.syfo.application.outbox.domain.OutboxMessage
import no.nav.syfo.application.outbox.domain.OutboxStatus
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedForesporselOmPlan
import no.nav.syfo.oppfolgingsplan.db.findForesporselOmPlanBy
import no.nav.syfo.util.logger
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val log = logger("no.nav.syfo.oppfolgingsplan.outbox.ForesporselOmPlanOutboxSource")

/** The forespørsel om plan that a varsel command refers to, or null when it no longer exists. */
internal suspend fun DatabaseInterface.findForesporselOmPlanFor(
    message: OutboxMessage,
): PersistedForesporselOmPlan? = findForesporselOmPlanBy(message.externalRef.toForesporselOmPlanUuid())

internal fun cancelMissingForesporselOmPlan(message: OutboxMessage): OutboxResult.Cancelled {
    log.error(
        "Cancelling outbox message because its source foresporsel om plan was not found {} {} {}",
        kv("outbox_uuid", message.uuid),
        kv("message_type", message.messageType.value),
        kv("cancellation_reason", OutboxCancellationReason.SOURCE_NOT_FOUND.value),
    )
    return OutboxResult.Cancelled(OutboxCancellationReason.SOURCE_NOT_FOUND)
}

/**
 * Closes a varsel once its creation is no longer queued. Budstikka keeps the creation and the closing
 * in order only when they are published in that order. A cancelled creation may still have reached
 * Kafka if its SENT status was lost, and outbox retention removes a creation after 90 days, so both
 * are closed too: closing a varsel that does not exist changes nothing in either channel.
 */
internal suspend fun DatabaseInterface.closeOnceCreationIsSettled(
    message: OutboxMessage,
    creationType: OppfolgingsplanOutboxMessageType,
    now: Instant,
    close: suspend (PersistedForesporselOmPlan) -> Unit,
): OutboxResult {
    val foresporselOmPlan = findForesporselOmPlanFor(message)
        ?: return cancelMissingForesporselOmPlan(message)

    return when (findOutboxMessage(creationType, foresporselOmPlan.uuid.toString())?.status) {
        OutboxStatus.READY, OutboxStatus.CLAIMED -> OutboxResult.Deferred(now.plus(CREATION_PENDING_RECHECK_DELAY))

        OutboxStatus.SENT, OutboxStatus.CANCELLED, null -> {
            close(foresporselOmPlan)
            OutboxResult.Sent
        }
    }
}

private val CREATION_PENDING_RECHECK_DELAY: Duration = Duration.ofMinutes(1)

private fun String.toForesporselOmPlanUuid(): UUID = try {
    UUID.fromString(this)
} catch (error: IllegalArgumentException) {
    throw IllegalArgumentException("Outbox externalRef must be a foresporsel om plan UUID", error)
}
