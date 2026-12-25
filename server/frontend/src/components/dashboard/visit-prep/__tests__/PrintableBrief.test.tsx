import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { PrintableBrief } from "@/components/dashboard/visit-prep/PrintableBrief";
import type { VisitBriefDetail } from "@/types/api";

vi.mock("@/navigation", () => ({ Link: () => null }));

const brief = {
  id: "a49bdde6-0000-0000-0000-000000000000",
  visit_type: "gp_routine",
  finalized_at: null,
  symptoms: [
    {
      id: "s1",
      concern_text: "Headache",
      concern_category: "neuro",
      severity_0_10: null,
      duration_value: 3,
      duration_unit: "days",
      triggers: "Bright light",
      meds_taken: "Paracetamol",
    },
  ],
  question_set: null,
  latest_triage: {
    bucket: "insufficient_info",
    ruleset_version: "v1",
    computed_at: "2026-12-24T23:32:00Z",
    matched_signals: [{ rule_id: "r1", signal: "raw match", copy_key: "visitPrep.routing.signals.anaphylaxis" }],
  },
  appointment_links: [{ id: "l1", appointment_id: "b7c9d1e2-0000-0000-0000-000000000000", is_active: true }],
} as unknown as VisitBriefDetail;

const labels = {
  title: "Visit Prep",
  disclaimer: "",
  concernsHeader: "Your concerns",
  questionsHeader: "Your questions",
  routingHeader: "Suggested next step",
  attachHeader: "Attached appointment",
  attachNone: "Not attached",
  finalizedTitle: "Brief finalized",
  visitType: "Routine GP visit",
};

const print = (attachedTo: string | null) =>
  render(
    <PrintableBrief
      brief={brief}
      attachedTo={attachedTo}
      locale="en"
      labels={labels}
      categoryLabels={{ neuro: "Brain / nerves" } as never}
    />,
  ).container;

describe("PrintableBrief", () => {
  it("words the suggested step and its reasons instead of printing their codes", () => {
    const text = print(null).textContent;
    expect(screen.getByText("We need more information")).toBeInTheDocument();
    expect(text).not.toContain("insufficient info");
    expect(text).not.toContain("raw match");
  });

  it("shows when and with whom the attached appointment is, never its id", () => {
    const text = print("01/08/2027, 10:30 AM · Dr Lan").textContent;
    expect(text).toContain("Attached appointment: 01/08/2027, 10:30 AM · Dr Lan");
    expect(text).not.toContain("b7c9d1e2");
  });

  it("says so when no appointment is attached", () => {
    expect(print(null).textContent).toContain("Not attached");
  });
});
