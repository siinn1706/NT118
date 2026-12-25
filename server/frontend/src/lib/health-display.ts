/**
 * Readable text for the codes the API sends in place of sentences
 * (`HEART_RATE_HIGH`, `TREND_SUMMARY`, `STEPS`...).
 */
import { formatNumber } from "@/lib/format-utils";
import type { TrendAnalysis } from "@/types/api";

/** What `useTranslations()` and `await getTranslations()` have in common. */
export interface Translate {
  (key: string, values?: Record<string, string | number>): string;
  has(key: string): boolean;
}

interface CodedAlert {
  message: string;
  alert_code?: string;
  alert_params?: Record<string, unknown>;
}

function textOr(t: Translate, key: string, fallback: string): string {
  return t.has(key) ? t(key) : fallback;
}

/**
 * The API fills a day without a reading with 0. Charts, tables and exports leave such a
 * day empty: a heart rate or a weight of 0 would read as a real value.
 */
export function measured(value: number | null | undefined): number | null {
  return value ? value : null;
}

/** One day of `/analytics/compare`. */
export interface DailyMetrics {
  date: string;
  values: Record<string, number | null>;
}

export interface Reading {
  date: string;
  value: number;
  /** Value of the reading before it, `null` when there is none in the period. */
  previous: number | null;
}

/** The last day that has a reading of `metric`. Days come oldest first. */
export function latestReading(days: DailyMetrics[], metric: string): Reading | null {
  const readings = days.flatMap((day) => {
    const value = measured(day.values[metric]);
    return value === null ? [] : [{ date: day.date, value }];
  });
  const last = readings.at(-1);
  return last ? { ...last, previous: readings.at(-2)?.value ?? null } : null;
}

/** Name of a trend metric (`heart_rate`). */
export function metricName(t: Translate, metric: string): string {
  return textOr(t, `trends.metrics.${metric}`, metric);
}

/** Name of the metric an alert is about (`HEART_RATE`). */
export function alertMetricName(t: Translate, code: string): string {
  return textOr(t, `dashboard.risk.factorLabels.${code}`, code);
}

export function alertText(t: Translate, alert: CodedAlert, locale: string): string {
  const key = `dashboard.risk.alerts.${alert.alert_code ?? alert.message}`;
  if (!t.has(key)) return alert.message;
  const show = (value: unknown) =>
    typeof value === "number" ? formatNumber(value, locale, { maximumFractionDigits: 1 }) : "--";
  return t(key, {
    value: show(alert.alert_params?.value),
    threshold: show(alert.alert_params?.threshold),
  });
}

export function trendSummaryText(t: Translate, analysis: TrendAnalysis, locale: string): string {
  const key = `dashboard.risk.trendSummary.${analysis.ai_summary}`;
  if (!t.has(key)) return analysis.ai_summary;
  const change = Math.round(analysis.change_percent * 10) / 10;
  return t(key, {
    metric: metricName(t, analysis.metric),
    period: t(`reports.period${analysis.period}`),
    trend: t(`reports.trend.${analysis.trend}`).toLocaleLowerCase(locale),
    change: `${change > 0 ? "+" : ""}${formatNumber(change, locale)}`,
  });
}

/** One-line description of a report section. */
export function sectionSummary(t: Translate, summaryCode: string): string {
  return textOr(t, `dashboard.risk.sections.${summaryCode}.summary`, summaryCode);
}
