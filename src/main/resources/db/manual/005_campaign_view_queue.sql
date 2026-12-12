BEGIN;
CREATE TABLE IF NOT EXISTS public.campaign_view_queue (
    sequence_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    view_id uuid NOT NULL UNIQUE,
    campaign_id uuid NOT NULL
);
COMMIT;
