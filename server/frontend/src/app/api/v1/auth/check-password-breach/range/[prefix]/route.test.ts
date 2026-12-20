import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import { __resetStoreForTests, __setStoreForTests } from "@/lib/bff-rate-limit";
import { MemoryStore } from "@/lib/bff-rate-limit-store-memory";

function rangeRequest(ip: string): NextRequest {
  return new NextRequest("http://localhost/api/v1/auth/check-password-breach/range/ABCDE", {
    method: "GET",
    headers: { host: "localhost", "cf-connecting-ip": ip },
  });
}

describe("HIBP range proxy route", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.resetModules();
    __setStoreForTests(new MemoryStore());
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    process.env.CORE_API_URL = "http://core.example";
    process.env.TRUST_PROXY = "1";
    delete process.env.REDIS_URL;
  });

  afterEach(() => {
    __resetStoreForTests();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    delete process.env.TRUST_PROXY;
  });

  it("forwards the visitor IP so Core rate-limits per browser", async () => {
    fetchMock.mockResolvedValueOnce(new Response("0018A45C4D1DEF81644B54AB7F969B88D65:1\n", { status: 200 }));
    const { GET } = await import("./route");

    const res = await GET(rangeRequest("198.51.100.7"), { params: Promise.resolve({ prefix: "ABCDE" }) });

    expect(res.status).toBe(200);
    expect(await res.text()).toContain("0018A45C4D1DEF81644B54AB7F969B88D65:1");
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe("http://core.example/v1/auth/check-password-breach/range/ABCDE");
    const headers = init.headers as Record<string, string>;
    expect(headers["X-Forwarded-For"]).toBe("198.51.100.7");
    expect(headers["CF-Connecting-IP"]).toBe("198.51.100.7");
  });

  it("passes Core's 429 through instead of reporting an upstream failure", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ detail: { code: "RATE_LIMIT_EXCEEDED" } }), {
        status: 429,
        headers: { "content-type": "application/json", "retry-after": "42" },
      }),
    );
    const { GET } = await import("./route");

    const res = await GET(rangeRequest("198.51.100.8"), { params: Promise.resolve({ prefix: "ABCDE" }) });

    expect(res.status).toBe(429);
    expect(res.headers.get("retry-after")).toBe("42");
    expect((await res.json()).error.code).toBe("RATE_LIMIT_EXCEEDED");
  });

  it("still maps other upstream failures to 502", async () => {
    fetchMock.mockResolvedValueOnce(new Response("boom", { status: 500 }));
    const { GET } = await import("./route");

    const res = await GET(rangeRequest("198.51.100.9"), { params: Promise.resolve({ prefix: "ABCDE" }) });

    expect(res.status).toBe(502);
  });
});
