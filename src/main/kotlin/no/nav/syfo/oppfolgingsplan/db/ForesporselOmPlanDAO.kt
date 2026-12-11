package no.nav.syfo.oppfolgingsplan.db

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.database.exposedTransaction
import no.nav.syfo.application.outbox.db.enqueueOutboxMessage
import no.nav.syfo.application.outbox.domain.NewOutboxMessage
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedForesporselOmPlan
import no.nav.syfo.oppfolgingsplan.domain.HendelseTidspunkt
import no.nav.syfo.oppfolgingsplan.domain.NEWEST_HENDELSE_FIRST
import no.nav.syfo.oppfolgingsplan.domain.foresporselOmPlanCountsFrom
import no.nav.syfo.oppfolgingsplan.outbox.OppfolgingsplanOutboxMessageType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.andIfNotNull
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * All forespørsler at the virksomheter, hidden or not. A hidden one still counts while it is made at or
 * after the cutoff in [no.nav.syfo.oppfolgingsplan.domain.foresporselOmPlanCountsFrom].
 */
suspend fun DatabaseInterface.findForesporslerOmPlanBy(
    sykmeldtFnr: String,
    organisasjonsnumre: Collection<String>,
): List<PersistedForesporselOmPlan> {
    if (organisasjonsnumre.isEmpty()) return emptyList()

    return exposedTransaction(readOnly = true) { foresporslerOmPlanBy(sykmeldtFnr, organisasjonsnumre) }
}

/**
 * What decides whether the sykmeldt can ask at the virksomhet: the forespørsler, the newest unntak and
 * whether a ferdigstilt plan is the newest hendelse, all from one snapshot.
 */
data class ForesporselOmPlanSnapshot(
    val foresporsler: List<PersistedForesporselOmPlan>,
    val newestUnntakAt: Instant?,
    val newestHendelseIsFerdigstiltPlan: Boolean,
)

/**
 * Reads the [ForesporselOmPlanSnapshot] in one repeatable-read transaction, so a new unntak cannot
 * reset the forespørsel in one read and replace the ferdigstilt plan as the newest hendelse in another.
 */
suspend fun DatabaseInterface.findForesporselOmPlanSnapshot(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
): ForesporselOmPlanSnapshot = exposedTransaction(readOnly = true) {
    val newestHendelser = newestHendelser(sykmeldtFnr, organisasjonsnummer)
    ForesporselOmPlanSnapshot(
        foresporsler = foresporslerOmPlanBy(sykmeldtFnr, listOf(organisasjonsnummer)),
        newestUnntakAt = newestHendelser.unntak?.tidspunkt,
        newestHendelseIsFerdigstiltPlan = newestHendelser.isFerdigstiltPlanNewest,
    )
}

private fun JdbcTransaction.foresporslerOmPlanBy(
    sykmeldtFnr: String,
    organisasjonsnumre: Collection<String>,
): List<PersistedForesporselOmPlan> = ForesporselOmPlanTable
    .selectAll()
    .where {
        (ForesporselOmPlanTable.sykmeldtFnr eq sykmeldtFnr) and
            (ForesporselOmPlanTable.organisasjonsnummer inList organisasjonsnumre)
    }.map { it.toPersistedForesporselOmPlan() }

suspend fun DatabaseInterface.findForesporselOmPlanBy(
    uuid: UUID,
): PersistedForesporselOmPlan? = exposedTransaction(readOnly = true) {
    ForesporselOmPlanTable
        .selectAll()
        .where { ForesporselOmPlanTable.uuid eq uuid }
        .singleOrNull()
        ?.toPersistedForesporselOmPlan()
}

enum class PersistForesporselOmPlanResult {
    CREATED,

    /** The sykmeldt already asked in the sykefravær after the newest unntak, so no new varsel is sent. */
    ALREADY_ASKED,

    /** A plan was finalized after the eligibility check. */
    NEWEST_HENDELSE_IS_FERDIGSTILT_PLAN,
}

/**
 * Stores the forespørsel and its varsel commands atomically, under the lock that plan finalization
 * also takes for the sykmeldt at the virksomhet. Under the lock it checks again that the newest
 * hendelse is not a ferdigstilt plan and that the sykmeldt has not asked, hidden or not, since
 * [sykefravaerStartedAt] or a later unntak, using one read of the unntak for both checks. So neither
 * a plan finalized during the request nor a concurrent request, with the same or another anker,
 * gives a second varsel. Reporting an unntak takes the same lock. `created_at` is the time of the
 * insert, so the stored forespørsel counts from the unntak the check saw, while an unntak keeps the
 * start of its own transaction as its time.
 */
suspend fun DatabaseInterface.persistForesporselOmPlanAndEnqueueVarsel(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
    sykmeldingsperiodeId: UUID,
    sykefravaerStartedAt: Instant,
    varselAvailableAt: Instant,
): PersistForesporselOmPlanResult = exposedTransaction(
    // READ_COMMITTED takes a fresh snapshot after waiting for the lock, so the checks see what the
    // previous lock holder committed.
    transactionIsolation = Connection.TRANSACTION_READ_COMMITTED,
) {
    acquireSykmeldtVirksomhetLock(sykmeldtFnr, organisasjonsnummer)
    val newestHendelser = newestHendelser(sykmeldtFnr, organisasjonsnummer)
    if (newestHendelser.isFerdigstiltPlanNewest) {
        return@exposedTransaction PersistForesporselOmPlanResult.NEWEST_HENDELSE_IS_FERDIGSTILT_PLAN
    }
    val askedSince = foresporselOmPlanCountsFrom(sykefravaerStartedAt, newestHendelser.unntak?.tidspunkt)
    if (hasAskedSince(sykmeldtFnr, organisasjonsnummer, askedSince)) {
        return@exposedTransaction PersistForesporselOmPlanResult.ALREADY_ASKED
    }

    val inserted = ForesporselOmPlanTable
        .insertReturning(listOf(ForesporselOmPlanTable.uuid, ForesporselOmPlanTable.createdAt)) {
            it[ForesporselOmPlanTable.sykmeldtFnr] = sykmeldtFnr
            it[ForesporselOmPlanTable.organisasjonsnummer] = organisasjonsnummer
            it[ForesporselOmPlanTable.sykmeldingsperiodeId] = sykmeldingsperiodeId
        }.single()
    // The database clock stamps created_at. A forespørsel stamped before the cutoff would not count, so
    // the next request could store another one; rolling back keeps the lock a complete guard.
    check(!inserted[ForesporselOmPlanTable.createdAt].toInstant().isBefore(askedSince)) {
        "A new foresporsel om plan must count from the cutoff it was checked against"
    }
    val foresporselUuid = inserted[ForesporselOmPlanTable.uuid]

    OppfolgingsplanOutboxMessageType.foresporselOmPlanTypes.forEach { messageType ->
        check(
            enqueueOutboxMessage(
                NewOutboxMessage(
                    messageType = messageType,
                    dedupKey = foresporselUuid.toString(),
                    externalRef = foresporselUuid.toString(),
                    payload = "{}",
                    availableAt = varselAvailableAt,
                ),
            ),
        ) { "A new foresporsel om plan must create a new outbox command" }
    }
    PersistForesporselOmPlanResult.CREATED
}

private fun JdbcTransaction.hasAskedSince(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
    startedAt: Instant,
): Boolean = !ForesporselOmPlanTable
    .select(ForesporselOmPlanTable.uuid)
    .where {
        (ForesporselOmPlanTable.sykmeldtFnr eq sykmeldtFnr) and
            (ForesporselOmPlanTable.organisasjonsnummer eq organisasjonsnummer) and
            (ForesporselOmPlanTable.createdAt greaterEq startedAt.atOffset(ZoneOffset.UTC))
    }.empty()

/**
 * A ferdigstilt plan answers every forespørsel at the virksomhet, so their varsler are closed. Plan
 * finalization calls it under [acquireSykmeldtVirksomhetLock], so it sees every stored forespørsel.
 */
internal fun JdbcTransaction.enqueueClosingOfForesporslerAnsweredByPlan(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
    availableAt: Instant,
) = enqueueClosing(foresporselUuids(sykmeldtFnr, organisasjonsnummer, madeBefore = null), availableAt)

/**
 * An unntak answers the forespørsler made before it, as in [foresporselOmPlanCountsFrom], so their
 * varsler are closed. A forespørsel made after it still counts and keeps its varsler.
 */
internal fun JdbcTransaction.enqueueClosingOfForesporslerAnsweredByUnntak(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
    unntakCreatedAt: Instant,
) = enqueueClosing(foresporselUuids(sykmeldtFnr, organisasjonsnummer, madeBefore = unntakCreatedAt), unntakCreatedAt)

/**
 * Closes now and again after [FOLLOW_UP_CLOSING_DELAY], with one dedup key for each. When a later answer
 * closes the same forespørsel, its outbox rows are skipped while the earlier rows with those keys exist.
 */
private fun JdbcTransaction.enqueueClosing(
    foresporselUuids: List<UUID>,
    availableAt: Instant,
) = foresporselUuids.forEach { foresporselUuid ->
    OppfolgingsplanOutboxMessageType.foresporselOmPlanInactivationTypes.forEach { messageType ->
        listOf(
            foresporselUuid.toString() to availableAt,
            "$foresporselUuid$FOLLOW_UP_CLOSING_DEDUP_SUFFIX" to availableAt.plus(FOLLOW_UP_CLOSING_DELAY),
        ).forEach { (dedupKey, closingAvailableAt) ->
            enqueueOutboxMessage(
                NewOutboxMessage(
                    messageType = messageType,
                    dedupKey = dedupKey,
                    externalRef = foresporselUuid.toString(),
                    payload = "{}",
                    availableAt = closingAvailableAt,
                ),
            )
        }
    }
}

/**
 * Budstikka can deliver a creation after its closing: it holds a varsel until opening hours and retries
 * failed deliveries, and a closing does not cancel a waiting creation (navikt/syfo-budstikka#284 and
 * #315). A second closing a week later removes a varsel delivered that late.
 */
private val FOLLOW_UP_CLOSING_DELAY: Duration = Duration.ofDays(7)
private const val FOLLOW_UP_CLOSING_DEDUP_SUFFIX = ":follow-up"

private fun JdbcTransaction.foresporselUuids(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
    madeBefore: Instant?,
): List<UUID> = ForesporselOmPlanTable
    .select(ForesporselOmPlanTable.uuid)
    .where {
        (ForesporselOmPlanTable.sykmeldtFnr eq sykmeldtFnr) and
            (ForesporselOmPlanTable.organisasjonsnummer eq organisasjonsnummer) andIfNotNull
            madeBefore?.let { ForesporselOmPlanTable.createdAt less it.atOffset(ZoneOffset.UTC) }
    }.map { it[ForesporselOmPlanTable.uuid] }

/**
 * The newest plan and unntak at the virksomhet, as the sykmeldt oversikt shows them: neither hidden
 * nor feilregistrert, in [NEWEST_HENDELSE_FIRST] order.
 */
private class NewestHendelser(
    val plan: HendelseTidspunkt?,
    val unntak: HendelseTidspunkt?,
) {
    val isFerdigstiltPlanNewest: Boolean
        get() = plan != null && (unntak == null || NEWEST_HENDELSE_FIRST.compare(plan, unntak) < 0)
}

private fun JdbcTransaction.newestHendelser(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
): NewestHendelser {
    val planer = OppfolgingsplanTable
        .select(OppfolgingsplanTable.createdAt, OppfolgingsplanTable.uuid)
        .where {
            (OppfolgingsplanTable.sykmeldtFnr eq sykmeldtFnr) and
                (OppfolgingsplanTable.organisasjonsnummer eq organisasjonsnummer) and
                OppfolgingsplanTable.skjultFra.isNull() and
                OppfolgingsplanTable.feilregistrert.isNull()
        }.map { HendelseTidspunkt(it[OppfolgingsplanTable.createdAt].toInstant(), it[OppfolgingsplanTable.uuid]) }
    val unntak = UnntaksvurderingTable
        .select(UnntaksvurderingTable.createdAt, UnntaksvurderingTable.uuid)
        .where {
            (UnntaksvurderingTable.sykmeldtFnr eq sykmeldtFnr) and
                (UnntaksvurderingTable.organisasjonsnummer eq organisasjonsnummer) and
                UnntaksvurderingTable.skjultFra.isNull()
        }.map { HendelseTidspunkt(it[UnntaksvurderingTable.createdAt].toInstant(), it[UnntaksvurderingTable.uuid]) }

    return NewestHendelser(
        plan = planer.minWithOrNull(NEWEST_HENDELSE_FIRST),
        unntak = unntak.minWithOrNull(NEWEST_HENDELSE_FIRST),
    )
}

suspend fun DatabaseInterface.softDeleteExpiredForesporslerOmPlan(
    batchSize: Int = 1000,
): Int = exposedTransaction {
    val statement = """
        WITH candidates AS (
            SELECT fop.uuid
            FROM foresporsel_om_plan fop
            JOIN LATERAL (
                SELECT MAX(sp.tom) AS latest_tom
                FROM sykmeldingsperiode sp
                WHERE sp.sykmeldt_fnr = fop.sykmeldt_fnr
                  AND sp.organisasjonsnummer = fop.organisasjonsnummer
                  AND sp.invalidated_at IS NULL
            ) latest_valid_sykmeldingsperiode ON true
            WHERE fop.skjult_fra IS NULL
              AND latest_valid_sykmeldingsperiode.latest_tom < CURRENT_DATE - CAST(? AS INTERVAL)
            ORDER BY fop.uuid
            LIMIT ?
        )
        UPDATE foresporsel_om_plan fop
        SET skjult_fra = NOW()
        FROM candidates
        WHERE fop.uuid = candidates.uuid
    """.trimIndent()

    (connection.connection as Connection).prepareStatement(statement).use {
        it.setString(1, SOFT_DELETE_RETENTION_INTERVAL)
        it.setInt(2, batchSize)
        it.executeUpdate()
    }
}

private fun ResultRow.toPersistedForesporselOmPlan(): PersistedForesporselOmPlan = PersistedForesporselOmPlan(
    uuid = this[ForesporselOmPlanTable.uuid],
    sykmeldtFnr = this[ForesporselOmPlanTable.sykmeldtFnr],
    organisasjonsnummer = this[ForesporselOmPlanTable.organisasjonsnummer],
    sykmeldingsperiodeId = this[ForesporselOmPlanTable.sykmeldingsperiodeId],
    createdAt = this[ForesporselOmPlanTable.createdAt].toInstant(),
    skjultFra = this[ForesporselOmPlanTable.skjultFra]?.toInstant(),
)
