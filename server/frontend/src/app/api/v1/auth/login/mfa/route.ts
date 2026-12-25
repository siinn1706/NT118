/**
 * BFF Auth — complete MFA login / MFA-gated password reset challenge.
 * POST /api/v1/auth/login/mfa
 *
 * Proxies to Core BE: POST /v1/auth/login/mfa and stores returned tokens in
 * httpOnly session cookies without returning raw tokens to browser JavaScript.
 *
 * Sign-ins keep the challenge in an httpOnly cookie and send only the code; the
 * password reset form sends its `challenge_id` in the body.
 */
import { NextRequest, NextResponse } from "next/server";

import {
  applyAuthCookies,
  clearMfaChallengeCookie,
  readCoreAuthPayload,
  sessionUserFromCoreAuth,
} from "@/lib/bff-auth-session";
import { MFA_CHALLENGE_COOKIE_NAME } from "@/lib/bff-auth-cookie";
import { normalizeCoreError } from "@/lib/bff-error-normalize";
import { endsMfaStep } from "@/lib/mfa-step";
import { fetchWithTimeout, parseJsonBody } from "@/lib/bff-fetch-utils";
import { assertSameOrigin } from "@/lib/bff-origin-guard";
import { enforceRateLimit, RATE_LIMITS } from "@/lib/bff-rate-limit";
import { visitorIpHeaders } from "@/lib/client-ip";
import { CORE_API_URL } from "@/lib/env";

export async function POST(req: NextRequest) {
  const csrfReject = assertSameOrigin(req);
  if (csrfReject) return csrfReject;

  const limited = await enforceRateLimit(req, RATE_LIMITS["auth:mfa_verify"]);
  if (limited) return limited;

  let body: unknown;
  try {
    body = await parseJsonBody(req);
  } catch (err: unknown) {
    const status = (err as { status?: number }).status === 413 ? 413 : 400;
    return NextResponse.json(
      {
        error: {
          code: "VALIDATION_ERROR",
          message: status === 413 ? "Request body too large." : "Invalid JSON body.",
        },
      },
      { status },
    );
  }

  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return NextResponse.json(
      { error: { code: "VALIDATION_ERROR", message: "Invalid JSON body." } },
      { status: 400 },
    );
  }

  const { challenge_id: bodyChallenge, ...fields } = body as Record<string, unknown>;
  const usesCookie = bodyChallenge === undefined;
  const challengeId = usesCookie ? req.cookies.get(MFA_CHALLENGE_COOKIE_NAME)?.value : bodyChallenge;
  if (!challengeId) {
    return NextResponse.json(
      { error: { code: "MFA_CHALLENGE_INVALID", message: "MFA challenge is invalid or expired." } },
      { status: 401 },
    );
  }

  let res: Response;
  try {
    res = await fetchWithTimeout(`${CORE_API_URL}/v1/auth/login/mfa`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...visitorIpHeaders(req.headers),
      },
      body: JSON.stringify({ ...fields, challenge_id: challengeId }),
    });
  } catch {
    return NextResponse.json(
      { error: { code: "UPSTREAM_ERROR", message: "Could not reach Core API." } },
      { status: 502 },
    );
  }

  const data = await res.json().catch(() => null);
  if (data === null) {
    return NextResponse.json(
      { error: { code: "UPSTREAM_ERROR", message: "Core API returned invalid JSON." } },
      { status: 502 },
    );
  }

  if (!res.ok) {
    const failure = normalizeCoreError(data, res.status);
    const response = NextResponse.json(failure, { status: res.status });
    if (usesCookie && endsMfaStep(failure.error.code)) clearMfaChallengeCookie(response);
    return response;
  }

  const auth = readCoreAuthPayload(data);
  if (!auth) {
    return NextResponse.json(
      { error: { code: "UPSTREAM_ERROR", message: "Core API returned no token." } },
      { status: 502 },
    );
  }

  const response = NextResponse.json(
    { data: sessionUserFromCoreAuth(auth) },
    { status: res.status },
  );
  applyAuthCookies(response, auth);
  if (usesCookie) clearMfaChallengeCookie(response);
  return response;
}
