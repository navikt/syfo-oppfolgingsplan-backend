package no.nav.syfo.oppfolgingsplan.api.v1

import io.micrometer.core.instrument.Counter
import no.nav.syfo.application.metric.METRICS_NS
import no.nav.syfo.application.metric.METRICS_REGISTRY

const val OPPFOLGINGSPLAN_CREATED = "${METRICS_NS}_oppfolgingsplan_created"
const val OPPFOLGINGSPLAN_SHARED_WITH_GP = "${METRICS_NS}_oppfolgingsplan_shared_with_gp"
const val OPPFOLGINGSPLAN_SHARED_WITH_NAV = "${METRICS_NS}_oppfolgingsplan_shared_with_nav"
const val OPPFOLGINGSPLAN_DRAFT_MANUALLY_DELETED = "${METRICS_NS}_oppfolgingsplan_draft_manually_deleted"
const val OPPFOLGINGSPLAN_DRAFT_AUTO_DELETED = "${METRICS_NS}_oppfolgingsplan_draft_auto_deleted"
const val OPPFOLGINGSPLAN_SOFT_DELETED = "${METRICS_NS}_oppfolgingsplan_soft_deleted"
const val UNNTAKSVURDERING_CREATED = "${METRICS_NS}_unntaksvurdering_created"
const val UNNTAKSVURDERING_SOFT_DELETED = "${METRICS_NS}_unntaksvurdering_soft_deleted"
const val OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_BESTILT = "${METRICS_NS}_paaminnelse_bestilt"
const val OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_AVBESTILT = "${METRICS_NS}_paaminnelse_avbestilt"
const val FORESPORSEL_OM_PLAN_CREATED = "${METRICS_NS}_foresporsel_om_plan_created"
const val FORESPORSEL_OM_PLAN_NARMESTE_LEDER_NOT_FOUND = "${METRICS_NS}_foresporsel_om_plan_narmeste_leder_not_found"
const val FORESPORSEL_OM_PLAN_UNAVAILABLE_WITHOUT_NARMESTE_LEDER =
    "${METRICS_NS}_foresporsel_om_plan_unavailable_without_narmeste_leder"
const val FORESPORSEL_OM_PLAN_SOFT_DELETED = "${METRICS_NS}_foresporsel_om_plan_soft_deleted"

val COUNT_OPPFOLGINGSPLAN_CREATED: Counter = Counter.builder(OPPFOLGINGSPLAN_CREATED)
    .description("Counts the number of created oppfolgingsplans")
    .register(METRICS_REGISTRY)
val COUNT_OPPFOLGINGSPLAN_SHARED_WITH_GP: Counter = Counter.builder(OPPFOLGINGSPLAN_SHARED_WITH_GP)
    .description("Counts the number of oppfolgingsplans that are shared with a doctor")
    .register(METRICS_REGISTRY)
val COUNT_OPPFOLGINGSPLAN_SHARED_WITH_NAV: Counter = Counter.builder(OPPFOLGINGSPLAN_SHARED_WITH_NAV)
    .description("Counts the number of created oppfolgingsplans that are shared with NAV")
    .register(METRICS_REGISTRY)
val COUNT_OPPFOLGINGSPLAN_DRAFT_MANUALLY_DELETED: Counter = Counter.builder(OPPFOLGINGSPLAN_DRAFT_MANUALLY_DELETED)
    .description("Counts the number of drafts oppfolgingsplan manually deleted")
    .register(METRICS_REGISTRY)
val COUNT_OPPFOLGINGSPLAN_DRAFT_AUTO_DELETED: Counter = Counter.builder(OPPFOLGINGSPLAN_DRAFT_AUTO_DELETED)
    .description("Counts the number of expired oppfolgingsplan drafts automatically deleted")
    .register(METRICS_REGISTRY)
val COUNT_OPPFOLGINGSPLAN_SOFT_DELETED: Counter = Counter.builder(OPPFOLGINGSPLAN_SOFT_DELETED)
    .description("Counts the number of oppfolgingsplaner soft-deleted by cleanup task")
    .register(METRICS_REGISTRY)
val COUNT_UNNTAKSVURDERING_CREATED: Counter = Counter.builder(UNNTAKSVURDERING_CREATED)
    .description("Counts the number of melded unntaksvurderinger")
    .register(METRICS_REGISTRY)
val COUNT_UNNTAKSVURDERING_SOFT_DELETED: Counter = Counter.builder(UNNTAKSVURDERING_SOFT_DELETED)
    .description("Counts the number of unntaksvurderinger soft-deleted by cleanup task")
    .register(METRICS_REGISTRY)
val COUNT_OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_BESTILT: Counter =
    Counter.builder(OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_BESTILT)
        .description("Counts the number of times an opprett oppfolgingsplan paaminnelse is ordered")
        .register(METRICS_REGISTRY)
val COUNT_OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_AVBESTILT: Counter =
    Counter.builder(OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_AVBESTILT)
        .description("Counts the number of times an opprett oppfolgingsplan paaminnelse is cancelled")
        .register(METRICS_REGISTRY)
val COUNT_FORESPORSEL_OM_PLAN_CREATED: Counter = Counter.builder(FORESPORSEL_OM_PLAN_CREATED)
    .description("Counts the number of times a sykmeldt asks the narmeste leder for an oppfolgingsplan")
    .register(METRICS_REGISTRY)
val COUNT_FORESPORSEL_OM_PLAN_NARMESTE_LEDER_NOT_FOUND: Counter =
    Counter.builder(FORESPORSEL_OM_PLAN_NARMESTE_LEDER_NOT_FOUND)
        .description("Counts foresporsler om plan rejected because the sykmeldt has no narmeste leder")
        .register(METRICS_REGISTRY)
val COUNT_FORESPORSEL_OM_PLAN_UNAVAILABLE_WITHOUT_NARMESTE_LEDER: Counter =
    Counter.builder(FORESPORSEL_OM_PLAN_UNAVAILABLE_WITHOUT_NARMESTE_LEDER)
        .description("Counts virksomheter in the sykmeldt oversikt where no narmeste leder is registered to ask for a plan")
        .register(METRICS_REGISTRY)
val COUNT_FORESPORSEL_OM_PLAN_SOFT_DELETED: Counter = Counter.builder(FORESPORSEL_OM_PLAN_SOFT_DELETED)
    .description("Counts the number of foresporsler om plan soft-deleted by cleanup task")
    .register(METRICS_REGISTRY)
