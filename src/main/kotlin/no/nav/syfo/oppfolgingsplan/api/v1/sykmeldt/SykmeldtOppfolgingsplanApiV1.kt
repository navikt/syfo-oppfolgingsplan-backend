package no.nav.syfo.oppfolgingsplan.api.v1.sykmeldt

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import no.nav.syfo.application.exception.ApiErrorException
import no.nav.syfo.oppfolgingsplan.api.v1.COUNT_FORESPORSEL_OM_PLAN_CREATED
import no.nav.syfo.oppfolgingsplan.api.v1.extractAndValidateUUIDParameter
import no.nav.syfo.oppfolgingsplan.db.domain.PersistedOppfolgingsplan
import no.nav.syfo.oppfolgingsplan.db.domain.limitKanBeOmPlanTo
import no.nav.syfo.oppfolgingsplan.db.domain.newestMeldtTidspunktByVirksomhet
import no.nav.syfo.oppfolgingsplan.db.domain.toResponse
import no.nav.syfo.oppfolgingsplan.db.domain.toSykmeldtOppfolgingsplanOverviewResponse
import no.nav.syfo.oppfolgingsplan.db.domain.virksomhetsnumreSomKanBeOmPlan
import no.nav.syfo.oppfolgingsplan.domain.Fodselsnummer
import no.nav.syfo.oppfolgingsplan.dto.ForesporselOmPlanRequest
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.oppfolgingsplan.service.OppfolgingsplanService
import no.nav.syfo.oppfolgingsplan.service.UnntaksvurderingService
import no.nav.syfo.pdfgen.PdfGenService
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.texas.client.TexasHttpClient
import no.nav.syfo.util.logger
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private val ZONE_OSLO: ZoneId = ZoneId.of("Europe/Oslo")
private val ORGANISASJONSNUMMER_PATTERN = Regex("^\\d{9}$")

@Suppress("LongParameterList")
fun Route.registerSykmeldtOppfolgingsplanApiV1(
    texasHttpClient: TexasHttpClient,
    oppfolgingsplanService: OppfolgingsplanService,
    unntaksvurderingService: UnntaksvurderingService,
    foresporselOmPlanService: ForesporselOmPlanService,
    pdfGenService: PdfGenService,
    sykmeldingsperiodeRepository: SykmeldingsperiodeRepository,
) {
    val logger = logger()

    suspend fun tryToGetPersistedOppfolgingsplanByUuid(
        uuid: UUID,
    ): PersistedOppfolgingsplan = oppfolgingsplanService.getPersistedOppfolgingsplanByUuid(uuid)

    fun checkIfOppfolgingsplanBelongsToSykmeldt(
        oppfolgingsplan: PersistedOppfolgingsplan,
        sykmeldtFnr: Fodselsnummer,
    ) {
        if (oppfolgingsplan.sykmeldtFnr != sykmeldtFnr.value) {
            logger.error("Oppfolgingsplan with uuid: ${oppfolgingsplan.uuid} does not belong to logged in user")
            throw ApiErrorException.NotFound("Oppfolgingsplan not found")
        }
    }

    route("/oppfolgingsplaner") {
        install(AddSykmeldtBrukerFnrAttributePlugin) {
            this.texasHttpClient = texasHttpClient
        }

        /**
         * Gir et subsett av felter for alle oppfolgingsplaner for sykmeldt.
         * Tiltenkt for oversiktsvisning.
         */
        get("/oversikt") {
            val brukerFnr = call.attributes[CALL_ATTRIBUTE_SYKMELDT_BRUKER_FODSELSNUMMER]
            val today = LocalDate.now(ZONE_OSLO)
            val oppfolgingsplaner = oppfolgingsplanService.getPersistedOppfolgingsplanListBy(brukerFnr.value)
            val unntaksvurderinger = unntaksvurderingService.getUnntaksvurderingerForSykmeldt(brukerFnr.value)
            val virksomhetsnumreMedAktivSykmelding =
                sykmeldingsperiodeRepository.findOrganisasjonsnumreMedAktivSykmelding(
                    sykmeldtFnr = brukerFnr.value,
                    today = today,
                )
            val gjeldendeSykefravaerByVirksomhet = foresporselOmPlanService.findGjeldendeSykefravaer(
                sykmeldtFnr = brukerFnr.value,
                virksomhetsnumre = virksomhetsnumreMedAktivSykmelding,
                newestUnntakAtByVirksomhet = unntaksvurderinger.newestMeldtTidspunktByVirksomhet(),
                today = today,
            )

            val oversikt = oppfolgingsplaner.toSykmeldtOppfolgingsplanOverviewResponse(
                unntaksvurderinger = unntaksvurderinger,
                virksomhetsnumreMedAktivSykmelding = virksomhetsnumreMedAktivSykmelding,
                gjeldendeSykefravaerByVirksomhet = gjeldendeSykefravaerByVirksomhet,
            )
            val virksomheterMedNarmesteleder = foresporselOmPlanService.findVirksomheterMedNarmesteleder(
                sykmeldtFnr = brukerFnr.value,
                organisasjonsnumre = oversikt.virksomhetsnumreSomKanBeOmPlan(),
            )

            call.respond(HttpStatusCode.OK, oversikt.limitKanBeOmPlanTo(virksomheterMedNarmesteleder))
        }

        /**
         * The sykmeldt asks the nærmeste leder to make an oppfølgingsplan at one virksomhet.
         */
        post("/foresporsel") {
            val brukerFnr = call.attributes[CALL_ATTRIBUTE_SYKMELDT_BRUKER_FODSELSNUMMER]
            val request = call.receive<ForesporselOmPlanRequest>()
            if (!ORGANISASJONSNUMMER_PATTERN.matches(request.organisasjonsnummer)) {
                throw ApiErrorException.BadRequest("Invalid organisasjonsnummer")
            }

            val created = foresporselOmPlanService.createForesporselOmPlan(
                sykmeldtFnr = brukerFnr.value,
                organisasjonsnummer = request.organisasjonsnummer,
            )

            if (created) {
                COUNT_FORESPORSEL_OM_PLAN_CREATED.increment()
            }
            call.respond(HttpStatusCode.NoContent)
        }

        /**
         * Gir en komplett oppfolgingsplan.
         */
        get("/{uuid}") {
            val uuid = call.parameters.extractAndValidateUUIDParameter()

            val persistedOppfolgingsplan = tryToGetPersistedOppfolgingsplanByUuid(uuid)

            val brukerFnr = call.attributes[CALL_ATTRIBUTE_SYKMELDT_BRUKER_FODSELSNUMMER]
            checkIfOppfolgingsplanBelongsToSykmeldt(persistedOppfolgingsplan, brukerFnr)

            call.respond(HttpStatusCode.OK, persistedOppfolgingsplan.toResponse(false))
        }

        get("/{uuid}/pdf") {
            val uuid = call.parameters.extractAndValidateUUIDParameter()

            val oppfolgingsplan = tryToGetPersistedOppfolgingsplanByUuid(uuid)

            val brukerFnr = call.attributes[CALL_ATTRIBUTE_SYKMELDT_BRUKER_FODSELSNUMMER]
            checkIfOppfolgingsplanBelongsToSykmeldt(oppfolgingsplan, brukerFnr)

            val pdfByteArray = pdfGenService.generatePdf(oppfolgingsplan)
                ?: throw ApiErrorException.InternalServerError("An error occurred while generating pdf")

            call.response.status(HttpStatusCode.OK)
            call.response.headers.append(HttpHeaders.ContentType, "application/pdf")
            call.respond<ByteArray>(pdfByteArray)
        }
    }
}
