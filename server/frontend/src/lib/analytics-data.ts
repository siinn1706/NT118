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
  MetricType,
  AggregationPeriod,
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
