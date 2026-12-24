"use client";

import { useCallback, useEffect, useRef, useState, useTransition } from "react";
import { useTranslations, useLocale } from "next-intl";
import { Heart, Activity, Droplets, Plus } from "lucide-react";
import { Link } from "@/navigation";
import { formatDateTime, formatDay, formatMeasure } from "@/lib/format-utils";
import { latestReading, measured, type DailyMetrics, type Reading } from "@/lib/health-display";
import { isToday } from "@/lib/local-day";
import { METRIC_COLORS } from "@/lib/metric-colors";
import { useVitalsRealtimeRefresh } from "@/hooks/useVitalsRealtimeRefresh";
import { Skeleton } from "@/components/ui/skeleton";
import { TimeRangeSelector } from "@/components/charts/TimeRangeSelector";
import { VitalsLineChart } from "@/components/charts/VitalsLineChart";
import { PageHeader } from "@/components/shared/page";
import type { ReportPeriod } from "@/types/api";

interface DeviceItem {
  id: string;
  provider: string;
  name: string;
  connected: boolean;
  last_sync: string | null;
}

async function fetchDevices(noDeviceInfoLabel: string): Promise<DeviceItem[]> {
  const res = await fetch("/api/v1/devices", { credentials: "include" });
  if (!res.ok) return [];
  const json = await res.json().catch(() => null);
  if (!Array.isArray(json?.data)) return [];
  return json.data.map(
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    (item: any): DeviceItem => ({
      id: typeof item?.id === "string" ? item.id : "",
      provider: typeof item?.provider === "string" ? item.provider : "--",
      name: typeof item?.name === "string" && item.name.trim() ? item.name : noDeviceInfoLabel,
      connected: Boolean(item?.connected),
      last_sync: typeof item?.last_sync === "string" ? item.last_sync : null,
    })
  );
}

/** Daily averages of the period, or `null` when they could not be loaded. */
async function fetchVitals(period: ReportPeriod): Promise<DailyMetrics[] | null> {
  const res = await fetch(
    `/api/v1/analytics/compare?metrics=heart_rate,blood_pressure_systolic,blood_pressure_diastolic&period=${period}`,
    { credentials: "include" }
  ).catch(() => null);
  if (!res?.ok) return null;
  const json = await res.json().catch(() => null);
  return Array.isArray(json?.data) ? json.data : null;
}

function formatLastSync(iso: string | null, noInfo: string, locale: string): string {
  if (!iso) return noInfo;
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return noInfo;
  return formatDateTime(date, locale);
}

/**
 * Vital tile that respects data state instead of rendering a literal "--"
 * placeholder when a metric has no reading yet (UX plan §B, P0 truth fix).
 *
 * - `loading=true` → skeleton.
 * - `failed=true` → says the readings could not be loaded, not that there are none.
 * - no `reading` → an explicit "no reading yet" prompt with a CTA to the
 *   manual log surface (no fake number).
 * - otherwise → the latest value, its day when that is not today, and how it
 *   compares with the reading before it.
 */
function VitalTile({
  icon: Icon,
  label,
  reading,
  unit,
  color,
  loading,
  failed,
}: {
  icon: React.ElementType;
  label: string;
  reading: Reading | null;
  unit: string;
  color: string;
  loading: boolean;
  failed: boolean;
}) {
  const t = useTranslations("dashboard.health");
  const locale = useLocale();
  const change = reading?.previous == null ? null : Math.round(reading.value) - Math.round(reading.previous);

  return (
    <div className="rounded-xl border border-border bg-card p-4 flex items-start gap-4 min-h-[100px]">
      <div
        className="flex-shrink-0 size-10 rounded-full flex items-center justify-center"
        style={{ background: `color-mix(in srgb, ${color} 12%, transparent)` }}
        aria-hidden
      >
        <Icon className="size-5" style={{ color }} />
      </div>
      <div className="flex-1 min-w-0">
        <p className="text-xs text-muted-foreground">{label}</p>
        {loading ? (
          <Skeleton className="h-7 w-20 mt-1" />
        ) : reading ? (
          <>
            <p className="text-2xl font-bold text-foreground mt-0.5">
              {formatMeasure(reading.value, unit, locale)}
              <span className="text-sm font-normal text-muted-foreground ml-1">
                {unit}
              </span>
            </p>
            {change !== null && (
              <p className="text-xs mt-1 text-muted-foreground">
                {change === 0 ? "=" : `${change > 0 ? "↑" : "↓"} ${formatMeasure(Math.abs(change), unit, locale)}`}{" "}
                {t("trendVsPrevious")}
              </p>
            )}
            {!isToday(reading.date) && (
              <p className="text-xs mt-0.5 text-muted-foreground">
                {t("measuredOn", { date: formatDay(reading.date, locale) })}
              </p>
            )}
          </>
        ) : failed ? (
          <p role="alert" className="mt-1 text-sm text-destructive">
            {t("loadError")}
          </p>
        ) : (
          <div className="mt-1 space-y-1">
            <p className="text-sm font-medium text-foreground leading-tight">
              {t("noReadingTitle")}
            </p>
            <p className="text-[11px] text-muted-foreground leading-snug">
              {t("noReadingBody")}
            </p>
            <Link
              href="/dashboard/health/add"
              className="text-xs font-medium text-primary hover:underline inline-block mt-1"
            >
              {t("addReading")} →
            </Link>
          </div>
        )}
      </div>
    </div>
  );
}

export default function HealthPage() {
  const t = useTranslations("dashboard.health");
  const tSource = useTranslations("primitives.source");
  const locale = useLocale();
  const [period, setPeriod] = useState<ReportPeriod>("7d");
  /** `null` until the first answer. */
  const [vitals, setVitals] = useState<DailyMetrics[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [, startTransition] = useTransition();
  const [devices, setDevices] = useState<DeviceItem[]>([]);
  const periodRef = useRef<ReportPeriod>("7d");
  const healthRequestSeqRef = useRef(0);
  const noDeviceInfoLabel = t("noDeviceInfo");

  const refreshHealthData = useCallback((targetPeriod: ReportPeriod) => {
    const requestSeq = ++healthRequestSeqRef.current;
    startTransition(async () => {
      if (requestSeq !== healthRequestSeqRef.current || targetPeriod !== periodRef.current) {
        return;
      }
      const data = await fetchVitals(targetPeriod);
      const isStale = requestSeq !== healthRequestSeqRef.current || targetPeriod !== periodRef.current;
      if (isStale) {
        return;
      }
      setFailed(data === null);
      // A failed refresh keeps the readings already on screen.
      if (data) setVitals(data);
    });
  }, [startTransition]);

  const refreshDevices = useCallback(async () => {
    const data = await fetchDevices(noDeviceInfoLabel);
    setDevices(data);
  }, [noDeviceInfoLabel]);

  const refreshAllForCurrentPeriod = useCallback(async () => {
    refreshHealthData(periodRef.current);
    await refreshDevices();
  }, [refreshDevices, refreshHealthData]);

  // Initial load — must be useEffect, NOT useState, to avoid calling startTransition during render
  useEffect(() => {
    let cancelled = false;
    periodRef.current = "7d";
    refreshHealthData("7d");
    void fetchDevices(noDeviceInfoLabel).then((data) => {
      if (!cancelled) setDevices(data);
    });
    return () => {
      cancelled = true;
    };
  }, [noDeviceInfoLabel, refreshHealthData]);

  useVitalsRealtimeRefresh({
    enabled: true,
    onRefresh: refreshAllForCurrentPeriod,
  });

  const handlePeriodChange = (newPeriod: ReportPeriod) => {
    setPeriod(newPeriod);
    setVitals(null);
    setFailed(false);
    periodRef.current = newPeriod;
    refreshHealthData(newPeriod);
  };

  const loading = vitals === null && !failed;
  const chartData = (vitals ?? []).map((day) => ({
    date: day.date,
    heartRate: measured(day.values.heart_rate) ?? undefined,
    systolic: measured(day.values.blood_pressure_systolic) ?? undefined,
    diastolic: measured(day.values.blood_pressure_diastolic) ?? undefined,
  }));
  const hasReadings = chartData.some((day) => day.heartRate || day.systolic || day.diastolic);

  return (
    <>
      <PageHeader
        title={t("title")}
        description={t("subtitle")}
        secondaryActions={
          <TimeRangeSelector value={period} onChange={handlePeriodChange} />
        }
        primaryAction={
          <Link
            href="/dashboard/health/add"
            className="flex items-center gap-2 h-9 px-4 rounded-lg bg-primary text-primary-foreground text-sm font-medium hover:bg-primary/90 transition-colors"
            aria-label={t("addMetricAria")}
          >
            <Plus className="size-4" />
            {t("addMetric")}
          </Link>
        }
      />
      <div className="max-w-[1400px] mx-auto space-y-5 px-4 py-5 sm:px-6 lg:px-8">
      {/* KPI cards — only render metrics we actually have a data source for.
          Temperature & SpO2 tiles were removed until upstream ingestion lands;
          rendering "--" placeholders for them eroded user trust (UX plan §B). */}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
        <VitalTile
          icon={Heart}
          label={t("heartRate")}
          reading={latestReading(vitals ?? [], "heart_rate")}
          unit="bpm"
          color={METRIC_COLORS.hr}
          loading={loading}
          failed={failed}
        />
        <VitalTile
          icon={Activity}
          label={t("systolic")}
          reading={latestReading(vitals ?? [], "blood_pressure_systolic")}
          unit="mmHg"
          color={METRIC_COLORS.systolic}
          loading={loading}
          failed={failed}
        />
        <VitalTile
          icon={Activity}
          label={t("diastolic")}
          reading={latestReading(vitals ?? [], "blood_pressure_diastolic")}
          unit="mmHg"
          color={METRIC_COLORS.diastolic}
          loading={loading}
          failed={failed}
        />
      </div>

      {/* Vitals chart + devices */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
        <div className="rounded-xl border border-border bg-card p-5">
          <div className="mb-4">
            <h2 className="text-sm font-semibold text-foreground">{t("chartTitle")}</h2>
            <p className="text-xs text-muted-foreground mt-0.5">{t("chartSubtitle")}</p>
          </div>
          {loading ? (
            <div className="h-[260px] flex items-center justify-center text-sm text-muted-foreground">
              {t("loading")}
            </div>
          ) : !hasReadings ? (
            <div className="h-[260px] flex items-center justify-center text-sm text-muted-foreground">
              {failed ? t("loadError") : t("noData")}
            </div>
          ) : (
            <VitalsLineChart
              data={chartData}
              labels={{ heartRate: t("heartRate"), systolic: t("systolic"), diastolic: t("diastolic") }}
              height={260}
            />
          )}
        </div>

        {/* Connected devices */}
        <div className="rounded-xl border border-border bg-card">
          <div className="flex items-center justify-between px-5 pt-5 pb-3 border-b border-border">
            <p className="text-sm font-semibold text-foreground">{t("connectedDevices")}</p>
            <Droplets className="size-4 text-muted-foreground" />
          </div>
          <ul className="divide-y divide-border">
            {devices.length === 0 ? (
              <li className="px-5 py-8 text-sm text-muted-foreground text-center">
                {t("noDeviceInfo")}
              </li>
            ) : (
              devices.map((device) => (
                <li key={device.id} className="px-5 py-4 flex items-center gap-3">
                  <div className="flex-1 min-w-0">
                    <p className="text-sm font-medium text-foreground truncate">{device.name}</p>
                    <p className="text-xs text-muted-foreground">{tSource.has(device.provider) ? tSource(device.provider) : device.provider}</p>
                  </div>
                  <div className="flex flex-col items-end gap-0.5">
                    <span
                      className={`text-xs font-medium ${
                        device.connected ? "text-green-500" : "text-muted-foreground"
                      }`}
                    >
                      {device.connected ? t("connected") : t("notConnected")}
                    </span>
                    <span className="text-[10px] text-muted-foreground">
                      {formatLastSync(device.last_sync, t("noDeviceInfo"), locale)}
                    </span>
                  </div>
                </li>
              ))
            )}
          </ul>
          <div className="px-5 py-3 border-t border-border">
            <Link
              href="/dashboard/settings/devices"
              className="w-full text-xs text-primary hover:underline cursor-pointer block text-center"
            >
              {t("addDevice")}
            </Link>
          </div>
        </div>
      </div>

      {/* Manual entry notice */}
      <div className="rounded-xl border border-border bg-card/50 px-5 py-4 flex items-start gap-3">
        <Activity className="size-4 text-muted-foreground mt-0.5 flex-shrink-0" />
        <div>
          <p className="text-sm font-medium text-foreground">{t("manualEntry")}</p>
          <p className="text-xs text-muted-foreground mt-0.5">{t("manualEntryHint")}</p>
        </div>
      </div>
      </div>
    </>
  );
}
