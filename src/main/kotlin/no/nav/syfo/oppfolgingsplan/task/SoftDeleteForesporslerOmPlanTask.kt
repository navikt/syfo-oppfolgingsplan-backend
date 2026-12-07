package no.nav.syfo.oppfolgingsplan.task

import no.nav.syfo.application.leaderelection.LeaderElection
import no.nav.syfo.application.task.RecurringTask
import no.nav.syfo.oppfolgingsplan.api.v1.COUNT_FORESPORSEL_OM_PLAN_SOFT_DELETED
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class SoftDeleteForesporslerOmPlanTask(
    leaderElection: LeaderElection,
    private val foresporselOmPlanService: ForesporselOmPlanService,
    interval: Duration = 1.days,
) : RecurringTask(
    name = requireNotNull(SoftDeleteForesporslerOmPlanTask::class.qualifiedName),
    interval = interval,
    leaderElection = leaderElection,
) {
    override suspend fun execute() {
        log.info("Starting task for soft-delete expired foresporsler om plan")
        val softDeletedForesporslerOmPlan = foresporselOmPlanService.softDeleteExpiredForesporslerOmPlan()

        if (softDeletedForesporslerOmPlan > 0) {
            COUNT_FORESPORSEL_OM_PLAN_SOFT_DELETED.increment(softDeletedForesporslerOmPlan.toDouble())
            log.info("Soft-deleted $softDeletedForesporslerOmPlan expired foresporsler om plan")
        } else {
            log.info("Found 0 expired foresporsler om plan to soft-delete")
        }
    }

    companion object {
        internal fun intervalForEnvironment(isProdEnv: Boolean): Duration = if (isProdEnv) {
            1.days
        } else {
            5.minutes
        }
    }
}
