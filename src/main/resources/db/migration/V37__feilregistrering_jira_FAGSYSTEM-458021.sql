UPDATE oppfolgingsplan
SET feilregistrert = now(),
    feilregistrert_aarsak = 'Opprettet på feil person. Jira FAGSYSTEM-458021'
WHERE uuid IN ('9c6e676b-7155-4d72-8413-28816778d8b9');
