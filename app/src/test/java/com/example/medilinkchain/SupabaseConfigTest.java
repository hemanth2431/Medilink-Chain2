package com.example.medilinkchain;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Unit tests for SupabaseConfig URL normalization and storage settings.
 */
public class SupabaseConfigTest {

    @Test
    public void sanitizeBaseUrlStripsApiSuffixesAndTrailingSlashes() {
        assertEquals("https://example.supabase.co",
                SupabaseConfig.sanitizeBaseUrl("https://example.supabase.co/rest/v1/", "https://fallback.co"));
        assertEquals("https://example.supabase.co",
                SupabaseConfig.sanitizeBaseUrl("https://example.supabase.co/storage/v1", "https://fallback.co"));
        assertEquals("https://example.supabase.co",
                SupabaseConfig.sanitizeBaseUrl("https://example.supabase.co/auth/v1/", "https://fallback.co"));
        assertEquals("https://fallback.co",
                SupabaseConfig.sanitizeBaseUrl("   ", "https://fallback.co"));
        assertEquals("https://fallback.co",
                SupabaseConfig.sanitizeBaseUrl(null, "https://fallback.co"));
    }

    @Test
    public void configConstantsAndValidationMatchProjectExpectations() {
        assertTrue(SupabaseConfig.isConfigured());
        assertTrue(SupabaseConfig.SUPABASE_URL.startsWith("https://"));
        assertEquals(SupabaseConfig.SUPABASE_URL + "/rest/v1", SupabaseConfig.REST_URL);
        assertEquals("medical-records", SupabaseConfig.BUCKET_NAME);
        assertEquals(10L * 1024L * 1024L, SupabaseConfig.MAX_FILE_SIZE_BYTES);
    }
}
