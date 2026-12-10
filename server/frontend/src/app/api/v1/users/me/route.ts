/**
 * BFF Users/me — proxy to Core BE /v1/users/me.
 * GET /api/v1/users/me — fetch current user profile
 * PATCH /api/v1/users/me — update current user profile
 *
 * Rule: Always validate session before forwarding to Core BE.
 * PATCH invalidates the gamification-summary cache so height/weight
 * changes are reflected immediately on /dashboard/progress.
 *
 * On successful PATCH, refresh `healthos.meta` from Core `data.onboarding_status`
 * so src/proxy.ts can allow navigation to /dashboard after onboarding completion.
 */
import { NextRequest, NextResponse } from "next/server";
import {
  META_COOKIE_NAME,
  SESSION_COOKIE_MAX_AGE,
  SESSION_COOKIE_SECURE,
} from "@/lib/bff-auth-cookie";
import { coreProxy } from "@/lib/core-api-proxy";
import { getBffAuthContext } from "@/lib/bff-auth-context";
import { cacheDel, cacheKey } from "@/lib/redis-cache";
import { sessionCacheScope } from "@/lib/user-scoped-cache";

export async function GET(req: NextRequest) {
  return coreProxy(req, "/v1/users/me");
}

/**
 * B7 P9 — Soft-delete the account (30-day grace period).
 *
 * The body must include `confirmation_email` and `password`. The route
 * forwards the request to Core; on success it also clears the local session
 * cookie so the next page load redirects to /login.
 */
export async function DELETE(req: NextRequest) {
  const upstream = await coreProxy(req, "/v1/users/me", { method: "DELETE" });
  if (!upstream.ok) return upstream;

  const payload = await upstream.json().catch(() => null);
  const response = NextResponse.json(payload ?? { data: { status: "pending_deletion" } }, {
    status: upstream.status,
  });
  // Sign the user out — their JWT was already blacklisted on Core.
  const { SESSION_COOKIE_NAME } = await import("@/lib/bff-auth-cookie");
  response.cookies.delete(SESSION_COOKIE_NAME);
  response.cookies.delete(META_COOKIE_NAME);
  return response;
}

export async function PATCH(req: NextRequest) {
  // Invalidate gamification-summary cache so progress page picks up new height/weight.
  // The key must match the one the summary route writes: cookie or bearer token, scoped by token hash.
  const { token } = await getBffAuthContext(req);
  if (token) {
    await cacheDel(cacheKey(sessionCacheScope(token), "gamification-summary", {}));
  }

  const upstream = await coreProxy(req, "/v1/users/me", { method: "PATCH" });
  const payload = await upstream.json().catch(() => null);
  const response = NextResponse.json(payload ?? {}, { status: upstream.status });

  if (
    upstream.ok &&
    payload &&
    typeof payload === "object" &&
    "data" in payload &&
    payload.data &&
    typeof (payload as { data: { onboarding_status?: unknown } }).data.onboarding_status === "string"
  ) {
    const onboardingStatus = (payload as { data: { onboarding_status: string } }).data
      .onboarding_status;
    response.cookies.set(META_COOKIE_NAME, JSON.stringify({ onboarding_status: onboardingStatus }), {
      httpOnly: true,
      secure: SESSION_COOKIE_SECURE,
      sameSite: "lax",
      maxAge: SESSION_COOKIE_MAX_AGE,
      path: "/",
    });
  }

  return response;
}
