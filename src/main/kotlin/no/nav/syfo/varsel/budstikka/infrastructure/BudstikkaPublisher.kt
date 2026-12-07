package no.nav.syfo.varsel.budstikka.infrastructure

import java.util.UUID

interface BudstikkaPublisher {
    suspend fun publishOppfolgingsplanCreated(
        oppfolgingsplanUuid: UUID,
        sykmeldtFnr: String,
        eventId: UUID,
    )

    suspend fun publishDineSykmeldteEvalueringspaaminnelse(
        oppfolgingsplanUuid: UUID,
        sykmeldtFnr: String,
        organisasjonsnummer: String,
        eventId: UUID,
    )

    suspend fun publishMinSideArbeidsgiverEvalueringspaaminnelse(
        oppfolgingsplanUuid: UUID,
        sykmeldtFnr: String,
        organisasjonsnummer: String,
        eventId: UUID,
    )

    suspend fun publishOpprettOppfolgingsplanPaaminnelse(
        bestillingId: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
        narmestelederId: UUID,
    )

    suspend fun publishOpprettOppfolgingsplanPaaminnelseToDineSykmeldte(
        bestillingId: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
    )

    suspend fun publishForesporselOmPlan(
        foresporselUuid: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
        narmestelederId: UUID,
    )

    suspend fun publishForesporselOmPlanToDineSykmeldte(
        foresporselUuid: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
    )

    suspend fun publishForesporselOmPlanInactivation(
        foresporselUuid: UUID,
        orgnummer: String,
        eventId: UUID,
    )

    suspend fun publishForesporselOmPlanInactivationToDineSykmeldte(
        foresporselUuid: UUID,
        sykmeldtFnr: String,
        eventId: UUID,
    )
}
