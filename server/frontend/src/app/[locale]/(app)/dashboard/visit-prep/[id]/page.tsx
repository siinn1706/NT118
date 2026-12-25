import { notFound } from "next/navigation";
import { VisitPrepWizardClient } from "@/components/dashboard/visit-prep/VisitPrepWizardClient";
import { serverGet } from "@/lib/server-get";
import type { VisitBriefDetail } from "@/types/api";
import type { Metadata } from "next";
import { getTranslations } from "next-intl/server";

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

interface PageProps {
  params: Promise<{ id: string }>;
  searchParams: Promise<{ attach?: string }>;
}

export default async function VisitPrepDetailPage({ params, searchParams }: PageProps) {
  const briefPromise = params.then(({ id }) => fetchBrief(id));
  const [{ attach }, brief] = await Promise.all([searchParams, briefPromise]);
  if (!brief) {
    notFound();
  }
  return (
    <VisitPrepWizardClient
      initial={brief}
      attachToAppointmentId={attach ?? null}
    />
  );
}
