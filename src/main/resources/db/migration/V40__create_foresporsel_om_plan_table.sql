CREATE TABLE foresporsel_om_plan
(
    uuid                  UUID PRIMARY KEY     DEFAULT gen_random_uuid(),
    sykmeldt_fnr          TEXT        NOT NULL,
    organisasjonsnummer   TEXT        NOT NULL,
    sykmeldingsperiode_id UUID        NOT NULL,
    -- Statement time, not transaction start, so a forespørsel stored under the lock counts as made
    -- after the unntak the locked check saw.
    created_at            TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    skjult_fra            TIMESTAMPTZ,
    -- When the first ferdigstilt plan at the virksomhet after the forespørsel was stored, for statistics.
    -- It is taken after the plan gets the lock, so it is never earlier than the forespørsel's created_at.
    -- Null until the leder makes a plan.
    oppfolgingsplan_created_at TIMESTAMPTZ,
    CONSTRAINT fk_foresporsel_om_plan_sykmeldingsperiode
        FOREIGN KEY (sykmeldingsperiode_id) REFERENCES sykmeldingsperiode (id)
);

CREATE INDEX idx_foresporsel_om_plan_lookup ON foresporsel_om_plan (sykmeldt_fnr, organisasjonsnummer);
CREATE INDEX idx_foresporsel_om_plan_skjult_fra_null ON foresporsel_om_plan (uuid) WHERE skjult_fra IS NULL;
