package no.nav.syfo.oppfolgingsplan.domain

import no.nav.syfo.oppfolgingsplan.db.domain.PersistedForesporselOmPlan
import java.time.Instant
import java.util.UUID

/**
 * The continuous sykefravær a forespørsel om plan belongs to. The anker is its first
 * sykmeldingsperiode (`findSykefravaerStart`), and the sykefravær started at the beginning of its
 * first day ([startedAt]). The sykmeldt can ask for a plan once per sykefravær, and again after each
 * new visible unntak: [foresporselOmPlan] is the newest forespørsel made since
 * [foresporselOmPlanCountsFrom]. A hidden one still counts until then, but it is never shown.
 */
data class GjeldendeSykefravaer(
    val sykmeldingsperiodeId: UUID,
    val startedAt: Instant,
    val foresporselOmPlan: PersistedForesporselOmPlan?,
)

/**
 * A forespørsel counts from the start of the sykefravær, or from the newest visible unntak when the
 * leder reported one later. A new unntak answers the forespørsel, so the sykmeldt can ask again.
 */
fun foresporselOmPlanCountsFrom(
    sykefravaerStartedAt: Instant,
    newestUnntakAt: Instant?,
): Instant = maxOf(sykefravaerStartedAt, newestUnntakAt ?: sykefravaerStartedAt)

/** Backend owns the rule for when the sykmeldt can ask the leder for an oppfølgingsplan at one virksomhet. */
sealed interface ForesporselOmPlanState {
    data object IngenAktivSykmelding : ForesporselOmPlanState

    data object HarAktivPlan : ForesporselOmPlanState

    data class Sendt(val foresporselOmPlan: PersistedForesporselOmPlan) : ForesporselOmPlanState

    data class KanBeOmPlan(val gjeldendeSykefravaer: GjeldendeSykefravaer) : ForesporselOmPlanState

    companion object {
        /**
         * A ferdigstilt plan as the newest hendelse is the aktiv plan, so it takes precedence over a
         * forespørsel that was already sent.
         */
        fun evaluate(
            gjeldendeSykefravaer: GjeldendeSykefravaer?,
            newestHendelseIsFerdigstiltPlan: Boolean,
        ): ForesporselOmPlanState = when {
            gjeldendeSykefravaer == null -> IngenAktivSykmelding
            newestHendelseIsFerdigstiltPlan -> HarAktivPlan
            gjeldendeSykefravaer.foresporselOmPlan != null -> Sendt(gjeldendeSykefravaer.foresporselOmPlan)
            else -> KanBeOmPlan(gjeldendeSykefravaer)
        }
    }
}
