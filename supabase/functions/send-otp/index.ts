/**
 * MediLinkChain — Supabase Edge Function: send-otp
 *
 * Generates a 6-digit OTP, stores it in the email_otps table,
 * and sends a branded email via Resend API.
 *
 * Deploy:
 *   supabase functions deploy send-otp --no-verify-jwt
 *
 * Secrets (set once):
 *   supabase secrets set RESEND_API_KEY=<your_resend_api_key>
 *   supabase secrets set SUPABASE_SERVICE_ROLE_KEY=<your_service_role_key>
 */

import { serve } from "https://deno.land/std@0.168.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const RESEND_API_KEY = Deno.env.get("RESEND_API_KEY")!;
const SUPABASE_URL   = Deno.env.get("SUPABASE_URL")!;
const SERVICE_KEY    = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

const corsHeaders = {
  "Access-Control-Allow-Origin":  "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

function generateOtp(): string {
  return Math.floor(100000 + Math.random() * 900000).toString();
}

serve(async (req: Request) => {
  if (req.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }

  try {
    const { email, purpose = "AUTH" } = await req.json();

    if (!email || typeof email !== "string" || !email.includes("@")) {
      return new Response(
        JSON.stringify({ error: "Invalid email address." }),
        { status: 400, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    const normalizedEmail = email.trim().toLowerCase();
    const otp = generateOtp();

    // Store OTP in Supabase (service role bypasses RLS)
    const supabase = createClient(SUPABASE_URL, SERVICE_KEY);

    // Invalidate any previous unused OTPs for this email+purpose
    await supabase
      .from("email_otps")
      .update({ used: true })
      .eq("email", normalizedEmail)
      .eq("purpose", purpose)
      .eq("used", false);

    const { error: insertError } = await supabase.from("email_otps").insert({
      email:      normalizedEmail,
      otp_code:   otp,
      purpose:    purpose,
      used:       false,
      expires_at: new Date(Date.now() + 10 * 60 * 1000).toISOString(),
    });

    if (insertError) {
      console.error("OTP insert error:", insertError);
      return new Response(
        JSON.stringify({ error: "Failed to generate OTP. Please try again." }),
        { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    // Send OTP email via Resend
    const emailHtml = `
<!DOCTYPE html>
<html>
<body style="font-family:Arial,sans-serif;background:#f4f8ff;margin:0;padding:0;">
<div style="max-width:480px;margin:40px auto;background:#fff;border-radius:16px;box-shadow:0 2px 16px rgba(30,58,138,0.10);overflow:hidden;">
  <div style="background:linear-gradient(135deg,#1D4ED8,#2563EB);padding:32px 24px;text-align:center;">
    <img src="https://jpnnsyatozetlgkwchuy.supabase.co/storage/v1/object/public/medical-records/brand/medilink_logo.png"
         alt="MediLinkChain" style="height:48px;margin-bottom:8px;" onerror="this.style.display='none'"/>
    <h1 style="color:#fff;margin:0;font-size:22px;letter-spacing:1px;">MediLinkChain</h1>
    <p style="color:#BFDBFE;margin:4px 0 0;font-size:13px;">Secure Healthcare Platform</p>
  </div>
  <div style="padding:32px 24px;">
    <h2 style="color:#1E293B;font-size:18px;margin:0 0 8px;">Your Verification Code</h2>
    <p style="color:#475569;font-size:14px;margin:0 0 24px;">
      Use the code below to verify your identity. It is valid for <strong>10 minutes</strong>.
    </p>
    <div style="background:#EFF6FF;border:2px solid #BFDBFE;border-radius:12px;padding:20px;text-align:center;margin-bottom:24px;">
      <span style="font-size:40px;font-weight:900;color:#1D4ED8;letter-spacing:10px;">${otp}</span>
    </div>
    <p style="color:#94A3B8;font-size:12px;text-align:center;margin:0;">
      If you did not request this code, please ignore this email.<br/>
      Do not share this code with anyone.
    </p>
  </div>
  <div style="background:#F8FAFC;padding:16px 24px;text-align:center;border-top:1px solid #E2E8F0;">
    <p style="color:#94A3B8;font-size:11px;margin:0;">
      © ${new Date().getFullYear()} MediLinkChain · Secure Medical Records Platform
    </p>
  </div>
</div>
</body>
</html>`;

    const resendResponse = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        "Authorization": `Bearer ${RESEND_API_KEY}`,
        "Content-Type":  "application/json",
      },
      body: JSON.stringify({
        from:    "MediLinkChain <noreply@medilinkchain.hemanth.dev>",
        to:      [normalizedEmail],
        subject: `${otp} — Your MediLinkChain Verification Code`,
        html:    emailHtml,
      }),
    });

    if (!resendResponse.ok) {
      const resendErr = await resendResponse.text();
      console.error("Resend API error:", resendErr);
      // OTP is stored — still return success so the app can proceed even if email
      // delivery is delayed; the user can request a resend
      return new Response(
        JSON.stringify({ success: false, error: "Email delivery failed. Please try again." }),
        { status: 502, headers: { ...corsHeaders, "Content-Type": "application/json" } }
      );
    }

    return new Response(
      JSON.stringify({ success: true, message: `OTP sent to ${normalizedEmail}` }),
      { status: 200, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );

  } catch (err) {
    console.error("send-otp error:", err);
    return new Response(
      JSON.stringify({ error: "Internal server error." }),
      { status: 500, headers: { ...corsHeaders, "Content-Type": "application/json" } }
    );
  }
});
