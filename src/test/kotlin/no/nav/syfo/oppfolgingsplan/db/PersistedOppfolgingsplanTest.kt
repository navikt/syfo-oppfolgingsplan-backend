package no.nav.syfo.oppfolgingsplan.db

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import no.nav.syfo.defaultFormSnapshot
import no.nav.syfo.defaultPersistedOppfolgingsplan
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedForesporselOmPlan
import no.nav.syfo.oppfolgingsplan.db.domain.toSykmeldtOppfolgingsplanOverviewResponse
import no.nav.syfo.oppfolgingsplan.domain.GjeldendeSykefravaer
import no.nav.syfo.oppfolgingsplan.domain.OrganizationDetails
import no.nav.syfo.oppfolgingsplan.dto.FerdigstiltPlanHendelse
import no.nav.syfo.oppfolgingsplan.dto.ForesporselOmPlanStatus
import no.nav.syfo.oppfolgingsplan.dto.MeldtAv
import no.nav.syfo.oppfolgingsplan.dto.MeldtAvRolle
import no.nav.syfo.oppfolgingsplan.dto.PlanIkkeNodvendigHendelse
import no.nav.syfo.oppfolgingsplan.dto.UnntaksvurderingMetadata
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.CheckboxGroupFieldOption
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.CheckboxGroupFieldSnapshot
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.DateFieldSnapshot
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.FormSnapshot
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.RadioGroupFieldOption
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.RadioGroupFieldSnapshot
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.Section
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.SingleCheckboxFieldSnapshot
import no.nav.syfo.oppfolgingsplan.dto.formsnapshot.TextFieldSnapshot
import no.nav.syfo.pdfgen.toOppfolgingsplanPdfV1
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class PersistedOppfolgingsplanTest :
    DescribeSpec({
        describe("PersistedOppfolgingsplan -> toOppfolgingsplanPdfV1") {
            it("should map all fields and sections including radio group and duplicate text fields") {
                val createdAt = Instant.parse("2024-06-01T22:30:00Z") // converts to 2024-06-02 Europe/Oslo (CEST +02)
                val evalueringsdato = LocalDate.parse("2024-08-15")

                val formSnapshot = defaultFormSnapshot().copy(
                    sections = defaultFormSnapshot().sections.map { section ->
                        section.copy(
                            fields = section.fields.map { field ->
                                if (field is DateFieldSnapshot && field.fieldId == "evalueringsDato") {
                                    field.copy(value = evalueringsdato)
                                } else {
                                    field
                                }
                            },
                        )
                    },
                )

                val plan = defaultPersistedOppfolgingsplan().copy(
                    createdAt = createdAt,
                    evalueringsdato = evalueringsdato,
                    content = formSnapshot,
                )

                val pdf = plan.toOppfolgingsplanPdfV1()

                // Top level mapping
                pdf.version shouldBe "1.0"
                pdf.oppfolgingsplan.createdDate shouldBe "02.06.2024"
                pdf.oppfolgingsplan.evaluationDate shouldBe "15.08.2024"
                pdf.oppfolgingsplan.sykmeldtName shouldBe plan.sykmeldtFullName
                pdf.oppfolgingsplan.sykmeldtFnr shouldBe plan.sykmeldtFnr
                pdf.oppfolgingsplan.organisasjonsnavn shouldBe plan.organisasjonsnavn
                pdf.oppfolgingsplan.organisasjonsnummer shouldBe plan.organisasjonsnummer
                pdf.oppfolgingsplan.stillingstittel shouldBe plan.stillingstittel
                pdf.oppfolgingsplan.stillingsprosent shouldBe plan.stillingsprosent?.toPlainString()
                pdf.oppfolgingsplan.narmesteLederName shouldBe plan.narmesteLederFullName

                // Sections
                val sections = pdf.oppfolgingsplan.sections
                sections.shouldHaveSize(2)
                sections[0].id shouldBe "arbeidsoppgaver"
                sections[0].title shouldBe "Arbeidsoppgaver"

                // Two text field snapshots are both mapped
                sections[0].inputFields.shouldHaveSize(2)
                sections[0].inputFields[0].id shouldBe "vanligArbeidsdag"
                sections[0].inputFields[0].value shouldBe "Jeg skriver litt om min vanlige arbeidsdag her"
                sections[0].inputFields[1].id shouldBe "ordinæreArbeidsoppgaver"
                sections[0].inputFields[1].value shouldBe "Jeg skriver litt om mine ordinære arbeidsoppgaver her"

                sections[1].id shouldBe "tilpasninger"
                sections[1].title shouldBe "Tilpasninger"
                // Radio group snapshot -> single selected option label
                sections[1].inputFields.shouldHaveSize(2)
                sections[1].inputFields[0].id shouldBe "arbeidsgiver"
                sections[1].inputFields[0].value shouldBe "Dette er option 2"
                // DateFieldSnapshot should be formatted as dd.MM.yyyy
                sections[1].inputFields[1].id shouldBe "evalueringsDato"
                sections[1].inputFields[1].title shouldBe "Evalueringsdato"
                sections[1].inputFields[1].value shouldBe "15.08.2024"
            }

            it("should map checkbox field values joined with newline in original order") {
                val formSnapshot = FormSnapshot(
                    formIdentifier = "oppfolgingsplan",
                    formSemanticVersion = "1.0.0",
                    formSnapshotVersion = "2.0.0",
                    sections = listOf(
                        Section(
                            sectionId = "s1",
                            sectionTitle = "Section 1",
                            fields = listOf(
                                CheckboxGroupFieldSnapshot(
                                    fieldId = "cb",
                                    label = "Checkbox field",
                                    description = null,
                                    options = listOf(
                                        CheckboxGroupFieldOption("a", "A", wasSelected = true),
                                        CheckboxGroupFieldOption("b", "B", wasSelected = false),
                                        CheckboxGroupFieldOption("c", "C", wasSelected = true),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
                val plan = defaultPersistedOppfolgingsplan().copy(content = formSnapshot)

                val pdf = plan.toOppfolgingsplanPdfV1()

                val fields = pdf.oppfolgingsplan.sections[0].inputFields
                fields.shouldHaveSize(1)
                fields[0].value shouldBe "A\nC"
            }

            it("should handle empty sections list") {
                val formSnapshot = FormSnapshot(
                    formIdentifier = "oppfolgingsplan",
                    formSemanticVersion = "1.0.0",
                    formSnapshotVersion = "2.0.0",
                    sections = emptyList(),
                )
                val plan = defaultPersistedOppfolgingsplan().copy(content = formSnapshot)

                val pdf = plan.toOppfolgingsplanPdfV1()

                pdf.oppfolgingsplan.sections.shouldHaveSize(0)
            }

            it("should throw when organisasjonsnavn is null") {
                val plan = defaultPersistedOppfolgingsplan().copy(organisasjonsnavn = null)
                val ex = shouldThrow<RuntimeException> { plan.toOppfolgingsplanPdfV1() }
                ex.message shouldBe "Organisasjonsnavn is null"
            }

            it("should throw when narmesteLederFullName is null") {
                val plan = defaultPersistedOppfolgingsplan().copy(narmesteLederFullName = null)
                val ex = shouldThrow<RuntimeException> { plan.toOppfolgingsplanPdfV1() }
                ex.message shouldBe "NarmesteLederName is null"
            }

            it("should map SingleCheckboxFieldSnapshot value correctly") {
                val formSnapshot = FormSnapshot(
                    formIdentifier = "oppfolgingsplan",
                    formSemanticVersion = "1.0.0",
                    formSnapshotVersion = "2.0.0",
                    sections = listOf(
                        Section(
                            sectionId = "singlecb",
                            sectionTitle = "Single Checkbox Section",
                            fields = listOf(
                                SingleCheckboxFieldSnapshot(
                                    fieldId = "singlecb1",
                                    label = "Single Checkbox field",
                                    description = "desc",
                                    value = true,
                                ),
                            ),
                        ),
                    ),
                )
                val plan = defaultPersistedOppfolgingsplan().copy(content = formSnapshot)

                val pdf = plan.toOppfolgingsplanPdfV1()
                val fields = pdf.oppfolgingsplan.sections[0].inputFields
                fields.shouldHaveSize(1)
                fields[0].id shouldBe "singlecb1"
                fields[0].title shouldBe "Single Checkbox field"
                fields[0].description shouldBe "desc"
                fields[0].value shouldBe "Ja"
            }

            it("should format DateFieldSnapshot value as dd.MM.yyyy in PDF") {
                val testDate = LocalDate.of(2025, 11, 25)
                val formSnapshot = FormSnapshot(
                    formIdentifier = "oppfolgingsplan",
                    formSemanticVersion = "1.0.0",
                    formSnapshotVersion = "2.0.0",
                    sections = listOf(
                        Section(
                            sectionId = "dateSection",
                            sectionTitle = "Date Section",
                            fields = listOf(
                                DateFieldSnapshot(
                                    fieldId = "testDate",
                                    label = "Test Date",
                                    description = "A test date",
                                    value = testDate,
                                    wasRequired = true,
                                ),
                            ),
                        ),
                    ),
                )
                val plan = defaultPersistedOppfolgingsplan().copy(content = formSnapshot)

                val pdf = plan.toOppfolgingsplanPdfV1()

                val fields = pdf.oppfolgingsplan.sections[0].inputFields
                fields.shouldHaveSize(1)
                fields[0].id shouldBe "testDate"
                fields[0].title shouldBe "Test Date"
                fields[0].value shouldBe "25.11.2025"
            }

            it("should remove zero width no-break space from content before PDF generation") {
                val formSnapshot = FormSnapshot(
                    formIdentifier = "oppfolgingsplan",
                    formSemanticVersion = "1.0.0",
                    formSnapshotVersion = "2.0.0",
                    sections = listOf(
                        Section(
                            sectionId = "arbeidsoppgaver",
                            sectionTitle = "Arbeidsoppgaver",
                            fields = listOf(
                                TextFieldSnapshot(
                                    fieldId = "vanligArbeidsdag",
                                    label = "Hvordan ser en vanlig arbeidsdag ut?",
                                    description = "Beskriv arbeidsdagen",
                                    value = "Tekst med\uFEFF usynlig tegn",
                                ),
                            ),
                        ),
                    ),
                )
                val plan = defaultPersistedOppfolgingsplan().copy(content = formSnapshot)

                val pdf = plan.toOppfolgingsplanPdfV1()

                val fields = pdf.oppfolgingsplan.sections[0].inputFields
                fields.shouldHaveSize(1)
                fields[0].value shouldBe "Tekst med usynlig tegn"
            }

            it("should sanitize all newly mapped string fields before PDF generation") {
                val dirty = "A\uFEFFB\uFFFEC"
                val formSnapshot = FormSnapshot(
                    formIdentifier = "oppfolgingsplan",
                    formSemanticVersion = "1.0.0",
                    formSnapshotVersion = "2.0.0",
                    sections = listOf(
                        Section(
                            sectionId = "section-1",
                            sectionTitle = "Section $dirty",
                            fields = listOf(
                                TextFieldSnapshot(
                                    fieldId = "text-1",
                                    label = "Label $dirty",
                                    description = "Description $dirty",
                                    value = "Text value $dirty",
                                ),
                                RadioGroupFieldSnapshot(
                                    fieldId = "radio-1",
                                    label = "Radio label $dirty",
                                    description = "Radio description $dirty",
                                    options = listOf(
                                        RadioGroupFieldOption(optionId = "1", optionLabel = "Option 1"),
                                        RadioGroupFieldOption(optionId = "2", optionLabel = "Selected $dirty"),
                                    ),
                                    selectedOptionId = "2",
                                ),
                                CheckboxGroupFieldSnapshot(
                                    fieldId = "checkbox-1",
                                    label = "Checkbox label $dirty",
                                    description = "Checkbox description $dirty",
                                    options = listOf(
                                        CheckboxGroupFieldOption(optionId = "a", optionLabel = "A $dirty", wasSelected = true),
                                        CheckboxGroupFieldOption(optionId = "b", optionLabel = "B $dirty", wasSelected = true),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )

                val plan = defaultPersistedOppfolgingsplan().copy(
                    sykmeldtFullName = "Sykmeldt $dirty",
                    sykmeldtFnr = "Fnr$dirty",
                    organisasjonsnavn = "Org navn $dirty",
                    organisasjonsnummer = "Org nr $dirty",
                    stillingstittel = "Stilling $dirty",
                    narmesteLederFullName = "Leder $dirty",
                    content = formSnapshot,
                )

                val pdf = plan.toOppfolgingsplanPdfV1()
                val cleaned = "ABC"

                pdf.oppfolgingsplan.sykmeldtName shouldBe "Sykmeldt $cleaned"
                pdf.oppfolgingsplan.sykmeldtFnr shouldBe "Fnr$cleaned"
                pdf.oppfolgingsplan.organisasjonsnavn shouldBe "Org navn $cleaned"
                pdf.oppfolgingsplan.organisasjonsnummer shouldBe "Org nr $cleaned"
                pdf.oppfolgingsplan.stillingstittel shouldBe "Stilling $cleaned"
                pdf.oppfolgingsplan.narmesteLederName shouldBe "Leder $cleaned"

                val section = pdf.oppfolgingsplan.sections[0]
                section.title shouldBe "Section $cleaned"
                section.inputFields[0].title shouldBe "Label $cleaned"
                section.inputFields[0].description shouldBe "Description $cleaned"
                section.inputFields[0].value shouldBe "Text value $cleaned"
                section.inputFields[1].title shouldBe "Radio label $cleaned"
                section.inputFields[1].description shouldBe "Radio description $cleaned"
                section.inputFields[1].value shouldBe "Selected $cleaned"
                section.inputFields[2].title shouldBe "Checkbox label $cleaned"
                section.inputFields[2].description shouldBe "Checkbox description $cleaned"
                section.inputFields[2].value shouldBe "A $cleaned\nB $cleaned"
            }
        }

        describe("toSykmeldtOppfolgingsplanOverviewResponse") {
            it("tar med virksomheter med aktiv sykmelding uten hendelser sist, uten navn og uten duplikater") {
                val plan = defaultPersistedOppfolgingsplan().copy(
                    organisasjonsnummer = "org1",
                    organisasjonsnavn = "Virksomhet 1",
                )

                val result = listOf(plan).toSykmeldtOppfolgingsplanOverviewResponse(
                    unntaksvurderinger = emptyList(),
                    virksomhetsnumreMedAktivSykmelding = listOf("123456789", "org1"),
                    gjeldendeSykefravaerByVirksomhet = emptyMap(),
                )

                result.virksomheter.map { it.virksomhet } shouldBe listOf(
                    OrganizationDetails("org1", "Virksomhet 1"),
                    OrganizationDetails("123456789", orgName = null),
                )
                result.virksomheter.last().oppfolgingsplanhendelser.shouldBeEmpty()
                result.virksomhetsnumreMedAktivSykmelding shouldBe listOf("123456789", "org1")
            }

            it("gir hver virksomhet status for forespørsel om plan i det gjeldende sykefraværet") {
                val planAsNewestHendelse = defaultPersistedOppfolgingsplan().copy(
                    organisasjonsnummer = "org1",
                    createdAt = Instant.parse("2024-06-01T10:00:00Z"),
                )
                val planAfterForesporsel = defaultPersistedOppfolgingsplan().copy(
                    organisasjonsnummer = "org5",
                    createdAt = Instant.parse("2024-06-03T10:00:00Z"),
                )
                val unntakWithForesporsel = unntaksvurdering(
                    organisasjonsnummer = "org2",
                    meldtTidspunkt = Instant.parse("2024-06-01T10:00:00Z"),
                )
                val unntakWithoutAktivSykmelding = unntaksvurdering(
                    organisasjonsnummer = "org4",
                    meldtTidspunkt = Instant.parse("2024-06-01T10:00:00Z"),
                )
                val foresporselCreatedAt = Instant.parse("2024-06-02T09:15:00Z")
                val sykefravaerStartedAt = Instant.parse("2024-05-01T00:00:00Z")
                val gjeldendeSykefravaer = mapOf(
                    "org1" to GjeldendeSykefravaer(UUID.randomUUID(), sykefravaerStartedAt, foresporselOmPlan = null),
                    "org2" to UUID.randomUUID().let { ankerId ->
                        GjeldendeSykefravaer(ankerId, sykefravaerStartedAt, foresporselOmPlan(ankerId, foresporselCreatedAt))
                    },
                    "org3" to GjeldendeSykefravaer(UUID.randomUUID(), sykefravaerStartedAt, foresporselOmPlan = null),
                    "org5" to UUID.randomUUID().let { ankerId ->
                        GjeldendeSykefravaer(ankerId, sykefravaerStartedAt, foresporselOmPlan(ankerId, foresporselCreatedAt))
                    },
                    "org6" to UUID.randomUUID().let { ankerId ->
                        GjeldendeSykefravaer(
                            ankerId,
                            sykefravaerStartedAt,
                            foresporselOmPlan(ankerId, foresporselCreatedAt).copy(skjultFra = Instant.parse("2025-01-01T00:00:00Z")),
                        )
                    },
                )

                val result = listOf(planAsNewestHendelse, planAfterForesporsel).toSykmeldtOppfolgingsplanOverviewResponse(
                    unntaksvurderinger = listOf(unntakWithForesporsel, unntakWithoutAktivSykmelding),
                    virksomhetsnumreMedAktivSykmelding = listOf("org1", "org2", "org3", "org5", "org6"),
                    gjeldendeSykefravaerByVirksomhet = gjeldendeSykefravaer,
                )

                result.virksomheter.associate { it.virksomhet.orgNumber to it.foresporselOmPlan } shouldBe mapOf(
                    "org1" to ForesporselOmPlanStatus(kanBeOmPlan = false, opprettetTidspunkt = null),
                    "org2" to ForesporselOmPlanStatus(kanBeOmPlan = false, opprettetTidspunkt = foresporselCreatedAt),
                    "org3" to ForesporselOmPlanStatus(kanBeOmPlan = true, opprettetTidspunkt = null),
                    "org4" to ForesporselOmPlanStatus(kanBeOmPlan = false, opprettetTidspunkt = null),
                    "org5" to ForesporselOmPlanStatus(kanBeOmPlan = false, opprettetTidspunkt = foresporselCreatedAt),
                    "org6" to ForesporselOmPlanStatus(kanBeOmPlan = false, opprettetTidspunkt = null),
                )
            }

            it("grupperer planer per virksomhet og sorterer nyeste hendelse først") {
                val olderPlan = defaultPersistedOppfolgingsplan().copy(
                    uuid = UUID.randomUUID(),
                    organisasjonsnummer = "org1",
                    organisasjonsnavn = "Virksomhet 1",
                    createdAt = Instant.parse("2024-01-01T10:00:00Z"),
                )
                val newerPlan = defaultPersistedOppfolgingsplan().copy(
                    uuid = UUID.randomUUID(),
                    organisasjonsnummer = "org1",
                    organisasjonsnavn = "Virksomhet 1",
                    createdAt = Instant.parse("2024-06-01T10:00:00Z"),
                )

                val result = listOf(olderPlan, newerPlan).toSykmeldtOppfolgingsplanOverviewResponse(
                    unntaksvurderinger = emptyList(),
                    virksomhetsnumreMedAktivSykmelding = emptyList(),
                    gjeldendeSykefravaerByVirksomhet = emptyMap(),
                )

                result.virksomheter shouldHaveSize 1
                result.virksomheter.single().virksomhet shouldBe OrganizationDetails("org1", "Virksomhet 1")
                result.virksomheter.single().oppfolgingsplanhendelser.map { it.id } shouldBe
                    listOf(newerPlan.uuid, olderPlan.uuid)
                result.virksomheter.single().oppfolgingsplanhendelser.forEach {
                    it.shouldBeInstanceOf<FerdigstiltPlanHendelse>()
                }
            }

            it("kombinerer plan og unntak som én sortert hendelsesstrøm") {
                val olderUnntak = unntaksvurdering(
                    organisasjonsnummer = "org1",
                    meldtTidspunkt = Instant.parse("2024-01-01T10:00:00Z"),
                )
                val plan = defaultPersistedOppfolgingsplan().copy(
                    uuid = UUID.randomUUID(),
                    organisasjonsnummer = "org1",
                    createdAt = Instant.parse("2024-03-01T10:00:00Z"),
                )
                val newerUnntak = unntaksvurdering(
                    organisasjonsnummer = "org1",
                    meldtTidspunkt = Instant.parse("2024-06-01T10:00:00Z"),
                )

                val result = listOf(plan)
                    .toSykmeldtOppfolgingsplanOverviewResponse(
                        unntaksvurderinger = listOf(olderUnntak, newerUnntak),
                        virksomhetsnumreMedAktivSykmelding = emptyList(),
                        gjeldendeSykefravaerByVirksomhet = emptyMap(),
                    )

                val hendelser = result.virksomheter.single().oppfolgingsplanhendelser
                hendelser.map { it.id } shouldBe listOf(newerUnntak.id, plan.uuid, olderUnntak.id)
                hendelser[0].shouldBeInstanceOf<PlanIkkeNodvendigHendelse>()
                hendelser[1].shouldBeInstanceOf<FerdigstiltPlanHendelse>()
                hendelser[2].shouldBeInstanceOf<PlanIkkeNodvendigHendelse>()
            }

            it("sorterer virksomheter etter nyeste hendelse og bruker virksomhetens nyeste navnesnapshot") {
                val olderPlan = defaultPersistedOppfolgingsplan().copy(
                    uuid = UUID.randomUUID(),
                    organisasjonsnummer = "org1",
                    organisasjonsnavn = "Gammelt navn",
                    createdAt = Instant.parse("2024-01-01T10:00:00Z"),
                )
                val middleUnntak = unntaksvurdering(
                    organisasjonsnummer = "org2",
                    meldtTidspunkt = Instant.parse("2024-03-01T10:00:00Z"),
                )
                val newestUnntak = unntaksvurdering(
                    organisasjonsnummer = "org1",
                    meldtTidspunkt = Instant.parse("2024-05-01T10:00:00Z"),
                    organisasjonsnavn = "Nytt navn",
                )

                val result = listOf(olderPlan).toSykmeldtOppfolgingsplanOverviewResponse(
                    unntaksvurderinger = listOf(middleUnntak, newestUnntak),
                    virksomhetsnumreMedAktivSykmelding = emptyList(),
                    gjeldendeSykefravaerByVirksomhet = emptyMap(),
                )

                result.virksomheter.map { it.virksomhet.orgNumber } shouldBe listOf("org1", "org2")
                result.virksomheter.first().virksomhet.orgName shouldBe "Nytt navn"
            }
        }
    })

private fun unntaksvurdering(
    organisasjonsnummer: String,
    meldtTidspunkt: Instant,
    organisasjonsnavn: String? = null,
): UnntaksvurderingMetadata = UnntaksvurderingMetadata(
    id = UUID.randomUUID(),
    meldtTidspunkt = meldtTidspunkt,
    meldtAv = MeldtAv(
        navn = "Nærmeste leder",
        rolle = MeldtAvRolle.ARBEIDSGIVER,
    ),
    organization = OrganizationDetails(
        orgNumber = organisasjonsnummer,
        orgName = organisasjonsnavn,
    ),
)

private fun foresporselOmPlan(
    sykmeldingsperiodeId: UUID,
    createdAt: Instant,
): PersistedForesporselOmPlan = PersistedForesporselOmPlan(
    uuid = UUID.randomUUID(),
    sykmeldtFnr = "00000000000",
    organisasjonsnummer = "org2",
    sykmeldingsperiodeId = sykmeldingsperiodeId,
    createdAt = createdAt,
    skjultFra = null,
)
