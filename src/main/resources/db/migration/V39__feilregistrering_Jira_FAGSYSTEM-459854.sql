UPDATE oppfolgingsplan
SET feilregistrert = now(),
    feilregistrert_aarsak = 'Opprettet på feil person'
WHERE uuid = 'a1fbc2dd-318c-47d1-820f-88e959d5588b';
