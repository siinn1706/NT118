import { renderHook, waitFor } from "@testing-library/react";
import { useLocale } from "next-intl";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useSyncLocale } from "@/hooks/useSyncLocale";

vi.mock("next-intl", () => ({ useLocale: vi.fn() }));

describe("useSyncLocale", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.mocked(useLocale).mockReturnValue("vi");
  });
  afterEach(() => vi.unstubAllGlobals());

  it("sends the language once, then again only when it changes", async () => {
    const fetchMock = vi.fn<typeof fetch>(async () => new Response(null, { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);

    renderHook(() => useSyncLocale());
    await waitFor(() => expect(window.localStorage.getItem("healthos.locale")).toBe("vi"));
    renderHook(() => useSyncLocale());
    expect(fetchMock).toHaveBeenCalledTimes(1);

    vi.mocked(useLocale).mockReturnValue("en");
    renderHook(() => useSyncLocale());
    await waitFor(() => expect(window.localStorage.getItem("healthos.locale")).toBe("en"));
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock.mock.calls[1][1]?.body).toBe(JSON.stringify({ locale: "en" }));
  });

  it("tries again on the next visit when the server refused", async () => {
    const fetchMock = vi.fn(async () => new Response(null, { status: 503 }));
    vi.stubGlobal("fetch", fetchMock);

    renderHook(() => useSyncLocale());
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    renderHook(() => useSyncLocale());
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    expect(window.localStorage.getItem("healthos.locale")).toBeNull();
  });
});
