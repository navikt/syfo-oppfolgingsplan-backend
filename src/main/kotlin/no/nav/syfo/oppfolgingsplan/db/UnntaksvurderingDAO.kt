package no.nav.syfo.oppfolgingsplan.db

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.database.exposedTransaction
import no.nav.syfo.dinesykmeldte.client.Sykmeldt
import no.nav.syfo.dinesykmeldte.client.getOrganizationName
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedUnntaksvurdering
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.andIfNotNull
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

sealed interface PersistUnntaksvurderingResult {
    data class Created(val uuid: UUID) : PersistUnntaksvurderingResult

    /** A plan or an utkast exists, so the leder cannot report an unntak. */
    data class NotAllowed(val existing: AktivPlanOrUtkastExists) : PersistUnntaksvurderingResult
}

/**
 * Stores the unntak and closes the varsler of the forespørsler it answers. It takes the lock that plan
 * finalization and a new forespørsel also take, so it checks again that no plan or utkast exists, and
 * it either sees a forespørsel or the forespørsel sees the unntak.
 */
suspend fun DatabaseInterface.persistUnntaksvurdering(
    narmesteLederFnr: String,
    sykmeldt: Sykmeldt,
    narmesteLederFullName: String?,
): PersistUnntaksvurderingResult = exposedTransaction(
    // READ_COMMITTED takes a fresh snapshot after waiting for the lock, so the checks see what the
    // previous lock holder committed.
    transactionIsolation = Connection.TRANSACTION_READ_COMMITTED,
) {
    acquireSykmeldtVirksomhetLock(sykmeldt.fnr, sykmeldt.orgnummer)
    val existing = aktivPlanOrUtkastExists(sykmeldt.fnr, sykmeldt.orgnummer)
    if (existing.blocksUnntak) {
        return@exposedTransaction PersistUnntaksvurderingResult.NotAllowed(existing)
    }

    val inserted = UnntaksvurderingTable.insertReturning(
        listOf(UnntaksvurderingTable.uuid, UnntaksvurderingTable.createdAt),
    ) {
        it[UnntaksvurderingTable.sykmeldtFnr] = sykmeldt.fnr
        it[UnntaksvurderingTable.organisasjonsnummer] = sykmeldt.orgnummer
        it[UnntaksvurderingTable.organisasjonsnavn] = sykmeldt.getOrganizationName()
        it[UnntaksvurderingTable.narmesteLederFnr] = narmesteLederFnr
        it[UnntaksvurderingTable.narmesteLederFullName] = narmesteLederFullName
    }.single()
    enqueueClosingOfForesporslerAnsweredByUnntak(
        sykmeldtFnr = sykmeldt.fnr,
        organisasjonsnummer = sykmeldt.orgnummer,
        unntakCreatedAt = inserted[UnntaksvurderingTable.createdAt].toInstant(),
    )
    PersistUnntaksvurderingResult.Created(inserted[UnntaksvurderingTable.uuid])
}

suspend fun DatabaseInterface.findAllUnntaksvurderingerBy(
    sykmeldtFnr: String,
    organisasjonsnummer: String? = null,
): List<PersistedUnntaksvurdering> = exposedTransaction(readOnly = true) {
    UnntaksvurderingTable
        .selectAll()
        .where {
            (UnntaksvurderingTable.sykmeldtFnr eq sykmeldtFnr) and
                UnntaksvurderingTable.skjultFra.isNull() andIfNotNull
                organisasjonsnummer?.let { UnntaksvurderingTable.organisasjonsnummer eq it }
        }.orderBy(UnntaksvurderingTable.createdAt to SortOrder.DESC)
        .map { it.toPersistedUnntaksvurdering() }
}

suspend fun DatabaseInterface.findAllUnntaksvurderingerBySykmeldtFnr(
    sykmeldtFnr: String,
): List<PersistedUnntaksvurdering> = exposedTransaction(readOnly = true) {
    UnntaksvurderingTable
        .selectAll()
        .where {
            (UnntaksvurderingTable.sykmeldtFnr eq sykmeldtFnr) and
                UnntaksvurderingTable.skjultFra.isNull()
        }.orderBy(
            UnntaksvurderingTable.createdAt to SortOrder.DESC,
            UnntaksvurderingTable.uuid to SortOrder.DESC,
        )
        .map { it.toPersistedUnntaksvurdering() }
}

fun DatabaseInterface.existsUnntaksvurderingCreatedAfter(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
    createdAfter: Instant,
): Boolean {
    val statement = """
        SELECT EXISTS (
            SELECT 1
            FROM unntaksvurdering
            WHERE sykmeldt_fnr = ?
              AND organisasjonsnummer = ?
              AND created_at >= ?
              AND skjult_fra IS NULL
        )
    """.trimIndent()

    return connection.use { connection ->
        connection.prepareStatement(statement).use { preparedStatement ->
            preparedStatement.setString(1, sykmeldtFnr)
            preparedStatement.setString(2, organisasjonsnummer)
            preparedStatement.setTimestamp(3, Timestamp.from(createdAfter))
            preparedStatement.executeQuery().use { resultSet ->
                resultSet.next()
                resultSet.getBoolean(1)
            }
        }
    }
}

suspend fun DatabaseInterface.softDeleteExpiredUnntaksvurderinger(
    batchSize: Int = 1000,
): Int = exposedTransaction {
    val statement = """
        WITH candidates AS (
            SELECT uv.uuid
            FROM unntaksvurdering uv
            JOIN LATERAL (
                SELECT MAX(sp.tom) AS latest_tom
                FROM sykmeldingsperiode sp
                WHERE sp.sykmeldt_fnr = uv.sykmeldt_fnr
                  AND sp.organisasjonsnummer = uv.organisasjonsnummer
                  AND sp.invalidated_at IS NULL
            ) latest_valid_sykmeldingsperiode ON true
            WHERE uv.skjult_fra IS NULL
              AND latest_valid_sykmeldingsperiode.latest_tom < CURRENT_DATE - CAST(? AS INTERVAL)
            ORDER BY uv.uuid
            LIMIT ?
        )
        UPDATE unntaksvurdering uv
        SET skjult_fra = NOW()
        FROM candidates
        WHERE uv.uuid = candidates.uuid
    """.trimIndent()

    (connection.connection as Connection).prepareStatement(statement).use {
        it.setString(1, SOFT_DELETE_RETENTION_INTERVAL)
        it.setInt(2, batchSize)
        it.executeUpdate()
    }
}

suspend fun DatabaseInterface.setUnntaksvurderingNarmesteLederFullName(
    uuid: UUID,
    narmesteLederFullName: String,
) {
    exposedTransaction {
        UnntaksvurderingTable.update({ UnntaksvurderingTable.uuid eq uuid }) {
            it[UnntaksvurderingTable.narmesteLederFullName] = narmesteLederFullName
        }
    }
}

private fun ResultRow.toPersistedUnntaksvurdering(): PersistedUnntaksvurdering = PersistedUnntaksvurdering(
    uuid = this[UnntaksvurderingTable.uuid],
    sykmeldtFnr = this[UnntaksvurderingTable.sykmeldtFnr],
    organisasjonsnummer = this[UnntaksvurderingTable.organisasjonsnummer],
    organisasjonsnavn = this[UnntaksvurderingTable.organisasjonsnavn],
    narmesteLederFnr = this[UnntaksvurderingTable.narmesteLederFnr],
    narmesteLederFullName = this[UnntaksvurderingTable.narmesteLederFullName],
    createdAt = this[UnntaksvurderingTable.createdAt].toInstant(),
    skjultFra = this[UnntaksvurderingTable.skjultFra]?.toInstant(),
)
