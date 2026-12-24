"use client";

import { useLocale, useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import { Download, Share2 } from "lucide-react";
import { toast } from "sonner";
import { getUnitLabel } from "@/lib/format-utils";
import { measured, metricName, trendSummaryText } from "@/lib/health-display";
import type { TrendAnalysis } from "@/types/api";

interface TrendExportBarProps {
  analysis: TrendAnalysis;
}

export function TrendExportBar({ analysis }: TrendExportBarProps) {
  const t = useTranslations("trends");
  const tAll = useTranslations();
  const locale = useLocale();
  const metric = metricName(tAll, analysis.metric);

  function handleExportCsv() {
    const rows = [
      [t("chart.srDate"), `${metric} (${getUnitLabel(analysis.unit, locale)})`, t("chart.trendLine")],
      ...analysis.data_points.map((p, i) => [
        p.date,
        measured(p.value)?.toString() ?? "",
        (analysis.trend_line[i] ?? "").toString(),
      ]),
    ];
    const csv = rows.map((r) => r.join(",")).join("\n");
    // Excel reads the file as ANSI without the byte order mark and garbles Vietnamese.
    const blob = new Blob(["\uFEFF", csv], { type: "text/csv;charset=utf-8;" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `trend-${analysis.metric}-${analysis.period}.csv`;
    a.click();
    URL.revokeObjectURL(url);
    toast.success(t("csvDownloaded"));
  }

  function handleShare() {
    const summary = trendSummaryText(tAll, analysis, locale);
    if (navigator.share) {
      navigator
        .share({
          title: t("shareTitle", { metric }),
          text: summary,
        })
        .catch(() => { /* dismissed */ });
    } else {
      navigator.clipboard.writeText(summary).then(() =>
        toast.success(t("summaryCopied"))
      );
    }
  }

  return (
    <div className="flex items-center gap-2 justify-end">
      <Button variant="outline" size="sm" className="gap-1.5 text-xs" onClick={handleShare}>
        <Share2 className="size-4" aria-hidden />
        {t("share")}
      </Button>
      <Button variant="outline" size="sm" className="gap-1.5 text-xs" onClick={handleExportCsv}>
        <Download className="size-4" aria-hidden />
        CSV
      </Button>
    </div>
  );
}
