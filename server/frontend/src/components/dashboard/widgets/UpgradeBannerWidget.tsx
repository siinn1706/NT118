"use client";

import { useTranslations } from "next-intl";
import { Link } from "@/navigation";
import { Sparkles, Brain, Download, BarChart2, UserCheck, ChevronRight, Crown } from "lucide-react";
import { cn } from "@/lib/utils";

const FEATURES = [
  { key: "analysis", icon: Brain },
  { key: "export",   icon: Download },
  { key: "charts",   icon: BarChart2 },
  { key: "coaching", icon: UserCheck },
] as const;

export function UpgradeBannerWidget() {
  const t = useTranslations("dashboard.upgrade");

  return (
    <div className={cn(
      "relative rounded-xl overflow-hidden border border-violet-200/60 dark:border-violet-800/40",
      "bg-gradient-to-br from-violet-50 via-purple-50 to-indigo-50",
      "dark:from-violet-950/30 dark:via-purple-950/20 dark:to-indigo-950/30",
    )}>
      <div className="pointer-events-none absolute -top-8 -right-8 size-40 rounded-full bg-violet-400/10 blur-2xl" aria-hidden />
      <div className="pointer-events-none absolute -bottom-6 -left-6 size-32 rounded-full bg-indigo-400/10 blur-2xl" aria-hidden />
      <div className="px-5 py-4 flex flex-col gap-4 sm:flex-row sm:flex-wrap sm:items-center sm:justify-between">
        <div className="flex items-center gap-3 flex-shrink-0">
          <div className="size-10 rounded-xl bg-gradient-to-br from-violet-500 to-indigo-600 flex items-center justify-center shadow-lg shadow-violet-500/20 flex-shrink-0">
            <Crown className="size-5 text-white" aria-hidden />
          </div>
          <div>
            <p className="text-sm font-bold text-foreground leading-tight flex items-center gap-1.5">
              <Sparkles className="size-3.5 text-violet-500" aria-hidden />
              HealthOS Pro
            </p>
            <p className="text-[11px] text-muted-foreground mt-0.5">{t("tagline")}</p>
          </div>
        </div>
        <div className="order-last grid w-full grid-cols-2 gap-x-4 gap-y-3 2xl:grid-cols-4">
          {FEATURES.map(({ key, icon: Icon }) => (
            <div key={key} className="flex items-start gap-1.5 min-w-0">
              <div className="flex-shrink-0 mt-0.5 size-5 rounded-md bg-violet-100 dark:bg-violet-900/40 flex items-center justify-center">
                <Icon className="size-3 text-violet-600 dark:text-violet-400" aria-hidden />
              </div>
              <div className="min-w-0">
                <p className="text-[11px] font-semibold text-foreground leading-tight">{t(`features.${key}.title`)}</p>
                <p className="text-[10px] text-muted-foreground leading-tight">{t(`features.${key}.body`)}</p>
              </div>
            </div>
          ))}
        </div>
        <div className="flex-shrink-0 flex flex-col items-start sm:items-end gap-1">
          <Link href={`/plans`}
            className={cn(
              "inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-xs font-bold whitespace-nowrap",
              "bg-gradient-to-r from-violet-600 to-indigo-600 text-white shadow-md shadow-violet-500/25",
              "hover:from-violet-500 hover:to-indigo-500 transition-all duration-200",
            )}>
            {t("cta")} <ChevronRight className="size-3.5" />
          </Link>
          <p className="text-[10px] text-muted-foreground">{t("price")}</p>
        </div>
      </div>
    </div>
  );
}
