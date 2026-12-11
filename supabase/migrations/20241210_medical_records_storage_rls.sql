-- ============================================================================
-- Migration: 20241210_medical_records_storage_rls.sql
-- Configures private 'medical-records' Supabase Storage bucket (10 MB max,
-- PDF/JPG/PNG only) and strict RLS policies for authenticated patients and
-- authorized doctors, plus medical_records table alignment.
-- ============================================================================

-- 1. Ensure existing private bucket 'medical-records' exists & enforces limits
INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES (
    'medical-records',
    'medical-records',
    FALSE,
    10485760,
    ARRAY['application/pdf', 'image/jpeg', 'image/jpg', 'image/png']
)
ON CONFLICT (id) DO UPDATE
SET public = FALSE,
    file_size_limit = 10485760,
    allowed_mime_types = ARRAY['application/pdf', 'image/jpeg', 'image/jpg', 'image/png'];

-- 2. Strict Storage RLS on storage.objects (RLS stays enabled)
-- Patient uploads/reads/deletes ONLY inside their own folder: ${auth.uid()}/...
DROP POLICY IF EXISTS "Patients upload own medical records" ON storage.objects;
CREATE POLICY "Patients upload own medical records"
    ON storage.objects FOR INSERT
    TO authenticated
    WITH CHECK (
        bucket_id = 'medical-records'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

DROP POLICY IF EXISTS "Patients read own medical records" ON storage.objects;
CREATE POLICY "Patients read own medical records"
    ON storage.objects FOR SELECT
    TO authenticated
    USING (
        bucket_id = 'medical-records'
        AND (
            (storage.foldername(name))[1] = auth.uid()::text
            OR EXISTS (
                SELECT 1 FROM public.profiles p
                WHERE p.id = auth.uid()::text
                  AND p.status = 'ACTIVE'
                  AND p.role IN ('DOCTOR', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')
            )
        )
    );

DROP POLICY IF EXISTS "Patients update own medical records" ON storage.objects;
CREATE POLICY "Patients update own medical records"
    ON storage.objects FOR UPDATE
    TO authenticated
    USING (
        bucket_id = 'medical-records'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

DROP POLICY IF EXISTS "Patients delete own medical records" ON storage.objects;
CREATE POLICY "Patients delete own medical records"
    ON storage.objects FOR DELETE
    TO authenticated
    USING (
        bucket_id = 'medical-records'
        AND (storage.foldername(name))[1] = auth.uid()::text
    );

-- 3. Ensure public.medical_records RLS & schema alignment
ALTER TABLE public.medical_records ENABLE ROW LEVEL SECURITY;

CREATE INDEX IF NOT EXISTS idx_medical_records_patient_created
    ON public.medical_records (patient_id, created_at DESC);
