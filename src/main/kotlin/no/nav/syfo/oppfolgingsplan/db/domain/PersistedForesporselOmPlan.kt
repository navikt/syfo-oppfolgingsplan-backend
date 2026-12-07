package no.nav.syfo.oppfolgingsplan.db.domain

import java.time.Instant
import java.util.UUID

data class PersistedForesporselOmPlan(
    val uuid: UUID,
    val sykmeldtFnr: String,
    val organisasjonsnummer: String,
    val sykmeldingsperiodeId: UUID,
    val createdAt: Instant,
    val skjultFra: Instant?,
) {
    override fun toString(): String = "PersistedForesporselOmPlan(uuid=$uuid, sykmeldingsperiodeId=$sykmeldingsperiodeId, " +
        "createdAt=$createdAt, skjultFra=$skjultFra)"
}
