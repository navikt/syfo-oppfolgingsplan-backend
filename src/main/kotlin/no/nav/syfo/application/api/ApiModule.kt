package no.nav.syfo.application.api

import io.ktor.server.application.Application
import io.ktor.server.plugins.swagger.swaggerUI
import io.ktor.server.routing.routing
import no.nav.syfo.application.ApplicationState
import no.nav.syfo.application.Environment
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.isProdEnv
import no.nav.syfo.application.metric.registerMetricApi
import no.nav.syfo.dinesykmeldte.DineSykmeldteService
import no.nav.syfo.dokarkiv.DokarkivService
import no.nav.syfo.isdialogmelding.IsDialogmeldingService
import no.nav.syfo.istilgangskontroll.IsTilgangskontrollService
import no.nav.syfo.oppfolgingsplan.api.v1.narmesteleder.registerOpprettOppfolgingsplanPaaminnelseApi
import no.nav.syfo.oppfolgingsplan.api.v1.registerApiV1
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.oppfolgingsplan.service.OppfolgingsplanService
import no.nav.syfo.oppfolgingsplan.service.OpprettOppfolgingsplanPaaminnelseService
import no.nav.syfo.oppfolgingsplan.service.UnntaksvurderingService
import no.nav.syfo.pdfgen.PdfGenService
import no.nav.syfo.plugins.installCallId
import no.nav.syfo.plugins.installContentNegotiation
import no.nav.syfo.plugins.installStatusPages
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.texas.client.TexasHttpClient
import org.koin.ktor.ext.inject

fun Application.configureRouting() {
    val applicationState by inject<ApplicationState>()
    val database by inject<DatabaseInterface>()
    val texasHttpClient by inject<TexasHttpClient>()
    val dineSykmeldteService by inject<DineSykmeldteService>()
    val oppfolgingsplanService by inject<OppfolgingsplanService>()
    val unntaksvurderingService by inject<UnntaksvurderingService>()
    val opprettOppfolgingsplanPaaminnelseService by inject<OpprettOppfolgingsplanPaaminnelseService>()
    val pdfGenService by inject<PdfGenService>()
    val isDialogmeldingService by inject<IsDialogmeldingService>()
    val isTilgangskontrollService by inject<IsTilgangskontrollService>()
    val dokarkivService by inject<DokarkivService>()
    val environment by inject<Environment>()
    val sykmeldingsperiodeRepository by inject<SykmeldingsperiodeRepository>()
    val foresporselOmPlanService by inject<ForesporselOmPlanService>()

    installCallId()
    installContentNegotiation()
    installStatusPages()

    routing {
        if (!isProdEnv()) {
            swaggerUI(path = "swagger/arbeidsgiver", swaggerFile = "openapi/arbeidsgiver.yaml")
            swaggerUI(path = "swagger/paaminnelse", swaggerFile = "openapi/paaminnelse.yaml")
            swaggerUI(path = "swagger/sykmeldt", swaggerFile = "openapi/sykmeldt.yaml")
            swaggerUI(path = "swagger/veileder", swaggerFile = "openapi/veileder.yaml")
        }
        registerPodApi(applicationState, database)
        registerMetricApi()
        registerApiV1(
            dineSykmeldteService = dineSykmeldteService,
            texasHttpClient = texasHttpClient,
            oppfolgingsplanService = oppfolgingsplanService,
            unntaksvurderingService = unntaksvurderingService,
            pdfGenService = pdfGenService,
            isDialogmeldingService = isDialogmeldingService,
            isTilgangskontrollService = isTilgangskontrollService,
            dokarkivService = dokarkivService,
            environment = environment,
            sykmeldingsperiodeRepository = sykmeldingsperiodeRepository,
            foresporselOmPlanService = foresporselOmPlanService,
        )
        registerOpprettOppfolgingsplanPaaminnelseApi(
            dineSykmeldteService = dineSykmeldteService,
            texasHttpClient = texasHttpClient,
            opprettOppfolgingsplanPaaminnelseService = opprettOppfolgingsplanPaaminnelseService,
            environment = environment,
        )
    }
}
