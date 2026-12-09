import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import { REFRESH_COOKIE_NAME, SESSION_COOKIE_NAME } from "@/lib/bff-auth-cookie";

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  });
}

function makeRequest(body: unknown) {
  return new NextRequest("http://localhost/api/v1/auth/reset-password", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      host: "localhost",
      origin: "http://localhost",
      "x-forwarded-for": "1.2.3.4, 203.0.113.19",
    },
    body: JSON.stringify(body),
  });
}

describe("auth reset-password route", () => {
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

  it("sets httpOnly auth cookies and never leaks access or refresh tokens to JSON body", async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse(
        {
          data: {
            access_token: "acc-secret",
            refresh_token: "ref-secret",
            user_id: "u1",
            email: "user@example.com",
            onboarding_status: "completed",
          },
        },
        200,
      ),
    );

    const { POST } = await import("./route");
    const response = await POST(
      makeRequest({
        email: "user@example.com",
        new_password: "NewStrongPassword!1",
        reset_token: "ticket_1234567890abcdef",
      }),
    );
    const payload = await response.json();

    expect(response.status).toBe(200);
    expect(payload).toEqual({ data: { reset: true } });
    expect(JSON.stringify(payload)).not.toContain("access_token");
    expect(JSON.stringify(payload)).not.toContain("refresh_token");
    expect(JSON.stringify(payload)).not.toContain("acc-secret");
    expect(JSON.stringify(payload)).not.toContain("ref-secret");
    expect(response.cookies.get(SESSION_COOKIE_NAME)?.value).toBe("acc-secret");
    expect(response.cookies.get(REFRESH_COOKIE_NAME)?.value).toBe("ref-secret");
    expect(fetchMock).toHaveBeenCalledWith(
      "http://core.example/v1/auth/reset-password",
      expect.objectContaining({
        headers: {
          "Content-Type": "application/json",
          "X-Forwarded-For": "203.0.113.19",
          "CF-Connecting-IP": "203.0.113.19",
        },
      }),
    );
  });

  it("returns only mfa_required challenge fields without setting cookies", async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse(
        {
          data: {
            mfa_required: true,
            challenge_id: "mfa-chal-1",
            expires_in_seconds: 300,
          },
        },
        200,
      ),
    );

    const { POST } = await import("./route");
    const response = await POST(
      makeRequest({
        email: "user@example.com",
        new_password: "NewStrongPassword!1",
        reset_token: "ticket_1234567890abcdef",
      }),
    );
    const payload = await response.json();

    expect(response.status).toBe(200);
    expect(payload).toEqual({
      data: {
        mfa_required: true,
        challenge_id: "mfa-chal-1",
        expires_in_seconds: 300,
      },
    });
    expect(response.headers.get("set-cookie")).toBeNull();
  });
});
