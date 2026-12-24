import { describe, expect, it } from "vitest";

import { dayOf, hourOf, isDayRange, lastDays, shiftDay } from "@/lib/local-day";

// 06:30 on 25 December in Vietnam, still the 24th in UTC.
const EARLY_MORNING = "2026-12-24T23:30:00Z";

describe("local day", () => {
  it("puts an early breakfast on the day it was eaten", () => {
    expect(dayOf(EARLY_MORNING)).toBe("2026-12-25");
    expect(dayOf(EARLY_MORNING, "UTC")).toBe("2026-12-24");
  });

  it("reads the hour on the local clock", () => {
    expect(hourOf(EARLY_MORNING)).toBe(6);
    expect(hourOf("2026-12-24T17:00:00Z")).toBe(0);
  });

  it("crosses month and year ends", () => {
    expect(shiftDay("2026-12-31", 1)).toBe("2027-01-01");
    expect(shiftDay("2028-03-01", -1)).toBe("2028-02-29");
  });

  it("ends the window today", () => {
    expect(lastDays(3, Date.parse(EARLY_MORNING))).toEqual(["2026-12-23", "2026-12-24", "2026-12-25"]);
  });

  it("accepts only real days, in order, in a window the API takes", () => {
    expect(isDayRange("2026-12-01", "2026-12-01")).toBe(true);
    expect(isDayRange("2025-12-24", "2026-12-25")).toBe(true);
    expect(isDayRange("2025-12-23", "2026-12-25")).toBe(false);
    expect(isDayRange("2026-12-02", "2026-12-01")).toBe(false);
    expect(isDayRange("2026-13-01", "2026-12-01")).toBe(false);
    expect(isDayRange("", "2026-12-01")).toBe(false);
    expect(isDayRange(undefined, undefined)).toBe(false);
  });
});
