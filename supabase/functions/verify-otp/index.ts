/**
 * MediLinkChain — Supabase Edge Function: verify-otp
 *
 * Verifies a 6-digit OTP submitted by the user.
 * Marks the OTP as used on success.
 *
 * Deploy:
 *   supabase functions deploy verify-otp --no-verify-jwt
 */

import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const SUPABASE_URL = Deno.env.get("SUPABASE_URL")!;
const SERVICE_KEY  = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

const corsHeaders = {
  "Access-Control-Allow-Origin":  "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  try {
    const { email, otp_code, purpose = "AUTH" } = await req.json();

    if (!email || !otp_code) {
      return new Response(
        JSON.stringify({ verified: false, error: "Email and OTP code are required." }),
        { status: 400, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    const normalizedEmail = email.trim().toLowerCase();
    const supabase = createClient(SUPABASE_URL, SERVICE_KEY);

    // Fetch the most recent valid OTP for this email
    const { data, error } = await supabase
      .from("email_otps")
      .select("id, otp_code, used, expires_at")
      .eq("email", normalizedEmail)
      .eq("purpose", purpose)
      .eq("used", false)
      .order("created_at", { ascending: false })
      .limit(1)
      .single();

    if (error || !data) {
      return new Response(
        JSON.stringify({ verified: false, error: "No active OTP found. Please request a new code." }),
        { status: 404, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    // Check expiry
    if (new Date(data.expires_at) < new Date()) {
      return new Response(
        JSON.stringify({ verified: false, error: "This OTP has expired. Please request a new code." }),
        { status: 410, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    // Check OTP code match
    if (data.otp_code !== otp_code.trim()) {
      return new Response(
        JSON.stringify({ verified: false, error: "Incorrect verification code. Please try again." }),
        { status: 401, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    // Mark OTP as used
    await supabase.from("email_otps").update({ used: true }).eq("id", data.id);

    return new Response(
      JSON.stringify({ verified: true, email: normalizedEmail }),
      { status: 200, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );

  } catch (err) {
    console.error("verify-otp error:", err);
    return new Response(
      JSON.stringify({ verified: false, error: "Internal server error." }),
      { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );
  }
});
