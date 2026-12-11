-- ============================================================
-- MediLinkChain: Email OTP Token Table
-- Run this migration in Supabase SQL Editor:
--   Dashboard → SQL Editor → paste and run
-- ============================================================

-- Table to store short-lived email OTP codes
CREATE TABLE IF NOT EXISTS public.email_otps (
    id          BIGSERIAL PRIMARY KEY,
    email       TEXT        NOT NULL,
    otp_code    TEXT        NOT NULL,
    purpose     TEXT        NOT NULL DEFAULT 'AUTH',  -- 'REGISTER' | 'LOGIN' | 'AUTH'
    used        BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at  TIMESTAMPTZ NOT NULL DEFAULT (NOW() + INTERVAL '10 minutes')
);

-- Index for fast lookup by email
CREATE INDEX IF NOT EXISTS idx_email_otps_email ON public.email_otps (email);

-- Auto-delete expired rows (cleanup function)
CREATE OR REPLACE FUNCTION public.cleanup_expired_otps()
RETURNS VOID LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM public.email_otps WHERE expires_at < NOW();
END;
$$;

-- Row Level Security: allow Edge Functions (service role) full access
ALTER TABLE public.email_otps ENABLE ROW LEVEL SECURITY;

-- Only service role (Edge Functions) can read/write OTPs
CREATE POLICY "service_role_all" ON public.email_otps
    FOR ALL
    TO service_role
    USING (TRUE)
    WITH CHECK (TRUE);

-- Public anon cannot access OTP table directly
CREATE POLICY "anon_deny" ON public.email_otps
    FOR ALL
    TO anon
    USING (FALSE);
