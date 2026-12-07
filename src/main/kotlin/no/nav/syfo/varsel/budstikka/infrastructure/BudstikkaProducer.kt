package no.nav.syfo.varsel.budstikka.infrastructure

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.logstash.logback.argument.StructuredArgument
import net.logstash.logback.argument.StructuredArguments.kv
import no.nav.budstikka.contract.Arbeidsgiversak
import no.nav.budstikka.contract.Arbeidsgivervarsel
import no.nav.budstikka.contract.Budstikka
import no.nav.budstikka.contract.EncodedDispatch
import no.nav.budstikka.contract.EventId
import no.nav.budstikka.contract.Oppgavetype
import no.nav.budstikka.contract.Orgnummer
import no.nav.budstikka.contract.PersonIdentifier
import no.nav.budstikka.contract.SendingWindow
import no.nav.budstikka.contract.Varseltype
import no.nav.syfo.application.kafka.BUDSTIKKA_SEND_TIMEOUT_MILLIS
import no.nav.syfo.util.logger
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

private const val BRUKERVARSEL_CREATE = "BrukervarselCreate"
private const val LEDERVARSEL_CREATE = "LedervarselCreate"
private const val LEDERVARSEL_INACTIVATE = "LedervarselInactivate"
private const val ARBEIDSGIVERVARSEL_CREATE = "ArbeidsgivervarselCreate"
private const val ARBEIDSGIVERVARSEL_INACTIVATE = "ArbeidsgivervarselInactivate"
const val OPPFOLGINGSPLAN_CREATED_BUDSTIKKA_TEXT = "Din arbeidsgiver har laget en oppfølgingsplan for deg"
const val EVALUERINGS_PAAMINNELSE_TEXT = "Oppdater oppfølgingsplan"
const val OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_BUDSTIKKA_TEXT = "Start oppfølgingsplan"
const val FORESPORSEL_OM_PLAN_BUDSTIKKA_TEXT = "Den sykmeldte har bedt om en oppfølgingsplan"

class BudstikkaProducer(
    private val producer: KafkaProducer<String, String>,
    private val budstikkaOppfolgingsplanSykmeldtUrl: String,
    private val dineSykmeldteOversiktUrl: String,
) : BudstikkaPublisher {
    private val log = logger()

    override suspend fun publishOppfolgingsplanCreated(
        oppfolgingsplanUuid: UUID,
        sykmeldtFnr: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.brukervarselCreate(
            eventId = EventId(eventId),
            reference = oppfolgingsplanUuid.toString(),
            sykmeldt = PersonIdentifier(sykmeldtFnr),
            varseltype = Varseltype.BESKJED,
            text = OPPFOLGINGSPLAN_CREATED_BUDSTIKKA_TEXT,
            link = budstikkaOppfolgingsplanSykmeldtUrl,
            sendingWindow = SendingWindow.BUDSTIKKA_OPENING_HOURS,
        )
        publish(dispatch, BRUKERVARSEL_CREATE, eventId)
    }

    override suspend fun publishDineSykmeldteEvalueringspaaminnelse(
        oppfolgingsplanUuid: UUID,
        sykmeldtFnr: String,
        organisasjonsnummer: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.dineSykmeldteVarselCreate(
            eventId = EventId(eventId),
            reference = oppfolgingsplanUuid.toString(),
            sykmeldt = PersonIdentifier(sykmeldtFnr),
            orgnummer = Orgnummer(organisasjonsnummer),
            oppgavetype = Oppgavetype.OPPFOLGINGSPLAN_PAAMINNELSE,
            text = EVALUERINGS_PAAMINNELSE_TEXT,
            sendingWindow = SendingWindow.ONGOING,
        )
        publish(dispatch, LEDERVARSEL_CREATE, eventId)
    }

    override suspend fun publishMinSideArbeidsgiverEvalueringspaaminnelse(
        oppfolgingsplanUuid: UUID,
        sykmeldtFnr: String,
        organisasjonsnummer: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.arbeidsgivervarselCreate(
            eventId = EventId(eventId),
            reference = oppfolgingsplanUuid.toString(),
            orgnummer = Orgnummer(organisasjonsnummer),
            recipient = Arbeidsgivervarsel.NarmesteLeder(
                sykmeldt = PersonIdentifier(sykmeldtFnr),
            ),
            htmlEmail = Arbeidsgivervarsel.HtmlEmailNotification(
                emailTitle = EVALUERINGS_PAAMINNELSE_EMAIL_TITLE,
                emailHtmlBody = EVALUERINGS_PAAMINNELSE_EMAIL_HTML,
            ),
            sakstype = Arbeidsgiversak.Type.OPPFOLGINGSPLAN,
            text = EVALUERINGS_PAAMINNELSE_TEXT,
            link = dineSykmeldteOversiktUrl,
            messageType = Arbeidsgivervarsel.MessageType.BESKJED,
            sendingWindow = SendingWindow.BUDSTIKKA_OPENING_HOURS,
        )
        publish(dispatch, ARBEIDSGIVERVARSEL_CREATE, eventId)
    }

    override suspend fun publishOpprettOppfolgingsplanPaaminnelse(
        bestillingId: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
        narmestelederId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = startOppfolgingsplanDispatch(
            reference = bestillingId,
            sykmeldtFnr = sykmeldtFnr,
            orgnummer = orgnummer,
            eventId = eventId,
            narmestelederId = narmestelederId,
            email = Arbeidsgivervarsel.HtmlEmailNotification(
                emailTitle = OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_EMAIL_TITLE,
                emailHtmlBody = OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_EMAIL_HTML,
            ),
            text = OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_BUDSTIKKA_TEXT,
            messageType = Arbeidsgivervarsel.MessageType.BESKJED,
        )

        publish(dispatch, bestillingId, eventId)
    }

    override suspend fun publishOpprettOppfolgingsplanPaaminnelseToDineSykmeldte(
        bestillingId: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.dineSykmeldteVarselCreate(
            eventId = EventId(eventId),
            reference = bestillingId.toString(),
            sykmeldt = PersonIdentifier(sykmeldtFnr),
            orgnummer = Orgnummer(orgnummer),
            oppgavetype = Oppgavetype.OPPFOLGINGSPLAN_PAAMINNELSE,
            text = OPPRETT_OPPFOLGINGSPLAN_PAAMINNELSE_BUDSTIKKA_TEXT,
            sendingWindow = SendingWindow.ONGOING,
        )

        publish(dispatch, bestillingId, eventId)
    }

    override suspend fun publishForesporselOmPlan(
        foresporselUuid: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
        narmestelederId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        // An oppgave stays open until the leder answers, so it is closed with publishForesporselOmPlanInactivation.
        val dispatch = startOppfolgingsplanDispatch(
            reference = foresporselUuid,
            sykmeldtFnr = sykmeldtFnr,
            orgnummer = orgnummer,
            eventId = eventId,
            narmestelederId = narmestelederId,
            email = Arbeidsgivervarsel.HtmlEmailNotification(
                emailTitle = FORESPORSEL_OM_PLAN_EMAIL_TITLE,
                emailHtmlBody = FORESPORSEL_OM_PLAN_EMAIL_HTML,
            ),
            text = FORESPORSEL_OM_PLAN_BUDSTIKKA_TEXT,
            messageType = Arbeidsgivervarsel.MessageType.OPPGAVE,
        )

        publish(dispatch, ARBEIDSGIVERVARSEL_CREATE, eventId)
    }

    override suspend fun publishForesporselOmPlanToDineSykmeldte(
        foresporselUuid: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.dineSykmeldteVarselCreate(
            eventId = EventId(eventId),
            reference = foresporselUuid.toString(),
            sykmeldt = PersonIdentifier(sykmeldtFnr),
            orgnummer = Orgnummer(orgnummer),
            oppgavetype = Oppgavetype.OPPFOLGINGSPLAN_PAAMINNELSE,
            text = FORESPORSEL_OM_PLAN_BUDSTIKKA_TEXT,
            sendingWindow = SendingWindow.ONGOING,
        )

        publish(dispatch, LEDERVARSEL_CREATE, eventId)
    }

    override suspend fun publishForesporselOmPlanInactivation(
        foresporselUuid: UUID,
        orgnummer: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.arbeidsgivervarselInactivate(
            eventId = EventId(eventId),
            reference = foresporselUuid.toString(),
            orgnummer = Orgnummer(orgnummer),
            sakstype = Arbeidsgiversak.Type.OPPFOLGINGSPLAN,
        )

        publish(dispatch, ARBEIDSGIVERVARSEL_INACTIVATE, eventId)
    }

    override suspend fun publishForesporselOmPlanInactivationToDineSykmeldte(
        foresporselUuid: UUID,
        sykmeldtFnr: String,
        eventId: UUID,
    ): Unit = withContext(Dispatchers.IO) {
        val dispatch = Budstikka.dineSykmeldteVarselInactivate(
            eventId = EventId(eventId),
            reference = foresporselUuid.toString(),
            sykmeldt = PersonIdentifier(sykmeldtFnr),
        )

        publish(dispatch, LEDERVARSEL_INACTIVATE, eventId)
    }

    /**
     * A varsel on Min side – arbeidsgiver and an email that ask the nærmeste leder to start an
     * oppfølgingsplan, linking to the sykmeldt in Dine sykmeldte.
     */
    private fun startOppfolgingsplanDispatch(
        reference: UUID,
        sykmeldtFnr: String,
        orgnummer: String,
        eventId: UUID,
        narmestelederId: UUID,
        email: Arbeidsgivervarsel.HtmlEmailNotification,
        text: String,
        messageType: Arbeidsgivervarsel.MessageType,
    ): EncodedDispatch = Budstikka.arbeidsgivervarselCreate(
        eventId = EventId(eventId),
        reference = reference.toString(),
        orgnummer = Orgnummer(orgnummer),
        recipient = Arbeidsgivervarsel.NarmesteLeder(PersonIdentifier(sykmeldtFnr)),
        htmlEmail = email,
        sakstype = Arbeidsgiversak.Type.OPPFOLGINGSPLAN,
        text = text,
        link = "$dineSykmeldteOversiktUrl/$narmestelederId",
        messageType = messageType,
        sendingWindow = SendingWindow.BUDSTIKKA_OPENING_HOURS,
    )

    private fun publish(
        dispatch: EncodedDispatch,
        dispatchType: String,
        eventId: UUID,
    ) = publish(dispatch, kv("type", dispatchType), eventId)

    private fun publish(
        dispatch: EncodedDispatch,
        referenceUuid: UUID,
        eventId: UUID,
    ) = publish(dispatch, kv("reference_uuid", referenceUuid), eventId)

    private fun publish(
        dispatch: EncodedDispatch,
        dispatchContext: StructuredArgument,
        eventId: UUID,
    ) {
        val record = dispatch.toProducerRecord()
        log.info(
            "Publiserer Budstikka dispatch {}, {}, {}",
            kv("topic", dispatch.topic),
            dispatchContext,
            kv("event_id", eventId),
        )
        try {
            producer.send(record).get(BUDSTIKKA_SEND_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            // Future.get wraps failures completed asynchronously by the Kafka producer.
            throw (e.cause as? Exception ?: e)
        }
    }

    private fun EncodedDispatch.toProducerRecord() = ProducerRecord(topic, key, value).apply {
        headerBytes().forEach { (name, value) ->
            headers().add(name, value)
        }
    }
}
