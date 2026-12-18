package no.nav.syfo.oppfolgingsplan.db

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ForesporselOmPlanTable : Table("foresporsel_om_plan") {
    val uuid = javaUUID("uuid").databaseGenerated()
    val sykmeldtFnr = text("sykmeldt_fnr")
    val organisasjonsnummer = text("organisasjonsnummer")
    val sykmeldingsperiodeId = javaUUID("sykmeldingsperiode_id")
    val createdAt = timestampWithTimeZone("created_at").databaseGenerated()
    val skjultFra = timestampWithTimeZone("skjult_fra").nullable()
    val oppfolgingsplanCreatedAt = timestampWithTimeZone("oppfolgingsplan_created_at").nullable()

    override val primaryKey = PrimaryKey(uuid)

    init {
        index(
            customIndexName = "idx_foresporsel_om_plan_lookup",
            columns = arrayOf(sykmeldtFnr, organisasjonsnummer),
        )
        index(
            customIndexName = "idx_foresporsel_om_plan_skjult_fra_null",
            columns = arrayOf(uuid),
            filterCondition = { skjultFra.isNull() },
        )
    }
}
