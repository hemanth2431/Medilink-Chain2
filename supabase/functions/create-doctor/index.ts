/**
 * MediLinkChain — Protected Supabase Edge Function: create-doctor
 *
 * Allows an authenticated SUPER_ADMIN or HOSPITAL_ADMIN (scoped to their hospital)
 * to create a Doctor account with email + password without modifying the caller's session.
 *
 * Secrets (server-side only, never exposed to Android client):
 *   SUPABASE_URL
 *   SUPABASE_ANON_KEY
 *   SUPABASE_SERVICE_ROLE_KEY
 */

import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;
const SUPABASE_ANON_KEY = Deno.env.get("SUPABASE_ANON_KEY")!;
const SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  try {
    const authHeader = req.headers.get("Authorization") ?? "";
    if (!authHeader.startsWith("Bearer ")) {
      return jsonResponse({ error: "Missing authorization token." }, 401);
    }

    // 1. Verify caller identity from JWT
    const callerClient = createClient(SUPABASE_URL, SUPABASE_ANON_KEY, {
      global: { headers: { Authorization: authHeader } },
    });
    const { data: callerData, error: callerErr } = await callerClient.auth.getUser();
    if (callerErr || !callerData?.user) {
      return jsonResponse({ error: "Unauthorized caller session." }, 401);
    }
    const callerUid = callerData.user.id;
    const callerEmail = callerData.user.email ?? "";

    const adminClient = createClient(SUPABASE_URL, SERVICE_KEY);

    // 2. Verify caller has active SUPER_ADMIN or HOSPITAL_ADMIN role
    const { data: callerProfile } = await adminClient
      .from("profiles")
      .select("role, status")
      .eq("id", callerUid)
      .maybeSingle();

    const { data: callerMembers } = await adminClient
      .from("organization_members")
      .select("role, status, organization_id")
      .eq("user_id", callerUid)
      .eq("status", "ACTIVE");

    const isSuperAdmin =
      (callerProfile?.role === "SUPER_ADMIN" && callerProfile?.status === "ACTIVE") ||
      (callerMembers ?? []).some((m) => m.role === "SUPER_ADMIN");

    const body = await req.json();
    const doctorId = String(body.doctor_id ?? "").trim().toUpperCase();
    const fullName = String(body.full_name ?? "").trim();
    const email = String(body.email ?? "").trim().toLowerCase();
    const organizationId = String(body.organization_id ?? "").trim();
    const specialization = String(body.specialization ?? "General Medicine").trim() || "General Medicine";
    const password = String(body.password ?? "");

    const isHospitalAdminForOrg = (callerMembers ?? []).some(
      (m) => (m.role === "HOSPITAL_ADMIN" || m.role === "ADMIN") && m.organization_id === organizationId
    );

    if (!isSuperAdmin && !isHospitalAdminForOrg) {
      return jsonResponse({ error: "Forbidden: Admin privileges required for this organization." }, 403);
    }

    // 3. Validate input fields
    if (!doctorId) return jsonResponse({ error: "Doctor ID is required." }, 400);
    if (!fullName) return jsonResponse({ error: "Doctor Name is required." }, 400);
    if (!email || !EMAIL_REGEX.test(email)) return jsonResponse({ error: "Valid Email Address is required." }, 400);
    if (!organizationId) return jsonResponse({ error: "Hospital organization is required." }, 400);
    if (password.length < 6) return jsonResponse({ error: "Password must be at least 6 characters long." }, 400);

    // 4. Verify hospital exists & is active
    const { data: orgRow } = await adminClient
      .from("organizations")
      .select("id, name, organization_name, code, status")
      .eq("id", organizationId)
      .maybeSingle();

    if (!orgRow || orgRow.status !== "ACTIVE") {
      return jsonResponse({ error: "Selected hospital organization is inactive or not found." }, 400);
    }
    const hospitalName = orgRow.name ?? orgRow.organization_name ?? "MediLinkChain Organization";
    const hospitalCode = orgRow.code ?? "MAIN";

    // 5. Duplicate Doctor ID & Email checks
    const { data: dupDocId } = await adminClient
      .from("doctor_profiles")
      .select("id")
      .eq("doctor_registration_id", doctorId)
      .maybeSingle();
    if (dupDocId) {
      return jsonResponse({ error: "Doctor ID already exists." }, 409);
    }

    const { data: dupEmail } = await adminClient
      .from("profiles")
      .select("id")
      .ilike("email", email)
      .maybeSingle();
    if (dupEmail) {
      return jsonResponse({ error: "An account with this email address already exists." }, 409);
    }

    // 6. Create Supabase Auth user (server-side Admin API, never disrupts caller session)
    const { data: createdAuth, error: createErr } = await adminClient.auth.admin.createUser({
      email,
      password,
      email_confirm: true,
      user_metadata: {
        role: "DOCTOR",
        doctor_id: doctorId,
        full_name: fullName,
        organization_id: organizationId,
      },
    });

    if (createErr || !createdAuth?.user) {
      const msg = createErr?.message ?? "Failed to create doctor auth account.";
      const status = msg.toLowerCase().includes("already") ? 409 : 400;
      return jsonResponse({ error: msg }, status);
    }

    const doctorUid = createdAuth.user.id;
    const nowIso = new Date().toISOString();

    // 7. Store profile records (no plaintext password stored anywhere)
    await adminClient.from("profiles").upsert({
      id: doctorUid,
      email,
      full_name: fullName,
      role: "DOCTOR",
      status: "PENDING",
      updated_at: nowIso,
    });

    await adminClient.from("organization_members").upsert({
      organization_id: organizationId,
      user_id: doctorUid,
      role: "DOCTOR",
      status: "PENDING",
      is_primary_admin: false,
      full_name: fullName,
      email,
      created_by: callerUid,
      updated_at: nowIso,
    }, { onConflict: "organization_id,user_id" });

    const { error: docProfileErr } = await adminClient.from("doctor_profiles").upsert({
      id: doctorUid,
      user_id: doctorUid,
      organization_id: organizationId,
      registration_id: doctorId,
      doctor_registration_id: doctorId,
      full_name: fullName,
      name: fullName,
      email,
      hospital_name: hospitalName,
      hospital_code: hospitalCode,
      specialization,
      verification_status: "PENDING",
      account_status: "PENDING",
      status: "PENDING",
      first_login: true,
      submitted_at: nowIso,
      updated_at: nowIso,
    });

    if (docProfileErr) {
      // Rollback auth user to keep database & auth consistent
      await adminClient.auth.admin.deleteUser(doctorUid);
      return jsonResponse({ error: "Failed to persist doctor profile: " + docProfileErr.message }, 500);
    }

    await adminClient.from("audit_logs").insert({
      organization_id: organizationId,
      actor_id: callerUid,
      actor_email: callerEmail,
      actor_role: isSuperAdmin ? "SUPER_ADMIN" : "HOSPITAL_ADMIN",
      action: "DOCTOR_INVITED",
      target_type: "DOCTOR",
      target_id: doctorUid,
      description: `Doctor invited: ${fullName} (${email}) [${doctorId}] at ${hospitalName}`,
      created_at: nowIso,
    });

    return jsonResponse({
      success: true,
      user_id: doctorUid,
      doctor_id: doctorId,
      email,
      hospital_name: hospitalName,
      verification_status: "PENDING",
    }, 201);
  } catch (err) {
    console.error("create-doctor error:", err);
    return jsonResponse({ error: "Internal server error." }, 500);
  }
});

function jsonResponse(payload: unknown, status: number): Response {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}
