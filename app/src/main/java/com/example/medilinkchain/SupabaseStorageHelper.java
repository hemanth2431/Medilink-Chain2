package com.example.medilinkchain;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * SupabaseStorageHelper — Handles private file upload, signed URL generation, deletion,
 * and medical_records database persistence in Supabase using authenticated user JWTs
 * with automatic token refresh.
 *
 * Folder structure rule:
 *   ${userId}/${featureName}/${uuid}.${extension}
 */
public class SupabaseStorageHelper {

    private static final String TAG = "SupabaseStorage";
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");

    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build();

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    private static volatile Handler mainHandler;

    public interface UploadCallback {
        void onSuccess(String signedUrl, String storagePath);
        void onFailure(String errorMessage);
        void onProgress(int percent);
    }

    public interface DeleteCallback {
        void onSuccess();
        void onFailure(String errorMessage);
    }

    public interface SignedUrlCallback {
        void onSuccess(String signedUrl);
        void onFailure(String errorMessage);
    }

    public interface DbInsertCallback {
        void onSuccess();
        void onFailure(String errorMessage);
    }

    public static void uploadFile(
            Context context,
            Uri fileUri,
            String fileName,
            String featureName,
            String mimeType,
            String uid,
            UploadCallback callback) {

        EXECUTOR.execute(() -> {
            if (context == null || fileUri == null) {
                postFailure(callback, "Invalid file selection. Please select a document again.");
                return;
            }
            if (SupabaseConfig.SUPABASE_URL == null || SupabaseConfig.SUPABASE_URL.trim().isEmpty()) {
                postFailure(callback, "Supabase Storage URL is not configured.");
                return;
            }
            if (!SupabaseConfig.isConfigured()) {
                postFailure(callback, "Supabase publishable key is not configured.");
                return;
            }
            if (!isNetworkAvailable(context)) {
                postFailure(callback, "No internet connection detected. Please check Wi-Fi or mobile data and try again.");
                return;
            }

            // Read & bound file bytes (max 10 MB)
            byte[] fileBytes;
            try (InputStream inputStream = context.getContentResolver().openInputStream(fileUri)) {
                if (inputStream == null) {
                    postFailure(callback, "Unable to open the selected document. Please re-select the file.");
                    return;
                }
                fileBytes = readBoundedBytes(inputStream, SupabaseConfig.MAX_FILE_SIZE_BYTES);
            } catch (FileNotFoundException e) {
                Log.e(TAG, "Selected file not found: " + e.getMessage(), e);
                postFailure(callback, "Selected document could not be found. Please choose another file.");
                return;
            } catch (SecurityException e) {
                Log.e(TAG, "URI read permission denied: " + e.getMessage(), e);
                postFailure(callback, "Permission denied reading the selected file. Please re-select it.");
                return;
            } catch (FileTooLargeException e) {
                postFailure(callback, "File size exceeds 10 MB limit.");
                return;
            } catch (IOException e) {
                Log.e(TAG, "Error reading file URI: " + e.getMessage(), e);
                postFailure(callback, "Unable to read the selected file from device storage.");
                return;
            }

            if (fileBytes.length == 0) {
                postFailure(callback, "The selected file is empty (0 bytes). Please choose a valid document.");
                return;
            }

            // Determine owner folder ID: prefer authenticated Supabase UID so Storage RLS matches auth.uid()
            SessionManager sm = new SessionManager(context.getApplicationContext());
            String supabaseUid = sm.getSupabaseUserId();
            String folderOwner = (supabaseUid != null && !supabaseUid.trim().isEmpty())
                    ? supabaseUid.trim()
                    : (uid != null && !uid.trim().isEmpty() ? uid.trim() : "anonymous");
            folderOwner = folderOwner.replaceAll("[^a-zA-Z0-9_-]", "_");

            String extension = extractExtension(fileName, mimeType);
            String safeMime = normalizeMimeType(mimeType, extension);
            String safeFeature = (featureName != null && !featureName.isEmpty())
                    ? featureName.replaceAll("[^a-zA-Z0-9_-]", "_")
                    : "medical-records";
            String storagePath = folderOwner + "/" + safeFeature + "/" + UUID.randomUUID() + "." + extension;

            String uploadUrl = SupabaseConfig.SUPABASE_URL
                    + "/storage/v1/object/"
                    + SupabaseConfig.BUCKET_NAME
                    + "/"
                    + storagePath;

            Log.d(TAG, "=== SUPABASE STORAGE UPLOAD START ===");
            Log.d(TAG, "Bucket: " + SupabaseConfig.BUCKET_NAME + " | Path: " + storagePath);
            Log.d(TAG, "MIME: " + safeMime + " | Size: " + fileBytes.length + " bytes");
            Log.d(TAG, "Upload URL: " + uploadUrl);

            postProgress(callback, 15);

            String authToken = resolveBearerToken(sm);
            try {
                UploadAttemptResult result = executeUpload(uploadUrl, fileBytes, safeMime, authToken);

                // Handle expired JWT -> refresh once and retry
                if (result.httpCode == 401 || isJwtExpiredBody(result.body)) {
                    Log.w(TAG, "Supabase token rejected/expired (HTTP " + result.httpCode + "). Attempting session refresh...");
                    String refreshed = SupabaseAuthHelper.refreshSessionSync(context);
                    if (refreshed != null && !refreshed.isEmpty()) {
                        authToken = refreshed;
                        result = executeUpload(uploadUrl, fileBytes, safeMime, authToken);
                    }
                }

                Log.d(TAG, "Upload HTTP Status: " + result.httpCode);
                Log.d(TAG, "Upload Response Body: " + result.body);

                if (result.isSuccessful) {
                    postProgress(callback, 80);
                    String signedUrl = fetchSignedUrlSync(context, storagePath, 604800, authToken);
                    postProgress(callback, 100);
                    final String finalSignedUrl = signedUrl != null ? signedUrl : "";
                    MAIN_HANDLER_POST(() -> callback.onSuccess(finalSignedUrl, storagePath));
                } else {
                    postFailure(callback, buildHttpErrorMessage(result.httpCode, result.body));
                }
            } catch (IOException e) {
                Log.e(TAG, "IO failure during Supabase upload (" + e.getClass().getSimpleName() + "): " + e.getMessage(), e);
                postFailure(callback, classifyIoException(e));
            }
        });
    }

    public static void uploadFile(
            Context context,
            Uri fileUri,
            String fileName,
            String mimeType,
            String uid,
            UploadCallback callback) {
        uploadFile(context, fileUri, fileName, "medical-records", mimeType, uid, callback);
    }

    /**
     * Saves uploaded medical record metadata to Supabase public.medical_records table
     * when a valid Supabase session token is present.
     */
    public static void saveMedicalRecordMetadata(
            Context context,
            String patientId,
            String organizationId,
            String recordType,
            String recordTitle,
            String dateOfRecord,
            String hospitalClinic,
            String description,
            String fileName,
            String fileType,
            String fileSize,
            String fileUrl,
            String storagePath,
            DbInsertCallback callback) {

        EXECUTOR.execute(() -> {
            if (context == null || !SupabaseConfig.isConfigured()) {
                postDbFailure(callback, "Supabase is not configured.");
                return;
            }
            SessionManager sm = new SessionManager(context.getApplicationContext());
            String token = sm.getSupabaseToken();
            if (token == null || token.trim().isEmpty()) {
                postDbFailure(callback, "No active Supabase user token.");
                return;
            }

            try {
                SimpleDateFormat isoFormat = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
                isoFormat.setTimeZone(TimeZone.getTimeZone("UTC"));

                String supabaseUid = sm.getSupabaseUserId();
                String effectivePatientId = (supabaseUid != null && !supabaseUid.trim().isEmpty())
                        ? supabaseUid.trim()
                        : patientId;

                JSONObject payload = new JSONObject();
                payload.put("id", UUID.randomUUID().toString());
                payload.put("patient_id", effectivePatientId);
                if (organizationId != null && !organizationId.trim().isEmpty()) {
                    payload.put("organization_id", organizationId.trim());
                }
                payload.put("record_type", recordType);
                payload.put("record_title", recordTitle);
                payload.put("date_of_record", dateOfRecord);
                payload.put("hospital_clinic", hospitalClinic);
                payload.put("description", description != null ? description : "");
                payload.put("file_name", fileName);
                payload.put("file_type", fileType);
                payload.put("file_size", fileSize);
                payload.put("file_url", fileUrl != null ? fileUrl : "");
                payload.put("storage_path", storagePath);
                payload.put("created_at", isoFormat.format(new Date()));

                String url = SupabaseConfig.SUPABASE_URL + "/rest/v1/medical_records";
                RequestBody body = RequestBody.create(payload.toString(), JSON_TYPE);

                UploadAttemptResult res = executePostJson(url, body, token);
                if (res.httpCode == 401 || isJwtExpiredBody(res.body)) {
                    String refreshed = SupabaseAuthHelper.refreshSessionSync(context);
                    if (refreshed != null && !refreshed.isEmpty()) {
                        res = executePostJson(url, body, refreshed);
                    }
                }

                Log.d(TAG, "Supabase medical_records insert HTTP " + res.httpCode + ": " + res.body);
                if (res.isSuccessful) {
                    MAIN_HANDLER_POST(() -> { if (callback != null) callback.onSuccess(); });
                } else {
                    postDbFailure(callback, buildHttpErrorMessage(res.httpCode, res.body));
                }
            } catch (IOException e) {
                postDbFailure(callback, classifyIoException(e));
            } catch (Exception e) {
                postDbFailure(callback, "Database save error: " + e.getMessage());
            }
        });
    }

    public static void createSignedUrl(String storagePath, int expiresInSeconds, SignedUrlCallback callback) {
        createSignedUrl(null, storagePath, expiresInSeconds, callback);
    }

    public static void createSignedUrl(Context context, String storagePath, int expiresInSeconds, SignedUrlCallback callback) {
        EXECUTOR.execute(() -> {
            String token = context != null
                    ? resolveBearerToken(new SessionManager(context.getApplicationContext()))
                    : SupabaseConfig.SUPABASE_ANON_KEY;
            String signedUrl = fetchSignedUrlSync(context, storagePath, expiresInSeconds, token);
            MAIN_HANDLER_POST(() -> {
                if (signedUrl != null) {
                    callback.onSuccess(signedUrl);
                } else {
                    callback.onFailure("Failed to generate authorized document URL for path: " + storagePath);
                }
            });
        });
    }

    private static String fetchSignedUrlSync(Context context, String storagePath, int expiresInSeconds, String token) {
        if (storagePath == null || storagePath.isEmpty()) return null;

        try {
            String signApiUrl = SupabaseConfig.SUPABASE_URL
                    + "/storage/v1/object/sign/"
                    + SupabaseConfig.BUCKET_NAME
                    + "/"
                    + storagePath;

            JSONObject jsonPayload = new JSONObject();
            jsonPayload.put("expiresIn", expiresInSeconds);
            RequestBody body = RequestBody.create(jsonPayload.toString(), JSON_TYPE);

            UploadAttemptResult res = executePostJson(signApiUrl, body, token);
            if ((res.httpCode == 401 || isJwtExpiredBody(res.body)) && context != null) {
                String refreshed = SupabaseAuthHelper.refreshSessionSync(context);
                if (refreshed != null && !refreshed.isEmpty()) {
                    res = executePostJson(signApiUrl, body, refreshed);
                }
            }

            if (res.isSuccessful && !res.body.isEmpty()) {
                JSONObject resObj = new JSONObject(res.body);
                String signedPath = resObj.optString("signedURL", null);
                if (signedPath != null && !signedPath.isEmpty()) {
                    return signedPath.startsWith("http")
                            ? signedPath
                            : (SupabaseConfig.SUPABASE_URL + "/storage/v1" + signedPath);
                }
            } else {
                Log.e(TAG, "Signed URL request failed. HTTP " + res.httpCode + ": " + res.body);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error fetching signed URL: " + e.getMessage(), e);
        }
        return null;
    }

    public static void deleteFile(String storagePath, DeleteCallback callback) {
        deleteFile(null, storagePath, callback);
    }

    public static void deleteFile(Context context, String storagePath, DeleteCallback callback) {
        if (storagePath == null || storagePath.isEmpty()) {
            if (callback != null) MAIN_HANDLER_POST(callback::onSuccess);
            return;
        }

        EXECUTOR.execute(() -> {
            try {
                String token = context != null
                        ? resolveBearerToken(new SessionManager(context.getApplicationContext()))
                        : SupabaseConfig.SUPABASE_ANON_KEY;

                String deleteUrl = SupabaseConfig.SUPABASE_URL
                        + "/storage/v1/object/"
                        + SupabaseConfig.BUCKET_NAME
                        + "/"
                        + storagePath;

                Request request = new Request.Builder()
                        .url(deleteUrl)
                        .addHeader("Authorization", "Bearer " + token)
                        .addHeader("apikey", SupabaseConfig.SUPABASE_ANON_KEY)
                        .delete()
                        .build();

                try (Response response = HTTP_CLIENT.newCall(request).execute()) {
                    if (response.isSuccessful() || response.code() == 404) {
                        Log.d(TAG, "Deleted storage object: " + storagePath);
                        if (callback != null) MAIN_HANDLER_POST(callback::onSuccess);
                    } else {
                        String err = "Failed to delete storage object (HTTP " + response.code() + ")";
                        Log.e(TAG, err);
                        if (callback != null) MAIN_HANDLER_POST(() -> callback.onFailure(err));
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error deleting file from Supabase Storage: " + e.getMessage(), e);
                if (callback != null) MAIN_HANDLER_POST(() -> callback.onFailure(e.getMessage()));
            }
        });
    }

    // =========================================================================
    // Internal HTTP, Validation & Error Classification Helpers
    // =========================================================================

    private static final class FileTooLargeException extends IOException {}

    private static final class UploadAttemptResult {
        final boolean isSuccessful;
        final int httpCode;
        final String body;

        UploadAttemptResult(boolean isSuccessful, int httpCode, String body) {
            this.isSuccessful = isSuccessful;
            this.httpCode = httpCode;
            this.body = body != null ? body : "";
        }
    }

    private static UploadAttemptResult executeUpload(String uploadUrl, byte[] fileBytes, String mimeType, String bearerToken)
            throws IOException {
        MediaType mediaType = MediaType.parse(mimeType);
        RequestBody requestBody = RequestBody.create(fileBytes, mediaType);

        Request request = new Request.Builder()
                .url(uploadUrl)
                .addHeader("Authorization", "Bearer " + bearerToken)
                .addHeader("apikey", SupabaseConfig.SUPABASE_ANON_KEY)
                .addHeader("Content-Type", mimeType)
                .addHeader("x-upsert", "false")
                .post(requestBody)
                .build();

        try (Response response = HTTP_CLIENT.newCall(request).execute()) {
            String responseBody = response.body() != null ? response.body().string() : "";
            return new UploadAttemptResult(response.isSuccessful(), response.code(), responseBody);
        }
    }

    private static UploadAttemptResult executePostJson(String url, RequestBody body, String bearerToken)
            throws IOException {
        Request request = new Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer " + bearerToken)
                .addHeader("apikey", SupabaseConfig.SUPABASE_ANON_KEY)
                .addHeader("Content-Type", "application/json")
                .addHeader("Prefer", "return=minimal")
                .post(body)
                .build();

        try (Response response = HTTP_CLIENT.newCall(request).execute()) {
            String responseBody = response.body() != null ? response.body().string() : "";
            return new UploadAttemptResult(response.isSuccessful(), response.code(), responseBody);
        }
    }

    private static String resolveBearerToken(SessionManager sm) {
        String userToken = sm.getSupabaseToken();
        if (userToken != null && !userToken.trim().isEmpty()) {
            return userToken.trim();
        }
        return SupabaseConfig.SUPABASE_ANON_KEY;
    }

    private static boolean isJwtExpiredBody(String body) {
        if (body == null) return false;
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("jwt expired") || lower.contains("invalidjwt") || lower.contains("token is expired");
    }

    static String classifyIoException(IOException e) {
        if (e instanceof UnknownHostException) {
            return "Unable to reach storage server (" + SupabaseConfig.SUPABASE_URL + "). Please verify your Supabase project URL and connection.";
        }
        if (e instanceof SocketTimeoutException) {
            return "Upload timed out while connecting to storage. Please check your connection and try again.";
        }
        if (e instanceof ConnectException || e instanceof SSLException) {
            return "Secure connection to storage server failed (" + e.getClass().getSimpleName() + "). Please try again.";
        }
        return "Connection error during upload: " + (e.getMessage() != null ? e.getMessage() : "Please try again.");
    }

    static String buildHttpErrorMessage(int httpCode, String body) {
        String lower = body != null ? body.toLowerCase(Locale.ROOT) : "";
        if (lower.contains("row-level security") || lower.contains("accessdenied")) {
            return "Permission denied by Supabase Row-Level Security (RLS) policy. Ensure you are signed in and storage policies allow uploads to your folder.";
        }
        switch (httpCode) {
            case 400:
                return "Invalid upload request or unsupported file format. " + extractServerMessage(body);
            case 401:
                return "Session expired or authentication required (HTTP 401). Please sign out and log in again.";
            case 403:
                return "Access denied by storage security policy (HTTP 403). " + extractServerMessage(body);
            case 404:
                return "Storage bucket '" + SupabaseConfig.BUCKET_NAME + "' was not found (HTTP 404).";
            case 409:
                return "A file with the same name already exists. Please try uploading again.";
            case 413:
                return "File size exceeds 10 MB limit.";
            default:
                if (httpCode >= 500) {
                    return "Storage server error (HTTP " + httpCode + "). Please try again shortly.";
                }
                return "Storage upload failed (HTTP " + httpCode + "). " + extractServerMessage(body);
        }
    }

    private static String extractServerMessage(String body) {
        if (body == null || body.trim().isEmpty()) return "";
        try {
            JSONObject obj = new JSONObject(body);
            if (obj.has("message")) return obj.getString("message");
            if (obj.has("error")) return obj.getString("error");
            if (obj.has("msg")) return obj.getString("msg");
        } catch (Exception ignored) {}
        return body.length() > 140 ? body.substring(0, 140) : body;
    }

    private static boolean isNetworkAvailable(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        Network active = cm.getActiveNetwork();
        if (active == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    static byte[] readBoundedBytes(InputStream inputStream, long maxBytes) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        long total = 0;
        int bytesRead;
        while ((bytesRead = inputStream.read(chunk)) != -1) {
            total += bytesRead;
            if (total > maxBytes) {
                throw new FileTooLargeException();
            }
            buffer.write(chunk, 0, bytesRead);
        }
        return buffer.toByteArray();
    }

    private static String extractExtension(String fileName, String mimeType) {
        if (fileName != null && fileName.contains(".")) {
            String ext = fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if ("pdf".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext)) {
                return ext;
            }
        }
        if (mimeType != null) {
            String lower = mimeType.toLowerCase(Locale.ROOT);
            if (lower.contains("pdf")) return "pdf";
            if (lower.contains("png")) return "png";
            if (lower.contains("jpeg") || lower.contains("jpg")) return "jpg";
        }
        return "pdf";
    }

    private static String normalizeMimeType(String mimeType, String extension) {
        if (mimeType != null && !mimeType.trim().isEmpty()) {
            String lower = mimeType.trim().toLowerCase(Locale.ROOT);
            if ("image/jpg".equals(lower)) return "image/jpeg";
            if ("application/pdf".equals(lower) || "image/jpeg".equals(lower) || "image/png".equals(lower)) {
                return lower;
            }
        }
        if ("png".equalsIgnoreCase(extension)) return "image/png";
        if ("jpg".equalsIgnoreCase(extension) || "jpeg".equalsIgnoreCase(extension)) return "image/jpeg";
        return "application/pdf";
    }

    private static void MAIN_HANDLER_POST(Runnable r) {
        if (mainHandler == null) {
            mainHandler = new Handler(Looper.getMainLooper());
        }
        mainHandler.post(r);
    }

    private static void postFailure(UploadCallback callback, String message) {
        MAIN_HANDLER_POST(() -> { if (callback != null) callback.onFailure(message); });
    }

    private static void postProgress(UploadCallback callback, int percent) {
        MAIN_HANDLER_POST(() -> { if (callback != null) callback.onProgress(percent); });
    }

    private static void postDbFailure(DbInsertCallback callback, String message) {
        MAIN_HANDLER_POST(() -> { if (callback != null) callback.onFailure(message); });
    }
}
