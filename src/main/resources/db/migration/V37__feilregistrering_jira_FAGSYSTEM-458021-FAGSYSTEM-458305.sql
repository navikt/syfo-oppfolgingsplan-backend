UPDATE oppfolgingsplan
SET feilregistrert = now(),
    feilregistrert_aarsak = 'Opprettet på feil person. Jira FAGSYSTEM-458021'
WHERE uuid IN ('9c6e676b-7155-4d72-8413-28816778d8b9');

UPDATE oppfolgingsplan
SET feilregistrert = now(),
    feilregistrert_aarsak = 'Opprettet på feil person. Jira FAGSYSTEM-458305'
WHERE uuid IN ('84940ea6-f2dd-447d-930a-aa70901b6ab0', 'cfb6a5e6-f6df-447b-8a40-e2b980823828');
