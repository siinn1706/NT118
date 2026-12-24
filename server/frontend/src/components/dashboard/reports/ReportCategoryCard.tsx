import {
  HeartPulse,
  UtensilsCrossed,
  Footprints,
  Moon,
  Scale,
  Pill,
  ChevronRight,
  TrendingUp,
  TrendingDown,
  Minus,
} from "lucide-react";
import { getTranslations } from "next-intl/server";
import { Link } from "@/navigation";
import { Badge } from "@/components/ui/badge";
import type { ReportSection } from "@/types/api";
import { statusColor, statusBadgeVariant, trendColor } from "@/lib/report-utils";
import { formatMeasure, formatNumber, getUnitLabel } from "@/lib/format-utils";
import { sectionSummary } from "@/lib/health-display";

// ─── Icon map ────────────────────────────────────────────────────────────────

const CATEGORY_ICONS = {
  vitals:     HeartPulse,
  nutrition:  UtensilsCrossed,
  activity:   Footprints,
  sleep:      Moon,
  bmi:        Scale,
  medication: Pill,
} as const;

const CATEGORY_COLORS: Record<string, string> = {
  vitals:     "#E8BDB7",
  nutrition:  "#41BCE6",
  activity:   "#6DE7F7",
  sleep:      "#E7DEA7",
  bmi:        "#E3B79A",
  medication: "#A8D8A8",
};

interface ReportCategoryCardProps {
  section: ReportSection;
  locale: string;
  period: string;
}

export async function ReportCategoryCard({
  section,
  locale,
  period,
}: ReportCategoryCardProps) {
  const [t, tAll] = await Promise.all([getTranslations("reports"), getTranslations()]);
  const name = t(`categories.${section.category}` as Parameters<typeof t>[0]);
  const hasReadings = section.data.some((d) => section.category === "medication" || d.value > 0);

  const Icon = CATEGORY_ICONS[section.category] ?? HeartPulse;
  const iconColor = CATEGORY_COLORS[section.category] ?? "#41BCE6";

  // The arrow follows the number, the colour and the label say whether that is good.
  const change = section.stats.change_percent;
  const TrendIcon = change > 0 ? TrendingUp : change < 0 ? TrendingDown : Minus;

  const trendCls = trendColor(section.stats.trend);

  return (
    <Link
      href={`/dashboard/reports/${section.category}?period=${period}`}
      className="group rounded-xl border border-border bg-card p-5 flex flex-col gap-3 hover:shadow-md transition-shadow duration-200 cursor-pointer"
      aria-label={`${t("viewDetail")}: ${name}`}
    >
      {/* Header row */}
      <div className="flex items-start justify-between gap-2">
        <div className="flex items-center gap-2">
          <div
            className="rounded-lg p-2"
            style={{ backgroundColor: `${iconColor}20` }}
          >
            <Icon className="size-4" style={{ color: iconColor }} aria-hidden />
          </div>
          <span className="text-sm font-semibold text-foreground">
            {name}
          </span>
        </div>
        <Badge
          variant={hasReadings ? statusBadgeVariant(section.status) : "outline"}
          className="text-[10px] px-1.5 py-0 shrink-0"
        >
          {!hasReadings
            ? tAll("dashboard.reports.noData")
            : t(`status${section.status.charAt(0).toUpperCase() + section.status.slice(1)}` as Parameters<typeof t>[0])}
        </Badge>
      </div>

      {/* Main stat */}
      <div>
        <p className={`text-2xl font-bold tabular-nums ${hasReadings ? statusColor(section.status) : "text-muted-foreground"}`}>
          {hasReadings ? formatMeasure(section.stats.average, section.stats.unit, locale) : "--"}
          {hasReadings && (
            <span className="text-xs font-normal text-muted-foreground ml-1">
              {getUnitLabel(section.stats.unit, locale)}
            </span>
          )}
        </p>
        <p className="text-[11px] text-muted-foreground mt-0.5">
          {t("stats.average")}
        </p>
      </div>

      {/* Trend row */}
      <div className="flex items-center justify-between">
        <div className={`flex items-center gap-1 text-xs font-medium ${trendCls} ${hasReadings ? "" : "invisible"}`}>
          <TrendIcon className="size-3.5" aria-hidden />
          <span>
            {change > 0 ? "+" : ""}
            {formatNumber(change, locale, { maximumFractionDigits: 1 })}%
          </span>
          <span className="text-muted-foreground font-normal">
            {t(`trend.${section.stats.trend}` as Parameters<typeof t>[0])}
          </span>
        </div>
        <ChevronRight className="size-4 text-muted-foreground group-hover:text-foreground transition-colors" aria-hidden />
      </div>

      {/* Summary line */}
      <p className="text-[11px] text-muted-foreground line-clamp-2 leading-relaxed">
        {sectionSummary(tAll, section.summary)}
      </p>

      {/* Alert badge */}
      {section.alerts.length > 0 && (
        <div className="flex items-center gap-1 text-[10px] font-medium text-amber-600 dark:text-amber-400">
          <span className="inline-block size-1.5 rounded-full bg-amber-500" aria-hidden />
          {t("alertsCount", { count: section.alerts.length })}
        </div>
      )}
    </Link>
  );
}
