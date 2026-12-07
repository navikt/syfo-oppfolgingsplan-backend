package no.nav.syfo.oppfolgingsplan.domain

import java.time.Instant
import java.util.UUID

/** When a hendelse in the sykmeldt oversikt happened, with its id as tiebreaker. */
data class HendelseTidspunkt(
    val tidspunkt: Instant,
    val id: UUID,
)

/**
 * Newest hendelse first; equal timestamps put the highest id first. The oversikt, the forespørsel
 * om plan rule and its varsel share this order so they agree on the newest hendelse.
 */
val NEWEST_HENDELSE_FIRST: Comparator<HendelseTidspunkt> =
    compareByDescending<HendelseTidspunkt> { it.tidspunkt }.thenByDescending { it.id.toString() }
