package no.nav.syfo.oppfolgingsplan.db

import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/**
 * Serializes writes that depend on the newest hendelse for one sykmeldt at one virksomhet: plan
 * finalization and forespørsel om plan. The lock is released when the transaction ends.
 */
internal fun JdbcTransaction.acquireSykmeldtVirksomhetLock(
    sykmeldtFnr: String,
    organisasjonsnummer: String,
) {
    // exec makes the column types of its arguments nullable, so the table's own column types would
    // change the Exposed mapping. The arguments get their own types instead.
    exec(
        stmt = "SELECT pg_advisory_xact_lock(hashtextextended(? || ':' || ?, 0))",
        args = listOf(
            TextColumnType() to sykmeldtFnr,
            TextColumnType() to organisasjonsnummer,
        ),
        explicitStatementType = StatementType.SELECT,
    ) { resultSet -> resultSet.next() }
}
