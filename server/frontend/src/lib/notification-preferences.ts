/** The kinds of notification the server lets people turn off. */
export type NotificationCategory = "med" | "appt" | "activity";
export type NotificationPrefs = Record<NotificationCategory, boolean>;

const ENDPOINT = "/api/v1/notifications/preferences";

/** What the server has saved, or `null` when it cannot be read. */
export async function fetchNotificationPrefs(): Promise<NotificationPrefs | null> {
  try {
    const res = await fetch(ENDPOINT);
    if (!res.ok) return null;
    const categories = (await res.json())?.data?.categories;
    if (!categories || typeof categories !== "object") return null;
    // The server sends every kind it has a switch for: one that is missing is on.
    return {
      med: categories.med !== false,
      appt: categories.appt !== false,
      activity: categories.activity !== false,
    };
  } catch {
    return null;
  }
}

/** Turns one kind on or off. Returns whether the server saved it. */
export async function saveNotificationPref(category: NotificationCategory, on: boolean): Promise<boolean> {
  try {
    const res = await fetch(ENDPOINT, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ categories: { [category]: on } }),
    });
    return res.ok;
  } catch {
    return false;
  }
}
