package com.example.medilinkchain;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.firebase.auth.FirebaseAuth;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Real-device end-to-end UI, navigation, back-arrow, and WindowInsets verification
 * across Patient, Doctor, Hospital Admin, and Super Admin portals on Android 15.
 */
@RunWith(AndroidJUnit4.class)
public class AllPortalsUiAndNavigationTest {

    private Context targetContext;
    private Map<String, ?> savedSessionSnapshot;

    @Before
    public void saveSessionState() {
        targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = targetContext.getSharedPreferences("MediLinkSession", Context.MODE_PRIVATE);
        savedSessionSnapshot = prefs.getAll();
    }

    @After
    public void restoreSessionState() {
        if (targetContext == null || savedSessionSnapshot == null) return;
        SharedPreferences prefs = targetContext.getSharedPreferences("MediLinkSession", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit().clear();
        for (Map.Entry<String, ?> entry : savedSessionSnapshot.entrySet()) {
            Object val = entry.getValue();
            if (val instanceof String) editor.putString(entry.getKey(), (String) val);
            else if (val instanceof Boolean) editor.putBoolean(entry.getKey(), (Boolean) val);
            else if (val instanceof Integer) editor.putInt(entry.getKey(), (Integer) val);
            else if (val instanceof Long) editor.putLong(entry.getKey(), (Long) val);
            else if (val instanceof Float) editor.putFloat(entry.getKey(), (Float) val);
        }
        editor.commit();
    }

    @Test
    public void verifyPatientDashboardSecurityBannerRemovedInLayoutAndLive() {
        // 1. Structural layout check (runs regardless of auth state)
        View inflated = LayoutInflater.from(targetContext).inflate(
                R.layout.activity_dashboard, new FrameLayout(targetContext), false);
        List<String> layoutTexts = new ArrayList<>();
        collectAllText(inflated, layoutTexts);
        for (String t : layoutTexts) {
            assertFalse("Security banner headline must be removed",
                    t.toLowerCase().contains("your data is 100% secure"));
            assertFalse("Security banner subtitle must be removed",
                    t.toLowerCase().contains("protected with end-to-end encryption"));
        }
        assertNotNull(inflated.findViewById(R.id.emergencyLayout));
        assertNotNull(inflated.findViewById(R.id.medicalRecordsLayout));
        assertNotNull(inflated.findViewById(R.id.prescriptionsLayout));
        assertNotNull(inflated.findViewById(R.id.medicineManagementLayout));
        assertNotNull(inflated.findViewById(R.id.viewRecordsLayout));
        assertNotNull(inflated.findViewById(R.id.healthRiskLayout));
        assertNotNull(inflated.findViewById(R.id.hospitalLayout));
        assertNotNull(inflated.findViewById(R.id.notificationBtn));
        assertNotNull(inflated.findViewById(R.id.menuBtn));
        assertNotNull(inflated.findViewById(R.id.drawerUserName));
        assertNotNull(inflated.findViewById(R.id.drawerPatientId));

        // 2. Live Activity check if user session is signed in
        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            new SessionManager(targetContext).createLoginSession("patient@test.local", "PATIENT");
            try (ActivityScenario<DashboardActivity> scenario = ActivityScenario.launch(DashboardActivity.class)) {
                scenario.onActivity(activity -> {
                    int statusBarHeight = getStatusBarHeight(activity);
                    View menuBtn = activity.findViewById(R.id.menuBtn);
                    int[] loc = new int[2];
                    menuBtn.getLocationOnScreen(loc);
                    assertTrue("Dashboard menuBtn must clear status bar", loc[1] >= statusBarHeight - 2);
                    assertTrue("notificationBtn must have click listener",
                            activity.findViewById(R.id.notificationBtn).hasOnClickListeners());
                });
            }
        }
    }

    @Test
    public void verifyEmergencyQrBackArrowLayoutAndLiveBehavior() {
        View inflated = LayoutInflater.from(targetContext).inflate(
                R.layout.activity_emergency, new FrameLayout(targetContext), false);
        assertTrue("activity_emergency root must opt into fitsSystemWindows", inflated.getFitsSystemWindows());
        View backBtnLayout = inflated.findViewById(R.id.backBtn);
        assertNotNull(backBtnLayout);
        assertTrue(backBtnLayout.isClickable());

        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            try (ActivityScenario<EmergencyActivity> scenario = ActivityScenario.launch(EmergencyActivity.class)) {
                scenario.onActivity(activity -> {
                    View backBtn = activity.findViewById(R.id.backBtn);
                    assertNotNull(backBtn);
                    int min48dp = Math.round(48f * activity.getResources().getDisplayMetrics().density);
                    assertTrue("backBtn width >= 48dp", backBtn.getWidth() >= min48dp - 2);
                    assertTrue("backBtn height >= 48dp", backBtn.getHeight() >= min48dp - 2);

                    int statusBarHeight = getStatusBarHeight(activity);
                    int[] loc = new int[2];
                    backBtn.getLocationOnScreen(loc);
                    assertTrue("Emergency backBtn must clear status bar", loc[1] >= statusBarHeight - 2);

                    backBtn.performClick();
                    assertTrue("Clicking backBtn must finish EmergencyActivity", activity.isFinishing());
                });
            }
        }
    }

    @Test
    public void verifyLoginAndCommonNavigation() {
        try (ActivityScenario<LoginActivity> scenario = ActivityScenario.launch(LoginActivity.class)) {
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.tabSignIn).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.tabRegister).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.loginBtn).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.btnCreateAccount).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.text_forgot_password).hasOnClickListeners());
            });
        }
    }

    @Test
    public void verifyPatientPortalScreensAndBackArrows() {
        new SessionManager(targetContext).createLoginSession("patient@test.local", "PATIENT");

        verifyBackArrowCloses(MedicalRecordActivity.class, R.id.backBtn);
        verifyBackArrowCloses(ViewRecordsActivity.class, R.id.backBtn);
        verifyBackArrowCloses(PrescriptionListActivity.class, R.id.backBtn);
        verifyBackArrowCloses(AddPrescriptionActivity.class, R.id.backBtn);
        verifyBackArrowCloses(MedicineDashboardActivity.class, R.id.backBtn);
        verifyBackArrowCloses(AddEditMedicineActivity.class, R.id.backBtn);
        verifyBackArrowCloses(HealthAssessmentActivity.class, R.id.backBtn);
        verifyBackArrowCloses(HealthAssessmentHistoryActivity.class, R.id.backBtn);
        verifyBackArrowCloses(HospitalActivity.class, R.id.backArrow);
        verifyBackArrowCloses(SettingsActivity.class, R.id.backArrow);

        // Verify Medicine refreshBtn & Assessment History button visibility/presence
        try (ActivityScenario<MedicineDashboardActivity> scenario = ActivityScenario.launch(MedicineDashboardActivity.class)) {
            scenario.onActivity(activity -> {
                View refreshBtn = activity.findViewById(R.id.refreshBtn);
                assertNotNull(refreshBtn);
                assertEquals(View.VISIBLE, refreshBtn.getVisibility());
                assertTrue(refreshBtn.hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.fabAddMedicine).hasOnClickListeners());
            });
        }

        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            verifyBackArrowCloses(ProfileActivity.class, R.id.backArrow);
            verifyBackArrowCloses(EditProfileActivity.class, R.id.backArrow);
        }
    }

    @Test
    public void verifyDoctorPortalScreensAndButtons() {
        new SessionManager(targetContext).createLoginSession(
                "doctor@test.local", "Dr Test", RolePermissionManager.ROLE_DOCTOR,
                OrganizationRepository.DEFAULT_ORG_ID, "MediLink Central", "MLC01",
                false, "DOC-MLC01-2026-001", "ACTIVE", "APPROVED"
        );

        try (ActivityScenario<DoctorDashboardActivity> scenario = ActivityScenario.launch(DoctorDashboardActivity.class)) {
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.cardScanPatientQR).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.cardDoctorProfile).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.cardDoctorTiming).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.cardHospitalPatients).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.doctorLogoutBtn).hasOnClickListeners());

                int statusBarHeight = getStatusBarHeight(activity);
                int[] loc = new int[2];
                activity.findViewById(R.id.doctorLogoutBtn).getLocationOnScreen(loc);
                assertTrue("DoctorDashboard logout button clears status bar", loc[1] >= statusBarHeight - 2);
            });
        }

        try (ActivityScenario<DoctorScanActivity> scenario = ActivityScenario.launch(DoctorScanActivity.class)) {
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.btnToggleFlashlight).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.btnImportGallery).hasOnClickListeners());
                assertTrue(activity.findViewById(R.id.securityShield).hasOnClickListeners());
                View backArrow = activity.findViewById(R.id.backArrow);
                assertNotNull(backArrow);
                int statusBarHeight = getStatusBarHeight(activity);
                int[] loc = new int[2];
                backArrow.getLocationOnScreen(loc);
                assertTrue("DoctorScan backArrow clears status bar", loc[1] >= statusBarHeight - 2);
                backArrow.performClick();
                assertTrue(activity.isFinishing());
            });
        }

        verifyBackArrowCloses(DoctorHospitalPatientsActivity.class, R.id.btnBack);
        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            verifyBackArrowCloses(DoctorProfileActivity.class, R.id.btnBack);
            verifyBackArrowCloses(DoctorTimingActivity.class, R.id.btnBack);
        }
    }

    @Test
    public void verifyHospitalAndSuperAdminScreensAndButtons() {
        new SessionManager(targetContext).createLoginSession(
                "superadmin@test.local", "Super Admin", RolePermissionManager.ROLE_SUPER_ADMIN,
                OrganizationRepository.DEFAULT_ORG_ID, "Global Network", "MLC",
                true, "SA001", "ACTIVE", "APPROVED"
        );

        try (ActivityScenario<HospitalManagementActivity> scenario = ActivityScenario.launch(HospitalManagementActivity.class)) {
            scenario.onActivity(activity -> {
                View btnAddAdmin = activity.findViewById(R.id.btnAddAdmin);
                View btnAddHospital = activity.findViewById(R.id.btnAddHospital);
                View btnTabHospitals = activity.findViewById(R.id.btnTabHospitals);
                View btnTabAdmins = activity.findViewById(R.id.btnTabAdmins);
                View btnBack = activity.findViewById(R.id.btnBack);

                assertTrue(btnAddAdmin.hasOnClickListeners());
                assertTrue(btnAddHospital.hasOnClickListeners());
                assertTrue(btnTabHospitals.hasOnClickListeners());
                assertTrue(btnTabAdmins.hasOnClickListeners());

                int statusBarHeight = getStatusBarHeight(activity);
                int[] loc = new int[2];
                btnBack.getLocationOnScreen(loc);
                assertTrue("HospitalManagement btnBack clears status bar", loc[1] >= statusBarHeight - 2);
                btnBack.performClick();
                assertTrue(activity.isFinishing());
            });
        }

        verifyBackArrowCloses(AdminManagementActivity.class, R.id.btnBack);
        verifyBackArrowCloses(DoctorManagementActivity.class, R.id.btnBack);
        verifyBackArrowCloses(PatientManagementActivity.class, R.id.btnBack);
        verifyBackArrowCloses(SuperAdminUserManagementActivity.class, R.id.btnBack);
        verifyBackArrowCloses(SystemMonitoringActivity.class, R.id.btnBack);
        verifyBackArrowCloses(AuditLogActivity.class, R.id.btnBack);
        verifyBackArrowCloses(OrganizationSettingsActivity.class, R.id.btnBack);
    }

    private <T extends Activity> void verifyBackArrowCloses(Class<T> clazz, int backViewId) {
        try (ActivityScenario<T> scenario = ActivityScenario.launch(clazz)) {
            scenario.onActivity(activity -> {
                View back = activity.findViewById(backViewId);
                assertNotNull("Back view missing on " + clazz.getSimpleName(), back);
                assertTrue("Back view must be clickable on " + clazz.getSimpleName(), back.isClickable());
                int statusBarHeight = getStatusBarHeight(activity);
                int[] loc = new int[2];
                back.getLocationOnScreen(loc);
                assertTrue("Back view on " + clazz.getSimpleName() + " (" + loc[1] + ") must clear status bar (" + statusBarHeight + ")",
                        loc[1] >= statusBarHeight - 2);
                back.performClick();
                assertTrue("Clicking back must finish " + clazz.getSimpleName(), activity.isFinishing());
            });
        }
    }

    private static int getStatusBarHeight(Activity activity) {
        int resId = activity.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? activity.getResources().getDimensionPixelSize(resId) : 0;
    }

    private static void collectAllText(View view, List<String> out) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null) out.add(text.toString());
        } else if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectAllText(vg.getChildAt(i), out);
            }
        }
    }
}
