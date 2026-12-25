import { notFound } from "next/navigation";
import { Suspense } from "react";
import { getTranslations } from "next-intl/server";
import { Link } from "@/navigation";
import { ChevronRight, Home } from "lucide-react";
import { Skeleton } from "@/components/ui/skeleton";

import { getHealthReport } from "@/lib/reports-data";
import { getProfileData } from "@/lib/profile-data";
import { getCategoryMeta } from "@/lib/report-utils";
import { sectionSummary } from "@/lib/health-display";
import { KeyStatsRow } from "@/components/dashboard/reports/detail/KeyStatsRow";
import { DetailChart } from "@/components/dashboard/reports/detail/DetailChart";
import { DetailDataTable } from "@/components/dashboard/reports/detail/DetailDataTable";
import { CategoryAlertsList } from "@/components/dashboard/reports/detail/CategoryAlertsList";
import { ReportActions } from "@/components/dashboard/reports/detail/ReportActions";
import type { ReportPeriod, ReportCategory } from "@/types/api";
import { PageHeader } from "@/components/shared/page";

const VALID_CATEGORIES: ReportCategory[] = [
  "vitals",
  "nutrition",
  "activity",
  "sleep",
  "bmi",
  "medication",
];

/** `dashboard.reports.detail` heading of the second value a category carries. */
const SECONDARY_LABEL: Partial<Record<ReportCategory, string>> = {
  vitals: "vitalsSys",
  nutrition: "protein",
  bmi: "weight",
};

interface DetailPageProps {
  params: Promise<{ locale: string; category: string }>;
  searchParams: Promise<{ period?: string }>;
}

export default async function CategoryDetailPage({ params, searchParams }: DetailPageProps) {
  const [{ category, locale }, { period: rawPeriod }] = await Promise.all([params, searchParams]);

  // Validate category
  if (!VALID_CATEGORIES.includes(category as ReportCategory)) {
    notFound();
  }

  const period: ReportPeriod =
    rawPeriod === "30d" || rawPeriod === "90d" ? rawPeriod : "7d";

  const [report, profile] = await Promise.all([getHealthReport(period), getProfileData()]);
  const section = report.sections.find((candidate) => candidate.category === category);

  if (!section) notFound();

  const [t, tDetail, tTrends, tAll] = await Promise.all([
    getTranslations("reports"),
    getTranslations("dashboard.reports.detail"),
    getTranslations("trends"),
    getTranslations(),
  ]);
  const meta = getCategoryMeta(category as ReportCategory);
  const CategoryIcon = meta.icon;

  const primaryStats = section.stats;
  // Adherence is the one series where 0 is a result; elsewhere it marks a day without a reading.
  const zeroIsReading = category === "medication";
  const hasReadings = section.data.some((d) => zeroIsReading || d.value > 0);
  const secondaryKey = SECONDARY_LABEL[category as ReportCategory];
  const secondaryLabel =
    secondaryKey && section.data.some((d) => d.value2 !== undefined)
      ? tDetail(secondaryKey as Parameters<typeof tDetail>[0])
      : undefined;

  return (
    <>
      <PageHeader
        title={
          <span className="flex items-center gap-3">
            <span
              className="flex size-10 shrink-0 items-center justify-center rounded-xl"
              style={{ background: meta.bgColor, color: meta.iconColor }}
              aria-hidden
            >
              <CategoryIcon className="size-5" />
            </span>
            {t(`categories.${category}`)}
          </span>
        }
        description={`${t("period")}: ${t(`period${period}`)} · ${sectionSummary(tAll, section.summary)}`}
        breadcrumbs={
          <nav aria-label="Breadcrumb" className="flex items-center gap-1">
            <Link href="/dashboard" className="hover:text-foreground transition-colors flex items-center gap-1">
              <Home className="size-3" aria-hidden />
              {tTrends("breadcrumb.root")}
            </Link>
            <ChevronRight className="size-3" aria-hidden />
            <Link href={`/dashboard/reports?period=${period}`} className="hover:text-foreground transition-colors">
              {t("title")}
            </Link>
            <ChevronRight className="size-3" aria-hidden />
            <span className="text-foreground font-medium">{t(`categories.${category}`)}</span>
          </nav>
        }
      />
      <div className="max-w-[1400px] mx-auto space-y-6 pb-4 px-4 py-5 sm:px-6 lg:px-8">
      {/* Key Stats */}
      {primaryStats && (
        <Suspense fallback={<div className="grid grid-cols-2 sm:grid-cols-4 gap-3">
          {Array.from({ length: 4 }).map((_, i) => <Skeleton key={i} className="h-20 rounded-xl" />)}
        </div>}>
          <KeyStatsRow stats={primaryStats} higherIsBetter={meta.higherIsBetter} hasReadings={hasReadings} />
        </Suspense>
      )}

      {/* Chart */}
      <Suspense fallback={<Skeleton className="h-80 rounded-xl" />}>
        <DetailChart section={section} height={340} />
      </Suspense>

      {/* Data Table */}
      {hasReadings && (
        <DetailDataTable
          data={section.data}
          unit={primaryStats?.unit ?? ""}
          secondaryLabel={secondaryLabel}
          zeroIsReading={zeroIsReading}
        />
      )}

      {/* Alerts */}
      <Suspense fallback={<Skeleton className="h-32 rounded-xl" />}>
        <CategoryAlertsList alerts={section.alerts} hasReadings={hasReadings} />
      </Suspense>

      {/* Sticky action bar */}
      <ReportActions
        report={report}
        category={category}
        emergencyContacts={profile.emergency_contacts}
        locale={locale}
      />
      </div>
    </>
  );
}

export async function generateMetadata({ params }: DetailPageProps) {
  const [{ category }, t] = await Promise.all([params, getTranslations("reports")]);
  const label = VALID_CATEGORIES.includes(category as ReportCategory)
    ? t(`categories.${category}`)
    : t("title");
  return { title: `${label} — HealthOS` };
}
