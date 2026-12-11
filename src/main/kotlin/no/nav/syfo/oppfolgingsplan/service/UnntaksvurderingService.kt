package no.nav.syfo.oppfolgingsplan.service

import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.exception.ApiErrorException
import no.nav.syfo.dinesykmeldte.client.Sykmeldt
import no.nav.syfo.oppfolgingsplan.db.AktivPlanOrUtkastExists
import no.nav.syfo.oppfolgingsplan.db.PersistUnntaksvurderingResult
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedUnntaksvurdering
import no.nav.syfo.oppfolgingsplan.db.domain.toUnntaksvurderingMetadata
import no.nav.syfo.oppfolgingsplan.db.existsAktivPlanOrUtkast
import no.nav.syfo.oppfolgingsplan.db.findAllUnntaksvurderingerBy
import no.nav.syfo.oppfolgingsplan.db.findAllUnntaksvurderingerBySykmeldtFnr
import no.nav.syfo.oppfolgingsplan.db.persistUnntaksvurdering
import no.nav.syfo.oppfolgingsplan.db.setUnntaksvurderingNarmesteLederFullName
import no.nav.syfo.oppfolgingsplan.db.softDeleteExpiredUnntaksvurderinger
import no.nav.syfo.oppfolgingsplan.dto.UnntaksvurderingMetadata
import no.nav.syfo.pdl.PdlService
import java.util.UUID

class UnntaksvurderingService(
    private val database: DatabaseInterface,
    private val pdlService: PdlService,
) {
    suspend fun createUnntaksvurdering(
        narmesteLederFnr: String,
        sykmeldt: Sykmeldt,
    ): UUID {
        // Answers before the PDL lookup when a plan or an utkast already exists.
        val existing = database.existsAktivPlanOrUtkast(sykmeldt.fnr, sykmeldt.orgnummer)
        if (existing.blocksUnntak) throw existing.toConflict()

        val narmesteLederFullName = pdlService.getNameFor(narmesteLederFnr)

        // A plan made during the lookup is caught when the unntak is stored under the lock.
        return when (val result = database.persistUnntaksvurdering(narmesteLederFnr, sykmeldt, narmesteLederFullName)) {
            is PersistUnntaksvurderingResult.Created -> result.uuid
            is PersistUnntaksvurderingResult.NotAllowed -> throw result.existing.toConflict()
        }
    }

    private fun AktivPlanOrUtkastExists.toConflict() = ApiErrorException.Conflict(
        if (aktivPlanExists) {
            "Cannot create unntaksvurdering when an aktiv oppfolgingsplan exists"
        } else {
            "Cannot create unntaksvurdering when an oppfolgingsplan utkast exists"
        },
    )

    suspend fun getUnntaksvurderingerFor(
        sykmeldt: Sykmeldt,
    ): List<UnntaksvurderingMetadata> = database
        .findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer)
        .tilMetadataMedNavn()

    suspend fun getUnntaksvurderingerForSykmeldt(
        sykmeldtFnr: String,
    ): List<UnntaksvurderingMetadata> = database
        .findAllUnntaksvurderingerBy(sykmeldtFnr)
        .tilMetadataMedNavn()

    suspend fun getPersistedUnntaksvurderingerForSykmeldt(
        sykmeldtFnr: String,
    ): List<PersistedUnntaksvurdering> = database.findAllUnntaksvurderingerBySykmeldtFnr(sykmeldtFnr)

    suspend fun softDeleteExpiredUnntaksvurderinger(): Int = runSoftDeleteBatchLoop {
        database.softDeleteExpiredUnntaksvurderinger()
    }

    private suspend fun List<PersistedUnntaksvurdering>.tilMetadataMedNavn(): List<UnntaksvurderingMetadata> = backfillNarmesteLederFullName()
        .map { it.toUnntaksvurderingMetadata() }

    /**
     * Ledernavnet persisteres ved opprettelse, men kolonnen er nullable for eldre rader. Manglende
     * navn slås opp i PDL (ett oppslag per unikt fnr) og skrives tilbake, slik at oppslaget bare
     * skjer én gang per rad.
     */
    private suspend fun List<PersistedUnntaksvurdering>.backfillNarmesteLederFullName(): List<PersistedUnntaksvurdering> {
        val navnPerFnr = filter { it.narmesteLederFullName.isNullOrEmpty() }
            .map { it.narmesteLederFnr }
            .distinct()
            .mapNotNull { fnr -> pdlService.getNameFor(fnr)?.let { navn -> fnr to navn } }
            .toMap()

        if (navnPerFnr.isEmpty()) return this

        return map { unntaksvurdering ->
            val navn = navnPerFnr[unntaksvurdering.narmesteLederFnr]
            if (unntaksvurdering.narmesteLederFullName.isNullOrEmpty() && navn != null) {
                database.setUnntaksvurderingNarmesteLederFullName(unntaksvurdering.uuid, navn)
                unntaksvurdering.copy(narmesteLederFullName = navn)
            } else {
                unntaksvurdering
            }
        }
    }
}
