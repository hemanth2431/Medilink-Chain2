package com.example.medilinkchain;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FirebaseFirestore;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * SignupActivity — Patient Account Registration Screen for MediLinkChain.
 *
 * OTP Flow (Registration):
 *   1. User fills email + password → validation
 *   2. sendOtp(email, "REGISTER") called → Loading shown
 *   3. EmailOtpActivity launched for code entry
 *   4. On RESULT_OK → Firebase + Supabase account creation proceeds
 *   5. Session established → Dashboard navigation
 */
public class SignupActivity extends AppCompatActivity {

    private static final int REQUEST_OTP = 1001;

    private EditText signupEmail, signupPassword, signupConfirmPassword;
    private RelativeLayout signupBtn;
    private TextView textSignupBtn, loginBtn;
    private ImageView btnTogglePassword, btnToggleConfirmPassword;
    private RelativeLayout loadingOverlay;

    private FirebaseAuth auth;
    private SessionManager sessionManager;
    private boolean isPasswordVisible = false;
    private boolean isConfirmPasswordVisible = false;

    // Held across OTP screen
    private String pendingEmail;
    private String pendingPassword;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_signup);

        auth = FirebaseAuth.getInstance();
        sessionManager = new SessionManager(this);

        initViews();
        disableAutofillAndClearFields();
        setupListeners();
    }

    private void initViews() {
        signupEmail              = findViewById(R.id.signupEmail);
        signupPassword           = findViewById(R.id.signupPassword);
        signupConfirmPassword    = findViewById(R.id.signupConfirmPassword);
        signupBtn                = findViewById(R.id.signupBtn);
        textSignupBtn            = findViewById(R.id.textSignupBtn);
        loginBtn                 = findViewById(R.id.loginBtn);
        btnTogglePassword        = findViewById(R.id.btn_toggle_password);
        btnToggleConfirmPassword = findViewById(R.id.btn_toggle_confirm_password);
        loadingOverlay           = findViewById(R.id.loadingOverlay);
    }

    private void disableAutofillAndClearFields() {
        EditText[] fields = new EditText[] { signupEmail, signupPassword, signupConfirmPassword };
        for (EditText field : fields) {
            if (field != null) {
                field.setText("");
                field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                field.clearFocus();
            }
        }
    }

    private void setupListeners() {
        // Toggle Password Visibility
        if (btnTogglePassword != null) {
            btnTogglePassword.setOnClickListener(v -> {
                isPasswordVisible = !isPasswordVisible;
                if (isPasswordVisible) {
                    signupPassword.setInputType(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                    btnTogglePassword.setImageResource(R.drawable.ic_eye_custom);
                    btnTogglePassword.setColorFilter(getColor(R.color.colorAccentBlue));
                } else {
                    signupPassword.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                    btnTogglePassword.setImageResource(R.drawable.ic_eye_off);
                    btnTogglePassword.setColorFilter(getColor(R.color.colorTextDarkMuted));
                }
                signupPassword.setSelection(signupPassword.getText().length());
            });
        }

        // Toggle Confirm Password Visibility
        if (btnToggleConfirmPassword != null) {
            btnToggleConfirmPassword.setOnClickListener(v -> {
                isConfirmPasswordVisible = !isConfirmPasswordVisible;
                if (isConfirmPasswordVisible) {
                    signupConfirmPassword.setInputType(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                    btnToggleConfirmPassword.setImageResource(R.drawable.ic_eye_custom);
                    btnToggleConfirmPassword.setColorFilter(getColor(R.color.colorAccentBlue));
                } else {
                    signupConfirmPassword.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                    btnToggleConfirmPassword.setImageResource(R.drawable.ic_eye_off);
                    btnToggleConfirmPassword.setColorFilter(getColor(R.color.colorTextDarkMuted));
                }
                signupConfirmPassword.setSelection(signupConfirmPassword.getText().length());
            });
        }

        // Sign In link
        if (loginBtn != null) {
            loginBtn.setOnClickListener(v -> {
                startActivity(new Intent(SignupActivity.this, LoginActivity.class));
                finish();
            });
        }

        // Create Account — triggers OTP flow
        if (signupBtn != null) {
            signupBtn.setOnClickListener(v -> handleSignup());
        }
    }

    // ──────────────────────────────────────────────────────────────────────────
    // STEP 1 — Validate fields → Send OTP
    // ──────────────────────────────────────────────────────────────────────────

    private void handleSignup() {
        String email           = signupEmail.getText().toString().trim();
        String password        = signupPassword.getText().toString().trim();
        String confirmPassword = signupConfirmPassword.getText().toString().trim();

        // Email validation
        if (email.isEmpty()) {
            signupEmail.setError("Email address is required");
            signupEmail.requestFocus();
            return;
        }
        if (!email.contains("@") || !email.contains(".")) {
            signupEmail.setError("Please enter a valid email address");
            signupEmail.requestFocus();
            return;
        }

        // Password validation
        if (password.isEmpty()) {
            signupPassword.setError("Password is required");
            signupPassword.requestFocus();
            return;
        }
        if (password.length() < 6) {
            signupPassword.setError("Password must be at least 6 characters long");
            signupPassword.requestFocus();
            return;
        }

        // Confirm password validation
        if (confirmPassword.isEmpty()) {
            signupConfirmPassword.setError("Please confirm your password");
            signupConfirmPassword.requestFocus();
            return;
        }
        if (!password.equals(confirmPassword)) {
            signupConfirmPassword.setError("Passwords do not match");
            signupConfirmPassword.requestFocus();
            return;
        }

        // Stash for use after OTP succeeds
        pendingEmail    = email;
        pendingPassword = password;

        // EmailOtpActivity auto-sends the OTP on open — just launch it
        Intent otpIntent = new Intent(SignupActivity.this, EmailOtpActivity.class);
        otpIntent.putExtra(EmailOtpActivity.EXTRA_EMAIL, email);
        otpIntent.putExtra(EmailOtpActivity.EXTRA_PURPOSE, "REGISTER");
        startActivityForResult(otpIntent, REQUEST_OTP);
    }

    // ──────────────────────────────────────────────────────────────────────────
    // STEP 2 — OTP verified → Proceed with account creation
    // ──────────────────────────────────────────────────────────────────────────

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_OTP) {
            if (resultCode == RESULT_OK) {
                // Email verified — now create accounts
                if (pendingEmail != null && pendingPassword != null) {
                    showLoading(true);
                    SupabaseAuthHelper.signUp(pendingEmail, pendingPassword, "PATIENT", new SupabaseAuthHelper.AuthCallback() {
                        @Override
                        public void onSuccess(@NonNull SupabaseAuthHelper.AuthResult result) {
                            completeFirebaseAndFirestoreSignup(pendingEmail, pendingPassword, result);
                        }

                        @Override
                        public void onFailure(@NonNull String errorMessage, boolean isDuplicateEmail) {
                            if (isDuplicateEmail) {
                                showLoading(false);
                                Toast.makeText(SignupActivity.this,
                                        "An account with this email address already exists. Please sign in instead.",
                                        Toast.LENGTH_LONG).show();
                            } else {
                                completeFirebaseAndFirestoreSignup(pendingEmail, pendingPassword, null);
                            }
                        }
                    });
                }
            } else {
                // User cancelled or failed OTP — stay on signup
                Toast.makeText(this, "Email verification cancelled. Please try again.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void completeFirebaseAndFirestoreSignup(String email, String password, SupabaseAuthHelper.AuthResult supabaseResult) {
        auth.createUserWithEmailAndPassword(email, password)
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful() && auth.getCurrentUser() != null) {
                        FirebaseUser user = auth.getCurrentUser();
                        String uid = user.getUid();
                        FirebaseFirestore db = FirebaseFirestore.getInstance();

                        String patientId = "MLC" + uid.substring(0, Math.min(uid.length(), 8)).toUpperCase();

                        Map<String, Object> userData = new HashMap<>();
                        userData.put("patientId", patientId);
                        userData.put("email", email);
                        userData.put("role", "patient");
                        userData.put("status", "ACTIVE");
                        userData.put("emailVerified", true);
                        userData.put("profileComplete", false);
                        userData.put("createdAt", new Date());
                        if (supabaseResult != null && !supabaseResult.userId.isEmpty()) {
                            userData.put("supabaseUid", supabaseResult.userId);
                        }

                        db.collection("users").document(uid).set(userData)
                                .addOnCompleteListener(dbTask -> {
                                    // Organization member entry
                                    String memberId = "member_" + uid;
                                    Map<String, Object> memberData = new HashMap<>();
                                    memberData.put("id", memberId);
                                    memberData.put("userId", uid);
                                    memberData.put("email", email);
                                    memberData.put("organizationId", OrganizationRepository.DEFAULT_ORG_ID);
                                    memberData.put("role", "PATIENT");
                                    memberData.put("status", "ACTIVE");
                                    memberData.put("createdAt", new Date());
                                    memberData.put("createdBy", uid);

                                    db.collection("organization_members").document(memberId).set(memberData);

                                    if (supabaseResult != null && supabaseResult.sessionAvailable) {
                                        sessionManager.saveSupabaseSession(supabaseResult.accessToken, supabaseResult.refreshToken, supabaseResult.userId);
                                    }

                                    boolean hasValidSession = (supabaseResult != null && supabaseResult.sessionAvailable)
                                            || auth.getCurrentUser() != null;

                                    if (supabaseResult != null && !supabaseResult.sessionAvailable && auth.getCurrentUser() == null) {
                                        showLoading(false);
                                        new MaterialAlertDialogBuilder(SignupActivity.this)
                                                .setTitle("Account Created")
                                                .setMessage("Your account has been created successfully, but your login session is not yet active. Please log in using your email and password.")
                                                .setPositiveButton("Go to Login", (dialog, which) -> {
                                                    Intent intent = new Intent(SignupActivity.this, LoginActivity.class);
                                                    intent.putExtra("email", email);
                                                    startActivity(intent);
                                                    finish();
                                                })
                                                .setCancelable(false)
                                                .show();
                                        return;
                                    }

                                    sessionManager.createLoginSession(
                                            email,
                                            RolePermissionManager.ROLE_PATIENT,
                                            OrganizationRepository.DEFAULT_ORG_ID,
                                            "ACTIVE",
                                            "APPROVED"
                                    );

                                    AuditLogManager.log(
                                            OrganizationRepository.DEFAULT_ORG_ID,
                                            uid, email, "PATIENT",
                                            "SIGNUP_SUCCESS", "AUTH", uid,
                                            "New patient account created with OTP verification: " + email
                                    );

                                    showLoading(false);
                                    Toast.makeText(SignupActivity.this,
                                            "Account created successfully! Welcome to MediLinkChain.",
                                            Toast.LENGTH_SHORT).show();

                                    Intent intent = new Intent(SignupActivity.this, CompleteProfileActivity.class);
                                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                                    startActivity(intent);
                                    finish();
                                });
                    } else {
                        showLoading(false);
                        Exception exp = task.getException();
                        if (exp instanceof FirebaseAuthUserCollisionException) {
                            Toast.makeText(SignupActivity.this,
                                    "An account with this email address already exists. Please sign in instead.",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            String error = exp != null ? exp.getMessage() : "Registration failed";
                            Toast.makeText(SignupActivity.this, "Error: " + error, Toast.LENGTH_LONG).show();
                        }
                    }
                });
    }

    private void showLoading(boolean show) {
        if (loadingOverlay != null) {
            loadingOverlay.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (signupBtn != null) {
            signupBtn.setEnabled(!show);
        }
    }
}
