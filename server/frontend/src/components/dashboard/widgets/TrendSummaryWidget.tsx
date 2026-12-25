"use client";

import { useCallback, useEffect, useRef, useState, useTransition } from "react";
import { TrendingUp, TrendingDown, Minus, BarChart3 } from "lucide-react";
import { useLocale, useTranslations } from "next-intl";
import { Link } from "@/navigation";
import { TimeRangeSelector } from "@/components/charts/TimeRangeSelector";
import { formatMeasure, formatNumber } from "@/lib/format-utils";
import { fetchTrendAnalysisBatch } from "@/lib/reports-trends-client";
import { cn } from "@/lib/utils";
import type { ReportPeriod, TrendAnalysis } from "@/types/api";

interface MetricDef { key: string; color: string }

const METRICS: MetricDef[] = [
  { key: "heart_rate", color: "#ef4444" },
  { key: "steps",      color: "#3b82f6" },
  { key: "sleep",      color: "#8b5cf6" },
  { key: "calories",   color: "#f97316" },
  { key: "weight",     color: "#f59e0b" },
];

// ── Mini sparkline SVG ─────────────────────────────────────────────────────────
function Sparkline({ points, color }: { points: number[]; color: string }) {
  if (points.length < 2) return null;

  const W = 64, H = 24;
  const min = Math.min(...points);
  const max = Math.max(...points);
  const range = max - min || 1;

  const coords = points.map((v, i) => {
    const x = (i / (points.length - 1)) * W;
    const y = H - ((v - min) / range) * (H - 4) - 2;
    return `${x.toFixed(1)},${y.toFixed(1)}`;
  });

  const lastX = W;
  const lastY = H - ((points[points.length - 1] - min) / range) * (H - 4) - 2;
  const gradId = `sg${color.replace("#", "")}`;

  const areaPath = `M0,${H} L${coords.join(" L")} L${lastX},${H} Z`;
  const linePath = `M${coords.join(" L")}`;

  return (
    <svg width={W} height={H} viewBox={`0 0 ${W} ${H}`} className="overflow-visible" aria-hidden>
      <defs>
        <linearGradient id={gradId} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%"   stopColor={color} stopOpacity="0.25" />
          <stop offset="100%" stopColor={color} stopOpacity="0.02" />
        </linearGradient>
      </defs>
      <path d={areaPath} fill={`url(#${gradId})`} />
      <path d={linePath} fill="none" stroke={color} strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx={lastX} cy={lastY.toFixed(1)} r="2.5" fill={color} />
    </svg>
  );
}

interface Props { initialPeriod?: ReportPeriod }

export function TrendSummaryWidget({ initialPeriod = "7d" }: Props) {
  const t      = useTranslations("dashboard.trends");
  const locale = useLocale();
  const [period,    setPeriod]    = useState<ReportPeriod>(initialPeriod);
  const [trends,    setTrends]    = useState<Record<string, TrendAnalysis>>({});
  const [isPending, startTransition] = useTransition();
  const latestTrendRequestId = useRef(0);

  const loadTrends = useCallback((p: ReportPeriod) => {
    const requestId = latestTrendRequestId.current + 1;
    latestTrendRequestId.current = requestId;
    startTransition(async () => {
      const data = await fetchTrendAnalysisBatch(METRICS.map((m) => m.key), p);
      if (latestTrendRequestId.current === requestId) {
        setTrends(data);
      }
    });
  }, [startTransition]);

  useEffect(() => { loadTrends(period); }, [loadTrends, period]);

  return (
    <div className="rounded-xl border border-border bg-card overflow-hidden">

      {/* ── Header ── */}
      <div className="flex flex-wrap items-center justify-between gap-3 px-5 pt-4 pb-3 border-b border-border">
        <div className="flex items-center gap-2.5 min-w-0">
          <div className="size-7 rounded-lg bg-primary/10 flex items-center justify-center flex-shrink-0">
            <BarChart3 className="size-4 text-primary" aria-hidden />
          </div>
          <div className="min-w-0">
            <p className="text-sm font-semibold text-foreground">{t("title")}</p>
            <p className="text-[11px] text-muted-foreground">{t("subtitle")}</p>
          </div>
        </div>
        <div className="min-w-0">
          <TimeRangeSelector value={period} onChange={setPeriod} />
        </div>
      </div>

      {/* ── Content ── */}
      <div className="px-5 py-4">
        {isPending ? (
          /* Loading skeleton */
          <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-5 gap-3">
            {METRICS.map((m) => (
              <div key={m.key} className="rounded-lg border border-border p-3 space-y-2">
                <div className="flex items-center justify-between">
                  <div className="size-2 rounded-full animate-pulse" style={{ backgroundColor: m.color }} />
                  <div className="w-12 h-4 rounded-full bg-muted animate-pulse" />
                </div>
                <div className="h-3 w-16 rounded bg-muted animate-pulse" />
                <div className="h-5 w-20 rounded bg-muted animate-pulse" />
                <div className="h-6 w-full rounded bg-muted animate-pulse opacity-40" />
              </div>
            ))}
          </div>
        ) : Object.keys(trends).length === 0 ? (
          <p className="text-sm text-muted-foreground text-center py-6">{t("noData")}</p>
        ) : (
          <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-5 gap-3">
            {METRICS.map((m) => {
              const data = trends[m.key];
              if (!data) return (
                <div key={m.key} className="rounded-lg border border-border p-3 opacity-40">
                  <div className="flex items-center justify-between mb-1.5">
                    <span className="size-2 rounded-full" style={{ backgroundColor: m.color }} />
                    <Minus className="size-3.5 text-muted-foreground" />
                  </div>
                  <p className="text-[11px] text-muted-foreground">{t(`metrics.${m.key}` as Parameters<typeof t>[0])}</p>
                  <p className="text-lg font-bold text-muted-foreground mt-0.5">--</p>
                </div>
              );

              // The arrow follows the number, the colour says whether that is good.
              const Icon   = data.change_percent > 0 ? TrendingUp : data.change_percent < 0 ? TrendingDown : Minus;
              const sign   = data.change_percent > 0 ? "+" : "";
              // Days without a reading arrive as 0; the card shows the latest real reading.
              const sparkPts = data.data_points.map((p) => p.value).filter((value) => value > 0);
              const latest = sparkPts.at(-1);

              const oneDecimal = { maximumFractionDigits: 1 };
              const dispVal = latest === undefined
                ? "--"
                : latest >= 1000
                  ? `${formatNumber(latest / 1000, locale, oneDecimal)}k`
                  : formatMeasure(latest, data.unit, locale);

              const trendColor =
                data.trend === "improving" ? "text-emerald-500"
                : data.trend === "declining" ? "text-destructive"
                : "text-muted-foreground";

              const trendPillBg =
                data.trend === "improving"
                  ? "bg-emerald-50 dark:bg-emerald-950/30"
                  : data.trend === "declining"
                    ? "bg-red-50 dark:bg-red-950/30"
                    : "bg-muted/50";

              return (
                <Link
                  key={m.key}
                  href={`/dashboard/reports/trends?metric=${m.key}&period=${period}`}
                  className="rounded-lg border border-border p-3 hover:bg-muted/50 transition-colors group flex flex-col"
                >
                  {/* Top row: dot + trend pill */}
                  <div className="flex items-center justify-between mb-1.5">
                    <span className="size-2 rounded-full flex-shrink-0" style={{ backgroundColor: m.color }} />
                    <div className={cn(
                      "flex items-center gap-0.5 rounded-full px-1.5 py-0.5",
                      trendPillBg,
                    )}>
                      <Icon className={cn("size-3 transition-transform group-hover:scale-110 flex-shrink-0", trendColor)} />
                      <span className={cn("text-[9px] font-bold tabular-nums", trendColor)}>
                        {sign}{formatNumber(data.change_percent, locale, oneDecimal)}%
                      </span>
                    </div>
                  </div>

                  {/* Label */}
                  <p className="text-[11px] text-muted-foreground leading-none">{t(`metrics.${m.key}` as Parameters<typeof t>[0])}</p>

                  {/* Value */}
                  <p className="text-lg font-bold text-foreground tabular-nums mt-1 leading-none">
                    {dispVal}
                    <span className="text-[10px] font-normal text-muted-foreground ml-1">{t(`units.${m.key}` as Parameters<typeof t>[0])}</span>
                  </p>

                  {/* Sparkline */}
                  <div className="mt-2 flex justify-start">
                    <Sparkline points={sparkPts} color={m.color} />
                  </div>
                </Link>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
