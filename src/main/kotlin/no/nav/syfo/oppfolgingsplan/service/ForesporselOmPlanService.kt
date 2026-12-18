package no.nav.syfo.oppfolgingsplan.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.exception.ApiErrorException
import no.nav.syfo.application.exception.NarmesteLederNotFoundException
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.narmesteleder.client.Narmesteleder
import no.nav.syfo.oppfolgingsplan.api.v1.COUNT_FORESPORSEL_OM_PLAN_NARMESTE_LEDER_NOT_FOUND
import no.nav.syfo.oppfolgingsplan.api.v1.COUNT_FORESPORSEL_OM_PLAN_UNAVAILABLE_WITHOUT_NARMESTE_LEDER
import no.nav.syfo.oppfolgingsplan.db.PersistForesporselOmPlanResult
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedForesporselOmPlan
import no.nav.syfo.oppfolgingsplan.db.findForesporslerOmPlanBy
import no.nav.syfo.oppfolgingsplan.db.persistForesporselOmPlanAndEnqueueVarsel
import no.nav.syfo.oppfolgingsplan.db.softDeleteExpiredForesporslerOmPlan
import no.nav.syfo.oppfolgingsplan.domain.GjeldendeSykefravaer
import no.nav.syfo.oppfolgingsplan.domain.foresporselOmPlanCountsFrom
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.db.domain.PersistedSykmeldingsperiode
import no.nav.syfo.util.logger
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration.Companion.seconds

class ForesporselOmPlanService(
    private val database: DatabaseInterface,
    private val sykmeldingsperiodeRepository: SykmeldingsperiodeRepository,
    private val narmestelederClient: INarmestelederClient,
    private val clock: Clock = Clock.system(ZoneId.of("Europe/Oslo")),
) {
    private val logger = logger()

    /**
     * The gjeldende sykefravær at each virksomhet where the sykmeldt has an active sykmelding [today].
     * Its forespørsel is the newest one made since the sykefravær started or since a later unntak, so
     * replacing the first sykmelding without a gap keeps it, and a new unntak answers it. The caller
     * supplies the unntak it shows, so the newest hendelse and the reset agree.
     */
    suspend fun findGjeldendeSykefravaer(
        sykmeldtFnr: String,
        virksomhetsnumre: Collection<String>,
        newestUnntakAtByVirksomhet: Map<String, Instant>,
        today: LocalDate,
    ): Map<String, GjeldendeSykefravaer> {
        val sykefravaerStartByVirksomhet = virksomhetsnumre.mapNotNull { organisasjonsnummer ->
            sykmeldingsperiodeRepository
                .findSykefravaerStart(sykmeldtFnr, organisasjonsnummer, today)
                ?.let { sykefravaerStart -> organisasjonsnummer to sykefravaerStart }
        }.toMap()
        val foresporslerByVirksomhet = database
            .findForesporslerOmPlanBy(sykmeldtFnr, sykefravaerStartByVirksomhet.keys)
            .groupBy { it.organisasjonsnummer }

        return sykefravaerStartByVirksomhet.mapValues { (organisasjonsnummer, sykefravaerStart) ->
            gjeldendeSykefravaer(
                sykefravaerStart = sykefravaerStart,
                foresporsler = foresporslerByVirksomhet[organisasjonsnummer].orEmpty(),
                newestUnntakAt = newestUnntakAtByVirksomhet[organisasjonsnummer],
            )
        }
    }

    /**
     * The organisasjonsnummer comes from the browser, so a forespørsel is only stored for a
     * virksomhet where the sykmeldt has an active sykmelding, checked before the leder lookup and
     * again after it. The locked write decides the rest: it stores nothing when a plan is the newest
     * hendelse or the sykmeldt already asked, so a repeated request sends no new varsel, but it still
     * requires a nærmeste leder. Returns true when a new forespørsel was stored.
     */
    suspend fun createForesporselOmPlan(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
    ): Boolean {
        requireSykefravaerStart(sykmeldtFnr, organisasjonsnummer)
        if (findNarmesteleder(sykmeldtFnr, organisasjonsnummer) == null) {
            COUNT_FORESPORSEL_OM_PLAN_NARMESTE_LEDER_NOT_FOUND.increment()
            throw NarmesteLederNotFoundException()
        }
        // The sykmelding can be annulled during the network call, and the write needs the current anker.
        val sykefravaerStart = requireSykefravaerStart(sykmeldtFnr, organisasjonsnummer)

        return when (
            database.persistForesporselOmPlanAndEnqueueVarsel(
                sykmeldtFnr = sykmeldtFnr,
                organisasjonsnummer = organisasjonsnummer,
                sykmeldingsperiodeId = sykefravaerStart.id,
                sykefravaerStartedAt = sykefravaerStart.startedAt(),
                varselAvailableAt = Instant.now(clock),
            )
        ) {
            PersistForesporselOmPlanResult.CREATED -> true
            PersistForesporselOmPlanResult.ALREADY_ASKED -> false
            PersistForesporselOmPlanResult.NEWEST_HENDELSE_IS_FERDIGSTILT_PLAN -> throw ApiErrorException.Conflict(
                "Cannot create foresporsel om plan when an aktiv oppfolgingsplan exists",
            )
        }
    }

    /**
     * The virksomheter among [organisasjonsnumre] where the sykmeldt has a registered nærmeste leder.
     * The oversikt must neither wait long for the lookups nor fail because of them, so a slow or failed
     * lookup leaves the virksomhet out. POST checks the leder again.
     */
    suspend fun findVirksomheterMedNarmesteleder(
        sykmeldtFnr: String,
        organisasjonsnumre: Collection<String>,
    ): Set<String> = coroutineScope {
        organisasjonsnumre
            .map { organisasjonsnummer ->
                async { organisasjonsnummer.takeIf { hasNarmesteleder(sykmeldtFnr, organisasjonsnummer) } }
            }
            .awaitAll()
            .filterNotNullTo(mutableSetOf())
    }

    suspend fun softDeleteExpiredForesporslerOmPlan(): Int = runSoftDeleteBatchLoop {
        database.softDeleteExpiredForesporslerOmPlan()
    }

    private suspend fun requireSykefravaerStart(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
    ): PersistedSykmeldingsperiode = sykmeldingsperiodeRepository
        .findSykefravaerStart(sykmeldtFnr, organisasjonsnummer, LocalDate.now(clock))
        ?: throw ApiErrorException.Forbidden(
            "Cannot create foresporsel om plan for sykmeldt without active sykmelding at the virksomhet",
        )

    /**
     * Bounds the lookup and leaves the rest of the frontend's 10-second budget for authentication and
     * database work. A timeout is a technical error, never a missing leder.
     */
    private suspend fun findNarmesteleder(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
    ): Narmesteleder? {
        val lookup = withTimeoutOrNull(NARMESTELEDER_LOOKUP_TIMEOUT) {
            NarmestelederLookup(narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer))
        } ?: throw ApiErrorException.InternalServerError("Narmesteleder lookup timed out")
        return lookup.narmesteleder
    }

    private suspend fun hasNarmesteleder(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
    ): Boolean {
        val lookup = try {
            withTimeoutOrNull(OVERSIKT_NARMESTELEDER_LOOKUP_TIMEOUT) {
                NarmestelederLookup(narmestelederClient.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the type is logged, as installStatusPages does, because the message can contain the response body.
            logger.warn("Narmesteleder lookup for the oversikt failed with {}", e::class.simpleName)
            return false
        }
        if (lookup == null) {
            logger.warn("Narmesteleder lookup for the oversikt timed out")
            return false
        }
        if (lookup.narmesteleder == null) {
            COUNT_FORESPORSEL_OM_PLAN_UNAVAILABLE_WITHOUT_NARMESTE_LEDER.increment()
            return false
        }
        return true
    }

    private fun gjeldendeSykefravaer(
        sykefravaerStart: PersistedSykmeldingsperiode,
        foresporsler: List<PersistedForesporselOmPlan>,
        newestUnntakAt: Instant?,
    ): GjeldendeSykefravaer {
        val countsFrom = foresporselOmPlanCountsFrom(sykefravaerStart.startedAt(), newestUnntakAt)
        return GjeldendeSykefravaer(
            foresporselOmPlan = foresporsler
                .filterNot { it.createdAt.isBefore(countsFrom) }
                .maxByOrNull { it.createdAt },
        )
    }

    /** A sykefravær starts at the beginning of the first day of its first sykmeldingsperiode. */
    private fun PersistedSykmeldingsperiode.startedAt(): Instant = fom.atStartOfDay(clock.zone).toInstant()

    private class NarmestelederLookup(val narmesteleder: Narmesteleder?)

    private companion object {
        val NARMESTELEDER_LOOKUP_TIMEOUT = 5.seconds
        val OVERSIKT_NARMESTELEDER_LOOKUP_TIMEOUT = 2.seconds
    }
}
