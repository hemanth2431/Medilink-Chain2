package com.example.medilinkchain;

import android.content.Intent;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

/**
 * EmailOtpActivity — Full-screen OTP verification screen.
 *
 * Usage:
 *   Intent i = new Intent(ctx, EmailOtpActivity.class);
 *   i.putExtra(EmailOtpActivity.EXTRA_EMAIL,   "user@example.com");
 *   i.putExtra(EmailOtpActivity.EXTRA_PURPOSE, "REGISTER"); // or "LOGIN"
 *   startActivityForResult(i, REQ_OTP);
 *
 * On verified: setResult(RESULT_OK)
 * On cancelled: setResult(RESULT_CANCELED)
 */
public class EmailOtpActivity extends AppCompatActivity {

    public static final String EXTRA_EMAIL   = "otp_email";
    public static final String EXTRA_PURPOSE = "otp_purpose";

    private static final long RESEND_COOLDOWN_MS = 60_000L; // 60 seconds

    private TextView  tvOtpEmail;
    private EditText  etOtp1, etOtp2, etOtp3, etOtp4, etOtp5, etOtp6;
    private RelativeLayout btnVerify;
    private TextView  textVerifyBtn;
    private TextView  tvResend;
    private TextView  tvTimer;
    private LinearLayout layoutLoading;
    private TextView  tvError;
    private TextView  btnBack;

    private String email;
    private String purpose;
    private CountDownTimer resendTimer;
    private boolean verified = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_email_otp);

        email   = getIntent().getStringExtra(EXTRA_EMAIL);
        purpose = getIntent().getStringExtra(EXTRA_PURPOSE);
        if (purpose == null) purpose = "AUTH";

        if (email == null || email.isEmpty()) {
            Toast.makeText(this, "Invalid email. Please go back.", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        initViews();
        setupOtpInputs();
        setupListeners();

        // Show the email hint
        tvOtpEmail.setText("Code sent to " + email);

        // Auto-send OTP on open
        sendOtp();
    }

    private void initViews() {
        tvOtpEmail    = findViewById(R.id.tvOtpEmail);
        etOtp1        = findViewById(R.id.etOtp1);
        etOtp2        = findViewById(R.id.etOtp2);
        etOtp3        = findViewById(R.id.etOtp3);
        etOtp4        = findViewById(R.id.etOtp4);
        etOtp5        = findViewById(R.id.etOtp5);
        etOtp6        = findViewById(R.id.etOtp6);
        btnVerify     = findViewById(R.id.btnVerify);
        textVerifyBtn = findViewById(R.id.textVerifyBtn);
        tvResend      = findViewById(R.id.tvResend);
        tvTimer       = findViewById(R.id.tvTimer);
        layoutLoading = findViewById(R.id.layoutOtpLoading);
        tvError       = findViewById(R.id.tvOtpError);
        btnBack       = findViewById(R.id.btnOtpBack);
    }

    private void setupOtpInputs() {
        EditText[] boxes = {etOtp1, etOtp2, etOtp3, etOtp4, etOtp5, etOtp6};
        for (int i = 0; i < boxes.length; i++) {
            final int idx = i;
            boxes[idx].addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
                @Override public void afterTextChanged(Editable s) {}
                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    clearError();
                    if (s.length() == 1 && idx < boxes.length - 1) {
                        boxes[idx + 1].requestFocus();
                    } else if (s.length() == 0 && idx > 0) {
                        boxes[idx - 1].requestFocus();
                    }
                    // Auto-submit when all 6 filled
                    if (getOtpCode().length() == 6) {
                        verifyOtp();
                    }
                }
            });
        }
    }

    private void setupListeners() {
        btnVerify.setOnClickListener(v -> verifyOtp());

        tvResend.setOnClickListener(v -> {
            clearOtp();
            clearError();
            sendOtp();
        });

        if (btnBack != null) {
            btnBack.setOnClickListener(v -> {
                setResult(RESULT_CANCELED);
                finish();
            });
        }
    }

    private String getOtpCode() {
        return etOtp1.getText().toString()
             + etOtp2.getText().toString()
             + etOtp3.getText().toString()
             + etOtp4.getText().toString()
             + etOtp5.getText().toString()
             + etOtp6.getText().toString();
    }

    private void clearOtp() {
        for (EditText et : new EditText[]{etOtp1, etOtp2, etOtp3, etOtp4, etOtp5, etOtp6}) {
            et.setText("");
        }
        etOtp1.requestFocus();
    }

    private void sendOtp() {
        showLoading(true, "Sending code…");
        setResendEnabled(false);
        startResendTimer();

        OtpHelper.sendOtp(email, purpose, new OtpHelper.OtpCallback() {
            @Override
            public void onSuccess(String message) {
                showLoading(false, "");
                Toast.makeText(EmailOtpActivity.this, message, Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onFailure(String errorMessage) {
                showLoading(false, "");
                showError(errorMessage);
                setResendEnabled(true);
                cancelTimer();
            }
        });
    }

    private void verifyOtp() {
        String code = getOtpCode();
        if (code.length() < 6) {
            showError("Please enter all 6 digits.");
            return;
        }

        showLoading(true, "Verifying…");
        clearError();

        OtpHelper.verifyOtp(email, code, purpose, new OtpHelper.VerifyCallback() {
            @Override
            public void onVerified(String verifiedEmail) {
                showLoading(false, "");
                verified = true;
                cancelTimer();
                Toast.makeText(EmailOtpActivity.this, "Email verified successfully!", Toast.LENGTH_SHORT).show();
                setResult(RESULT_OK);
                finish();
            }

            @Override
            public void onFailed(String errorMessage) {
                showLoading(false, "");
                clearOtp();
                showError(errorMessage);
            }
        });
    }

    // ── Timer ──────────────────────────────────────────────────────────────────

    private void startResendTimer() {
        cancelTimer();
        resendTimer = new CountDownTimer(RESEND_COOLDOWN_MS, 1000) {
            @Override
            public void onTick(long ms) {
                long secs = ms / 1000;
                runOnUiThread(() -> tvTimer.setText("Resend in " + secs + "s"));
            }

            @Override
            public void onFinish() {
                runOnUiThread(() -> {
                    tvTimer.setText("");
                    setResendEnabled(true);
                });
            }
        }.start();
    }

    private void cancelTimer() {
        if (resendTimer != null) {
            resendTimer.cancel();
            resendTimer = null;
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private void showLoading(boolean show, String msg) {
        if (layoutLoading != null) layoutLoading.setVisibility(show ? View.VISIBLE : View.GONE);
        btnVerify.setEnabled(!show);
    }

    private void showError(String msg) {
        if (tvError != null) {
            tvError.setVisibility(View.VISIBLE);
            tvError.setText(msg);
        }
    }

    private void clearError() {
        if (tvError != null) tvError.setVisibility(View.GONE);
    }

    private void setResendEnabled(boolean enabled) {
        if (tvResend != null) {
            tvResend.setEnabled(enabled);
            tvResend.setAlpha(enabled ? 1.0f : 0.4f);
        }
        if (!enabled && tvTimer != null) tvTimer.setText("");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelTimer();
    }
}
