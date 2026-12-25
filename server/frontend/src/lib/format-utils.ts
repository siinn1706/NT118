/**
 * Centralized locale-aware formatting utilities.
 * Use these instead of hardcoding "vi-VN" / "en-US" throughout the app.
 * All functions accept a `locale` string: "vi" | "en" (or any BCP-47 tag).
 *
 * Instants are written in the app's zone. Most pages are first drawn on a server whose clock
 * runs on UTC: without a zone that page shows a time seven hours off.
 */
import { APP_TIME_ZONE } from "@/lib/local-day";

// ─── Locale tag mapping ──────────────────────────────────────────────────────

export function getLocaleTag(locale: string): string {
  if (locale === "vi") return "vi-VN";
  if (locale === "en") return "en-US";
  return locale; // pass through BCP-47 tags unchanged
}

// ─── Date / Time formatting ──────────────────────────────────────────────────

export function formatDate(
  date: string | Date,
  locale: string,
  style: "short" | "medium" | "long" = "medium"
): string {
  try {
    const localeTag = getLocaleTag(locale);
    const options: Intl.DateTimeFormatOptions =
      style === "short"
        ? { day: "2-digit", month: "2-digit" }
        : style === "long"
          ? { day: "2-digit", month: "long", year: "numeric" }
          : { day: "2-digit", month: "2-digit", year: "numeric" };
    return new Intl.DateTimeFormat(localeTag, { ...options, timeZone: APP_TIME_ZONE }).format(new Date(date));
  } catch {
    return String(date);
  }
}

/** A calendar day (`YYYY-MM-DD`): it has no time zone, so it never moves to the day before. */
export function formatDay(day: string, locale: string): string {
  try {
    return new Intl.DateTimeFormat(getLocaleTag(locale), {
      day: "2-digit",
      month: "2-digit",
      year: "numeric",
      timeZone: "UTC",
    }).format(new Date(`${day}T00:00:00Z`));
  } catch {
    return day;
  }
}

/** `2026-12-05` as a chart axis label: `5/12`, or `12/5` in English. Anything else stays as it is. */
export function axisDay(day: string, locale: string): string {
  const parts = /^\d{4}-(\d{2})-(\d{2})$/.exec(day);
  if (!parts) return day;
  const [month, date] = [Number(parts[1]), Number(parts[2])];
  return locale === "en" ? `${month}/${date}` : `${date}/${month}`;
}

export function formatTime(date: string | Date, locale: string): string {
  try {
    return new Intl.DateTimeFormat(getLocaleTag(locale), {
      hour: "2-digit",
      minute: "2-digit",
      timeZone: APP_TIME_ZONE,
    }).format(new Date(date));
  } catch {
    return String(date);
  }
}

export function formatDateTime(date: string | Date, locale: string): string {
  try {
    return new Intl.DateTimeFormat(getLocaleTag(locale), {
      day: "2-digit",
      month: "2-digit",
      year: "numeric",
      hour: "2-digit",
      minute: "2-digit",
      timeZone: APP_TIME_ZONE,
    }).format(new Date(date));
  } catch {
    return String(date);
  }
}

// ─── Number formatting ───────────────────────────────────────────────────────

export function formatNumber(
  value: number,
  locale: string,
  options?: Intl.NumberFormatOptions
): string {
  try {
    return new Intl.NumberFormat(getLocaleTag(locale), options).format(value);
  } catch {
    return String(value);
  }
}

// ─── Unit formatting ─────────────────────────────────────────────────────────

/**
 * Mapping from unit keys to locale labels.
 * Most medical/scientific units (kcal, bpm, kg, cm, mmHg, SpO₂) are universal.
 * Only units like "steps", "hours", "points" differ across locales.
 */
const UNIT_MAP: Record<string, Record<string, string>> = {
  kcal:    { vi: "kcal",     en: "kcal"    },  // universal
  bpm:     { vi: "bpm",      en: "bpm"     },  // universal
  steps:   { vi: "bước",     en: "steps"   },
  kg:      { vi: "kg",       en: "kg"      },  // universal
  cm:      { vi: "cm",       en: "cm"      },  // universal
  mmHg:    { vi: "mmHg",     en: "mmHg"    },  // universal
  spo2:    { vi: "SpO₂",     en: "SpO₂"   },  // universal
  "%":     { vi: "%",        en: "%"       },  // universal
  hours:   { vi: "giờ",      en: "hours"   },
  gio:     { vi: "giờ",      en: "hours"   },  // spelling used by the report API
  "kg/m2": { vi: "kg/m²",    en: "kg/m²"   },  // universal
  minutes: { vi: "phút",     en: "min"     },
  points:  { vi: "điểm",     en: "points"  },
  badges:  { vi: "huy hiệu", en: "badges"  },
  days:    { vi: "ngày",     en: "days"    },
  weeks:   { vi: "tuần",     en: "weeks"   },
  months:  { vi: "tháng",    en: "months"  },
};

/** Returns the localised label for a unit key, e.g. getUnitLabel("steps", "vi") → "bước" */
export function getUnitLabel(unitKey: string, locale: string): string {
  return UNIT_MAP[unitKey]?.[locale] ?? UNIT_MAP[unitKey]?.["en"] ?? unitKey;
}

const WHOLE_UNITS = new Set(["steps", "kcal", "bpm", "mmHg", "ml"]);

/** An average or total without decimals nobody can use: 7.737 steps, 7,2 hours. */
export function formatMeasure(value: number, unitKey: string, locale: string): string {
  return formatNumber(value, locale, { maximumFractionDigits: WHOLE_UNITS.has(unitKey) ? 0 : 1 });
}

/** Returns formatted value + unit label, e.g. formatUnit(5000, "steps", "vi") → "5.000 bước" */
export function formatUnit(value: number | string, unitKey: string, locale: string): string {
  const numValue = typeof value === "number" ? value : parseFloat(value);
  const formattedValue = Number.isFinite(numValue)
    ? formatNumber(numValue, locale)
    : String(value);
  const label = getUnitLabel(unitKey, locale);
  return `${formattedValue} ${label}`;
}
