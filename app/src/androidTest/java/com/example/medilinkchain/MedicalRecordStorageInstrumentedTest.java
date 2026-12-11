package com.example.medilinkchain;

import android.content.Context;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import static org.junit.Assert.*;

/**
 * Live end-to-end instrumentation test on an Android device verifying real JPG and PDF
 * uploads to Supabase Storage, signed URL generation, private bucket access, and cleanup.
 */
@RunWith(AndroidJUnit4.class)
public class MedicalRecordStorageInstrumentedTest {

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();

    @Test
    public void uploadSampleJpgAndPdf_endToEndOnDevice() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue("Supabase must be configured", SupabaseConfig.isConfigured());
        assertEquals("https://jpnnsyatozetlgkwchuy.supabase.co", SupabaseConfig.SUPABASE_URL);

        // 1. Sample ~38 KB JPG payload matching real X-Ray upload size
        byte[] jpgHeader = new byte[]{
                (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10,
                0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01,
                0x00, 0x01, 0x00, 0x00
        };
        ByteArrayOutputStream jpgStream = new ByteArrayOutputStream();
        jpgStream.write(jpgHeader);
        byte[] padding = new byte[38912 - jpgHeader.length - 2];
        Arrays.fill(padding, (byte) 0x00);
        jpgStream.write(padding);
        jpgStream.write(new byte[]{(byte) 0xFF, (byte) 0xD9});
        verifyUploadDownloadAndDelete(context, "sample-xray.jpg", "image/jpeg", jpgStream.toByteArray());

        // 2. Sample PDF payload
        byte[] pdfBytes = ("%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
        verifyUploadDownloadAndDelete(context, "sample-report.pdf", "application/pdf", pdfBytes);
    }

    private void verifyUploadDownloadAndDelete(
            Context context,
            String fileName,
            String mimeType,
            byte[] payload) throws Exception {

        File tempFile = File.createTempFile("mlc_test_", "_" + fileName, context.getCacheDir());
        try {
            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                fos.write(payload);
                fos.flush();
            }

            CountDownLatch uploadLatch = new CountDownLatch(1);
            AtomicReference<String> signedUrlRef = new AtomicReference<>();
            AtomicReference<String> storagePathRef = new AtomicReference<>();
            AtomicReference<String> errorRef = new AtomicReference<>();

            SupabaseStorageHelper.uploadFile(
                    context,
                    Uri.fromFile(tempFile),
                    fileName,
                    "medical-records-test",
                    mimeType,
                    "android_e2e_probe",
                    new SupabaseStorageHelper.UploadCallback() {
                        @Override
                        public void onSuccess(String signedUrl, String storagePath) {
                            signedUrlRef.set(signedUrl);
                            storagePathRef.set(storagePath);
                            uploadLatch.countDown();
                        }

                        @Override
                        public void onFailure(String errorMessage) {
                            errorRef.set(errorMessage);
                            uploadLatch.countDown();
                        }

                        @Override
                        public void onProgress(int percent) {
                            // No-op in headless instrumentation test
                        }
                    }
            );

            assertTrue("Upload timed out for " + fileName, uploadLatch.await(45, TimeUnit.SECONDS));
            assertNull("Upload failed for " + fileName + ": " + errorRef.get(), errorRef.get());

            String storagePath = storagePathRef.get();
            String signedUrl = signedUrlRef.get();
            assertNotNull("Expected non-null storagePath", storagePath);
            assertFalse("Expected non-empty storagePath", storagePath.isEmpty());
            assertNotNull("Expected non-null signedUrl", signedUrl);
            assertTrue("Expected signed URL for " + fileName + ", got: " + signedUrl,
                    signedUrl.contains("/storage/v1/object/sign/" + SupabaseConfig.BUCKET_NAME + "/"));

            // Verify private object cannot be accessed unauthenticated via public endpoint
            Request publicReq = new Request.Builder()
                    .url(SupabaseConfig.SUPABASE_URL + "/storage/v1/object/public/" + SupabaseConfig.BUCKET_NAME + "/" + storagePath)
                    .get()
                    .build();
            try (Response publicResp = HTTP.newCall(publicReq).execute()) {
                assertFalse("Bucket must remain private (public URL should not succeed)", publicResp.isSuccessful());
            }

            // Verify authorized signed URL downloads exact uploaded bytes
            Request signedReq = new Request.Builder().url(signedUrl).get().build();
            try (Response signedResp = HTTP.newCall(signedReq).execute()) {
                assertTrue("Signed URL download failed (HTTP " + signedResp.code() + ")", signedResp.isSuccessful());
                assertNotNull(signedResp.body());
                byte[] downloaded = signedResp.body().bytes();
                assertArrayEquals("Downloaded bytes must match uploaded bytes for " + fileName, payload, downloaded);
            }

            // Cleanup test object from Supabase Storage
            CountDownLatch deleteLatch = new CountDownLatch(1);
            AtomicReference<String> deleteErrRef = new AtomicReference<>();
            SupabaseStorageHelper.deleteFile(context, storagePath, new SupabaseStorageHelper.DeleteCallback() {
                @Override
                public void onSuccess() {
                    deleteLatch.countDown();
                }

                @Override
                public void onFailure(String errorMessage) {
                    deleteErrRef.set(errorMessage);
                    deleteLatch.countDown();
                }
            });
            assertTrue("Delete cleanup timed out for " + fileName, deleteLatch.await(30, TimeUnit.SECONDS));
            assertNull("Delete cleanup failed: " + deleteErrRef.get(), deleteErrRef.get());
        } finally {
            if (tempFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }
    }
}
