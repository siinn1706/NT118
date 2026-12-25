"use client";

import { Suspense, useEffect, useMemo, useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { useTranslations } from "next-intl";
import { toast } from "sonner";
import {
  Bell,
  Plus,
  Pill,
  Calendar,
  Dumbbell,
  CheckCircle2,
  Clock,
  Repeat,
  Trash2,
  Stethoscope,
} from "lucide-react";

import { cn } from "@/lib/utils";
import {
  rowsForTab,
  toOccurrenceRows,
  type ReminderOccurrence,
  type ReminderRow,
  type ReminderTab,
} from "@/lib/reminder-occurrences";
import { Link } from "@/navigation";
import {
  AddReminderDialog,
  type Reminder,
  type ReminderRepeat,
} from "@/components/dashboard/reminders/AddReminderDialog";
import { NotificationPermissionBanner } from "@/components/dashboard/reminders/NotificationPermissionBanner";
import { RecurringExplanation } from "@/components/dashboard/reminders/RecurringExplanation";
import { SnoozeMenu } from "@/components/dashboard/reminders/SnoozeMenu";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { PageHeader } from "@/components/shared/page";
import {
  AlertDialog,
  AlertDialogContent,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogCancel,
  AlertDialogAction,
} from "@/components/ui/alert-dialog";
import { Button } from "@/components/ui/button";

type FilterType = "all" | "medicine" | "appointment" | "exercise";

const STATE_TABS: ReminderTab[] = ["today", "upcoming", "missed", "completed", "all"];
const FILTER_TYPES: FilterType[] = ["all", "medicine", "appointment", "exercise"];

interface LoadResult<T> {
  ok: boolean;
  data: T[];
}

async function fetchList<T>(url: string): Promise<LoadResult<T>> {
  try {
    const res = await fetch(url);
    if (!res.ok) return { ok: false, data: [] };
    const json = await res.json().catch(() => null);
    return { ok: true, data: Array.isArray(json?.data) ? json.data : [] };
  } catch {
    return { ok: false, data: [] };
  }
}

function fetchSchedules(type: FilterType): Promise<LoadResult<Reminder>> {
  return fetchList<Reminder>(`/api/v1/reminders${type === "all" ? "" : `?type=${type}`}`);
}

async function fetchTodayRows(type: FilterType): Promise<LoadResult<ReminderRow>> {
  const tzid =
    (typeof Intl !== "undefined" && Intl.DateTimeFormat().resolvedOptions().timeZone) ||
    "Asia/Ho_Chi_Minh";
  const search = new URLSearchParams({ today: "true", tzid });
  const [slots, schedules] = await Promise.all([
    fetchList<ReminderOccurrence>(`/api/v1/reminders/occurrences?${search.toString()}`),
    fetchSchedules(type),
  ]);
  const wanted = type === "all" ? slots.data : slots.data.filter((slot) => slot.type === type);
  return { ok: slots.ok, data: toOccurrenceRows(wanted, schedules.data) };
}

function rowKey(row: ReminderRow): string {
  return row.occurrence_id ?? row.id;
}

function RemindersPageInner() {
  const t = useTranslations("dashboard");
  const router = useRouter();
  const searchParams = useSearchParams();

  const initialState = (searchParams.get("state") as ReminderTab) ?? "today";
  const initialType = (searchParams.get("type") as FilterType) ?? "all";

  const [reminders, setReminders] = useState<ReminderRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [errorState, setErrorState] = useState<string | null>(null);
  const [filter, setFilter] = useState<FilterType>(initialType);
  const [stateTab, setStateTab] = useState<ReminderTab>(initialState);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);
  const [pendingDelete, setPendingDelete] = useState<ReminderRow | null>(null);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setErrorState(null);
    const loader: Promise<LoadResult<ReminderRow>> =
      stateTab === "all" ? fetchSchedules(filter) : fetchTodayRows(filter);
    loader.then((r) => {
      if (cancelled) return;
      if (!r.ok) setErrorState(t("reminders.loadErrorBody"));
      setReminders(r.data);
      setLoading(false);
    });
    return () => {
      cancelled = true;
    };
  }, [filter, stateTab, t, refreshKey]);

  useEffect(() => {
    const next = new URLSearchParams(searchParams.toString());
    if (stateTab === "today") next.delete("state");
    else next.set("state", stateTab);
    if (filter === "all") next.delete("type");
    else next.set("type", filter);
    const qs = next.toString();
    // oxlint-disable-next-line react-doctor/nextjs-no-client-side-redirect -- Syncs filter controls to query params without leaving the reminders view.
    router.replace(qs ? `?${qs}` : "?", { scroll: false });
  }, [filter, stateTab]); // eslint-disable-line react-hooks/exhaustive-deps

  /** A slot can only be ticked off; a whole schedule can be closed and opened again. */
  const toggleDone = async (row: ReminderRow) => {
    if (row.occurrence_id && row.done) return;
    const previous = reminders;
    setReminders((prev) =>
      prev.map((r) => (rowKey(r) === rowKey(row) ? { ...r, done: !r.done } : r)),
    );
    try {
      const res = row.occurrence_id
        ? await fetch(`/api/v1/reminders/${row.id}/done`, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ occurrence_id: row.occurrence_id }),
          })
        : await fetch(`/api/v1/reminders/${row.id}`, {
            method: "PATCH",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ done: !row.done }),
          });
      if (!res.ok) throw new Error("BFF failed");
    } catch {
      setReminders(previous);
      toast.error(t("reminders.ackFailed"));
    }
  };

  const deleteReminder = async (id: string) => {
    const previous = reminders;
    setReminders((prev) => prev.filter((r) => r.id !== id));
    setPendingDelete(null);
    try {
      const res = await fetch(`/api/v1/reminders/${id}`, { method: "DELETE" });
      if (!res.ok) throw new Error("BFF failed");
    } catch {
      setReminders(previous);
      toast.error(t("reminders.deleteFailed"));
    }
  };

  const skipOccurrence = async (row: ReminderRow) => {
    setPendingDelete(null);
    try {
      const res = await fetch(`/api/v1/reminders/${row.id}/skip`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(row.occurrence_id ? { occurrence_id: row.occurrence_id } : {}),
      });
      if (!res.ok) throw new Error("BFF failed");
    } catch {
      toast.error(t("reminders.skipFailed"));
    } finally {
      setRefreshKey((k) => k + 1);
    }
  };

  const handleAddReminder = () => setRefreshKey((k) => k + 1);

  const displayed = useMemo(
    () => rowsForTab(reminders, stateTab),
    [reminders, stateTab],
  );

  const pending = reminders.filter((r) => !r.done).length;
  const done = reminders.filter((r) => r.done).length;

  const getTypeConfig = (type: string) => {
    const configs: Record<string, { icon: typeof Pill; color: string; label: string }> = {
      medicine:    { icon: Pill,        color: "#E7DEA7", label: t("reminders.types.medicine") },
      appointment: { icon: Calendar,    color: "#41BCE6", label: t("reminders.types.appointment") },
      exercise:    { icon: Dumbbell,    color: "#E8BDB7", label: t("reminders.types.exercise") },
    };
    return configs[type] || configs.medicine;
  };

  return (
    <>
      <PageHeader
        title={t("reminders.pageTitle")}
        description={t("reminders.pageSubtitle")}
        primaryAction={
          <button type="button"
            onClick={() => setDialogOpen(true)}
            className="flex items-center gap-2 h-9 px-4 rounded-lg bg-primary text-primary-foreground text-sm font-medium hover:bg-primary/90 transition-colors cursor-pointer"
            aria-label={t("reminders.addReminder")}
          >
            <Plus className="size-4" />
            {t("reminders.addReminder")}
          </button>
        }
      />
      <div className="max-w-[1400px] mx-auto space-y-5 px-4 py-5 sm:px-6 lg:px-8">
        <NotificationPermissionBanner />

        {/* Summary strip */}
        <div className="grid grid-cols-3 gap-3">
          {loading ? (
            <>
              <Skeleton className="h-20 rounded-xl" />
              <Skeleton className="h-20 rounded-xl" />
              <Skeleton className="h-20 rounded-xl" />
            </>
          ) : (
            [
              { label: t("reminders.pending"), value: pending, color: "#41BCE6" },
              { label: t("reminders.done"), value: done, color: "#34D399" },
              { label: t("reminders.total"), value: reminders.length, color: "#A78BFA" },
            ].map(({ label, value, color }) => (
              <div key={label} className="rounded-xl border border-border bg-card px-4 py-3">
                <p className="text-xs text-muted-foreground">{label}</p>
                <p className="text-2xl font-bold mt-0.5" style={{ color }}>
                  {value}
                </p>
              </div>
            ))
          )}
        </div>

        {/* State tabs */}
        <Tabs value={stateTab} onValueChange={(v) => setStateTab(v as ReminderTab)}>
          <TabsList variant="line" className="w-full sm:w-fit">
            {STATE_TABS.map((tab) => (
              <TabsTrigger key={tab} value={tab} className="px-1 text-xs sm:px-2 sm:text-sm">
                {t(`reminders.tabs.${tab}` as Parameters<typeof t>[0])}
              </TabsTrigger>
            ))}
          </TabsList>
        </Tabs>

        {/* Type filters */}
        <div className="flex items-center gap-2 flex-wrap">
          {FILTER_TYPES.map((f) => (
            <button type="button"
              key={f}
              onClick={() => setFilter(f)}
              className={cn(
                "flex items-center gap-1.5 h-8 px-3 rounded-full text-xs font-medium border transition-colors cursor-pointer",
                filter === f
                  ? "bg-primary text-primary-foreground border-primary"
                  : "border-border text-muted-foreground hover:text-foreground hover:bg-muted",
              )}
            >
              {f === "all" ? (
                <>
                  <Bell className="size-3" />
                  {t("reminders.filterAll")}
                </>
              ) : (
                (() => {
                  const cfg = getTypeConfig(f);
                  const Icon = cfg.icon;
                  return (
                    <>
                      <Icon className="size-3" />
                      {cfg.label}
                    </>
                  );
                })()
              )}
            </button>
          ))}
        </div>

        {/* Reminders list */}
        <div className="rounded-xl border border-border bg-card overflow-hidden">
          {loading ? (
            <div className="divide-y divide-border">
              {Array.from({ length: 4 }).map((_, i) => (
                <div key={i} className="flex items-start gap-4 px-5 py-4">
                  <Skeleton className="size-9 rounded-full" />
                  <div className="flex-1 space-y-2">
                    <Skeleton className="h-4 w-2/3 rounded" />
                    <Skeleton className="h-3 w-1/3 rounded" />
                  </div>
                </div>
              ))}
            </div>
          ) : errorState ? (
            <div className="flex flex-col items-center justify-center py-16 text-center text-muted-foreground gap-2 px-6">
              <Bell className="size-8 opacity-40" />
              <p className="text-sm font-medium">{t("reminders.loadErrorTitle")}</p>
              <p className="text-xs max-w-sm">{errorState}</p>
            </div>
          ) : displayed.length === 0 ? (
            <div className="flex flex-col items-center justify-center py-16 text-muted-foreground gap-2">
              <Bell className="size-8 opacity-40" />
              <p className="text-sm">{t("reminders.empty")}</p>
            </div>
          ) : (
            <ul className="divide-y divide-border">
              {displayed.map((r) => {
                const cfg = getTypeConfig(r.type);
                const Icon = cfg.icon;
                const isAppointmentLinked = Boolean(r.appointment_id);
                // Plan-owned reminders surface a small chip linking to the
                // medication detail. The DTO field arrives in either camelCase
                // or snake_case depending on where the row was hydrated.
                const linkedPlanId =
                  (r as unknown as { medication_plan_id?: string | null })
                    .medication_plan_id ??
                  (r as unknown as { medicationPlanId?: string | null })
                    .medicationPlanId ??
                  null;
                return (
                  <li
                    key={rowKey(r)}
                    className={cn(
                      "flex flex-wrap items-start gap-x-4 gap-y-2 px-5 py-4 transition-colors sm:flex-nowrap",
                      r.done && "opacity-50",
                    )}
                  >
                    {/* Icon */}
                    <div
                      className="flex-shrink-0 size-9 rounded-full flex items-center justify-center mt-0.5"
                      style={{ background: `${cfg.color}20` }}
                    >
                      <Icon className="size-4" style={{ color: cfg.color }} />
                    </div>

                    {/* Content */}
                    <div className="flex-1 min-w-0">
                      <div className="flex items-center gap-2 flex-wrap">
                        <p
                          className={cn(
                            "min-w-0 break-words text-sm font-medium text-foreground",
                            r.done && "line-through",
                          )}
                        >
                          {r.title}
                        </p>
                        <span
                          className="text-[10px] px-1.5 py-0.5 rounded-full border text-muted-foreground"
                          style={{ borderColor: cfg.color }}
                        >
                          {cfg.label}
                        </span>
                        {isAppointmentLinked && (
                          <span className="text-[10px] px-1.5 py-0.5 rounded-full border border-primary/40 text-primary inline-flex items-center gap-1">
                            <Stethoscope className="size-2.5" />
                            {t("reminders.appointmentLinked")}
                          </span>
                        )}
                        {linkedPlanId && (
                          <Link
                            href={`/dashboard/medications/${linkedPlanId}`}
                            className="text-[10px] px-1.5 py-0.5 rounded-full border border-warm-gold text-foreground inline-flex items-center gap-1 hover:bg-warm-gold/20 transition-colors"
                          >
                            <Pill className="size-2.5" />
                            {t("reminders.medicationLinked")}
                          </Link>
                        )}
                      </div>
                      <div className="flex items-center gap-3 mt-1 flex-wrap">
                        <span className="flex items-center gap-1 text-xs text-muted-foreground">
                          <Clock className="size-3" />
                          {r.time}
                        </span>
                        {r.repeat && (
                          <span className="flex items-center gap-1 text-xs text-muted-foreground">
                            <Repeat className="size-3" />
                            <RecurringExplanation
                              repeat={r.repeat as ReminderRepeat}
                              time={r.schedule_time ?? r.time}
                            />
                          </span>
                        )}
                      </div>
                      {r.note && (
                        <p className="text-xs text-muted-foreground mt-1 italic">{r.note}</p>
                      )}
                    </div>

                    {/* Actions */}
                    <div className="flex w-full flex-shrink-0 items-center justify-end gap-1.5 sm:mt-0.5 sm:w-auto">
                      {!r.done && <SnoozeMenu reminderId={r.id} occurrenceId={r.occurrence_id} onSnoozed={() => setRefreshKey((k) => k + 1)} />}
                      <button type="button"
                        onClick={() => toggleDone(r)}
                        disabled={Boolean(r.occurrence_id) && r.done}
                        aria-label={t("reminders.ack")}
                        className={cn(
                          "size-8 rounded-lg flex items-center justify-center transition-colors cursor-pointer",
                          r.done
                            ? "text-muted-foreground hover:bg-muted"
                            : "text-green-500 hover:bg-green-500/10",
                        )}
                      >
                        <CheckCircle2 className="size-4" />
                      </button>
                      <button type="button"
                        onClick={() => setPendingDelete(r)}
                        aria-label={t("reminders.deleteLabel")}
                        className="size-8 rounded-lg flex items-center justify-center text-muted-foreground hover:text-destructive hover:bg-destructive/10 transition-colors cursor-pointer"
                      >
                        <Trash2 className="size-3.5" />
                      </button>
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
        </div>

        {/* Add Reminder Dialog */}
        <AddReminderDialog
          open={dialogOpen}
          onOpenChange={setDialogOpen}
          onAdd={handleAddReminder}
        />

        {/* Delete / Skip confirmation */}
        <AlertDialog open={!!pendingDelete} onOpenChange={(open) => { if (!open) setPendingDelete(null); }}>
          <AlertDialogContent>
            <AlertDialogHeader>
              <AlertDialogTitle>
                {pendingDelete?.repeat !== "once"
                  ? t("reminders.deleteOrSkipTitle")
                  : t("reminders.deleteConfirmTitle")}
              </AlertDialogTitle>
              <AlertDialogDescription>
                {pendingDelete?.repeat !== "once"
                  ? t("reminders.deleteOrSkipBody")
                  : t("reminders.deleteConfirmBody")}
              </AlertDialogDescription>
            </AlertDialogHeader>
            <AlertDialogFooter>
              <AlertDialogCancel>{t("reminders.cancelDelete")}</AlertDialogCancel>
              {pendingDelete?.repeat !== "once" && (
                <Button
                  variant="outline"
                  onClick={() => pendingDelete && skipOccurrence(pendingDelete)}
                >
                  {t("reminders.skipOccurrence")}
                </Button>
              )}
              <AlertDialogAction
                variant="destructive"
                onClick={() => pendingDelete && deleteReminder(pendingDelete.id)}
              >
                {t("reminders.deleteEntire")}
              </AlertDialogAction>
            </AlertDialogFooter>
          </AlertDialogContent>
        </AlertDialog>
      </div>
    </>
  );
}

/**
 * Route default export wraps the inner component in Suspense.
 * Required because RemindersPageInner calls useSearchParams(), which must be
 * inside a Suspense boundary per the Next.js App Router rules.
 */
export default function RemindersPage() {
  return (
    <Suspense>
      <RemindersPageInner />
    </Suspense>
  );
}
