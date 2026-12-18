package no.nav.syfo.oppfolgingsplan.domain

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedForesporselOmPlan
import java.time.Instant
import java.util.UUID

class ForesporselOmPlanStateTest :
    DescribeSpec({
        val foresporsel = PersistedForesporselOmPlan(
            uuid = UUID.fromString("0f3c9d7a-5b2e-4f61-8a4d-7c1e2b3a4d5f"),
            sykmeldtFnr = "00000000000",
            organisasjonsnummer = "999999999",
            sykmeldingsperiodeId = UUID.fromString("6b1d2f8e-3c55-4a8e-9c3a-2f0d1e7b9a10"),
            createdAt = Instant.parse("2026-01-22T12:33:00Z"),
            skjultFra = null,
        )
        val utenForesporsel = GjeldendeSykefravaer(foresporselOmPlan = null)
        val medForesporsel = GjeldendeSykefravaer(foresporsel)

        data class Case(
            val description: String,
            val gjeldendeSykefravaer: GjeldendeSykefravaer?,
            val newestHendelseIsFerdigstiltPlan: Boolean,
            val expected: ForesporselOmPlanState,
        )

        describe("ForesporselOmPlanState.evaluate") {
            listOf(
                Case(
                    description = "gives IngenAktivSykmelding without an active sykmelding, even when a plan is newest",
                    gjeldendeSykefravaer = null,
                    newestHendelseIsFerdigstiltPlan = true,
                    expected = ForesporselOmPlanState.IngenAktivSykmelding,
                ),
                Case(
                    description = "gives HarAktivPlan when the newest hendelse is a ferdigstilt plan",
                    gjeldendeSykefravaer = utenForesporsel,
                    newestHendelseIsFerdigstiltPlan = true,
                    expected = ForesporselOmPlanState.HarAktivPlan,
                ),
                Case(
                    description = "lets a newer ferdigstilt plan take precedence over a sent forespørsel",
                    gjeldendeSykefravaer = medForesporsel,
                    newestHendelseIsFerdigstiltPlan = true,
                    expected = ForesporselOmPlanState.HarAktivPlan,
                ),
                Case(
                    description = "gives Sendt when the anker already has a forespørsel",
                    gjeldendeSykefravaer = medForesporsel,
                    newestHendelseIsFerdigstiltPlan = false,
                    expected = ForesporselOmPlanState.Sendt,
                ),
                Case(
                    description = "gives KanBeOmPlan for the anker when there is neither a plan nor a forespørsel",
                    gjeldendeSykefravaer = utenForesporsel,
                    newestHendelseIsFerdigstiltPlan = false,
                    expected = ForesporselOmPlanState.KanBeOmPlan,
                ),
            ).forEach { case ->
                it(case.description) {
                    ForesporselOmPlanState.evaluate(
                        gjeldendeSykefravaer = case.gjeldendeSykefravaer,
                        newestHendelseIsFerdigstiltPlan = case.newestHendelseIsFerdigstiltPlan,
                    ) shouldBe case.expected
                }
            }
        }
    })
