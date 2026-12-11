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
import no.nav.syfo.oppfolgingsplan.db.findForesporselOmPlanSnapshot
import no.nav.syfo.oppfolgingsplan.db.findForesporslerOmPlanBy
import no.nav.syfo.oppfolgingsplan.db.persistForesporselOmPlanAndEnqueueVarsel
import no.nav.syfo.oppfolgingsplan.db.softDeleteExpiredForesporslerOmPlan
import no.nav.syfo.oppfolgingsplan.domain.ForesporselOmPlanState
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
     * virksomhet where the sykmeldt has an active sykmelding. Repeating the request before the leder
     * reports a new unntak neither stores nor sends a new varsel, but still requires a nærmeste leder.
     * Returns true when a new forespørsel was stored.
     */
    suspend fun createForesporselOmPlan(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
    ): Boolean {
        // Answers 403 or 409 before the network call when the sykmeldt cannot ask.
        sykefravaerForNewForesporsel(sykmeldtFnr, organisasjonsnummer)
        val narmesteleder = findNarmesteleder(sykmeldtFnr, organisasjonsnummer)
        // The leder lookup is a network call, so eligibility is evaluated again before answering or writing.
        val gjeldendeSykefravaer = sykefravaerForNewForesporsel(sykmeldtFnr, organisasjonsnummer)
        if (narmesteleder == null) {
            COUNT_FORESPORSEL_OM_PLAN_NARMESTE_LEDER_NOT_FOUND.increment()
            throw NarmesteLederNotFoundException()
        }
        gjeldendeSykefravaer ?: return false

        return when (
            database.persistForesporselOmPlanAndEnqueueVarsel(
                sykmeldtFnr = sykmeldtFnr,
                organisasjonsnummer = organisasjonsnummer,
                sykmeldingsperiodeId = gjeldendeSykefravaer.sykmeldingsperiodeId,
                sykefravaerStartedAt = gjeldendeSykefravaer.startedAt,
                varselAvailableAt = Instant.now(clock),
            )
        ) {
            PersistForesporselOmPlanResult.CREATED -> true
            PersistForesporselOmPlanResult.ALREADY_ASKED -> false
            PersistForesporselOmPlanResult.NEWEST_HENDELSE_IS_FERDIGSTILT_PLAN -> throw aktivPlanConflict()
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

    /**
     * The varsel is only sent while the forespørsel is still the gjeldende one for its sykefravær and
     * not hidden, so neither a hidden forespørsel nor one a new unntak answered reaches the leder.
     */
    suspend fun isGjeldende(
        foresporselOmPlan: PersistedForesporselOmPlan,
        today: LocalDate,
    ): Boolean {
        val state = evaluate(foresporselOmPlan.sykmeldtFnr, foresporselOmPlan.organisasjonsnummer, today)
        return state is ForesporselOmPlanState.Sendt &&
            state.foresporselOmPlan.uuid == foresporselOmPlan.uuid &&
            state.foresporselOmPlan.skjultFra == null
    }

    suspend fun softDeleteExpiredForesporslerOmPlan(): Int = runSoftDeleteBatchLoop {
        database.softDeleteExpiredForesporslerOmPlan()
    }

    /** The sykefravær a new forespørsel belongs to, or null when the sykmeldt already asked in it after the newest unntak. */
    private suspend fun sykefravaerForNewForesporsel(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
    ): GjeldendeSykefravaer? = when (val state = evaluate(sykmeldtFnr, organisasjonsnummer, LocalDate.now(clock))) {
        ForesporselOmPlanState.IngenAktivSykmelding -> throw ApiErrorException.Forbidden(
            "Cannot create foresporsel om plan for sykmeldt without active sykmelding at the virksomhet",
        )

        ForesporselOmPlanState.HarAktivPlan -> throw aktivPlanConflict()

        is ForesporselOmPlanState.Sendt -> null

        is ForesporselOmPlanState.KanBeOmPlan -> state.gjeldendeSykefravaer
    }

    private fun aktivPlanConflict() = ApiErrorException.Conflict(
        "Cannot create foresporsel om plan when an aktiv oppfolgingsplan exists",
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

    private suspend fun evaluate(
        sykmeldtFnr: String,
        organisasjonsnummer: String,
        today: LocalDate,
    ): ForesporselOmPlanState {
        val sykefravaerStart = sykmeldingsperiodeRepository.findSykefravaerStart(sykmeldtFnr, organisasjonsnummer, today)
            ?: return ForesporselOmPlanState.IngenAktivSykmelding
        val snapshot = database.findForesporselOmPlanSnapshot(sykmeldtFnr, organisasjonsnummer)

        return ForesporselOmPlanState.evaluate(
            gjeldendeSykefravaer = gjeldendeSykefravaer(sykefravaerStart, snapshot.foresporsler, snapshot.newestUnntakAt),
            newestHendelseIsFerdigstiltPlan = snapshot.newestHendelseIsFerdigstiltPlan,
        )
    }

    private fun gjeldendeSykefravaer(
        sykefravaerStart: PersistedSykmeldingsperiode,
        foresporsler: List<PersistedForesporselOmPlan>,
        newestUnntakAt: Instant?,
    ): GjeldendeSykefravaer {
        val startedAt = sykefravaerStart.fom.atStartOfDay(clock.zone).toInstant()
        val countsFrom = foresporselOmPlanCountsFrom(startedAt, newestUnntakAt)
        return GjeldendeSykefravaer(
            sykmeldingsperiodeId = sykefravaerStart.id,
            startedAt = startedAt,
            foresporselOmPlan = foresporsler
                .filterNot { it.createdAt.isBefore(countsFrom) }
                .maxByOrNull { it.createdAt },
        )
    }

    private class NarmestelederLookup(val narmesteleder: Narmesteleder?)

    private companion object {
        val NARMESTELEDER_LOOKUP_TIMEOUT = 5.seconds
        val OVERSIKT_NARMESTELEDER_LOOKUP_TIMEOUT = 2.seconds
    }
}
