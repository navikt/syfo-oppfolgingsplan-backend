package no.nav.syfo.oppfolgingsplan.api.v1.sykmeldt

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.node.BooleanNode
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.InternalServerError
import io.ktor.http.contentType
import io.ktor.serialization.jackson.jackson
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import no.nav.syfo.TestDB
import no.nav.syfo.aareg.AaregService
import no.nav.syfo.application.Environment
import no.nav.syfo.application.LocalEnvironment
import no.nav.syfo.application.valkey.ValkeyCache
import no.nav.syfo.defaultMocks
import no.nav.syfo.defaultPersistedOppfolgingsplan
import no.nav.syfo.defaultPersistedOppfolgingsplanUtkast
import no.nav.syfo.defaultSykmeldt
import no.nav.syfo.dinesykmeldte.DineSykmeldteService
import no.nav.syfo.dinesykmeldte.client.DineSykmeldteHttpClient
import no.nav.syfo.dokarkiv.DokarkivService
import no.nav.syfo.generatedPdfStandin
import no.nav.syfo.isdialogmelding.IsDialogmeldingService
import no.nav.syfo.isdialogmelding.client.IsDialogmeldingClient
import no.nav.syfo.istilgangskontroll.IsTilgangskontrollService
import no.nav.syfo.istilgangskontroll.client.IIsTilgangskontrollClient
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.narmesteleder.client.Narmesteleder
import no.nav.syfo.oppfolgingsplan.api.v1.COUNT_FORESPORSEL_OM_PLAN_CREATED
import no.nav.syfo.oppfolgingsplan.api.v1.registerApiV1
import no.nav.syfo.oppfolgingsplan.db.OppfolgingsplanFinalizationRepository
import no.nav.syfo.oppfolgingsplan.db.persistUnntaksvurdering
import no.nav.syfo.oppfolgingsplan.db.softDeleteExpiredUnntaksvurderinger
import no.nav.syfo.oppfolgingsplan.dto.FerdigstiltPlanHendelse
import no.nav.syfo.oppfolgingsplan.dto.ForesporselOmPlanRequest
import no.nav.syfo.oppfolgingsplan.dto.OppfolgingsplanResponse
import no.nav.syfo.oppfolgingsplan.dto.PlanIkkeNodvendigHendelse
import no.nav.syfo.oppfolgingsplan.dto.SykmeldtOppfolgingsplanOverviewResponse
import no.nav.syfo.oppfolgingsplan.outbox.OppfolgingsplanOutboxMessageType
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.oppfolgingsplan.service.OppfolgingsplanService
import no.nav.syfo.oppfolgingsplan.service.UnntaksvurderingService
import no.nav.syfo.pdfgen.PdfGenService
import no.nav.syfo.pdl.PdlService
import no.nav.syfo.persistOppfolgingsplan
import no.nav.syfo.persistOppfolgingsplanUtkast
import no.nav.syfo.plugins.installContentNegotiation
import no.nav.syfo.plugins.installStatusPages
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.db.domain.SykmeldingsperiodeToStore
import no.nav.syfo.texas.client.TexasHttpClient
import no.nav.syfo.texas.client.TexasIntrospectionResponse
import no.nav.syfo.util.configuredJacksonMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private val ZONE_OSLO: ZoneId = ZoneId.of("Europe/Oslo")

class OppfolgingsplanApiV1Test :
    DescribeSpec({

        val texasClientMock = mockk<TexasHttpClient>()
        val dineSykmeldteHttpClientMock = mockk<DineSykmeldteHttpClient>()
        val valkeyCacheMock = mockk<ValkeyCache>(relaxUnitFun = true)
        val testDb = TestDB.database
        val narmestelederId = UUID.randomUUID().toString()
        val pdfGenService = mockk<PdfGenService>()
        val isDialogmeldingClientMock = mockk<IsDialogmeldingClient>()
        val dokarkivServiceMock = mockk<DokarkivService>()
        val isTilgangskontrollClientMock = mockk<IIsTilgangskontrollClient>()
        val isTilgangskontrollServiceMock = IsTilgangskontrollService(isTilgangskontrollClientMock)
        val pdlServiceMock = mockk<PdlService>(relaxed = true)
        val unntaksvurderingService = UnntaksvurderingService(testDb, pdlServiceMock)
        val environment: Environment = LocalEnvironment()
        val aaregServiceMock = mockk<AaregService>(relaxed = true)
        val narmestelederClientMock = mockk<INarmestelederClient>()

        beforeTest {
            clearAllMocks(currentThreadOnly = true)
            TestDB.clearAllData()
            every { valkeyCacheMock.getSykmeldt(any(), any()) } returns null
            coEvery { narmestelederClientMock.findActiveNarmesteleder(any(), any()) } returns Narmesteleder(
                id = UUID.fromString("9e629cad-a60c-464c-98ef-f30dd33f2da6"),
                nationalIdentificationNumber = "10987654321",
                emailAddresses = emptyList(),
            )
        }

        fun withTestApplication(
            fn: suspend ApplicationTestBuilder.() -> Unit,
        ) {
            testApplication {
                this.client = createClient {
                    install(ContentNegotiation) {
                        jackson {
                            registerKotlinModule()
                            registerModule(JavaTimeModule())
                            configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
                            configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                        }
                    }
                }
                application {
                    installContentNegotiation()
                    installStatusPages()
                    routing {
                        registerApiV1(
                            DineSykmeldteService(dineSykmeldteHttpClientMock, valkeyCacheMock),
                            texasClientMock,
                            oppfolgingsplanService = OppfolgingsplanService(
                                database = testDb,
                                pdlService = pdlServiceMock,
                                aaregService = aaregServiceMock,
                                unntaksvurderingService = unntaksvurderingService,
                                oppfolgingsplanFinalizationRepository =
                                OppfolgingsplanFinalizationRepository(testDb),
                            ),
                            unntaksvurderingService = unntaksvurderingService,
                            pdfGenService = pdfGenService,
                            isDialogmeldingService = IsDialogmeldingService(isDialogmeldingClientMock),
                            dokarkivService = dokarkivServiceMock,
                            isTilgangskontrollService = isTilgangskontrollServiceMock,
                            environment = environment,
                            sykmeldingsperiodeRepository = SykmeldingsperiodeRepository(testDb),
                            foresporselOmPlanService = ForesporselOmPlanService(
                                database = testDb,
                                sykmeldingsperiodeRepository = SykmeldingsperiodeRepository(testDb),
                                narmestelederClient = narmestelederClientMock,
                            ),
                        )
                    }
                }
                fn(this)
            }
        }

        fun storeAktivSykmelding(
            sykmeldtFnr: String,
            organisasjonsnummer: String,
        ) {
            val today = LocalDate.now(ZONE_OSLO)
            SykmeldingsperiodeRepository(testDb).storeSykmeldingsperioder(
                listOf(
                    SykmeldingsperiodeToStore(
                        sykmeldtFnr = sykmeldtFnr,
                        organisasjonsnummer = organisasjonsnummer,
                        sykmeldingId = "aktiv-sykmelding-$sykmeldtFnr-$organisasjonsnummer",
                        fom = today.minusDays(7),
                        tom = today.plusDays(7),
                    ),
                ),
            )
        }

        suspend fun ApplicationTestBuilder.getOversikt(): JsonNode {
            val response = client.get {
                url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                bearerAuth("Bearer token")
            }
            response.status shouldBe HttpStatusCode.OK
            return configuredJacksonMapper.readTree(response.bodyAsText())
        }

        suspend fun ApplicationTestBuilder.postForesporselBody(body: Any): HttpResponse = client.post {
            url("/api/v1/sykmeldt/oppfolgingsplaner/foresporsel")
            bearerAuth("Bearer token")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

        suspend fun ApplicationTestBuilder.postForesporsel(organisasjonsnummer: String): HttpResponse = postForesporselBody(ForesporselOmPlanRequest(organisasjonsnummer))

        suspend fun HttpResponse.errorType(): String = configuredJacksonMapper.readTree(bodyAsText()).path("type").asText()

        /** The varsel commands for both channels. */
        fun countVarselCommands(): Int = testDb.connection.use { connection ->
            connection.prepareStatement("SELECT COUNT(*) FROM outbox WHERE message_type IN (?, ?)").use { statement ->
                statement.setString(1, OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER.value)
                statement.setString(2, OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE.value)
                statement.executeQuery().use { resultSet ->
                    resultSet.next()
                    resultSet.getInt(1)
                }
            }
        }

        fun storeHiddenForesporsel(
            sykmeldtFnr: String,
            organisasjonsnummer: String,
            sykmeldingsperiodeId: UUID,
            createdAt: Instant,
        ) = testDb.connection.use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO foresporsel_om_plan (sykmeldt_fnr, organisasjonsnummer, sykmeldingsperiode_id, created_at, skjult_fra)
                VALUES (?, ?, ?, ?, NOW())
                """.trimIndent(),
            ).use { statement ->
                statement.setString(1, sykmeldtFnr)
                statement.setString(2, organisasjonsnummer)
                statement.setObject(3, sykmeldingsperiodeId)
                statement.setTimestamp(4, Timestamp.from(createdAt))
                statement.executeUpdate()
            }
            connection.commit()
        }

        describe("Oppfolgingsplan API") {
            describe("Oversikt") {
                it("GET /oppfolgingsplaner/oversikt should respond with Unauthorized when no authentication is provided") {
                    withTestApplication {
                        // Act
                        val response = client.get("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")

                        // Assert
                        response.status shouldBe HttpStatusCode.Unauthorized
                    }
                }
                it("GET /oppfolgingsplaner/oversikt should respond with Unauthorized when no bearer token is provided") {
                    withTestApplication {
                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.Unauthorized
                    }
                }
                it("GET /oppfolgingsplaner/oversikt should respond with Forbidden when client is not allowed") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"
                        // Mock with WRONG client (syfomodiaperson trying to access sykmeldt route)
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfomodiapersonClientId,
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("Bearer token")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.Forbidden
                    }
                }
                it("GET /oppfolgingsplaner/oversikt should respond with OK when texas client gives active response") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("Bearer token")
                        }
                        // Assert
                        response.status shouldBe HttpStatusCode.OK
                    }
                }
                it("GET /oppfolgingsplaner/oversikt should respond with Forbidden when texas acr claim is not Level4") {
                    withTestApplication {
                        // Arrange
                        texasClientMock.defaultMocks(acr = "Level3", clientId = environment.syfoOppfolgingsplanFrontendClientId)

                        // Act
                        val response = client.get {
                            url("api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("Bearer token")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.Forbidden
                    }
                }
                it("GET /oppfolgingsplaner/oversikt should respond with Unauthorized when texas client gives inactive response") {
                    withTestApplication {
                        // Arrange
                        coEvery {
                            texasClientMock.introspectToken(any(), any())
                        } returns TexasIntrospectionResponse(
                            active = false,
                            sub = "user",
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("Bearer token")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.Unauthorized
                    }
                }
                it("GET /oppfolgingsplaner/oversikt should respond with OK and return overview") {
                    val sykmeldtFnr = "12345678901"
                    val narmestelederFnr = "10987654321"
                    withTestApplication {
                        // Arrange
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )

                        val firstPlanUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(
                                    narmesteLederId = narmestelederId,
                                    evalueringsdato = LocalDate.now().minus(45, ChronoUnit.DAYS),
                                    createdAt = Instant.parse("2025-01-01T10:00:00Z"),
                                ),
                        )
                        val latestPlanUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(
                                    narmesteLederId = narmestelederId,
                                    createdAt = Instant.parse("2025-02-01T10:00:00Z"),
                                ),
                        )
                        testDb.persistOppfolgingsplanUtkast(
                            defaultPersistedOppfolgingsplanUtkast()
                                .copy(
                                    narmesteLederId = narmestelederId,
                                    narmesteLederFnr = narmestelederFnr,
                                    sykmeldtFnr = sykmeldtFnr,
                                ),
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("Bearer token")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.OK
                        val overview = response.body<SykmeldtOppfolgingsplanOverviewResponse>()
                        overview.virksomheter.size shouldBe 1
                        val virksomhet = overview.virksomheter.single()
                        virksomhet.virksomhet.orgNumber shouldBe defaultPersistedOppfolgingsplan().organisasjonsnummer
                        virksomhet.oppfolgingsplanhendelser.map { it.id } shouldBe listOf(latestPlanUUID, firstPlanUUID)
                        virksomhet.oppfolgingsplanhendelser.all { it is FerdigstiltPlanHendelse } shouldBe true
                    }
                }

                it("GET /oppfolgingsplaner/oversikt should return all visible unntaksvurderinger and ignore private drafts") {
                    val sykmeldtFnr = "12345678901"
                    val oldestSykmeldt = defaultSykmeldt().copy(
                        fnr = sykmeldtFnr,
                        orgnummer = "111111111",
                    )
                    val hiddenSykmeldt = defaultSykmeldt().copy(
                        fnr = sykmeldtFnr,
                        orgnummer = "222222222",
                    )
                    val newestSykmeldt = defaultSykmeldt().copy(
                        fnr = sykmeldtFnr,
                        orgnummer = "333333333",
                    )
                    val sykmeldingsperiodeRepository = SykmeldingsperiodeRepository(testDb)

                    withTestApplication {
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )

                        val oldestId = testDb.persistUnntaksvurdering(
                            "10987654321",
                            oldestSykmeldt,
                            "Eldste arbeidsgiver",
                        )
                        testDb.persistUnntaksvurdering(
                            "10987654322",
                            hiddenSykmeldt,
                            "Skjult arbeidsgiver",
                        )
                        val previousNewestOrganizationId = testDb.persistUnntaksvurdering(
                            "10987654323",
                            newestSykmeldt,
                            "Tidligere vurdering fra samme arbeidsgiver",
                        )
                        val newestId = testDb.persistUnntaksvurdering(
                            "10987654323",
                            newestSykmeldt,
                            "Nyeste arbeidsgiver",
                        )
                        testDb.persistOppfolgingsplanUtkast(
                            defaultPersistedOppfolgingsplanUtkast().copy(
                                sykmeldtFnr = sykmeldtFnr,
                                organisasjonsnummer = newestSykmeldt.orgnummer,
                            ),
                        )
                        sykmeldingsperiodeRepository.storeSykmeldingsperioder(
                            listOf(
                                SykmeldingsperiodeToStore(
                                    sykmeldtFnr = sykmeldtFnr,
                                    organisasjonsnummer = hiddenSykmeldt.orgnummer,
                                    sykmeldingId = "expired-sykmelding",
                                    fom = LocalDate.now().minusMonths(8),
                                    tom = LocalDate.now().minusMonths(7),
                                ),
                            ),
                        )
                        testDb.softDeleteExpiredUnntaksvurderinger()

                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("******")
                        }

                        response.status shouldBe HttpStatusCode.OK
                        val overview = response.body<SykmeldtOppfolgingsplanOverviewResponse>()
                        overview.virksomheter.map { it.virksomhet.orgNumber }.toSet() shouldBe setOf(
                            newestSykmeldt.orgnummer,
                            oldestSykmeldt.orgnummer,
                        )
                        overview.virksomheter.map { it.virksomhet.orgName }.toSet() shouldBe setOf("Test AS")

                        val newestOrganizationEvents = overview.virksomheter
                            .single { it.virksomhet.orgNumber == newestSykmeldt.orgnummer }
                            .oppfolgingsplanhendelser
                        newestOrganizationEvents.map { it.id } shouldBe listOf(newestId, previousNewestOrganizationId)
                        newestOrganizationEvents.map { (it as PlanIkkeNodvendigHendelse).meldtAv.navn } shouldBe listOf(
                            "Nyeste arbeidsgiver",
                            "Tidligere vurdering fra samme arbeidsgiver",
                        )

                        val oldestOrganizationEvents = overview.virksomheter
                            .single { it.virksomhet.orgNumber == oldestSykmeldt.orgnummer }
                            .oppfolgingsplanhendelser
                        oldestOrganizationEvents.map { it.id } shouldBe listOf(oldestId)
                        (oldestOrganizationEvents.single() as PlanIkkeNodvendigHendelse).meldtAv.navn shouldBe
                            "Eldste arbeidsgiver"
                    }
                }

                it("GET /oppfolgingsplaner/oversikt should return empty lists when only hidden plans exist") {
                    val sykmeldtFnr = "12345678901"
                    withTestApplication {
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )

                        testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan().copy(
                                narmesteLederId = narmestelederId,
                                skjultFra = Instant.now(),
                            ),
                        )

                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/oversikt")
                            bearerAuth("Bearer token")
                        }

                        response.status shouldBe HttpStatusCode.OK
                        val overview = response.body<SykmeldtOppfolgingsplanOverviewResponse>()
                        overview.virksomheter shouldBe emptyList()
                    }
                }
                it("GET /oppfolgingsplaner/oversikt includes a virksomhet with an active sykmelding but no hendelser") {
                    val sykmeldtFnr = "12345678901"
                    val activeOrganization = "987654321"
                    withTestApplication {
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )
                        storeAktivSykmelding(sykmeldtFnr, activeOrganization)

                        val oversikt = getOversikt()

                        val virksomhet = oversikt["virksomheter"].single()
                        virksomhet.path("virksomhet").path("orgNumber").asText() shouldBe activeOrganization
                        virksomhet.path("virksomhet").path("orgName").isNull shouldBe true
                        virksomhet.path("oppfolgingsplanhendelser").size() shouldBe 0
                        virksomhet.path("foresporselOmPlan").path("kanBeOmPlan") shouldBe BooleanNode.TRUE
                        virksomhet.path("foresporselOmPlan").path("opprettetTidspunkt").isNull shouldBe true
                        oversikt["virksomhetsnumreMedAktivSykmelding"].map { it.asText() } shouldBe listOf(activeOrganization)
                    }
                }
            }
            describe("Forespørsel om plan") {
                val sykmeldtFnr = "12345678901"
                val organisasjonsnummer = "123456789"

                listOf<Pair<String, suspend () -> Narmesteleder?>>(
                    "finds no narmeste leder" to suspend { null },
                    "fails" to suspend { throw IllegalStateException("Narmesteleder returned an invalid response") },
                    "takes longer than the oversikt waits" to suspend {
                        delay(10.seconds)
                        Narmesteleder(
                            id = UUID.fromString("9e629cad-a60c-464c-98ef-f30dd33f2da6"),
                            nationalIdentificationNumber = "10987654321",
                            emailAddresses = emptyList(),
                        )
                    },
                ).forEach { (lookupOutcome, lookup) ->
                    it("GET /oppfolgingsplaner/oversikt does not let the sykmeldt ask for a plan when the leder lookup $lookupOutcome") {
                        withTestApplication {
                            texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                            storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                            coEvery { narmestelederClientMock.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } coAnswers { lookup() }

                            val foresporsel = getOversikt()["virksomheter"].single().path("foresporselOmPlan")

                            foresporsel.path("kanBeOmPlan") shouldBe BooleanNode.FALSE
                            foresporsel.path("opprettetTidspunkt").isNull shouldBe true
                        }
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 204, counts only a new forespørsel, and the oversikt shows when the sykmeldt asked, with a time zone") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        val createdBefore = COUNT_FORESPORSEL_OM_PLAN_CREATED.count()

                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent
                        COUNT_FORESPORSEL_OM_PLAN_CREATED.count() shouldBe createdBefore + 1
                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent
                        COUNT_FORESPORSEL_OM_PLAN_CREATED.count() shouldBe createdBefore + 1

                        val foresporsel = getOversikt()["virksomheter"].single().path("foresporselOmPlan")
                        foresporsel.path("kanBeOmPlan") shouldBe BooleanNode.FALSE
                        foresporsel.path("opprettetTidspunkt").asText() shouldMatch
                            Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z""")
                    }
                }

                it("an unntak reported after the forespørsel lets the sykmeldt ask again once, but an earlier unntak does not") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        val sykmeldt = defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer)
                        testDb.persistUnntaksvurdering("10987654321", sykmeldt, "Unntak før forespørselen")
                        val createdBefore = COUNT_FORESPORSEL_OM_PLAN_CREATED.count()

                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent
                        getOversikt()["virksomheter"].single().path("foresporselOmPlan").path("kanBeOmPlan") shouldBe BooleanNode.FALSE

                        testDb.persistUnntaksvurdering("10987654321", sykmeldt, "Nytt unntak etter forespørselen")
                        val etterNyttUnntak = getOversikt()["virksomheter"].single().path("foresporselOmPlan")
                        etterNyttUnntak.path("kanBeOmPlan") shouldBe BooleanNode.TRUE
                        etterNyttUnntak.path("opprettetTidspunkt").isNull shouldBe true

                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent
                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent

                        COUNT_FORESPORSEL_OM_PLAN_CREATED.count() shouldBe createdBefore + 2
                        countVarselCommands() shouldBe 4
                        getOversikt()["virksomheter"].single().path("foresporselOmPlan").path("kanBeOmPlan") shouldBe BooleanNode.FALSE
                    }
                }

                it("a hidden forespørsel still counts when late sykmeldinger rejoin its sykefravær, so the oversikt offers no button and POST sends no varsel") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        val today = LocalDate.now(ZONE_OSLO)
                        val sykmeldingsperiodeRepository = SykmeldingsperiodeRepository(testDb)
                        val tidligereSykmelding = SykmeldingsperiodeToStore(
                            sykmeldtFnr = sykmeldtFnr,
                            organisasjonsnummer = organisasjonsnummer,
                            sykmeldingId = "tidligere-sykmelding",
                            fom = today.minusMonths(9),
                            tom = today.minusMonths(7),
                        )
                        sykmeldingsperiodeRepository.storeSykmeldingsperioder(listOf(tidligereSykmelding))
                        storeHiddenForesporsel(
                            sykmeldtFnr = sykmeldtFnr,
                            organisasjonsnummer = organisasjonsnummer,
                            sykmeldingsperiodeId = sykmeldingsperiodeRepository.findBySykmeldingId("tidligere-sykmelding").single().id,
                            createdAt = today.minusMonths(8).atStartOfDay(ZONE_OSLO).toInstant(),
                        )
                        sykmeldingsperiodeRepository.storeSykmeldingsperioder(
                            listOf(
                                tidligereSykmelding.copy(
                                    sykmeldingId = "sen-sykmelding",
                                    fom = tidligereSykmelding.tom.plusDays(1),
                                    tom = today.plusDays(7),
                                ),
                            ),
                        )

                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent

                        val foresporsel = getOversikt()["virksomheter"].single().path("foresporselOmPlan")
                        foresporsel.path("kanBeOmPlan") shouldBe BooleanNode.FALSE
                        foresporsel.path("opprettetTidspunkt").isNull shouldBe true
                        countVarselCommands() shouldBe 0
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 403 and creates no varsel without an active sykmelding at the virksomhet") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding("10987654321", organisasjonsnummer)

                        val response = postForesporsel(organisasjonsnummer)

                        response.status shouldBe HttpStatusCode.Forbidden
                        val error = configuredJacksonMapper.readTree(response.bodyAsText())
                        error.path("type").asText() shouldBe "AUTHORIZATION_ERROR"
                        error.path("status") shouldBe configuredJacksonMapper.readTree("""{"value":403,"description":"Forbidden"}""")
                        countVarselCommands() shouldBe 0
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 409 and creates no varsel when the newest hendelse is a ferdigstilt plan") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        testDb.persistUnntaksvurdering(
                            "10987654321",
                            defaultSykmeldt().copy(fnr = sykmeldtFnr, orgnummer = organisasjonsnummer),
                            "Eldre unntak",
                        )
                        testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan().copy(
                                sykmeldtFnr = sykmeldtFnr,
                                organisasjonsnummer = organisasjonsnummer,
                                createdAt = Instant.now().plusSeconds(60),
                            ),
                        )

                        val response = postForesporsel(organisasjonsnummer)

                        response.status shouldBe HttpStatusCode.Conflict
                        countVarselCommands() shouldBe 0
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 409 and creates no varsel when a plan is finalized during the leder lookup") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        coEvery { narmestelederClientMock.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } coAnswers {
                            testDb.persistOppfolgingsplan(
                                defaultPersistedOppfolgingsplan().copy(
                                    sykmeldtFnr = sykmeldtFnr,
                                    organisasjonsnummer = organisasjonsnummer,
                                ),
                            )
                            Narmesteleder(
                                id = UUID.fromString("9e629cad-a60c-464c-98ef-f30dd33f2da6"),
                                nationalIdentificationNumber = "10987654321",
                                emailAddresses = emptyList(),
                            )
                        }

                        val response = postForesporsel(organisasjonsnummer)

                        response.status shouldBe HttpStatusCode.Conflict
                        countVarselCommands() shouldBe 0
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 403 and creates no varsel when the sykmelding is annulled during the leder lookup") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        coEvery { narmestelederClientMock.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } coAnswers {
                            SykmeldingsperiodeRepository(testDb).invalidateSykmelding("aktiv-sykmelding-$sykmeldtFnr-$organisasjonsnummer")
                            Narmesteleder(
                                id = UUID.fromString("9e629cad-a60c-464c-98ef-f30dd33f2da6"),
                                nationalIdentificationNumber = "10987654321",
                                emailAddresses = emptyList(),
                            )
                        }

                        val response = postForesporsel(organisasjonsnummer)

                        response.status shouldBe HttpStatusCode.Forbidden
                        countVarselCommands() shouldBe 0
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 404 NARMESTE_LEDER_NOT_FOUND and stores nothing without a narmeste leder, also when a plan exists") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan().copy(sykmeldtFnr = sykmeldtFnr, organisasjonsnummer = organisasjonsnummer),
                        )
                        coEvery { narmestelederClientMock.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } returns null

                        val response = postForesporsel(organisasjonsnummer)

                        response.status shouldBe HttpStatusCode.NotFound
                        response.errorType() shouldBe "NARMESTE_LEDER_NOT_FOUND"
                        getOversikt()["virksomheter"].single().path("foresporselOmPlan").path("opprettetTidspunkt").isNull shouldBe true
                        countVarselCommands() shouldBe 0
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 404 NARMESTE_LEDER_NOT_FOUND to a repeat after the leder is gone, without a new varsel") {
                    withTestApplication {
                        texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)
                        storeAktivSykmelding(sykmeldtFnr, organisasjonsnummer)
                        postForesporsel(organisasjonsnummer).status shouldBe HttpStatusCode.NoContent
                        coEvery { narmestelederClientMock.findActiveNarmesteleder(sykmeldtFnr, organisasjonsnummer) } returns null

                        val response = postForesporsel(organisasjonsnummer)

                        response.status shouldBe HttpStatusCode.NotFound
                        response.errorType() shouldBe "NARMESTE_LEDER_NOT_FOUND"
                        countVarselCommands() shouldBe 2
                    }
                }

                listOf(
                    Triple("the organisasjonsnummer is not nine digits", ForesporselOmPlanRequest("12345678a"), "Invalid organisasjonsnummer"),
                    Triple(
                        "the body has no organisasjonsnummer",
                        emptyMap<String, String>(),
                        "Invalid request body. Missing required field: organisasjonsnummer",
                    ),
                ).forEach { (problem, body, message) ->
                    it("POST /oppfolgingsplaner/foresporsel responds 400 when $problem") {
                        withTestApplication {
                            texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                            val response = postForesporselBody(body)

                            response.status shouldBe HttpStatusCode.BadRequest
                            val error = configuredJacksonMapper.readTree(response.bodyAsText())
                            error.path("type").asText() shouldBe "BAD_REQUEST"
                            error.path("message").asText() shouldBe message
                        }
                    }
                }

                it("POST /oppfolgingsplaner/foresporsel responds 401 without a token") {
                    withTestApplication {
                        val response = client.post {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/foresporsel")
                            contentType(ContentType.Application.Json)
                            setBody(ForesporselOmPlanRequest(organisasjonsnummer))
                        }

                        response.status shouldBe HttpStatusCode.Unauthorized
                    }
                }
            }
            it("GET /oppfolgingsplaner/{uuid} should respond with NotFound if oppfolgingsplan does not exist") {
                withTestApplication {
                    // Arrange
                    val sykmeldtFnr = "12345678901"
                    texasClientMock.defaultMocks(pid = sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                    // Act
                    val response = client.get {
                        url("/api/v1/sykmeldt/oppfolgingsplaner/00000000-0000-0000-0000-000000000000")
                        bearerAuth("Bearer token")
                    }

                    // Assert
                    response.status shouldBe HttpStatusCode.NotFound
                }
            }
            describe("By uuid") {
                it("GET /oppfolgingsplaner/{uuid} should respond with OK and return oppfolgingsplan when found and authorized") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"
                        texasClientMock.defaultMocks(sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                        val existingUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(narmesteLederId = narmestelederId),
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/$existingUUID")
                            bearerAuth("Bearer token")
                        }
                        // Assert
                        response.status shouldBe HttpStatusCode.OK
                        response.body<OppfolgingsplanResponse>()
                    }
                }

                it("GET /oppfolgingsplaner/{uuid} should respond with Not found when found and plan does not belong to logged in user") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"

                        texasClientMock.defaultMocks(sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                        val existingUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(narmesteLederId = narmestelederId, sykmeldtFnr = "12345678902"),
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/$existingUUID")
                            bearerAuth("Bearer token")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.NotFound
                    }
                }

                it("GET /oppfolgingsplaner/{uuid} should respond with NotFound when plan is hidden") {
                    withTestApplication {
                        val sykmeldtFnr = "12345678901"
                        texasClientMock.defaultMocks(sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                        val hiddenUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(
                                    narmesteLederId = narmestelederId,
                                    skjultFra = Instant.now(),
                                ),
                        )

                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/$hiddenUUID")
                            bearerAuth("Bearer token")
                        }

                        response.status shouldBe HttpStatusCode.NotFound
                    }
                }
            }
            describe("PDF") {
                it("GET /oppfolgingsplaner/{uuid}/pdf should respond with NotFound if oppfolgingsplan does not exist") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"
                        texasClientMock.defaultMocks(
                            pid = sykmeldtFnr,
                            clientId = environment.syfoOppfolgingsplanFrontendClientId,
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/00000000-0000-0000-0000-000000000000/pdf")
                            bearerAuth("Bearer token")
                        }

                        // Assert
                        response.status shouldBe HttpStatusCode.NotFound
                    }
                }

                it("GET /oppfolgingsplaner/{uuid}/pdf should respond with OK and return a ByteArray when found and authorized") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"

                        texasClientMock.defaultMocks(sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                        coEvery { pdfGenService.generatePdf(any()) } returns generatedPdfStandin

                        val existingUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(narmesteLederId = narmestelederId),
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/$existingUUID/pdf")
                            bearerAuth("Bearer token")
                        }
                        // Assert
                        response.status shouldBe HttpStatusCode.OK
                        response.contentType() shouldBe ContentType.Application.Pdf
                        val pdf = response.body<ByteArray>()
                        pdf.toString(Charsets.UTF_8) shouldBeEqual generatedPdfStandin.toString(Charsets.UTF_8)
                    }
                }

                it("GET /oppfolgingsplaner/{uuid}/pdf should respond with InternalServerError if pdf generation fails") {
                    withTestApplication {
                        // Arrange
                        val sykmeldtFnr = "12345678901"

                        texasClientMock.defaultMocks(sykmeldtFnr, clientId = environment.syfoOppfolgingsplanFrontendClientId)

                        coEvery { pdfGenService.generatePdf(any()) } throws RuntimeException("Forced")

                        val existingUUID = testDb.persistOppfolgingsplan(
                            defaultPersistedOppfolgingsplan()
                                .copy(narmesteLederId = narmestelederId),
                        )

                        // Act
                        val response = client.get {
                            url("/api/v1/sykmeldt/oppfolgingsplaner/$existingUUID/pdf")
                            bearerAuth("Bearer token")
                        }
                        // Assert
                        response.status shouldBe InternalServerError
                    }
                }
            }
        }
    })
