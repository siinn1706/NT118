"use client";

import { useState } from "react";
import { useLocale, useTranslations } from "next-intl";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { EChartWrapper } from "@/components/charts/EChartWrapper";
import { getUnitLabel } from "@/lib/format-utils";
import { measured, metricName } from "@/lib/health-display";
import type { TrendAnalysis } from "@/types/api";
import type { EChartsOption } from "echarts-for-react";

const COLORS = {
  left:  "#41BCE6",
  right: "#E8BDB7",
  grid:  "rgba(255,255,255,0.06)",
  axis:  "rgba(255,255,255,0.35)",
};

interface MetricComparePanelProps {
  primary: TrendAnalysis;
  comparisons: TrendAnalysis[]; // list of other available metrics
}

export function MetricComparePanel({ primary, comparisons }: MetricComparePanelProps) {
  const t = useTranslations("trends");
  const tAll = useTranslations();
  const locale = useLocale();
  const [compareId, setCompareId] = useState<string>(comparisons[0]?.metric ?? "");

  // The list changes with the page's main metric, so the earlier choice can be gone.
  const secondary = comparisons.find((c) => c.metric === compareId) ?? comparisons[0];
  const secondaryByDate = new Map(secondary?.data_points.map((p) => [p.date, p.value]));

  const dates = primary.data_points.map((p) => p.date);
  const primaryVals  = primary.data_points.map((p) => measured(p.value));
  const secondaryVals = dates.map((date) => measured(secondaryByDate.get(date)));

  const option: EChartsOption = {
    backgroundColor: "transparent",
    tooltip: { trigger: "axis", backgroundColor: "#0F2743", borderColor: "#1B3A5C",
      textStyle: { color: "#e2e8f0", fontSize: 11 } },
    legend: {
      top: 0, right: 0, itemWidth: 12, itemHeight: 8,
      textStyle: { color: "#94a3b8", fontSize: 11 },
    },
    grid: { top: 52, left: 52, right: 52, bottom: 28, containLabel: false },
    xAxis: {
      type: "category", data: dates,
      axisLine: { lineStyle: { color: COLORS.axis } },
      axisTick: { show: false },
      axisLabel: {
        color: "#64748b", fontSize: 10,
        interval: Math.floor(dates.length / 6),
      },
      splitLine: { show: false },
    },
    yAxis: [
      {
        type: "value", name: getUnitLabel(primary.unit, locale),
        nameTextStyle: { color: COLORS.left, fontSize: 10 },
        axisLine: { show: true, lineStyle: { color: COLORS.left } },
        axisTick: { show: false },
        splitLine: { lineStyle: { color: COLORS.grid } },
        axisLabel: { color: "#64748b", fontSize: 10 },
      },
      {
        type: "value", name: secondary ? getUnitLabel(secondary.unit, locale) : "",
        nameTextStyle: { color: COLORS.right, fontSize: 10 },
        axisLine: { show: true, lineStyle: { color: COLORS.right } },
        axisTick: { show: false },
        splitLine: { show: false },
        axisLabel: { color: "#64748b", fontSize: 10 },
      },
    ],
    series: [
      {
        name: metricName(tAll, primary.metric),
        type: "line",
        yAxisIndex: 0,
        data: primaryVals,
        smooth: true,
        connectNulls: true,
        showSymbol: primaryVals.filter((v) => v !== null).length < 2,
        itemStyle: { color: COLORS.left },
        lineStyle: { color: COLORS.left, width: 2.5 },
        areaStyle: {
          color: { type: "linear", x: 0, y: 0, x2: 0, y2: 1,
            colorStops: [
              { offset: 0, color: "rgba(65,188,230,0.13)" },
              { offset: 1, color: "rgba(65,188,230,0)" },
            ],
          },
        },
      },
      ...(secondary
        ? [{
            name: metricName(tAll, secondary.metric),
            type: "line" as const,
            yAxisIndex: 1,
            data: secondaryVals,
            smooth: true,
            connectNulls: true,
            showSymbol: secondaryVals.filter((v) => v !== null).length < 2,
            itemStyle: { color: COLORS.right },
            lineStyle: { color: COLORS.right, width: 2 },
            areaStyle: {
              color: { type: "linear" as const, x: 0, y: 0, x2: 0, y2: 1,
                colorStops: [
                  { offset: 0, color: "rgba(232,189,183,0.1)" },
                  { offset: 1, color: "rgba(232,189,183,0)" },
                ],
              },
            },
          }]
        : []),
    ],
  };

  if (comparisons.length === 0) return null;

  return (
    <div className="rounded-xl border border-border bg-card p-4 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-sm font-semibold text-foreground">{t("compare")}</h3>
        <Select value={secondary.metric} onValueChange={setCompareId}>
          <SelectTrigger className="h-7 w-44 text-xs">
            <SelectValue placeholder={t("compareMetric")} />
          </SelectTrigger>
          <SelectContent>
            {comparisons.map((c) => (
              <SelectItem key={c.metric} value={c.metric} className="text-xs">
                {metricName(tAll, c.metric)}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
      </div>
      <EChartWrapper option={option} height={280} />
    </div>
  );
}
