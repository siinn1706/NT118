/**
 * Analytics data helpers — called in Server Components (direct) or Client Components (HTTP).
 * Server Components: import and call the service functions directly.
 * Client Components: use bffFetch() with HTTP call to /api/v1/analytics/*.
 *
 * analytics-data.ts replaces the BFF HTTP route as the primary entry point for Server Components.
 * The BFF routes remain for Client Components (which cannot import server code).
 */
import { serverGet } from "@/lib/server-get";
import type {
  AggregationPoint,
  AggregationResponse,
  ComparisonPoint,
  ComparisonResponse,
  GoalProgressPoint,
  GoalProgressResponse,
  PeriodComparisonResponse,
  MetricType,
  AggregationPeriod,
  ReportPeriod,
} from "@/types/api";

export async function getAggregatedMetrics(
  metricType: MetricType,
  period: AggregationPeriod = "daily",
  dateFrom?: string,
  dateTo?: string
): Promise<AggregationPoint[]> {
  let url = `/api/v1/analytics/aggregated?metric_type=${metricType}&period=${period}`;
  if (dateFrom) url += `&date_from=${dateFrom}`;
  if (dateTo) url += `&date_to=${dateTo}`;
  const json = await serverGet<AggregationResponse>(url);
  return json?.data ?? [];
}

export async function getMultiMetricComparison(
  metrics: MetricType[],
  period: ReportPeriod = "30d"
): Promise<ComparisonPoint[]> {
  const json = await serverGet<ComparisonResponse>(
    `/api/v1/analytics/compare?metrics=${metrics.join(",")}&period=${period}`
  );
  return json?.data ?? [];
}

export async function getGoalProgress(
  metric: MetricType,
  target: number,
  period: ReportPeriod = "30d"
): Promise<GoalProgressPoint[]> {
  const json = await serverGet<GoalProgressResponse>(
    `/api/v1/analytics/goal-progress?metric=${metric}&target=${target}&period=${period}`
  );
  return json?.data ?? [];
}

export async function getPeriodComparison(
  metric: MetricType,
  period: ReportPeriod = "30d"
): Promise<PeriodComparisonResponse["data"] | null> {
  const json = await serverGet<PeriodComparisonResponse>(
    `/api/v1/analytics/period-comparison?metric=${metric}&period=${period}`
  );
  return json?.data ?? null;
}

// Calories come from meals, not health_metrics
export async function getMealCalorieProgress(days: number = 7): Promise<GoalProgressPoint[]> {
  const json = await serverGet<GoalProgressResponse>(
    `/api/v1/analytics/meal-calories?days=${days}&target=2000`
  );
  return json?.data ?? [];
}
