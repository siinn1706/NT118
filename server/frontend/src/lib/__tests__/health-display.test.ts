import { createTranslator } from "use-intl/core";
import { describe, expect, it } from "vitest";

import en from "../../../messages/en.json";
import vi from "../../../messages/vi.json";
import {
  alertText,
  latestReading,
  measured,
  sectionSummary,
  trendSummaryText,
  type Translate,
} from "@/lib/health-display";
import { axisDay, formatDay, getUnitLabel } from "@/lib/format-utils";
import type { TrendAnalysis } from "@/types/api";

const tVi = createTranslator({ locale: "vi", messages: vi }) as unknown as Translate;
const tEn = createTranslator({ locale: "en", messages: en }) as unknown as Translate;

const analysis: TrendAnalysis = {
  metric: "steps",
  metric_label: "STEPS",
  unit: "steps",
  period: "7d",
  data_points: [{ date: "2026-05-29", value: 8000 }],
  trend_line: [8000],
  prediction: [],
  anomalies: [],
  trend: "improving",
  change_percent: 12.34,
  ai_summary: "TREND_SUMMARY",
};

describe("health display", () => {
  it("leaves out days the API filled with 0", () => {
    expect([0, null, undefined, 72].map(measured)).toEqual([null, null, null, 72]);
  });

  it("writes an alert code as a sentence with its numbers", () => {
    const alert = {
      message: "HEART_RATE_HIGH",
      alert_code: "HEART_RATE_HIGH",
      alert_params: { value: 121, threshold: 100 },
    };
    for (const [t, locale] of [[tVi, "vi"], [tEn, "en"]] as const) {
      const text = alertText(t, alert, locale);
      expect(text).not.toContain("HEART_RATE_HIGH");
      expect(text).toContain("121");
    }
  });

  it("keeps text that is not a known code", () => {
    expect(alertText(tVi, { message: "Uống đủ nước" }, "vi")).toBe("Uống đủ nước");
    expect(sectionSummary(tVi, "Tóm tắt có sẵn")).toBe("Tóm tắt có sẵn");
  });

  it("describes a trend in the language of the page", () => {
    const textVi = trendSummaryText(tVi, analysis, "vi");
    const textEn = trendSummaryText(tEn, analysis, "en");
    expect(textVi).toContain("+12,3%");
    expect(textEn).toContain("+12.3%");
    expect(textVi).toContain("cải thiện");
    expect(textEn).toContain("improving");
    expect(textVi + textEn).not.toMatch(/TREND_|\{|undefined/);
    expect(trendSummaryText(tVi, { ...analysis, ai_summary: "TREND_NO_DATA" }, "vi")).not.toContain("TREND_");
  });

  it("has a label for the units the report API sends", () => {
    expect(getUnitLabel("gio", "vi")).toBe("giờ");
    expect(getUnitLabel("gio", "en")).toBe("hours");
    expect(getUnitLabel("kg/m2", "vi")).toBe("kg/m²");
  });

  it("finds the last day with a reading, not the last day", () => {
    const days = [
      { date: "2026-12-20", values: { heart_rate: 70 } },
      { date: "2026-12-22", values: { heart_rate: 76 } },
      { date: "2026-12-23", values: { heart_rate: null } },
      { date: "2026-12-24", values: { heart_rate: 0 } },
    ];
    expect(latestReading(days, "heart_rate")).toEqual({ date: "2026-12-22", value: 76, previous: 70 });
    expect(latestReading(days.slice(0, 1), "heart_rate")?.previous).toBeNull();
    expect(latestReading(days, "blood_pressure_systolic")).toBeNull();
  });

  it("writes a calendar day the local way without moving it", () => {
    expect(formatDay("2026-12-05", "vi")).toBe("05/12/2026");
    expect(formatDay("2026-12-05", "en")).toBe("12/05/2026");
    expect(axisDay("2026-12-05", "vi")).toBe("5/12");
    expect(axisDay("2026-12-05", "en")).toBe("12/5");
    expect(axisDay("Mon", "vi")).toBe("Mon");
  });
});
