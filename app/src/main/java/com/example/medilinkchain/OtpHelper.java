package com.example.medilinkchain;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * OtpHelper — Generates, sends, and verifies 6-digit email OTPs for MediLinkChain.
 *
 * Delivery pipeline:
 *   1. Gmail SMTP over SSL (smtp.gmail.com:465) — delivers to any recipient email.
 *   2. Gmail SMTP over STARTTLS (smtp.gmail.com:587) — fallback if port 465 is blocked.
 *   3. Resend HTTPS API (api.resend.com) — secondary fallback over HTTPS port 443.
 */
public class OtpHelper {

    private static final String TAG = "OtpHelper";

    private static final String SMTP_HOST = "smtp.gmail.com";
    private static final int SMTP_SSL_PORT = 465;
    private static final int SMTP_STARTTLS_PORT = 587;
    private static final int SOCKET_TIMEOUT_MS = 15_000;

    private static final String RESEND_API_URL = "https://api.resend.com/emails";
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");

    private static final long OTP_TTL_MS = 10 * 60 * 1000L; // 10 minutes
    private static final int MAX_ATTEMPTS = 5;

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build();

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, OtpRecord> OTP_STORE = new ConcurrentHashMap<>();

    private static final class OtpRecord {
        final String code;
        final long expiresAtMs;
        volatile boolean used;
        volatile int attempts;

        OtpRecord(String code, long expiresAtMs) {
            this.code = code;
            this.expiresAtMs = expiresAtMs;
            this.used = false;
            this.attempts = 0;
        }
    }

    public interface OtpCallback {
        void onSuccess(String message);
        void onFailure(String errorMessage);
    }

    public interface VerifyCallback {
        void onVerified(String email);
        void onFailed(String errorMessage);
    }

    /**
     * Generates and sends a 6-digit OTP to the given email address.
     *
     * @param email   destination email
     * @param purpose "REGISTER" | "LOGIN" | "AUTH"
     * @param cb      result callback on main thread
     */
    public static void sendOtp(String email, String purpose, OtpCallback cb) {
        if (email == null || !email.trim().contains("@")) {
            MAIN.post(() -> cb.onFailure("Please enter a valid email address."));
            return;
        }

        final String normalizedEmail = sanitizeHeaderValue(email.trim().toLowerCase(Locale.ROOT));
        final String normalizedPurpose = normalizePurpose(purpose);
        final String otpCode = String.format(Locale.US, "%06d", 100000 + RANDOM.nextInt(900000));
        final String storeKey = buildStoreKey(normalizedEmail, normalizedPurpose);

        OTP_STORE.put(storeKey, new OtpRecord(otpCode, System.currentTimeMillis() + OTP_TTL_MS));

        EXECUTOR.execute(() -> {
            String html = buildOtpEmailHtml(otpCode, normalizedPurpose);
            String subject = otpCode + " - Your MediLinkChain Verification Code";

            // 1. Try Gmail SMTP (works for every recipient email)
            Exception smtpError = null;
            if (isConfigured(BuildConfig.SMTP_USER) && isConfigured(BuildConfig.SMTP_PASS)) {
                try {
                    sendViaGmailSmtp(normalizedEmail, subject, html);
                    MAIN.post(() -> cb.onSuccess("Verification code sent to " + normalizedEmail));
                    return;
                } catch (Exception e) {
                    smtpError = e;
                    Log.w(TAG, "Gmail SMTP send failed: " + e.getMessage(), e);
                }
            }

            // 2. Fallback to Resend API over HTTPS
            Exception resendError = null;
            if (isConfigured(BuildConfig.RESEND_API_KEY)) {
                try {
                    sendViaResend(normalizedEmail, subject, html);
                    MAIN.post(() -> cb.onSuccess("Verification code sent to " + normalizedEmail));
                    return;
                } catch (Exception e) {
                    resendError = e;
                    Log.w(TAG, "Resend API fallback failed: " + e.getMessage(), e);
                }
            }

            // Both delivery methods failed — invalidate stored OTP and notify caller
            OTP_STORE.remove(storeKey);
            String msg = buildFailureMessage(smtpError, resendError);
            MAIN.post(() -> cb.onFailure(msg));
        });
    }

    /**
     * Verifies the 6-digit OTP code entered by the user.
     */
    public static void verifyOtp(String email, String otpCode, String purpose, VerifyCallback cb) {
        EXECUTOR.execute(() -> {
            if (email == null || otpCode == null) {
                MAIN.post(() -> cb.onFailed("Invalid verification request."));
                return;
            }

            String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
            String normalizedPurpose = normalizePurpose(purpose);
            String storeKey = buildStoreKey(normalizedEmail, normalizedPurpose);
            OtpRecord record = OTP_STORE.get(storeKey);

            if (record == null || record.used) {
                MAIN.post(() -> cb.onFailed("No active code found. Please tap Resend Code."));
                return;
            }

            if (System.currentTimeMillis() > record.expiresAtMs) {
                OTP_STORE.remove(storeKey);
                MAIN.post(() -> cb.onFailed("Verification code expired. Please request a new one."));
                return;
            }

            if (record.attempts >= MAX_ATTEMPTS) {
                OTP_STORE.remove(storeKey);
                MAIN.post(() -> cb.onFailed("Too many incorrect attempts. Please request a new code."));
                return;
            }

            byte[] expected = record.code.getBytes(StandardCharsets.UTF_8);
            byte[] provided = otpCode.trim().getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(expected, provided)) {
                record.used = true;
                OTP_STORE.remove(storeKey);
                MAIN.post(() -> cb.onVerified(normalizedEmail));
            } else {
                record.attempts++;
                int remaining = MAX_ATTEMPTS - record.attempts;
                String msg = remaining > 0
                        ? "Invalid verification code. " + remaining + " attempt(s) left."
                        : "Too many incorrect attempts. Please request a new code.";
                if (remaining <= 0) {
                    OTP_STORE.remove(storeKey);
                }
                MAIN.post(() -> cb.onFailed(msg));
            }
        });
    }

    private static void sendViaGmailSmtp(String recipient, String subject, String htmlBody) throws IOException {
        try {
            sendViaSmtpSsl(recipient, subject, htmlBody);
        } catch (IOException sslErr) {
            Log.w(TAG, "SMTP SSL (465) failed, trying STARTTLS (587): " + sslErr.getMessage());
            sendViaSmtpStartTls(recipient, subject, htmlBody);
        }
    }

    private static void sendViaSmtpSsl(String recipient, String subject, String htmlBody) throws IOException {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        try (Socket raw = factory.createSocket()) {
            raw.connect(new InetSocketAddress(SMTP_HOST, SMTP_SSL_PORT), SOCKET_TIMEOUT_MS);
            raw.setSoTimeout(SOCKET_TIMEOUT_MS);
            SSLSocket sslSocket = (SSLSocket) raw;
            sslSocket.startHandshake();
            executeSmtpConversation(sslSocket, recipient, subject, htmlBody);
        }
    }

    private static void sendViaSmtpStartTls(String recipient, String subject, String htmlBody) throws IOException {
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(SMTP_HOST, SMTP_STARTTLS_PORT), SOCKET_TIMEOUT_MS);
            plain.setSoTimeout(SOCKET_TIMEOUT_MS);

            BufferedReader reader = new BufferedReader(new InputStreamReader(plain.getInputStream(), StandardCharsets.UTF_8));
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(plain.getOutputStream(), StandardCharsets.UTF_8));

            expectCode(reader, 220);
            sendCommand(writer, "EHLO medilinkchain.local");
            expectCode(reader, 250);
            sendCommand(writer, "STARTTLS");
            expectCode(reader, 220);

            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket tlsSocket = (SSLSocket) factory.createSocket(plain, SMTP_HOST, SMTP_STARTTLS_PORT, true)) {
                tlsSocket.setSoTimeout(SOCKET_TIMEOUT_MS);
                tlsSocket.startHandshake();
                executeSmtpConversationAfterGreeting(tlsSocket, recipient, subject, htmlBody);
            }
        }
    }

    private static void executeSmtpConversation(Socket socket, String recipient, String subject, String htmlBody) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        expectCode(reader, 220);
        executeSmtpConversationAfterGreeting(socket, recipient, subject, htmlBody);
    }

    private static void executeSmtpConversationAfterGreeting(Socket socket, String recipient, String subject, String htmlBody) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

        String user = BuildConfig.SMTP_USER.trim();
        String pass = BuildConfig.SMTP_PASS.replace(" ", "").trim();

        sendCommand(writer, "EHLO medilinkchain.local");
        expectCode(reader, 250);

        sendCommand(writer, "AUTH LOGIN");
        expectCode(reader, 334);
        sendCommand(writer, Base64.encodeToString(user.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        expectCode(reader, 334);
        sendCommand(writer, Base64.encodeToString(pass.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        expectCode(reader, 235);

        sendCommand(writer, "MAIL FROM:<" + user + ">");
        expectCode(reader, 250);
        sendCommand(writer, "RCPT TO:<" + recipient + ">");
        expectCode(reader, 250, 251);

        sendCommand(writer, "DATA");
        expectCode(reader, 354);

        String message = buildMimeMessage(user, recipient, subject, htmlBody);
        writer.write(message);
        writer.write("\r\n.\r\n");
        writer.flush();
        expectCode(reader, 250);

        try {
            sendCommand(writer, "QUIT");
        } catch (IOException ignored) {
            // Mail is already accepted by server (250 OK)
        }
    }

    private static String buildMimeMessage(String sender, String recipient, String subject, String htmlBody) {
        String safeBody = dotStuff(htmlBody.replace("\r\n", "\n").replace("\n", "\r\n"));
        return "From: MediLinkChain <" + sender + ">\r\n"
                + "To: <" + recipient + ">\r\n"
                + "Subject: " + sanitizeHeaderValue(subject) + "\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/html; charset=UTF-8\r\n"
                + "\r\n"
                + safeBody;
    }

    private static String dotStuff(String text) {
        if (text.startsWith(".")) {
            text = "." + text;
        }
        return text.replace("\r\n.", "\r\n..");
    }

    private static void sendCommand(BufferedWriter writer, String command) throws IOException {
        writer.write(command);
        writer.write("\r\n");
        writer.flush();
    }

    private static void expectCode(BufferedReader reader, int... allowedCodes) throws IOException {
        StringBuilder full = new StringBuilder();
        int code = -1;
        String line;
        while ((line = reader.readLine()) != null) {
            full.append(line).append('\n');
            if (line.length() >= 3 && Character.isDigit(line.charAt(0))
                    && Character.isDigit(line.charAt(1)) && Character.isDigit(line.charAt(2))) {
                code = Integer.parseInt(line.substring(0, 3));
                if (line.length() == 3 || line.charAt(3) == ' ') {
                    break;
                }
            } else {
                break;
            }
        }
        for (int allowed : allowedCodes) {
            if (code == allowed) return;
        }
        throw new IOException("SMTP unexpected response (" + code + "): " + full.toString().trim());
    }

    private static void sendViaResend(String recipient, String subject, String htmlBody) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("from", "MediLinkChain <onboarding@resend.dev>");
        payload.put("to", new JSONArray().put(recipient));
        payload.put("subject", subject);
        payload.put("html", htmlBody);

        Request req = new Request.Builder()
                .url(RESEND_API_URL)
                .post(RequestBody.create(payload.toString(), JSON_TYPE))
                .addHeader("Authorization", "Bearer " + BuildConfig.RESEND_API_KEY.trim())
                .addHeader("Content-Type", "application/json")
                .build();

        try (Response res = HTTP.newCall(req).execute()) {
            String resBody = res.body() != null ? res.body().string() : "";
            Log.d(TAG, "Resend HTTP " + res.code() + ": " + resBody);
            if (!res.isSuccessful()) {
                throw new IOException(extractError(resBody, "Resend HTTP " + res.code()));
            }
        }
    }

    private static String buildOtpEmailHtml(String otp, String purpose) {
        String actionLabel = "REGISTER".equals(purpose) ? "complete your registration" : "sign in to your account";
        return "<!DOCTYPE html><html><body style=\"font-family:Arial,sans-serif;background:#f4f8ff;margin:0;padding:0;\">"
                + "<div style=\"max-width:480px;margin:32px auto;background:#ffffff;border-radius:16px;overflow:hidden;border:1px solid #dbeafe;\">"
                + "<div style=\"background:#1D4ED8;padding:28px 24px;text-align:center;\">"
                + "<h1 style=\"color:#ffffff;margin:0;font-size:22px;letter-spacing:0.5px;\">MediLinkChain</h1>"
                + "<p style=\"color:#BFDBFE;margin:6px 0 0;font-size:13px;\">Secure Healthcare Platform</p>"
                + "</div>"
                + "<div style=\"padding:28px 24px;\">"
                + "<h2 style=\"color:#1E293B;font-size:18px;margin:0 0 8px;\">Your Verification Code</h2>"
                + "<p style=\"color:#475569;font-size:14px;margin:0 0 20px;\">Use the 6-digit code below to " + actionLabel + ". It expires in <strong>10 minutes</strong>.</p>"
                + "<div style=\"background:#EFF6FF;border:2px solid #BFDBFE;border-radius:12px;padding:18px;text-align:center;margin-bottom:20px;\">"
                + "<span style=\"font-size:36px;font-weight:bold;color:#1D4ED8;letter-spacing:8px;\">" + otp + "</span>"
                + "</div>"
                + "<p style=\"color:#94A3B8;font-size:12px;text-align:center;margin:0;\">If you did not request this code, you can safely ignore this email.</p>"
                + "</div>"
                + "</div></body></html>";
    }

    private static String buildFailureMessage(Exception smtpError, Exception resendError) {
        if (smtpError != null && smtpError.getMessage() != null && smtpError.getMessage().contains("535")) {
            return "Email authentication failed. Please check SMTP credentials.";
        }
        if (smtpError != null || resendError != null) {
            return "Unable to deliver verification email. Please verify your internet connection and email address.";
        }
        return "Email service is not configured. Please contact support.";
    }

    private static String buildStoreKey(String email, String purpose) {
        return email + "|" + purpose;
    }

    private static String normalizePurpose(String purpose) {
        return (purpose == null || purpose.trim().isEmpty())
                ? "AUTH"
                : purpose.trim().toUpperCase(Locale.ROOT);
    }

    private static String sanitizeHeaderValue(String value) {
        return value.replace("\r", "").replace("\n", "");
    }

    private static boolean isConfigured(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String extractError(String resBody, String fallback) {
        try {
            JSONObject j = new JSONObject(resBody);
            if (j.has("message")) return j.getString("message");
            if (j.has("error")) return j.getString("error");
        } catch (Exception ignored) {}
        return fallback;
    }
}
