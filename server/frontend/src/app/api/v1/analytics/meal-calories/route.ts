import { NextRequest, NextResponse } from "next/server";
import { getBffAuthContext } from "@/lib/bff-auth-context";

import { CORE_API_URL } from "@/lib/env";
import { dayOf, lastDays, shiftDay } from "@/lib/local-day";

const MAX_DAYS = 90;

/** One row per day, so a day without a meal shows as a gap instead of vanishing from the axis. */
function toRows(dates: string[], totals: Map<string, number>, target: number) {
  return dates.map((date) => {
    const value = totals.get(date) ?? 0;
    return {
      date,
      value,
      target,
      progress_percent: target > 0 ? Math.round((value / target) * 1000) / 10 : null,
    };
  });
}

export async function GET(req: NextRequest) {
  const ctx = await getBffAuthContext(req);
  if (!ctx.token) {
    return NextResponse.json({ error: { code: "AUTH_REQUIRED" } }, { status: 401 });
  }

  const { searchParams } = req.nextUrl;
  const requestedDays = parseInt(searchParams.get("days") ?? "7", 10);
  const days = Number.isFinite(requestedDays) ? Math.min(Math.max(requestedDays, 1), MAX_DAYS) : 7;
  const target = parseFloat(searchParams.get("target") ?? "2000");

  const dates = lastDays(days);
  const from = dates[0];
  const to = dates[dates.length - 1];

  // Try BE endpoint first
  try {
    const beParams = new URLSearchParams({ date_from: from, date_to: to });
    const beRes = await fetch(
      `${CORE_API_URL}/v1/meals/calories-summary?${beParams}`,
      { headers: { Authorization: `Bearer ${ctx.token}` }, cache: "no-store" }
    );
    if (beRes.ok) {
      const json = await beRes.json();
      const rows: Array<{ date: string; total_calories: number }> = json?.data ?? [];
      const totals = new Map(rows.map((r) => [r.date, r.total_calories]));
      return NextResponse.json({ data: toRows(dates, totals, target) });
    }
  } catch {
    // fall through to client-side
  }

  // Fallback: fetch raw meals and aggregate. This list filters by UTC date, hence the extra day.
  const mealsParams = new URLSearchParams({ date_from: shiftDay(from, -1), date_to: to, per_page: "100" });
  const mealsRes = await fetch(
    `${CORE_API_URL}/v1/meals?${mealsParams}`,
    { headers: { Authorization: `Bearer ${ctx.token}` }, cache: "no-store" }
  );

  if (!mealsRes.ok) {
    return NextResponse.json({ error: { code: "UPSTREAM_ERROR" } }, { status: 503 });
  }

  const mealsJson = await mealsRes.json();
  const meals: Array<{
    logged_at?: string;
    nutrition_result?: { calories?: number };
  }> = mealsJson?.data ?? [];

  const byDate = new Map<string, number>();
  for (const meal of meals) {
    if (!meal.logged_at) continue;
    const day = dayOf(meal.logged_at);
    const cal = meal.nutrition_result?.calories ?? 0;
    byDate.set(day, (byDate.get(day) ?? 0) + cal);
  }

  return NextResponse.json({ data: toRows(dates, byDate, target) });
}
