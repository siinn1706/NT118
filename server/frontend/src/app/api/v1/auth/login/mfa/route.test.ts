import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import { REFRESH_COOKIE_NAME, SESSION_COOKIE_NAME } from "@/lib/bff-auth-cookie";

describe("auth login/mfa route", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.resetModules();
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    process.env.CORE_API_URL = "http://core.example";
    process.env.TRUST_PROXY = "1";
    process.env.VITEST = "true";
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    delete process.env.TRUST_PROXY;
  });

  it("sets httpOnly auth cookies, forwards visitor IP, and strips raw tokens from JSON response", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          data: {
            access_token: "mfa-access-token",
            refresh_token: "mfa-refresh-token",
            user_id: "user-1",
            email: "user@example.com",
            display_name: "Test User",
            onboarding_status: "completed",
          },
        }),
        { status: 200, headers: { "content-type": "application/json" } },
      ),
    );

    const { POST } = await import("./route");
    const req = new NextRequest("http://localhost/api/v1/auth/login/mfa", {
      method: "POST",
      headers: {
        "content-type": "application/json",
        host: "localhost",
        origin: "http://localhost",
        "cf-connecting-ip": "198.51.100.31",
      },
      body: JSON.stringify({ challenge_id: "chal-1", code: "123456" }),
    });
    const response = await POST(req);
    const payload = await response.json();

    expect(response.status).toBe(200);
    expect(payload.data.user_id).toBe("user-1");
    expect(JSON.stringify(payload)).not.toContain("mfa-access-token");
    expect(JSON.stringify(payload)).not.toContain("mfa-refresh-token");
    expect(response.cookies.get(SESSION_COOKIE_NAME)?.value).toBe("mfa-access-token");
    expect(response.cookies.get(REFRESH_COOKIE_NAME)?.value).toBe("mfa-refresh-token");
    expect(fetchMock).toHaveBeenCalledWith(
      "http://core.example/v1/auth/login/mfa",
      expect.objectContaining({
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "X-Forwarded-For": "198.51.100.31",
          "CF-Connecting-IP": "198.51.100.31",
        },
      }),
    );
  });
});
