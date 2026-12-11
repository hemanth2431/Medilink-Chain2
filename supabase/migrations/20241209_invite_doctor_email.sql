-- ============================================================================
-- Migration: 20241209_invite_doctor_email.sql
-- Adds email uniqueness & first-login support on existing doctor_profiles
-- without duplicating tables or breaking existing records.
-- ============================================================================

ALTER TABLE public.doctor_profiles
    ADD COLUMN IF NOT EXISTS hospital_code VARCHAR(32),
    ADD COLUMN IF NOT EXISTS first_login BOOLEAN NOT NULL DEFAULT TRUE;

-- Ensure doctor email and registration ID cannot be duplicated
CREATE UNIQUE INDEX IF NOT EXISTS idx_doctor_profiles_email_unique
    ON public.doctor_profiles (LOWER(email));

CREATE UNIQUE INDEX IF NOT EXISTS idx_doctor_profiles_reg_id_unique
    ON public.doctor_profiles (UPPER(doctor_registration_id))
    WHERE doctor_registration_id IS NOT NULL AND doctor_registration_id <> '';

-- Strict RLS policies on public.profiles & public.doctor_profiles
ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Profiles self or admin read" ON public.profiles;
CREATE POLICY "Profiles self or admin read"
    ON public.profiles FOR SELECT
    USING (
        id = auth.uid()::text
        OR EXISTS (
            SELECT 1 FROM public.profiles p
            WHERE p.id = auth.uid()::text
              AND p.role IN ('SUPER_ADMIN', 'HOSPITAL_ADMIN')
              AND p.status = 'ACTIVE'
        )
    );

DROP POLICY IF EXISTS "Doctor profiles role read" ON public.doctor_profiles;
CREATE POLICY "Doctor profiles role read"
    ON public.doctor_profiles FOR SELECT
    USING (
        user_id = auth.uid()::text
        OR EXISTS (
            SELECT 1 FROM public.organization_members m
            WHERE m.user_id = auth.uid()::text
              AND m.status = 'ACTIVE'
              AND (
                  m.role = 'SUPER_ADMIN'
                  OR (m.role IN ('HOSPITAL_ADMIN', 'ADMIN') AND m.organization_id = doctor_profiles.organization_id)
              )
        )
    );
