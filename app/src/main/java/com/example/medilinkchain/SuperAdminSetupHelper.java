package com.example.medilinkchain;

import android.util.Log;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SuperAdminSetupHelper — Manages Super Admin identity metadata and Firestore profile synchronization.
 *
 * Security: No password is ever hardcoded or stored in application source code.
 * Authentication uses Firebase Auth signInWithEmailAndPassword; once authenticated,
 * this helper ensures the Super Admin's Firestore role records exist in profiles,
 * organization_members, and users.
 */
public class SuperAdminSetupHelper {

    private static final String TAG = "SuperAdminSetup";

    public static final String SUPER_ADMIN_EMAIL = "hemanthreddyp5046.sse@saveetha.com";
    public static final String SUPER_ADMIN_NAME = "Hemanth Reddy";

    public interface SetupCallback {
        void onComplete(boolean alreadyExists, String message);
        void onError(String error);
    }

    /**
     * Checks Firestore for an active Super Admin profile and ensures the currently
     * authenticated Super Admin user's role documents are synchronized.
     */
    public static void bootstrapIfNeeded(SetupCallback callback) {
        FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
        if (currentUser != null && currentUser.getEmail() != null
                && SUPER_ADMIN_EMAIL.equalsIgnoreCase(currentUser.getEmail())) {
            writeSuperAdminFirestoreProfile(currentUser.getUid(), currentUser.getEmail(), callback);
            return;
        }

        FirebaseFirestore.getInstance().collection("profiles")
                .whereEqualTo("role", "SUPER_ADMIN")
                .whereEqualTo("email", SUPER_ADMIN_EMAIL)
                .limit(1)
                .get()
                .addOnSuccessListener(querySnapshot -> {
                    boolean exists = querySnapshot != null && !querySnapshot.isEmpty();
                    if (callback != null) {
                        callback.onComplete(exists, exists
                                ? "Super Admin account configured."
                                : "Super Admin profile will sync upon sign-in.");
                    }
                })
                .addOnFailureListener(e -> {
                    Log.w(TAG, "Super Admin profile lookup notice: " + e.getMessage());
                    if (callback != null) {
                        callback.onComplete(false, "Lookup deferred.");
                    }
                });
    }

    /**
     * Synchronizes SUPER_ADMIN role documents in Firestore for an already-authenticated user.
     */
    public static void syncAuthenticatedSuperAdminProfile(String uid, String email) {
        if (uid == null || uid.isEmpty()) return;
        String effectiveEmail = (email != null && !email.isEmpty()) ? email : SUPER_ADMIN_EMAIL;
        writeSuperAdminFirestoreProfile(uid, effectiveEmail, null);
    }

    private static void writeSuperAdminFirestoreProfile(String uid, String email, SetupCallback callback) {
        FirebaseFirestore db = FirebaseFirestore.getInstance();

        Map<String, Object> profile = new HashMap<>();
        profile.put("id", uid);
        profile.put("email", email);
        profile.put("full_name", SUPER_ADMIN_NAME);
        profile.put("role", "SUPER_ADMIN");
        profile.put("status", "ACTIVE");
        profile.put("updated_at", new Date());

        db.collection("profiles").document(uid)
                .set(profile, SetOptions.merge())
                .addOnSuccessListener(aVoid -> {
                    Map<String, Object> member = new HashMap<>();
                    member.put("id", "member_" + uid);
                    member.put("userId", uid);
                    member.put("user_id", uid);
                    member.put("email", email);
                    member.put("fullName", SUPER_ADMIN_NAME);
                    member.put("role", "SUPER_ADMIN");
                    member.put("status", "ACTIVE");
                    member.put("organizationId", OrganizationRepository.DEFAULT_ORG_ID);
                    member.put("is_primary_admin", true);
                    member.put("isPrimaryAdmin", true);
                    member.put("updatedAt", new Date());
                    member.put("createdBy", uid);

                    List<String> perms = new ArrayList<>();
                    perms.add("MANAGE_HOSPITALS");
                    perms.add("MANAGE_ADMINS");
                    perms.add("MANAGE_DOCTORS");
                    perms.add("MANAGE_PATIENTS");
                    perms.add("VIEW_ALL_DATA");
                    perms.add("SYSTEM_MONITORING");
                    perms.add("AUDIT_LOGS");
                    member.put("adminPermissions", perms);

                    db.collection("organization_members").document("member_" + uid)
                            .set(member, SetOptions.merge());

                    Map<String, Object> userDoc = new HashMap<>();
                    userDoc.put("email", email);
                    userDoc.put("fullName", SUPER_ADMIN_NAME);
                    userDoc.put("name", SUPER_ADMIN_NAME);
                    userDoc.put("role", "SUPER_ADMIN");
                    userDoc.put("status", "ACTIVE");
                    userDoc.put("organizationId", OrganizationRepository.DEFAULT_ORG_ID);
                    userDoc.put("updatedAt", new Date());

                    db.collection("users").document(uid).set(userDoc, SetOptions.merge());

                    Log.d(TAG, "Super Admin Firestore profile synchronized for UID: " + uid);
                    if (callback != null) {
                        callback.onComplete(true, "Super Admin profile synchronized.");
                    }
                })
                .addOnFailureListener(e -> {
                    Log.w(TAG, "Failed to sync Super Admin profile: " + e.getMessage());
                    if (callback != null) {
                        callback.onError("Failed to sync profile: " + e.getMessage());
                    }
                });
    }
}
