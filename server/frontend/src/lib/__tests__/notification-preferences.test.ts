import { afterEach, describe, expect, it, vi } from "vitest";
import { fetchNotificationPrefs, saveNotificationPref } from "@/lib/notification-preferences";

afterEach(() => vi.unstubAllGlobals());

function stubFetch(answer: () => Promise<Response>) {
  const fetchMock = vi.fn(answer);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

describe("notification preferences", () => {
  it("reads the switches the server has saved", async () => {
    const fetchMock = stubFetch(async () =>
      Response.json({ data: { enabled: true, categories: { med: false, appt: true, vitals: true } } }),
    );

    expect(await fetchNotificationPrefs()).toEqual({ med: false, appt: true, activity: true });
    expect(fetchMock).toHaveBeenCalledWith("/api/v1/notifications/preferences");
  });

  it("sends only the switch that changed", async () => {
    const fetchMock = stubFetch(async () => Response.json({ data: {} }));

    expect(await saveNotificationPref("appt", false)).toBe(true);
    expect(fetchMock).toHaveBeenCalledWith(
      "/api/v1/notifications/preferences",
      expect.objectContaining({ method: "PATCH", body: JSON.stringify({ categories: { appt: false } }) }),
    );
  });

  it("reports a failure instead of pretending it was saved", async () => {
    stubFetch(async () => new Response(null, { status: 500 }));
    expect(await fetchNotificationPrefs()).toBeNull();
    expect(await saveNotificationPref("med", true)).toBe(false);

    stubFetch(async () => {
      throw new TypeError("offline");
    });
    expect(await fetchNotificationPrefs()).toBeNull();
    expect(await saveNotificationPref("med", true)).toBe(false);
  });
});
