import { describe, expect, it } from "vitest";
import type { Reminder } from "@/components/dashboard/reminders/AddReminderDialog";
import { rowsForTab, toOccurrenceRows, type ReminderOccurrence } from "@/lib/reminder-occurrences";

const now = new Date(2026, 5, 10, 12, 0);

function slot(id: string, hour: number, status = "pending", reminderId = "r1"): ReminderOccurrence {
  return {
    id,
    reminder_id: reminderId,
    title: "Vitamin D",
    type: "medicine",
    scheduled_at: new Date(2026, 5, 10, hour, 30).toISOString(),
    status,
  };
}

const schedule: Reminder = {
  id: "r1",
  type: "medicine",
  title: "Vitamin D",
  time: "08:30",
  repeat: "daily",
  note: "After food",
  done: false,
};

const ids = (rows: { occurrence_id?: string }[]) => rows.map((row) => row.occurrence_id);

describe("toOccurrenceRows", () => {
  it("keeps the repeat rule and note of the schedule and the time of the slot", () => {
    expect(toOccurrenceRows([slot("o1", 14)], [schedule])).toEqual([
      expect.objectContaining({ id: "r1", occurrence_id: "o1", time: "14:30", repeat: "daily", note: "After food" }),
    ]);
  });

  it("keeps the repeat time of the schedule when the slot was snoozed", () => {
    const [row] = toOccurrenceRows([slot("o1", 14)], [schedule]);
    expect(row).toMatchObject({ time: "14:30", schedule_time: "08:30" });
  });

  it("takes done from the slot, not from the schedule", () => {
    const [row] = toOccurrenceRows([slot("o1", 8, "done")], [schedule]);
    expect(row.done).toBe(true);
  });

  it("drops slots that were skipped or cancelled", () => {
    expect(toOccurrenceRows([slot("o1", 8, "skipped"), slot("o2", 9, "cancelled")], [schedule])).toEqual([]);
  });

  it("still lists a slot whose schedule did not load", () => {
    expect(toOccurrenceRows([slot("o1", 14)], [])).toHaveLength(1);
  });
});

describe("rowsForTab", () => {
  const rows = toOccurrenceRows(
    [slot("past", 8), slot("taken", 9, "done"), slot("later", 14), slot("swept", 15, "missed")],
    [schedule],
  );

  it("lists every open slot of a daily reminder under today", () => {
    expect(ids(rowsForTab(rows, "today", now))).toEqual(["past", "later", "swept"]);
  });

  it("splits the open slots into upcoming and missed", () => {
    expect(ids(rowsForTab(rows, "upcoming", now))).toEqual(["later"]);
    expect(ids(rowsForTab(rows, "missed", now))).toEqual(["past", "swept"]);
  });

  it("lists finished slots under completed", () => {
    expect(ids(rowsForTab(rows, "completed", now))).toEqual(["taken"]);
  });
});
