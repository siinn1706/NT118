import { notFound } from "next/navigation";
import { getLocale, getTranslations } from "next-intl/server";
import { formatDateTime } from "@/lib/format-utils";
import { serverGet } from "@/lib/server-get";
import type { VisitBriefDetail } from "@/types/api";
import { PrintableBrief } from "@/components/dashboard/visit-prep/PrintableBrief";
import type { Metadata } from "next";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("dashboard.nav");
  return { title: t("visitPrep") };
}

async function fetchBrief(id: string): Promise<VisitBriefDetail | null> {
  const json = await serverGet<{ data?: VisitBriefDetail }>(
    `/api/v1/visit-briefs/${encodeURIComponent(id)}`
  );
  return json?.data ?? null;
}

/** "08/01/2027 10:30 · Dr Lan · City Clinic" for the appointment that the brief is attached to. */
async function describeAttachedAppointment(brief: VisitBriefDetail, locale: string): Promise<string | null> {
  const link = brief.appointment_links.find((l) => l.is_active);
  if (!link) return null;
  const json = await serverGet<{
    data?: { appointment_date?: string | null; doctor_name?: string | null; clinic?: string | null };
  }>(`/api/v1/appointments/${encodeURIComponent(link.appointment_id)}`);
  const appointment = json?.data;
  if (!appointment?.appointment_date) return null;
  return [formatDateTime(appointment.appointment_date, locale), appointment.doctor_name, appointment.clinic]
    .filter(Boolean)
    .join(" · ");
}

interface Props {
  params: Promise<{ id: string }>;
}

export default async function PrintBriefPage({ params }: Props) {
  const { id } = await params;
  const [brief, t, tCat, tType, locale] = await Promise.all([
    fetchBrief(id),
    getTranslations("dashboard.visitPrep"),
    getTranslations("dashboard.visitPrep.concernCategories"),
    getTranslations("dashboard.visitPrep.visitTypes"),
    getLocale(),
  ]);
  if (!brief) {
    notFound();
  }
  const attachedTo = await describeAttachedAppointment(brief, locale);
  return (
    <PrintableBrief
      brief={brief}
      attachedTo={attachedTo}
      locale={locale}
      labels={{
        title: t("pageTitle"),
        disclaimer: t("disclaimer"),
        concernsHeader: t("review.concernsHeader"),
        questionsHeader: t("review.questionsHeader"),
        routingHeader: t("review.routingHeader"),
        attachHeader: t("review.attachHeader"),
        attachNone: t("review.attachNone"),
        finalizedTitle: t("finalized.title"),
        visitType: tType(brief.visit_type),
      }}
      categoryLabels={{
        pain: tCat("pain"),
        fever: tCat("fever"),
        gi: tCat("gi"),
        resp: tCat("resp"),
        mental: tCat("mental"),
        skin: tCat("skin"),
        neuro: tCat("neuro"),
        cardio: tCat("cardio"),
        other: tCat("other"),
      }}
    />
  );
}
