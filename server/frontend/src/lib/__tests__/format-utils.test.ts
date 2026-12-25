import { describe, expect, it } from "vitest";
import { formatDate, formatDateTime, formatTime } from "@/lib/format-utils";

describe("dates and times", () => {
  it("are written on the Vietnamese clock wherever the page is drawn", () => {
    const lateEvening = "2026-12-24T23:30:00Z"; // 06:30 on the 25th in Vietnam
    const machineZone = process.env.TZ;
    try {
      for (const zone of ["UTC", "America/New_York"]) {
        process.env.TZ = zone;
        expect(formatDate(lateEvening, "vi")).toBe("25/12/2026");
        expect(formatTime(lateEvening, "vi")).toBe("06:30");
        expect(formatDateTime(lateEvening, "vi")).toContain("06:30");
      }
    } finally {
      if (machineZone === undefined) delete process.env.TZ;
      else process.env.TZ = machineZone;
    }
  });
});
