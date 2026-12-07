package no.nav.syfo.oppfolgingsplan.db

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.nav.syfo.TestDB
import no.nav.syfo.defaultSykmeldt
import no.nav.syfo.persistAllowedUnntaksvurdering
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.db.domain.SykmeldingsperiodeToStore
import java.time.LocalDate

class UnntaksvurderingDAOTest :
    DescribeSpec({
        val testDb = TestDB.database
        val sykmeldingsperiodeRepository = SykmeldingsperiodeRepository(testDb)
        val sykmeldt = defaultSykmeldt()
        val narmesteLederFnr = "10987654321"

        beforeTest {
            TestDB.clearAllData()
        }

        describe("persistUnntaksvurdering and findAllUnntaksvurderingerBy") {
            it("persists and reads back an unntaksvurdering") {
                val uuid = testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, "Maren Hegna")

                val result = testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer)

                result.size shouldBe 1
                result.first().uuid shouldBe uuid
                result.first().sykmeldtFnr shouldBe sykmeldt.fnr
                result.first().organisasjonsnummer shouldBe sykmeldt.orgnummer
                result.first().organisasjonsnavn shouldBe "Test AS"
                result.first().narmesteLederFnr shouldBe narmesteLederFnr
                result.first().narmesteLederFullName shouldBe "Maren Hegna"
                result.first().createdAt.shouldNotBeNull()
                result.first().skjultFra shouldBe null
            }

            it("allows null narmesteLederFullName") {
                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)

                testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer)
                    .first()
                    .narmesteLederFullName shouldBe null
            }

            it("allows null organisasjonsnavn when the source has no name") {
                val sykmeldtUtenOrganisasjonsnavn = sykmeldt.copy(sykmeldinger = null)

                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldtUtenOrganisasjonsnavn, null)

                testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer)
                    .first()
                    .organisasjonsnavn shouldBe null
            }

            it("returns newest first") {
                val first = testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)
                val second = testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)

                val result = testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer)

                result.map { it.uuid } shouldBe listOf(second, first)
            }

            it("does not return unntaksvurderinger for other arbeidsforhold") {
                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)

                testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, "annetorgnummer").shouldBeEmpty()
                testDb.findAllUnntaksvurderingerBy("99999999999", sykmeldt.orgnummer).shouldBeEmpty()
            }

            it("returns unntaksvurderinger for all arbeidsforhold for a sykmeldt") {
                val first = testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)
                val second = testDb.persistAllowedUnntaksvurdering(
                    narmesteLederFnr,
                    sykmeldt.copy(orgnummer = "annetorgnummer"),
                    null,
                )
                testDb.persistAllowedUnntaksvurdering(
                    narmesteLederFnr,
                    sykmeldt.copy(fnr = "99999999999"),
                    null,
                )

                testDb.findAllUnntaksvurderingerBySykmeldtFnr(sykmeldt.fnr).map { it.uuid } shouldBe listOf(second, first)
            }
        }

        describe("softDeleteExpiredUnntaksvurderinger") {
            fun storeSykmeldingsperiode(tomMonthsAgo: Long) {
                sykmeldingsperiodeRepository.storeSykmeldingsperioder(
                    listOf(
                        SykmeldingsperiodeToStore(
                            sykmeldtFnr = sykmeldt.fnr,
                            organisasjonsnummer = sykmeldt.orgnummer,
                            sykmeldingId = "sykmelding-1",
                            fom = LocalDate.now().minusMonths(tomMonthsAgo + 1),
                            tom = LocalDate.now().minusMonths(tomMonthsAgo),
                        ),
                    ),
                )
            }

            it("soft-deletes unntaksvurdering when last tom is 7 months ago") {
                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)
                storeSykmeldingsperiode(tomMonthsAgo = 7)

                testDb.softDeleteExpiredUnntaksvurderinger() shouldBe 1

                testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer).shouldBeEmpty()
            }

            it("does not soft-delete unntaksvurdering when last tom is 5 months ago") {
                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)
                storeSykmeldingsperiode(tomMonthsAgo = 5)

                testDb.softDeleteExpiredUnntaksvurderinger() shouldBe 0

                testDb.findAllUnntaksvurderingerBy(sykmeldt.fnr, sykmeldt.orgnummer).size shouldBe 1
            }

            it("does not soft-delete unntaksvurdering without sykmeldingsperiode") {
                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)

                testDb.softDeleteExpiredUnntaksvurderinger() shouldBe 0
            }

            it("does not soft-delete twice") {
                testDb.persistAllowedUnntaksvurdering(narmesteLederFnr, sykmeldt, null)
                storeSykmeldingsperiode(tomMonthsAgo = 7)

                testDb.softDeleteExpiredUnntaksvurderinger() shouldBe 1
                testDb.softDeleteExpiredUnntaksvurderinger() shouldBe 0
            }
        }
    })
