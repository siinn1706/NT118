/** Gamification & Goal Tracking — type definitions. */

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
