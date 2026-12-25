/** Gamification & Goal Tracking — type definitions and the milestones the goal wizard offers. */

// ─────────────────────────── Types ───────────────────────────

export type ActivityType =
  | "running"
  | "cycling"
  | "swimming"
  | "steps";

export type AchievementStatus = "locked" | "in-progress" | "unlocked";
export type AchievementTier = "bronze" | "silver" | "gold" | "platinum" | "diamond";

/** One specific milestone for a given activity (e.g., Run 300m/day). */
export interface ActivityMilestone {
  id: string;
  activityType: ActivityType;
  /** Translation key under dashboard.goals.milestoneLabels and dashboard.achievements.milestoneLabels */
  labelKey: string;
  targetValue: number;
  unit: string;
  /** Points awarded on unlock */
  pointValue: number;
  tier: AchievementTier;
  /** Current tracking towards unlock (5 days/week × 4 weeks = 20 qualifying days) */
  currentWeek: 1 | 2 | 3 | 4;
  daysThisWeek: number; // 0-5
  totalDaysCompleted: number; // 0-20
  status: AchievementStatus;
  unlockedAt?: string; // ISO date string
}

/** An active goal the user is currently working towards each day. */
export interface UserGoal {
  id: string;
  activityType: ActivityType;
  /** Translation key under dashboard.goals.milestoneLabels and dashboard.achievements.milestoneLabels */
  labelKey: string;
  dailyTarget: number;
  unit: string;
  todayProgress: number;
  isActive: boolean;
  /** Hex colour used for progress ring / bar */
  color: string;
  createdAt: string;
}

/** A single day entry for streak heatmap (last 8 weeks). */
export interface UserStreakEntry {
  date: string; // YYYY-MM-DD
  completed: boolean;
  activitiesCount: number; // how many goals met that day
}

/** One row in the global leaderboard. */
export interface LeaderboardEntry {
  rank: number;
  userId: string;
  displayName: string;
  avatarInitial: string;
  avatarColor: string;
  totalScore: number;
  achievementsCount: number;
  currentStreak: number;
  bmiScore: number;
  weeklyChange: number; // +/- rank change this week
  isCurrentUser?: boolean;
}

/** BMI statistics with ranking contribution. */
export interface UserBmiData {
  heightCm: number | null;
  weightKg: number | null;
  bmi: number | null;
  status: "underweight" | "normal" | "overweight" | "obese";
  /** 0-100: contributes to total ranking score */
  bmiScore: number | null;
  targetBmi: number | null;
  targetWeightKg: number | null;
  /** ISO date string, null if no deadline set */
  deadline: string | null;
  /** null if no goal saved yet */
  goalId: string | null;
}

/** Top-level summary for the Goals hub page. */
export interface GamificationSummary {
  currentUser: {
    displayName: string;
    totalScore: number;
    /** null when leaderboard rank has not yet been computed for this user. */
    globalRank: number | null;
    currentStreak: number;
    longestStreak: number;
    unlockedAchievements: number;
    /** null when the milestone catalog has not yet been wired up server-side. */
    totalAchievements: number | null;
  };
  bmi: UserBmiData;
  activeGoals: UserGoal[];
  streakHistory: UserStreakEntry[];
  recentUnlocked: ActivityMilestone[];
}

// ── Possible milestones per activity (for Goal Wizard) ────────
export const ACTIVITY_CONFIG: Record<
  ActivityType,
  { emoji: string; labelKey: string; milestones: { value: number; unit: string }[] }
> = {
  running: {
    emoji: "🏃",
    labelKey: "running",
    milestones: [
      { value: 100, unit: "m" },
      { value: 200, unit: "m" },
      { value: 300, unit: "m" },
      { value: 400, unit: "m" },
      { value: 500, unit: "m" },
      { value: 1000, unit: "m" },
      { value: 2000, unit: "m" },
      { value: 5000, unit: "m" },
    ],
  },
  cycling: {
    emoji: "🚴",
    labelKey: "cycling",
    milestones: [
      { value: 5, unit: "km" },
      { value: 10, unit: "km" },
      { value: 15, unit: "km" },
      { value: 20, unit: "km" },
      { value: 25, unit: "km" },
    ],
  },
  swimming: {
    emoji: "🏊",
    labelKey: "swimming",
    milestones: [
      { value: 100, unit: "m" },
      { value: 200, unit: "m" },
      { value: 400, unit: "m" },
      { value: 500, unit: "m" },
      { value: 1000, unit: "m" },
    ],
  },
  steps: {
    emoji: "👟",
    labelKey: "steps",
    milestones: [
      { value: 5000, unit: "steps" },
      { value: 7000, unit: "steps" },
      { value: 8000, unit: "steps" },
      { value: 10000, unit: "steps" },
      { value: 15000, unit: "steps" },
    ],
  },
};
