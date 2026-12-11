package com.example.medilinkchain;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import static org.junit.Assert.*;

/**
 * Unit tests for SupabaseStorageHelper error differentiation and bounded stream reading.
 */
public class SupabaseStorageHelperTest {

    @Test
    public void classifyIoException_distinguishesDnsAndTimeouts() {
        String dnsMsg = SupabaseStorageHelper.classifyIoException(
                new UnknownHostException("jpnnsyatozetlgkwchuy.supabase.co"));
        assertTrue(dnsMsg.contains("Unable to reach storage server"));

        String timeoutMsg = SupabaseStorageHelper.classifyIoException(
                new SocketTimeoutException("timeout"));
        assertTrue(timeoutMsg.contains("timed out"));
    }

    @Test
    public void buildHttpErrorMessage_distinguishesStatusCodes() {
        assertTrue(SupabaseStorageHelper.buildHttpErrorMessage(401, "Unauthorized").contains("401"));
        assertTrue(SupabaseStorageHelper.buildHttpErrorMessage(403, "new row violates row-level security").contains("Row-Level Security"));
        assertTrue(SupabaseStorageHelper.buildHttpErrorMessage(404, "Bucket not found").contains("not found"));
        assertTrue(SupabaseStorageHelper.buildHttpErrorMessage(413, "Payload too large").contains("10 MB"));
        assertTrue(SupabaseStorageHelper.buildHttpErrorMessage(500, "Internal error").contains("500"));
    }

    @Test
    public void readBoundedBytes_acceptsValidAndRejectsOversized() throws Exception {
        byte[] sample = new byte[1024];
        byte[] read = SupabaseStorageHelper.readBoundedBytes(new ByteArrayInputStream(sample), 2048);
        assertEquals(1024, read.length);

        try {
            SupabaseStorageHelper.readBoundedBytes(new ByteArrayInputStream(new byte[3000]), 2048);
            fail("Expected IOException when exceeding maxBytes");
        } catch (IOException expected) {
            // Expected FileTooLargeException
        }
    }

    @Test
    public void sanitizeBaseUrl_stripsRestSuffixAndTrailingSlashes() {
        String normalized = SupabaseConfig.sanitizeBaseUrl(
                "https://jpnnsyatozetlgkwchuy.supabase.co/rest/v1/",
                "https://fallback.supabase.co");
        assertEquals("https://jpnnsyatozetlgkwchuy.supabase.co", normalized);
        assertEquals("https://jpnnsyatozetlgkwchuy.supabase.co",
                SupabaseConfig.sanitizeBaseUrl("https://jpnnsyatozetlgkwchuy.supabase.co/storage/v1", "https://fallback.supabase.co"));
        assertTrue(SupabaseConfig.isConfigured());
    }
}
