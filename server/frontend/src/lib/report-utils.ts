/**
 * Shared utilities and constants for the reports feature.
 * Usable in both Server and Client Components.
 */
import {
  HeartPulse,
  UtensilsCrossed,
  Footprints,
  Moon,
  Scale,
  Pill,
  type LucideIcon,
} from "lucide-react";
import type { HealthStatus, ReportCategory, TrendDirection } from "@/types/api";

// ─── Status helpers ──────────────────────────────────────────────────────────

export function statusColor(status: HealthStatus): string {
  switch (status) {
    case "critical": return "text-destructive";
    case "warning":  return "text-amber-500";
    default:         return "text-emerald-500";
  }
}

export function statusBadgeVariant(status: HealthStatus): "destructive" | "outline" | "secondary" {
  switch (status) {
    case "critical": return "destructive";
    case "warning":  return "outline";
    default:         return "secondary";
  }
}

// ─── Trend helpers ───────────────────────────────────────────────────────────

export function trendColor(trend: TrendDirection): string {
  if (trend === "stable") return "text-muted-foreground";
  const positive = trend === "improving";
  return positive ? "text-success" : "text-warning";
}

// ─── Category metadata ───────────────────────────────────────────────────────

export interface CategoryMeta {
  icon: LucideIcon;
  color: string;
  bgColor: string;
  iconColor: string;
  higherIsBetter: boolean;
}

const CATEGORY_META: Record<ReportCategory, CategoryMeta> = {
  vitals:     { icon: HeartPulse,      color: "#E8BDB7", bgColor: "#FDF0EF", iconColor: "#C25D57", higherIsBetter: false },
  nutrition:  { icon: UtensilsCrossed, color: "#41BCE6", bgColor: "#EBF8FD", iconColor: "#1A8BB5", higherIsBetter: true },
  activity:   { icon: Footprints,      color: "#6DE7F7", bgColor: "#EEFCFE", iconColor: "#1AAFC5", higherIsBetter: true },
  sleep:      { icon: Moon,            color: "#E7DEA7", bgColor: "#FDFBEC", iconColor: "#A08020", higherIsBetter: true },
  bmi:        { icon: Scale,           color: "#E3B79A", bgColor: "#FDF4EE", iconColor: "#B5622A", higherIsBetter: false },
  medication: { icon: Pill,            color: "#A8D8A8", bgColor: "#EDFAED", iconColor: "#2E8B2E", higherIsBetter: true },
};

export function getCategoryMeta(category: ReportCategory): CategoryMeta {
  return CATEGORY_META[category];
}
