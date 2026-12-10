import { createHash } from "node:crypto";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";

const cookiesMock = vi.hoisted(() => vi.fn());
const cacheGetMock = vi.hoisted(() => vi.fn());
const cacheSetMock = vi.hoisted(() => vi.fn());
const fetchMock = vi.hoisted(() => vi.fn());

vi.mock("next/headers", () => ({
  cookies: cookiesMock,
}));

vi.mock("@/lib/redis-cache", () => ({
  cacheGet: cacheGetMock,
  cacheSet: cacheSetMock,
  cacheKey: (scope: string, name: string) => `${scope}:${name}`,
}));

global.fetch = fetchMock as unknown as typeof fetch;

function withSessionCookie(token: string) {
  cookiesMock.mockResolvedValue({
    get: () => ({ value: token }),
  });
}

async function callAggregated() {
  const { GET } = await import("@/app/api/v1/analytics/aggregated/route");
  return GET(new NextRequest("http://localhost/api/v1/analytics/aggregated?metric_type=steps&period=daily"));
}

describe("GET /api/v1/analytics/aggregated cache", () => {
  beforeEach(() => {
    vi.resetModules();
    cookiesMock.mockReset();
    cacheGetMock.mockReset().mockResolvedValue(null);
    cacheSetMock.mockReset();
    fetchMock.mockReset();
    process.env.CORE_API_URL = "http://core.test";
  });

  it("keys the cache by a hash of the session token, not by the user id the token claims", async () => {
    const token = "header.eyJzdWIiOiJ2aWN0aW0tdXNlciJ9.signature";
    withSessionCookie(token);
    fetchMock.mockResolvedValue(new Response(JSON.stringify({ data: [] }), { status: 200 }));

    const response = await callAggregated();

    const expectedKey = `session:${createHash("sha256").update(token).digest("hex")}:aggregated`;
    expect(response.status).toBe(200);
    expect(cacheGetMock).toHaveBeenCalledWith(expectedKey);
    expect(cacheGetMock).not.toHaveBeenCalledWith(expect.stringContaining("victim-user"));
    expect(cacheSetMock).toHaveBeenCalledWith(expectedKey, JSON.stringify({ data: [] }), 300);
  });

  it("does not cache the fallback result when Core rejects the token", async () => {
    withSessionCookie("forged-token");
    fetchMock
      .mockResolvedValueOnce(new Response("", { status: 503 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({ detail: "Invalid token" }), { status: 401 }));

    const response = await callAggregated();

    expect(await response.json()).toMatchObject({ error: { code: "UPSTREAM_ERROR" } });
    expect(cacheSetMock).not.toHaveBeenCalled();
  });
});
