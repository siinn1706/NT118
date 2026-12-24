/**
 * Calendar days on the user's clock.
 *
 * `toISOString().slice(0, 10)` is the UTC date, which is still yesterday in Vietnam until
 * 07:00. Server code must not rely on `getHours()` or `getDate()` either: those follow the
 * time zone of the machine, not of the person reading the page.
 */

/** Zone the API groups days by. */
export const APP_TIME_ZONE = "Asia/Ho_Chi_Minh";

const DAY_MS = 86_400_000;

/** `YYYY-MM-DD` of an instant, in the app zone unless another one is given. */
export function dayOf(value: Date | string | number, timeZone: string = APP_TIME_ZONE): string {
  const parts = new Intl.DateTimeFormat("en-CA", {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    timeZone,
  }).formatToParts(new Date(value));
  const pick = (type: string) => parts.find((part) => part.type === type)?.value ?? "";
  return `${pick("year")}-${pick("month")}-${pick("day")}`;
}

/** Whether a `YYYY-MM-DD` day is today in the app zone. */
export function isToday(day: string): boolean {
  return day === dayOf(Date.now());
}

/** Hour of the day, 0-23, in the app zone. */
export function hourOf(value: Date | string | number): number {
  const hour = new Intl.DateTimeFormat("en-GB", {
    hour: "2-digit",
    hourCycle: "h23",
    timeZone: APP_TIME_ZONE,
  }).format(new Date(value));
  return Number(hour);
}

/** Moves a `YYYY-MM-DD` day by a number of calendar days. */
export function shiftDay(day: string, days: number): string {
  return new Date(Date.parse(`${day}T00:00:00Z`) + days * DAY_MS).toISOString().slice(0, 10);
}

/** The last `days` calendar days, today included, oldest first. */
export function lastDays(days: number, now: Date | number = Date.now()): string[] {
  const today = dayOf(now);
  return Array.from({ length: days }, (_, i) => shiftDay(today, i - days + 1));
}

/** Longest window the API accepts, in days between both ends. */
const MAX_RANGE_DAYS = 366;

/** Whether both values are real `YYYY-MM-DD` days, in order, in a window the API accepts. */
export function isDayRange(from: string | undefined, to: string | undefined): boolean {
  const [start, end] = [from, to].map((day) =>
    day && /^\d{4}-\d{2}-\d{2}$/.test(day) ? Date.parse(`${day}T00:00:00Z`) : NaN,
  );
  return start <= end && end - start <= MAX_RANGE_DAYS * DAY_MS;
}

/** Today on the device, for the limits and defaults of date fields. */
export function deviceToday(): string {
  return dayOf(Date.now(), Intl.DateTimeFormat().resolvedOptions().timeZone);
}
