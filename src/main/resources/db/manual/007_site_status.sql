-- Additive. Run before using the Under Maintenance switch. Undo: DROP TABLE public.site_status;
BEGIN;
CREATE TABLE IF NOT EXISTS public.site_status (
    id boolean PRIMARY KEY DEFAULT true CHECK (id),
    maintenance boolean NOT NULL DEFAULT false,
    message text NOT NULL DEFAULT '' CHECK (length(message) <= 200),
    updated_by text,
    updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.site_status (id) VALUES (true) ON CONFLICT (id) DO NOTHING;
ALTER TABLE public.site_status ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.site_status FROM PUBLIC;
DO $$
DECLARE client text;
BEGIN
    FOREACH client IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = client) THEN
            EXECUTE format('REVOKE ALL ON public.site_status FROM %I', client);
        END IF;
    END LOOP;
END $$;
COMMIT;
SELECT maintenance, message FROM public.site_status;
