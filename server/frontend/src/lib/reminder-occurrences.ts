import type { Reminder } from "@/components/dashboard/reminders/AddReminderDialog";

/** One scheduled slot of a reminder, as returned by `/api/v1/reminders/occurrences`. */
export interface ReminderOccurrence {
  id: string;
  reminder_id: string;
  title: string;
  type: Reminder["type"];
  scheduled_at: string;
  status: string;
}

/** A reminder row; `occurrence_id` is set when the row stands for a single slot instead of the whole schedule. */
export interface ReminderRow extends Reminder {
  occurrence_id?: string;
  /** The time the schedule repeats at; `time` is the slot's own and moves when the slot is snoozed. */
  schedule_time?: string;
  scheduled_at?: string;
  status?: string;
}

export type ReminderTab = "today" | "upcoming" | "missed" | "completed" | "all";

/** Slots the user skipped or the system withdrew no longer ask for anything. */
const CLOSED_STATUSES = new Set(["skipped", "cancelled"]);

function localTime(iso: string): string {
  const at = new Date(iso);
  return `${String(at.getHours()).padStart(2, "0")}:${String(at.getMinutes()).padStart(2, "0")}`;
}

/** Joins slots with their schedules, which carry the repeat rule, the note and the linked medication. */
export function toOccurrenceRows(occurrences: ReminderOccurrence[], schedules: Reminder[]): ReminderRow[] {
  const byId = new Map(schedules.map((schedule) => [schedule.id, schedule]));
  return occurrences
    .filter((slot) => !CLOSED_STATUSES.has(slot.status))
    .map((slot) => ({
      ...byId.get(slot.reminder_id),
      id: slot.reminder_id,
      type: slot.type,
      title: slot.title,
      time: localTime(slot.scheduled_at),
      schedule_time: byId.get(slot.reminder_id)?.time,
      done: slot.status === "done",
      occurrence_id: slot.id,
      scheduled_at: slot.scheduled_at,
      status: slot.status,
    }));
}

/** "All" lists every schedule; the other tabs split today's slots by what still has to happen. */
export function rowsForTab(rows: ReminderRow[], tab: ReminderTab, now: Date = new Date()): ReminderRow[] {
  if (tab === "all") return rows;
  return rows.filter((row) => {
    if (tab === "completed") return row.done;
    if (row.done) return false;
    if (tab === "today") return true;
    const missed =
      row.status === "missed" || (row.scheduled_at !== undefined && new Date(row.scheduled_at) <= now);
    return tab === "missed" ? missed : !missed;
  });
}
