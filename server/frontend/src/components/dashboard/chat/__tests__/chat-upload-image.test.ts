import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => "/dashboard/chat",
  useSearchParams: () => new URLSearchParams(),
}));

vi.mock("@/navigation", () => ({
  Link: ({ children }: { children: unknown }) => children,
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => "/dashboard/chat",
}));

import { uploadChatImage } from "../ChatWindow";

describe("uploadChatImage", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("includes conversation_id in both the FormData body and request query", async () => {
    const convId = "11111111-1111-4111-8111-111111111111";
    const expected = {
      id: `chat-images/user/${convId}/img.png`,
      url: `/v1/conversations/${convId}/attachments/chat-images/user/${convId}/img.png`,
      name: "pic.png",
      size: 4,
      mime_type: "image/png",
    };
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ data: expected }), {
        status: 201,
        headers: { "content-type": "application/json" },
      }),
    );

    const file = new File([new Uint8Array([1, 2, 3, 4])], "pic.png", { type: "image/png" });
    const att = await uploadChatImage(file, convId);

    expect(att).toEqual(expected);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`/api/v1/conversations/uploads/image?conversation_id=${convId}`);
    expect(init.method).toBe("POST");
    const form = init.body as FormData;
    expect(form.get("conversation_id")).toBe(convId);
    expect(form.get("image")).toBe(file);
  });
});
