"use client";

import { useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { Button } from "@/components/ui/button";
import {
  Popover,
  PopoverContent,
  PopoverTrigger,
} from "@/components/ui/popover";
import { CalendarIcon } from "lucide-react";
import { axisDay } from "@/lib/format-utils";
import { deviceToday, isDayRange } from "@/lib/local-day";
import type { ReportPeriod } from "@/types/api";

interface TimeRangeSelectorProps {
  value: ReportPeriod | "custom";
  dateFrom?: string;
  dateTo?: string;
  onChange: (period: ReportPeriod) => void;
  /** Adds the "custom" button. Leave it out where the data only comes in fixed periods. */
  onCustomRange?: (dateFrom: string, dateTo: string) => void;
}

export function TimeRangeSelector({
  value,
  dateFrom,
  dateTo,
  onChange,
  onCustomRange,
}: TimeRangeSelectorProps) {
  const t = useTranslations("common.timeRange");
  const PRESETS: { label: string; value: ReportPeriod }[] = [
    { label: t("days7"), value: "7d" },
    { label: t("days30"), value: "30d" },
    { label: t("days90"), value: "90d" },
  ];

  return (
    <div className="flex items-center gap-1 overflow-x-auto scrollbar-none min-w-0">
      {PRESETS.map((preset) => (
        <Button
          key={preset.value}
          variant={value === preset.value ? "default" : "outline"}
          size="sm"
          className="flex-shrink-0"
          onClick={() => onChange(preset.value)}
        >
          {preset.label}
        </Button>
      ))}
      {onCustomRange && (
        <CustomRange active={value === "custom"} dateFrom={dateFrom} dateTo={dateTo} onApply={onCustomRange} />
      )}
    </div>
  );
}

function CustomRange({
  active,
  dateFrom = "",
  dateTo = "",
  onApply,
}: {
  active: boolean;
  dateFrom?: string;
  dateTo?: string;
  onApply: (dateFrom: string, dateTo: string) => void;
}) {
  const t = useTranslations("common.timeRange");
  const locale = useLocale();
  const [open, setOpen] = useState(false);
  const [from, setFrom] = useState(dateFrom);
  const [to, setTo] = useState(dateTo);
  const valid = isDayRange(from, to);

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <Button variant={active ? "default" : "outline"} size="sm" className="gap-1 flex-shrink-0">
          <CalendarIcon className="size-3" />
          {active && dateFrom && dateTo ? `${axisDay(dateFrom, locale)} - ${axisDay(dateTo, locale)}` : t("custom")}
        </Button>
      </PopoverTrigger>
      <PopoverContent className="w-auto" align="end">
        <div className="flex flex-col gap-3 p-3">
          <div className="grid grid-cols-2 gap-3">
            <div className="flex flex-col gap-1">
              <span className="text-xs text-muted-foreground">{t("fromDate")}</span>
              <input
                type="date"
                aria-label={t("fromDate")}
                value={from}
                max={to || deviceToday()}
                onChange={(e) => setFrom(e.target.value)}
                className="rounded-md border border-input bg-background px-2 py-1 text-sm"
              />
            </div>
            <div className="flex flex-col gap-1">
              <span className="text-xs text-muted-foreground">{t("toDate")}</span>
              <input
                type="date"
                aria-label={t("toDate")}
                value={to}
                min={from || undefined}
                max={deviceToday()}
                onChange={(e) => setTo(e.target.value)}
                className="rounded-md border border-input bg-background px-2 py-1 text-sm"
              />
            </div>
          </div>
          {from && to && !valid && (
            <p role="alert" className="text-xs text-destructive">
              {t("invalidRange")}
            </p>
          )}
          <Button
            size="sm"
            disabled={!valid}
            onClick={() => {
              onApply(from, to);
              setOpen(false);
            }}
          >
            {t("apply")}
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
}
