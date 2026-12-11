package no.nav.syfo.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.install
import no.nav.syfo.aareg.AaregService
import no.nav.syfo.aareg.client.AaregClient
import no.nav.syfo.aareg.client.FakeAaregClient
import no.nav.syfo.aareg.client.IAaregClient
import no.nav.syfo.application.ApplicationState
import no.nav.syfo.application.Environment
import no.nav.syfo.application.LocalEnvironment
import no.nav.syfo.application.NaisEnvironment
import no.nav.syfo.application.database.Database
import no.nav.syfo.application.database.DatabaseConfig
import no.nav.syfo.application.database.DatabaseInterface
import no.nav.syfo.application.isLocalEnv
import no.nav.syfo.application.isProdEnv
import no.nav.syfo.application.kafka.budstikkaProducerProperties
import no.nav.syfo.application.leaderelection.LeaderElection
import no.nav.syfo.application.outbox.OutboxRetentionPolicy
import no.nav.syfo.application.outbox.OutboxRetentionTask
import no.nav.syfo.application.outbox.OutboxTask
import no.nav.syfo.application.outbox.OutboxWorker
import no.nav.syfo.application.valkey.ValkeyCache
import no.nav.syfo.dinesykmeldte.DineSykmeldteService
import no.nav.syfo.dinesykmeldte.client.DineSykmeldteHttpClient
import no.nav.syfo.dinesykmeldte.client.FakeDineSykmeldteHttpClient
import no.nav.syfo.dokarkiv.DokarkivService
import no.nav.syfo.dokarkiv.client.DokarkivClient
import no.nav.syfo.dokarkiv.client.FakeDokarkivClient
import no.nav.syfo.dokumentporten.DokumentportenService
import no.nav.syfo.dokumentporten.SendOppfolgingsplanTask
import no.nav.syfo.dokumentporten.client.DokumentportenClient
import no.nav.syfo.dokumentporten.client.FakeDokumentportenClient
import no.nav.syfo.dokumentporten.client.IDokumentportenClient
import no.nav.syfo.isdialogmelding.IsDialogmeldingService
import no.nav.syfo.isdialogmelding.client.FakeIsDialogmeldingClient
import no.nav.syfo.isdialogmelding.client.IsDialogmeldingClient
import no.nav.syfo.istilgangskontroll.IsTilgangskontrollService
import no.nav.syfo.istilgangskontroll.client.FakeIsTilgangskontrollClient
import no.nav.syfo.istilgangskontroll.client.IsTilgangskontrollClient
import no.nav.syfo.narmesteleder.client.FakeNarmestelederClient
import no.nav.syfo.narmesteleder.client.INarmestelederClient
import no.nav.syfo.narmesteleder.client.NarmestelederClient
import no.nav.syfo.oppfolgingsplan.db.EvalueringspaaminnelseSourceRepository
import no.nav.syfo.oppfolgingsplan.db.OppfolgingsplanFinalizationRepository
import no.nav.syfo.oppfolgingsplan.outbox.DineSykmeldteEvalueringspaaminnelseHandler
import no.nav.syfo.oppfolgingsplan.outbox.ForesporselOmPlanDineSykmeldteInactivationOutboxHandler
import no.nav.syfo.oppfolgingsplan.outbox.ForesporselOmPlanDineSykmeldteOutboxHandler
import no.nav.syfo.oppfolgingsplan.outbox.ForesporselOmPlanMinSideArbeidsgiverInactivationOutboxHandler
import no.nav.syfo.oppfolgingsplan.outbox.ForesporselOmPlanMinSideArbeidsgiverOutboxHandler
import no.nav.syfo.oppfolgingsplan.outbox.MinSideArbeidsgiverEvalueringspaaminnelseHandler
import no.nav.syfo.oppfolgingsplan.outbox.OppfolgingsplanCreatedOutboxHandler
import no.nav.syfo.oppfolgingsplan.outbox.OppfolgingsplanOutboxMessageType
import no.nav.syfo.oppfolgingsplan.outbox.OpprettOppfolgingsplanPaaminnelseArbeidsgiverOutboxHandler
import no.nav.syfo.oppfolgingsplan.outbox.OpprettOppfolgingsplanPaaminnelseDineSykmeldteOutboxHandler
import no.nav.syfo.oppfolgingsplan.service.EvalueringspaaminnelseEligibilityService
import no.nav.syfo.oppfolgingsplan.service.ForesporselOmPlanService
import no.nav.syfo.oppfolgingsplan.service.OppfolgingsplanService
import no.nav.syfo.oppfolgingsplan.service.OpprettOppfolgingsplanPaaminnelseService
import no.nav.syfo.oppfolgingsplan.service.UnntaksvurderingService
import no.nav.syfo.oppfolgingsplan.task.CleanupUtkastTask
import no.nav.syfo.oppfolgingsplan.task.SoftDeleteForesporslerOmPlanTask
import no.nav.syfo.oppfolgingsplan.task.SoftDeleteOppfolgingsplanerTask
import no.nav.syfo.oppfolgingsplan.task.SoftDeleteUnntaksvurderingerTask
import no.nav.syfo.pdfgen.PdfGenService
import no.nav.syfo.pdfgen.client.PdfGenClient
import no.nav.syfo.pdl.PdlService
import no.nav.syfo.pdl.client.FakePdlClient
import no.nav.syfo.pdl.client.PdlClient
import no.nav.syfo.sykmelding.db.SykmeldingsperiodeRepository
import no.nav.syfo.sykmelding.kafka.SykmeldingsperiodeConsumer
import no.nav.syfo.texas.client.TexasHttpClient
import no.nav.syfo.util.httpClientDefault
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaProducer
import no.nav.syfo.varsel.budstikka.infrastructure.BudstikkaPublisher
import org.apache.kafka.clients.producer.KafkaProducer
import org.koin.core.scope.Scope
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import org.koin.logger.slf4jLogger
import java.time.Duration

fun Application.configureDependencies() {
    install(Koin) {
        slf4jLogger()

        modules(
            applicationStateModule(),
            environmentModule(isLocalEnv()),
            clientsModule(),
            databaseModule(),
            valkeyModule(),
            servicesModule(),
            kafkeProducerModule(),
        )
    }
}

private fun applicationStateModule() = module { single { ApplicationState() } }

private fun environmentModule(isLocalEnv: Boolean) = module {
    single {
        if (isLocalEnv) {
            LocalEnvironment()
        } else {
            NaisEnvironment()
        }
    }
}

private fun clientsModule() = module {
    single { httpClientDefault() }
    single { PdfGenClient(get(), env().pdfGenUrl) }
    single { TexasHttpClient(get(), env().texas) }
    single<IAaregClient> {
        if (isLocalEnv()) {
            FakeAaregClient()
        } else {
            AaregClient(
                httpClient = get(),
                aaregBaseUrl = env().aaregBaseUrl,
                texasHttpClient = get(),
                scope = env().aaregScope,
            )
        }
    }
    single {
        if (isLocalEnv()) {
            FakeDokarkivClient()
        } else {
            DokarkivClient(
                dokarkivBaseUrl = env().dokarkivBaseUrl,
                texasHttpClient = get(),
                scope = env().dokarkivScope,
                httpClient = get(),
            )
        }
    }
    single {
        if (isLocalEnv()) {
            FakePdlClient()
        } else {
            PdlClient(
                httpClient = get(),
                pdlBaseUrl = env().pdlBaseUrl,
                texasHttpClient = get(),
                scope = env().pdlScope,
            )
        }
    }
    single {
        if (isLocalEnv()) {
            FakeIsDialogmeldingClient()
        } else {
            IsDialogmeldingClient(
                get(),
                env().isDialogmeldingBaseUrl,
            )
        }
    }
    single {
        if (isLocalEnv()) {
            FakeDineSykmeldteHttpClient()
        } else {
            DineSykmeldteHttpClient(
                httpClient = get(),
                dineSykmeldteBaseUrl = env().dineSykmeldteBaseUrl,
            )
        }
    }
    single {
        if (isLocalEnv()) {
            FakeDokumentportenClient()
        } else {
            DokumentportenClient(
                dokumentportenBaseUrl = env().dokumentportenBaseUrl,
                texasHttpClient = get(),
                scope = env().dokumentportenScope,
                httpClient = get(),
            ) as IDokumentportenClient
        }
    }
    single {
        if (isLocalEnv()) {
            FakeIsTilgangskontrollClient()
        } else {
            IsTilgangskontrollClient(
                get(),
                env().isTilgangskontrollBaseUrl,
            )
        }
    }
    single<INarmestelederClient> {
        if (isLocalEnv()) {
            FakeNarmestelederClient()
        } else {
            NarmestelederClient(
                httpClient = get(),
                narmestelederBaseUrl = env().narmestelederBaseUrl,
                texasHttpClient = get(),
                scope = env().narmestelederScope,
            )
        }
    }
}

private fun databaseModule() = module {
    single<DatabaseInterface> {
        Database(
            DatabaseConfig(
                jdbcUrl = env().database.jdbcUrl(),
                username = env().database.username,
                password = env().database.password,
            ),
        )
    }
}

private fun valkeyModule() = module {
    single {
        ValkeyCache(env().valkeyEnvironment)
    }
}

private fun kafkeProducerModule() = module {
    single<BudstikkaPublisher> {
        BudstikkaProducer(
            KafkaProducer<String, String>(
                budstikkaProducerProperties(env().kafka),
            ),
            env().minSideSykmeldtOppfolgingsplanUrl,
            env().dineSykmeldteOversiktUrl,
        )
    }
}

private fun servicesModule() = module {
    single { DokumentportenService(get(), get(), get(), get()) }
    single { DineSykmeldteService(get(), get()) }
    single { DokarkivService(get()) }
    single { IsDialogmeldingService(get()) }
    single { IsTilgangskontrollService(get()) }
    single { LeaderElection(get(), env().electorPath) }
    single { PdlService(get()) }
    single { AaregService(get()) }
    single { UnntaksvurderingService(database = get(), pdlService = get()) }
    single { OppfolgingsplanFinalizationRepository(database = get()) }
    single { EvalueringspaaminnelseSourceRepository(database = get()) }
    single { EvalueringspaaminnelseEligibilityService(repository = get()) }
    single {
        OppfolgingsplanService(
            database = get(),
            pdlService = get(),
            aaregService = get(),
            unntaksvurderingService = get(),
            oppfolgingsplanFinalizationRepository = get(),
        )
    }
    single { OpprettOppfolgingsplanPaaminnelseService(database = get(), sykmeldingsperiodeRepository = get()) }
    single {
        ForesporselOmPlanService(
            database = get(),
            sykmeldingsperiodeRepository = get(),
            narmestelederClient = get(),
        )
    }
    single { PdfGenService(get(), get()) }
    single { SendOppfolgingsplanTask(get(), get()) }
    single { CleanupUtkastTask(get(), get()) }
    single { OppfolgingsplanCreatedOutboxHandler(database = get(), publisher = get()) }
    single {
        MinSideArbeidsgiverEvalueringspaaminnelseHandler(
            eligibilityService = get(),
            publisher = get(),
        )
    }
    single {
        DineSykmeldteEvalueringspaaminnelseHandler(
            eligibilityService = get(),
            publisher = get(),
        )
    }
    single {
        OpprettOppfolgingsplanPaaminnelseArbeidsgiverOutboxHandler(
            database = get(),
            opprettOppfolgingsplanPaaminnelseService = get(),
            publisher = get(),
            narmestelederClient = get(),
        )
    }
    single {
        OpprettOppfolgingsplanPaaminnelseDineSykmeldteOutboxHandler(
            database = get(),
            opprettOppfolgingsplanPaaminnelseService = get(),
            publisher = get(),
        )
    }
    single {
        ForesporselOmPlanMinSideArbeidsgiverOutboxHandler(
            database = get(),
            foresporselOmPlanService = get(),
            narmestelederClient = get(),
            publisher = get(),
        )
    }
    single {
        ForesporselOmPlanDineSykmeldteOutboxHandler(
            database = get(),
            foresporselOmPlanService = get(),
            publisher = get(),
        )
    }
    single { ForesporselOmPlanMinSideArbeidsgiverInactivationOutboxHandler(database = get(), publisher = get()) }
    single { ForesporselOmPlanDineSykmeldteInactivationOutboxHandler(database = get(), publisher = get()) }
    single {
        OutboxWorker(
            database = get(),
            handlers = listOf(
                get<OppfolgingsplanCreatedOutboxHandler>(),
                get<MinSideArbeidsgiverEvalueringspaaminnelseHandler>(),
                get<OpprettOppfolgingsplanPaaminnelseArbeidsgiverOutboxHandler>(),
                get<OpprettOppfolgingsplanPaaminnelseDineSykmeldteOutboxHandler>(),
                get<DineSykmeldteEvalueringspaaminnelseHandler>(),
                get<ForesporselOmPlanMinSideArbeidsgiverOutboxHandler>(),
                get<ForesporselOmPlanDineSykmeldteOutboxHandler>(),
                get<ForesporselOmPlanMinSideArbeidsgiverInactivationOutboxHandler>(),
                get<ForesporselOmPlanDineSykmeldteInactivationOutboxHandler>(),
            ),
            observedMessageTypes = OppfolgingsplanOutboxMessageType.entries,
        )
    }
    single { OutboxTask(worker = get()) }
    single {
        OutboxRetentionTask(
            database = get(),
            leaderElection = get(),
            policies = listOf(
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.CREATED,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.PAAMINNELSE_ARBEIDSGIVER,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.PAAMINNELSE_DINE_SYKMELDTE,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.EVALUERING_PAAMINNELSE_MIN_SIDE_ARBEIDSGIVER,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.EVALUERING_PAAMINNELSE_DINE_SYKMELDTE,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_MIN_SIDE_ARBEIDSGIVER_INACTIVATION,
                    retention = Duration.ofDays(90),
                ),
                OutboxRetentionPolicy(
                    messageType = OppfolgingsplanOutboxMessageType.FORESPORSEL_OM_PLAN_DINE_SYKMELDTE_INACTIVATION,
                    retention = Duration.ofDays(90),
                ),
            ),
        )
    }
    single {
        SoftDeleteOppfolgingsplanerTask(
            leaderElection = get(),
            oppfolgingsplanService = get(),
            interval = SoftDeleteOppfolgingsplanerTask.intervalForEnvironment(isProdEnv()),
        )
    }
    single {
        SoftDeleteUnntaksvurderingerTask(
            leaderElection = get(),
            unntaksvurderingService = get(),
            interval = SoftDeleteUnntaksvurderingerTask.intervalForEnvironment(isProdEnv()),
        )
    }
    single {
        SoftDeleteForesporslerOmPlanTask(
            leaderElection = get(),
            foresporselOmPlanService = get(),
            interval = SoftDeleteForesporslerOmPlanTask.intervalForEnvironment(isProdEnv()),
        )
    }
    single { SykmeldingsperiodeRepository(get()) }
    single { SykmeldingsperiodeConsumer(get(), env().kafka) }
}

private fun Scope.env() = get<Environment>()
