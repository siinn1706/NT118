/**
 * Gamification server-side data helpers.
 * Called ONLY in Server Components (no "use client").
 */

import { serverGet } from "@/lib/server-get";
import type { GamificationSummary, UserBmiData } from "@/data/gamification";

/** Derive BMI status label from BMI value. */
function getBmiStatus(bmi: number): "underweight" | "normal" | "overweight" | "obese" {
  if (bmi < 18.5) return "underweight";
  if (bmi < 25) return "normal";
  if (bmi < 30) return "overweight";
  return "obese";
}

// ─── Public API ───────────────────────────────────────────────

export async function getUserBmiData(): Promise<UserBmiData> {
  // Always fetch from /api/v1/users/me (uncached) for height/weight — guarantees
  // profile and progress pages always show the same values.
  // Gamification-summary provides goal/streak/achievement data but its BMI fields
  // are Redis-cached and may lag behind a profile update.
  const [profileJson, goalJson] = await Promise.all([
    serverGet<{ data?: { height_cm?: number; weight_kg?: number } }>("/api/v1/users/me"),
    serverGet<{ data?: HealthGoalBEData }>("/api/v1/health-goals"),
  ]);

  const profile = profileJson?.data ?? null;

  // Derive BMI from profile height/weight (always fresh, never cached)
  let bmi: number | null = null;
  let status: UserBmiData["status"] = "normal";
  if (profile?.height_cm && profile?.weight_kg && profile.height_cm > 0) {
    const hm = profile.height_cm / 100;
    bmi = parseFloat((profile.weight_kg / (hm * hm)).toFixed(1));
    status = getBmiStatus(bmi);
  }

  // Merge goal targets on top of profile current values
  const goal = goalJson?.data ?? null;

  let targetBmi: number | null = null;
  let targetWeightKg: number | null = null;
  let deadline: string | null = null;
  let goalId: string | null = null;

  if (goal?.target_weight_kg && profile?.height_cm && profile.height_cm > 0) {
    const hm = profile.height_cm / 100;
    targetBmi = parseFloat((goal.target_weight_kg / (hm * hm)).toFixed(1));
    targetWeightKg = goal.target_weight_kg;
    deadline = goal.deadline ?? null;
    goalId = goal.id;
  }

  // Each value stands on its own: without a weight, the height and the goal are still known.
  return {
    heightCm: profile?.height_cm ?? null,
    weightKg: profile?.weight_kg ?? null,
    bmi,
    status,
    bmiScore: null,
    targetBmi,
    targetWeightKg,
    deadline,
    goalId,
  };
}

// Backend health-goal response shape
interface HealthGoalBEData {
  id: string;
  user_id: string;
  target_weight_kg: number | null;
  deadline: string | null;
}

/** Full summary for the Goals hub page. */
export async function getGamificationSummary(): Promise<GamificationSummary> {
  const data = await serverGet<Partial<GamificationSummary>>("/api/v1/analytics/gamification-summary");

  return {
    currentUser: data?.currentUser ?? {
      displayName: "",
      totalScore: 0,
      globalRank: null,
      currentStreak: 0,
      longestStreak: 0,
      unlockedAchievements: 0,
      totalAchievements: 0,
    },
    bmi: data?.bmi ?? {
      heightCm: null,
      weightKg: null,
      bmi: null,
      status: "normal" as const,
      bmiScore: null,
      targetBmi: null,
      targetWeightKg: null,
      deadline: null,
      goalId: null,
    },
    activeGoals: data?.activeGoals ?? [],
    streakHistory: data?.streakHistory ?? [],
    recentUnlocked: data?.recentUnlocked ?? [],
  };
}
