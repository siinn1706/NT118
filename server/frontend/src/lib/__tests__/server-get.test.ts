import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("next/headers", () => ({
  headers: async () => new Headers({ cookie: "session=abc", host: "localhost:3000" }),
}));

import { serverGet } from "@/lib/server-get";
import { getHealthReport } from "@/lib/reports-data";
import { getProfileData } from "@/lib/profile-data";

const fetchMock = vi.fn();

beforeEach(() => vi.stubGlobal("fetch", fetchMock));
afterEach(() => {
  vi.unstubAllGlobals();
  fetchMock.mockReset();
});

describe("serverGet", () => {
  it("asks as the signed-in user and returns the body", async () => {
    fetchMock.mockResolvedValue(Response.json({ data: [1] }));
    expect(await serverGet("/api/v1/devices")).toEqual({ data: [1] });
    expect(fetchMock.mock.calls[0][1].headers).toEqual({ cookie: "session=abc" });
  });

  it("returns null when there is no such thing", async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 404 }));
    expect(await serverGet("/api/v1/visit-briefs/unknown")).toBeNull();
  });

  it.each([401, 429, 500, 503])("throws on %i instead of passing for an empty answer", async (status) => {
    fetchMock.mockResolvedValue(new Response(null, { status }));
    await expect(serverGet("/api/v1/devices?limit=5")).rejects.toThrow(`/api/v1/devices answered ${status}`);
  });
});

describe("pages that show health results", () => {
  it("does not report normal results or an empty profile during an outage", async () => {
    fetchMock.mockRejectedValue(new TypeError("fetch failed"));
    await expect(getHealthReport("7d")).rejects.toThrow();
    await expect(getProfileData()).rejects.toThrow();
  });
});
