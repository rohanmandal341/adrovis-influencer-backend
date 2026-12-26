-- Additive. Run before setting MARKETING_EVENTS_ENABLED=true. Undo: DROP TABLE public.marketing_event_outbox;
BEGIN;
CREATE TABLE IF NOT EXISTS public.marketing_event_outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    kind text NOT NULL CHECK (kind IN ('APPROVED', 'CHANGED', 'APPLICATION')),
    source text NOT NULL CHECK (source IN ('SCRAPED', 'MANAGED')),
    campaign_id uuid NOT NULL,
    application_id uuid,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    delivered_at timestamptz,
    attempts int NOT NULL DEFAULT 0,
    available_at timestamptz NOT NULL DEFAULT now(),
    last_error text
);
CREATE INDEX IF NOT EXISTS ix_marketing_outbox_pending ON public.marketing_event_outbox (available_at) WHERE delivered_at IS NULL;
CREATE INDEX IF NOT EXISTS ix_marketing_outbox_campaign ON public.marketing_event_outbox (campaign_id, id);
ALTER TABLE public.marketing_event_outbox ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.marketing_event_outbox FROM PUBLIC;
DO $$
DECLARE client text;
BEGIN
    FOREACH client IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = client) THEN
            EXECUTE format('REVOKE ALL ON public.marketing_event_outbox FROM %I', client);
        END IF;
    END LOOP;
END $$;
COMMIT;
