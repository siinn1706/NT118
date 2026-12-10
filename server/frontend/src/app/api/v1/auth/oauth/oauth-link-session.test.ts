import { beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import { GET as googleLinkInit } from "@/app/api/v1/auth/oauth/google/link/init/route";
import { GET as googleLinkCallback } from "@/app/api/v1/auth/oauth/google/link/callback/route";
import { encodeOAuthContext } from "@/lib/oauth/flow-context";
import { SESSION_COOKIE_NAME } from "@/lib/bff-auth-cookie";

const ORIGIN = "https://healthos-dev.example.com";

/** A session cookie anyone can mint: an unsigned JWT whose payload names the victim. */
function forgedSessionToken(sub: string) {
  const payload = Buffer.from(JSON.stringify({ sub }), "utf-8").toString("base64url");
  return `header.${payload}.signature`;
}

function makeRequest(url: string, cookies: Record<string, string>) {
  const headers = new Headers();
  headers.set(
    "cookie",
    Object.entries(cookies)
      .map(([key, value]) => `${key}=${encodeURIComponent(value)}`)
      .join("; "),
  );
  return new NextRequest(url, { headers });
}

function linkCallbackRequest(boundUserId: string, sessionSub: string) {
  return makeRequest(
    `${ORIGIN}/api/v1/auth/oauth/google/link/callback?code=oauth-code&state=expected-state`,
    {
      oauth_link_context_google: encodeOAuthContext({
        initiatedOrigin: ORIGIN,
        locale: "vi",
        postLoginPath: "/dashboard/profile",
        mobileRedirectUri: null,
      }),
      oauth_link_state_google: "expected-state",
      oauth_link_verifier_google: "verifier",
      oauth_link_user_google: boundUserId,
      [SESSION_COOKIE_NAME]: forgedSessionToken(sessionSub),
    },
  );
}

function calledUrls(spy: ReturnType<typeof vi.spyOn>) {
  return spy.mock.calls.map(([url]) => String(url));
}

describe("OAuth link routes take the user id from Core, not from the session cookie", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    process.env.GOOGLE_CLIENT_ID = "google-client-id";
    process.env.GOOGLE_CLIENT_SECRET = "google-client-secret";
    process.env.BFF_SHARED_SECRET = "bff-secret";
    process.env.NEXT_PUBLIC_APP_URL = ORIGIN;
  });

  it("sends a forged session to login instead of starting a link", async () => {
    const fetchSpy = vi.spyOn(global, "fetch").mockResolvedValue(
      new Response(JSON.stringify({ error: { code: "AUTH_REQUIRED" } }), { status: 401 }),
    );

    const response = await googleLinkInit(
      makeRequest(`${ORIGIN}/api/v1/auth/oauth/google/link/init`, {
        [SESSION_COOKIE_NAME]: forgedSessionToken("victim-user-id"),
      }),
    );

    expect(response.headers.get("location")).toContain("/login");
    expect(response.cookies.get("oauth_link_user_google")).toBeUndefined();
    expect(calledUrls(fetchSpy).some((url) => url.endsWith("/v1/auth/me"))).toBe(true);
  });

  it("never attaches the provider when Core rejects the session token", async () => {
    const fetchSpy = vi.spyOn(global, "fetch").mockResolvedValue(
      new Response(JSON.stringify({ error: { code: "AUTH_REQUIRED" } }), { status: 401 }),
    );

    const response = await googleLinkCallback(linkCallbackRequest("victim-user-id", "victim-user-id"));

    expect(response.headers.get("location")).toBe(
      `${ORIGIN}/vi/dashboard/profile?link_error=auth_required`,
    );
    expect(calledUrls(fetchSpy).some((url) => url.endsWith("/v1/auth/oauth/links/attach"))).toBe(false);
  });

  it("rejects the link when Core's user differs from the user bound at init", async () => {
    const fetchSpy = vi.spyOn(global, "fetch").mockResolvedValue(
      new Response(JSON.stringify({ data: { id: "attacker-user-id" } }), { status: 200 }),
    );

    const response = await googleLinkCallback(linkCallbackRequest("victim-user-id", "victim-user-id"));

    expect(response.headers.get("location")).toBe(
      `${ORIGIN}/vi/dashboard/profile?link_error=user_mismatch`,
    );
    expect(calledUrls(fetchSpy).some((url) => url.endsWith("/v1/auth/oauth/links/attach"))).toBe(false);
  });
});
