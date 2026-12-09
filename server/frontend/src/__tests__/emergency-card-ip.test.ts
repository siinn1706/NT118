import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";

describe("emergency card visitor IP propagation", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.resetModules();
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    process.env.CORE_API_URL = "http://core.internal:8000";
    process.env.NEXT_PUBLIC_APP_URL = "https://app.healthos.example";
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("getPublicEmergencyCard fetches Core directly with visitor IP headers and no credentials", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          data: {
            full_name: "Test Patient",
            age_years: 30,
            gender: "other",
            preferred_language: "en",
            blood_type: "O+",
            nkda_confirmed: true,
            allergies: [],
            chronic_conditions: [],
            medications: [],
            assistance_needed: [],
            equipment_notes: null,
            communication_notes: null,
            emergency_contacts: [],
            last_updated_at: null,
          },
        }),
        { status: 200, headers: { "content-type": "application/json" } },
      ),
    );

    const { getPublicEmergencyCard } = await import("@/lib/emergency-card-data");
    const result = await getPublicEmergencyCard("tok_valid_1234567890", "198.51.100.7");

    expect(result.kind).toBe("ok");
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe("http://core.internal:8000/v1/public/emergency/tok_valid_1234567890");
    expect(init.credentials).toBe("omit");
    expect(init.headers).toEqual({
      Accept: "application/json",
      "X-Forwarded-For": "198.51.100.7",
      "CF-Connecting-IP": "198.51.100.7",
    });
  });

  it("getPublicEmergencyCard extracts retry_after_s from Core detail or Retry-After header", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({ detail: { code: "RATE_LIMITED", details: { retry_after_s: 42 } } }),
        { status: 429, headers: { "content-type": "application/json" } },
      ),
    );

    const { getPublicEmergencyCard } = await import("@/lib/emergency-card-data");
    const result = await getPublicEmergencyCard("tok_valid_1234567890", "198.51.100.7");
    expect(result).toEqual({ kind: "rate_limited", retry_after_s: 42 });
  });

  it("public BFF GET /api/v1/public/emergency/[token] uses right-most XFF instead of copying spoofed prefix", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ data: { full_name: "Test" } }), {
        status: 200,
        headers: { "content-type": "application/json" },
      }),
    );

    const { GET } = await import("@/app/api/v1/public/emergency/[token]/route");
    const req = new NextRequest("http://localhost/api/v1/public/emergency/tok_valid_1234567890", {
      method: "GET",
      headers: {
        "x-forwarded-for": "1.2.3.4, 203.0.113.88",
      },
    });
    const res = await GET(req, { params: Promise.resolve({ token: "tok_valid_1234567890" }) });
    expect(res.status).toBe(200);
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(init.headers).toMatchObject({
      "X-Forwarded-For": "203.0.113.88",
      "CF-Connecting-IP": "203.0.113.88",
    });
  });
});
