package com.example.medilinkchain;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Unit tests for RolePermissionManager covering RBAC boundaries, role hierarchy, and privilege escalation prevention.
 */
public class RolePermissionManagerTest {

    @Test
    public void superAdminHasAllPermissionsAndManagementGates() {
        assertTrue(RolePermissionManager.canManageHospitals(RolePermissionManager.ROLE_SUPER_ADMIN));
        assertTrue(RolePermissionManager.canManageAdmins(RolePermissionManager.ROLE_SUPER_ADMIN));
        assertTrue(RolePermissionManager.canManageOrganization(RolePermissionManager.ROLE_SUPER_ADMIN));
        assertTrue(RolePermissionManager.isAdministrativeRole(RolePermissionManager.ROLE_SUPER_ADMIN));

        for (String perm : RolePermissionManager.ALL_PERMISSIONS) {
            assertTrue("SUPER_ADMIN should have " + perm,
                    RolePermissionManager.hasPermission(RolePermissionManager.ROLE_SUPER_ADMIN, null, perm));
        }
    }

    @Test
    public void hospitalAdminCannotManageHospitalsAdminsOrOrganization() {
        assertFalse(RolePermissionManager.canManageHospitals(RolePermissionManager.ROLE_HOSPITAL_ADMIN));
        assertFalse(RolePermissionManager.canManageAdmins(RolePermissionManager.ROLE_HOSPITAL_ADMIN));
        assertFalse(RolePermissionManager.canManageOrganization(RolePermissionManager.ROLE_HOSPITAL_ADMIN));
        assertTrue(RolePermissionManager.isAdministrativeRole(RolePermissionManager.ROLE_HOSPITAL_ADMIN));

        assertTrue(RolePermissionManager.hasPermission(
                RolePermissionManager.ROLE_HOSPITAL_ADMIN, null, RolePermissionManager.PERM_DOCTOR_INVITE));
        assertFalse(RolePermissionManager.hasPermission(
                RolePermissionManager.ROLE_HOSPITAL_ADMIN, Collections.emptyList(), RolePermissionManager.PERM_HOSPITAL_CREATE));
        assertFalse(RolePermissionManager.hasPermission(
                RolePermissionManager.ROLE_HOSPITAL_ADMIN, Collections.emptyList(), RolePermissionManager.PERM_ADMIN_CREATE));
    }

    @Test
    public void doctorAndPatientCannotEscalateToAdminPermissions() {
        String[] nonAdmins = {RolePermissionManager.ROLE_DOCTOR, RolePermissionManager.ROLE_PATIENT, null, "", "UNKNOWN"};
        for (String role : nonAdmins) {
            assertFalse("Role " + role + " must not be administrative",
                    RolePermissionManager.isAdministrativeRole(role));
            assertFalse("Role " + role + " must not manage hospitals",
                    RolePermissionManager.canManageHospitals(role));
            assertFalse("Role " + role + " must not manage admins",
                    RolePermissionManager.canManageAdmins(role));
            assertFalse("Role " + role + " must not hold SYSTEM_VIEW even if list passed",
                    RolePermissionManager.hasPermission(role, RolePermissionManager.ALL_PERMISSIONS, RolePermissionManager.PERM_SYSTEM_VIEW));
        }
    }

    @Test
    public void customGrantedPermissionsHonoredOnlyForAdminRoles() {
        List<String> granted = Collections.singletonList(RolePermissionManager.PERM_ORG_SETTINGS_MANAGE);
        assertTrue(RolePermissionManager.hasPermission(
                RolePermissionManager.ROLE_HOSPITAL_ADMIN, granted, RolePermissionManager.PERM_ORG_SETTINGS_MANAGE));
        assertFalse(RolePermissionManager.hasPermission(
                RolePermissionManager.ROLE_PATIENT, granted, RolePermissionManager.PERM_ORG_SETTINGS_MANAGE));
    }
}
