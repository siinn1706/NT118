"use client";

import { useState } from "react";
import { useTranslations, useLocale } from "next-intl";
import { Button } from "@/components/ui/button";
import { ChevronLeft, ChevronRight } from "lucide-react";
import type { TimeseriesPoint } from "@/types/api";
import { formatDay, formatMeasure, formatNumber, getUnitLabel } from "@/lib/format-utils";
import { measured } from "@/lib/health-display";

interface DetailDataTableProps {
  data: TimeseriesPoint[];
  unit: string;
  /** Heading of the second column; without it the column is left out. */
  secondaryLabel?: string;
  /** Whether 0 is a result (0% adherence) instead of a day without a reading. */
  zeroIsReading?: boolean;
}

const PAGE_SIZE = 10;

export function DetailDataTable({
  data,
  unit,
  secondaryLabel,
  zeroIsReading = false,
}: DetailDataTableProps) {
  const t = useTranslations("reports.detail");
  const locale = useLocale();
  const [page, setPage] = useState(0);

  const show = (value: number | undefined, format: (reading: number) => string) => {
    const reading = zeroIsReading ? value : measured(value);
    return typeof reading === "number" ? format(reading) : "—";
  };

  const totalPages = Math.ceil(data.length / PAGE_SIZE);
  const slice = data.slice(page * PAGE_SIZE, page * PAGE_SIZE + PAGE_SIZE);

  return (
    <div className="rounded-xl border border-border bg-card overflow-hidden">
      <div className="px-5 py-3 border-b border-border">
        <h3 className="text-sm font-semibold text-foreground">{t("dataTable")}</h3>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full text-xs">
          <thead>
            <tr className="border-b border-border bg-muted/40">
              <th className="px-4 py-2.5 text-left font-semibold text-muted-foreground">{t("date")}</th>
              <th className="px-4 py-2.5 text-right font-semibold text-muted-foreground">
                {t("value")} ({getUnitLabel(unit, locale)})
              </th>
              {secondaryLabel && (
                <th className="px-4 py-2.5 text-right font-semibold text-muted-foreground">
                  {secondaryLabel}
                </th>
              )}
            </tr>
          </thead>
          <tbody>
            {slice.map((row) => (
              <tr key={row.date} className="border-b border-border last:border-0 hover:bg-muted/30 transition-colors">
                <td className="px-4 py-2.5 whitespace-nowrap tabular-nums text-muted-foreground">{formatDay(row.date, locale)}</td>
                <td className="px-4 py-2.5 text-right font-medium tabular-nums">
                  {show(row.value, (v) => formatMeasure(v, unit, locale))}
                </td>
                {secondaryLabel && (
                  <td className="px-4 py-2.5 text-right text-muted-foreground tabular-nums">
                    {show(row.value2, (v) => formatNumber(v, locale, { maximumFractionDigits: 1 }))}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {/* Pagination */}
      {totalPages > 1 && (
        <div className="flex items-center justify-between px-5 py-2.5 border-t border-border">
          <span className="text-[11px] text-muted-foreground">
            {t("pageOf", { page: page + 1, total: totalPages })}
          </span>
          <div className="flex gap-1">
            <Button
              variant="ghost"
              size="icon"
              className="size-7"
              disabled={page === 0}
              onClick={() => setPage((p) => p - 1)}
              aria-label={t("previousPage")}
            >
              <ChevronLeft className="size-4" aria-hidden />
            </Button>
            <Button
              variant="ghost"
              size="icon"
              className="size-7"
              disabled={page === totalPages - 1}
              onClick={() => setPage((p) => p + 1)}
              aria-label={t("nextPage")}
            >
              <ChevronRight className="size-4" aria-hidden />
            </Button>
          </div>
        </div>
      )}
    </div>
  );
}
