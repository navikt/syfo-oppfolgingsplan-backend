package no.nav.syfo.oppfolgingsplan.domain

import java.time.Instant
import java.util.UUID

/** When a hendelse in the sykmeldt oversikt happened, with its id as tiebreaker. */
data class HendelseTidspunkt(
    val tidspunkt: Instant,
    val id: UUID,
)

/**
 * Newest hendelse first; equal timestamps put the highest id first. The oversikt and the locked write
 * of a forespørsel om plan share this order so they agree on the newest hendelse.
 */
val NEWEST_HENDELSE_FIRST: Comparator<HendelseTidspunkt> =
    compareByDescending<HendelseTidspunkt> { it.tidspunkt }.thenByDescending { it.id.toString() }
