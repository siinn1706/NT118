import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { NextRequest } from "next/server";
import { SESSION_COOKIE_NAME } from "@/lib/bff-auth-cookie";

const cookiesMock = vi.hoisted(() => vi.fn());

vi.mock("next/headers", () => ({
  cookies: cookiesMock,
}));

describe("conversation attachments proxy route", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.resetModules();
    cookiesMock.mockResolvedValue({
      get: (name: string) =>
        name === SESSION_COOKIE_NAME ? { name, value: "session-jwt" } : undefined,
    });
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    process.env.CORE_API_URL = "http://core.example";
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("streams authorized attachment bytes from Core with bearer auth", async () => {
    const bytes = new Uint8Array([1, 2, 3, 4]);
    fetchMock.mockResolvedValueOnce(
      new Response(bytes, {
        status: 200,
        headers: { "content-type": "image/webp", "cache-control": "private, max-age=3600" },
      }),
    );

    const convId = "11111111-1111-4111-8111-111111111111";
    const userId = "22222222-2222-4222-8222-222222222222";
    const imgId = "33333333-3333-4333-8333-333333333333";
    const key = ["chat-images", userId, convId, `${imgId}.webp`];

    const { GET } = await import("./route");
    const req = new NextRequest(
      `http://localhost/api/v1/conversations/${convId}/attachments/${key.join("/")}`,
      { method: "GET" },
    );
    const res = await GET(req, { params: Promise.resolve({ id: convId, key }) });

    expect(res.status).toBe(200);
    expect(res.headers.get("content-type")).toBe("image/webp");
    expect(fetchMock).toHaveBeenCalledWith(
      `http://core.example/v1/conversations/${convId}/attachments/chat-images/${userId}/${convId}/${imgId}.webp`,
      expect.objectContaining({
        method: "GET",
        headers: expect.objectContaining({ Authorization: "Bearer session-jwt" }),
      }),
    );
  });

  it("rejects traversal and unexpected attachment paths with 404 before calling Core", async () => {
    const convId = "11111111-1111-4111-8111-111111111111";
    const { GET } = await import("./route");
    const req = new NextRequest(
      `http://localhost/api/v1/conversations/${convId}/attachments/other/secret.txt`,
      { method: "GET" },
    );

    const res = await GET(req, {
      params: Promise.resolve({ id: convId, key: ["chat-images", "..", "secret.png"] }),
    });
    expect(res.status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
