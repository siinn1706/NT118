import { Suspense } from "react";
import { ProgressPageClient } from "@/components/dashboard/progress/ProgressPageClient";
import { getUserBmiData } from "@/lib/gamification-data";
import { getAggregatedMetrics } from "@/lib/analytics-data";
import type { ReportPeriod } from "@/types/api";
import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";
import { isDayRange, lastDays } from "@/lib/local-day";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("dashboard.nav");
  return { title: t("goals") };
}

function Skeleton() {
  return <div className="animate-pulse rounded-xl bg-muted h-64" />;
}

interface BmiProgressPageProps {
  searchParams: Promise<{ period?: string; from?: string; to?: string }>;
}

const SUPPORTED_PERIODS: readonly ReportPeriod[] = ["7d", "30d", "90d"] as const;
const DEFAULT_PERIOD: ReportPeriod = "30d";

function parsePeriod(raw: string | undefined): ReportPeriod {
  if (!raw) return DEFAULT_PERIOD;
  return (SUPPORTED_PERIODS as readonly string[]).includes(raw)
    ? (raw as ReportPeriod)
    : DEFAULT_PERIOD;
}

/** The (date_from, date_to) pair the aggregated endpoint expects for a report window. */
function periodToDateRange(period: ReportPeriod): { dateFrom: string; dateTo: string } {
  const days = period === "7d" ? 7 : period === "90d" ? 90 : 30;
  const dates = lastDays(days);
  return { dateFrom: dates[0], dateTo: dates[dates.length - 1] };
}

async function BmiProgressContent({
  period,
  dateFrom,
  dateTo,
  nowIso,
}: {
  period: ReportPeriod | "custom";
  dateFrom: string;
  dateTo: string;
  nowIso: string;
}) {
  const [bmiData, weightHistory] = await Promise.all([
    getUserBmiData(),
    getAggregatedMetrics("weight_kg", "daily", dateFrom, dateTo),
  ]);

  return (
    <ProgressPageClient
      bmiData={bmiData}
      weightHistory={weightHistory}
      period={period}
      dateFrom={dateFrom}
      dateTo={dateTo}
      nowIso={nowIso}
    />
  );
}

export default async function ProgressPage({ searchParams }: BmiProgressPageProps) {
  const params = await searchParams;
  const custom =
    params.period === "custom" && params.from && params.to && isDayRange(params.from, params.to)
      ? { dateFrom: params.from, dateTo: params.to }
      : null;
  const period = custom ? "custom" : parsePeriod(params.period);
  const { dateFrom, dateTo } = custom ?? periodToDateRange(parsePeriod(params.period));
  // Compute "now" once on the server so `TodayInsightCard.interpretBmiSeries`
  // returns the same result during SSR and the first client render — avoids
  // hydration-time `data-insight-kind` mismatches when the visit straddles UTC
  // midnight or the user has a stale HTML cache.
  const nowIso = new Date().toISOString();

  return (
    <Suspense key={`${dateFrom}_${dateTo}`} fallback={<Skeleton />}>
      <BmiProgressContent period={period} dateFrom={dateFrom} dateTo={dateTo} nowIso={nowIso} />
    </Suspense>
  );
}
