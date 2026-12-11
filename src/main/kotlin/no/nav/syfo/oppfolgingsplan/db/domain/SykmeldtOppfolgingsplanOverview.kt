package no.nav.syfo.oppfolgingsplan.db.domain

import no.nav.syfo.oppfolgingsplan.domain.ForesporselOmPlanState
import no.nav.syfo.oppfolgingsplan.domain.GjeldendeSykefravaer
import no.nav.syfo.oppfolgingsplan.domain.HendelseTidspunkt
import no.nav.syfo.oppfolgingsplan.domain.NEWEST_HENDELSE_FIRST
import no.nav.syfo.oppfolgingsplan.domain.OrganizationDetails
import no.nav.syfo.oppfolgingsplan.dto.FerdigstiltPlanHendelse
import no.nav.syfo.oppfolgingsplan.dto.ForesporselOmPlanStatus
import no.nav.syfo.oppfolgingsplan.dto.PlanIkkeNodvendigHendelse
import no.nav.syfo.oppfolgingsplan.dto.SykmeldtOppfolgingsplanHendelse
import no.nav.syfo.oppfolgingsplan.dto.SykmeldtOppfolgingsplanOverviewResponse
import no.nav.syfo.oppfolgingsplan.dto.SykmeldtVirksomhetsoversikt
import no.nav.syfo.oppfolgingsplan.dto.UnntaksvurderingMetadata
import java.time.Instant

/**
 * Virksomheter with an active sykmelding but no hendelser come last, without a name. Each virksomhet
 * gets its forespørsel om plan status from [gjeldendeSykefravaerByVirksomhet].
 */
fun List<PersistedOppfolgingsplan>.toSykmeldtOppfolgingsplanOverviewResponse(
    unntaksvurderinger: List<UnntaksvurderingMetadata>,
    virksomhetsnumreMedAktivSykmelding: List<String>,
    gjeldendeSykefravaerByVirksomhet: Map<String, GjeldendeSykefravaer>,
): SykmeldtOppfolgingsplanOverviewResponse {
    val planhendelser = map { it.toSykmeldtHendelse() }
    val unntakshendelser = unntaksvurderinger.map { it.toSykmeldtHendelse() }

    val virksomheterWithHendelser = (planhendelser + unntakshendelser)
        .groupBy { it.virksomhet.orgNumber }
        .values
        .map { it.toVirksomhetsoversikt(gjeldendeSykefravaerByVirksomhet) }
        .sortedWith(virksomhetsoversiktComparator)
        .map { it.oversikt }
    val virksomhetsnumreWithHendelser = virksomheterWithHendelser.map { it.virksomhet.orgNumber }.toSet()
    val virksomheterWithoutHendelser = virksomhetsnumreMedAktivSykmelding
        .filterNot { it in virksomhetsnumreWithHendelser }
        .map { orgNumber ->
            SykmeldtVirksomhetsoversikt(
                virksomhet = OrganizationDetails(orgNumber = orgNumber, orgName = null),
                oppfolgingsplanhendelser = emptyList(),
                foresporselOmPlan = gjeldendeSykefravaerByVirksomhet.foresporselOmPlanStatus(orgNumber, newestHendelse = null),
            )
        }

    return SykmeldtOppfolgingsplanOverviewResponse(
        virksomheter = virksomheterWithHendelser + virksomheterWithoutHendelser,
        virksomhetsnumreMedAktivSykmelding = virksomhetsnumreMedAktivSykmelding,
    )
}

/** The virksomheter where the sykmeldt can ask for a plan, before the nærmeste leder is checked. */
fun SykmeldtOppfolgingsplanOverviewResponse.virksomhetsnumreSomKanBeOmPlan(): Set<String> = virksomheter
    .filter { it.foresporselOmPlan.kanBeOmPlan }
    .mapTo(mutableSetOf()) { it.virksomhet.orgNumber }

/** When the leder last reported an unntak at each virksomhet, among the unntak the oversikt shows. */
fun List<UnntaksvurderingMetadata>.newestMeldtTidspunktByVirksomhet(): Map<String, Instant> = groupBy { it.organization.orgNumber }
    .mapValues { (_, unntak) -> unntak.maxOf { it.meldtTidspunkt } }

/** A forespørsel notifies the nærmeste leder, so the sykmeldt can only ask where a leder is registered. */
fun SykmeldtOppfolgingsplanOverviewResponse.limitKanBeOmPlanTo(
    virksomheterMedNarmesteleder: Set<String>,
): SykmeldtOppfolgingsplanOverviewResponse = copy(
    virksomheter = virksomheter.map { virksomhet ->
        val foresporselOmPlan = virksomhet.foresporselOmPlan
        if (foresporselOmPlan.kanBeOmPlan && virksomhet.virksomhet.orgNumber !in virksomheterMedNarmesteleder) {
            virksomhet.copy(foresporselOmPlan = foresporselOmPlan.copy(kanBeOmPlan = false))
        } else {
            virksomhet
        }
    },
)

private fun Map<String, GjeldendeSykefravaer>.foresporselOmPlanStatus(
    orgNumber: String,
    newestHendelse: SykmeldtOppfolgingsplanHendelse?,
): ForesporselOmPlanStatus {
    val gjeldendeSykefravaer = this[orgNumber]
    val state = ForesporselOmPlanState.evaluate(
        gjeldendeSykefravaer = gjeldendeSykefravaer,
        newestHendelseIsFerdigstiltPlan = newestHendelse is FerdigstiltPlanHendelse,
    )
    return ForesporselOmPlanStatus(
        kanBeOmPlan = state is ForesporselOmPlanState.KanBeOmPlan,
        opprettetTidspunkt = gjeldendeSykefravaer?.foresporselOmPlan?.takeIf { it.skjultFra == null }?.createdAt,
    )
}

private fun PersistedOppfolgingsplan.toSykmeldtHendelse() = HendelseMedVirksomhet(
    virksomhet = OrganizationDetails(
        orgNumber = organisasjonsnummer,
        orgName = organisasjonsnavn,
    ),
    tidspunkt = createdAt,
    hendelse = FerdigstiltPlanHendelse(
        id = uuid,
        evalueringsDato = evalueringsdato,
        deltMedLegeTidspunkt = deltMedLegeTidspunkt,
        deltMedVeilederTidspunkt = deltMedVeilederTidspunkt,
        ferdigstiltTidspunkt = createdAt,
        stillingstittel = stillingstittel,
        stillingsprosent = stillingsprosent,
    ),
)

private fun UnntaksvurderingMetadata.toSykmeldtHendelse() = HendelseMedVirksomhet(
    virksomhet = organization,
    tidspunkt = meldtTidspunkt,
    hendelse = PlanIkkeNodvendigHendelse(
        id = id,
        meldtTidspunkt = meldtTidspunkt,
        meldtAv = meldtAv,
    ),
)

private fun List<HendelseMedVirksomhet>.toVirksomhetsoversikt(
    gjeldendeSykefravaerByVirksomhet: Map<String, GjeldendeSykefravaer>,
): SorterbarVirksomhetsoversikt {
    val sorterteHendelser = sortedWith(hendelseComparator)
    val nyesteHendelse = sorterteHendelser.first()
    return SorterbarVirksomhetsoversikt(
        oversikt = SykmeldtVirksomhetsoversikt(
            virksomhet = nyesteHendelse.virksomhet,
            oppfolgingsplanhendelser = sorterteHendelser.map { it.hendelse },
            foresporselOmPlan = gjeldendeSykefravaerByVirksomhet.foresporselOmPlanStatus(
                orgNumber = nyesteHendelse.virksomhet.orgNumber,
                newestHendelse = nyesteHendelse.hendelse,
            ),
        ),
        nyesteHendelse = nyesteHendelse,
    )
}

private data class HendelseMedVirksomhet(
    val virksomhet: OrganizationDetails,
    val tidspunkt: Instant,
    val hendelse: SykmeldtOppfolgingsplanHendelse,
) {
    val hendelseTidspunkt: HendelseTidspunkt
        get() = HendelseTidspunkt(tidspunkt = tidspunkt, id = hendelse.id)
}

private data class SorterbarVirksomhetsoversikt(
    val oversikt: SykmeldtVirksomhetsoversikt,
    val nyesteHendelse: HendelseMedVirksomhet,
)

private val hendelseComparator =
    compareBy<HendelseMedVirksomhet, HendelseTidspunkt>(NEWEST_HENDELSE_FIRST) { it.hendelseTidspunkt }

private val virksomhetsoversiktComparator =
    compareBy<SorterbarVirksomhetsoversikt, HendelseTidspunkt>(NEWEST_HENDELSE_FIRST) { it.nyesteHendelse.hendelseTidspunkt }
