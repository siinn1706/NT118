import { Suspense } from "react";
import { getTranslations } from "next-intl/server";
import type { Metadata } from "next";
import { AppointmentsPageClient } from "@/components/dashboard/appointments/AppointmentsPageClient";
import { normalizeAppointment } from "@/components/dashboard/appointments/appointment-normalizer";
import { serverGet } from "@/lib/server-get";
import type { Appointment } from "@/types/api";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("dashboard.nav");
  return { title: t("appointments") };
}

async function fetchAppointments(): Promise<Appointment[]> {
  const t = await getTranslations("dashboard.appointments");
  const noInfo = t("noData");
  const json = await serverGet<{ data?: unknown[] }>("/api/v1/appointments?page=1&limit=50");
  return (json?.data ?? [])
    .map((item) => normalizeAppointment(item, noInfo))
    .filter((item): item is Appointment => item !== null);
}

export default async function AppointmentsPage() {
  const appointments = await fetchAppointments();

  // AppointmentsPageClient calls useSearchParams — must be inside Suspense.
  return (
    <Suspense>
      <AppointmentsPageClient appointments={appointments} />
    </Suspense>
  );
}
