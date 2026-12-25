/**
 * OverviewCards.test.tsx — property-based tests for the recommended-plan card
 *
 * For any overview API response `r`, the recommended-plan card renders iff
 * `r.recommended_plan` is present AND its label length is in [1, 80].
 */

import { describe, it, expect, beforeEach } from "vitest";
import { vi } from "vitest";
import * as fc from "fast-check";
import { render, screen, cleanup } from "@testing-library/react";

import { OverviewCards } from "../OverviewCards";
import type { OverviewData } from "../OverviewCards";

// ── Mock next-intl ────────────────────────────────────────────────────────────

vi.mock("next-intl", () => ({ useLocale: () => "vi" }));

// ── Arbitraries ───────────────────────────────────────────────────────────────

/** Generates a valid OverviewData base (without recommended_plan). */
const baseDataArb = fc.record({
  total_accounts: fc.integer({ min: 0, max: 9_999_999_999 }),
  active_users: fc.integer({ min: 0, max: 9_999_999_999 }),
  banned_users: fc.integer({ min: 0, max: 9_999_999_999 }),
  online_users: fc.integer({ min: 0, max: 9_999_999_999 }),
  total_plans: fc.integer({ min: 0, max: 9_999_999_999 }),
  active_subscriptions: fc.integer({ min: 0, max: 9_999_999_999 }),
});

/**
 * Generates an OverviewData with an optional recommended_plan.
 * Uses fc.option to produce undefined (absent) or a record with code + label.
 */
const overviewDataArb = fc
  .tuple(
    baseDataArb,
    fc.option(
      fc.record({
        code: fc.constantFrom<"free" | "basic" | "family" | "professional">("free", "basic", "family", "professional"),
        label: fc.string({ minLength: 0, maxLength: 100 }),
      }),
    ),
  )
  .map(([base, recPlan]) => ({
    ...base,
    ...(recPlan !== null ? { recommended_plan: recPlan } : {}),
  }));

// ── Helpers ───────────────────────────────────────────────────────────────────

/** Renders OverviewCards with the given data (not loading, no error). */
function renderOverviewCards(data: OverviewData) {
  return render(<OverviewCards data={data} isLoading={false} />);
}

// ── Recommended-plan card ───────────────────────────────────────────────────────────────

describe("Recommended-plan conditional rendering", () => {
  beforeEach(() => {
    cleanup();
  });

  describe("Recommended-plan card renders iff label.length ∈ [1, 80]", () => {
    /**
     * For any overview data where recommended_plan is present and
     * label.length ∈ [1, 80], the recommended-plan card SHALL be rendered.
     */
    it("renders recommended-plan card when recommended_plan is present and label.length ∈ [1, 80]", () => {
      fc.assert(
        fc.property(
          baseDataArb,
          fc.record({
            code: fc.constantFrom<"free" | "basic" | "family" | "professional">("free", "basic", "family", "professional"),
            label: fc.string({ minLength: 1, maxLength: 80 }),
          }),
          (base, recPlan) => {
            cleanup();
            const data: OverviewData = { ...base, recommended_plan: recPlan };
            renderOverviewCards(data);

            // The recommended-plan card should be present — check for the heading
            const heading = screen.queryByText("Recommended Plan");
            cleanup();
            return heading !== null;
          },
        ),
        { numRuns: 100 },
      );
    });

    /**
     * For any overview data where recommended_plan is absent, the
     * recommended-plan card SHALL NOT be rendered.
     */
    it("does NOT render recommended-plan card when recommended_plan is absent", () => {
      fc.assert(
        fc.property(baseDataArb, (base) => {
          cleanup();
          // No recommended_plan field
          const data: OverviewData = { ...base };
          renderOverviewCards(data);

          const heading = screen.queryByText("Recommended Plan");
          cleanup();
          return heading === null;
        }),
        { numRuns: 100 },
      );
    });

    /**
     * For any overview data where recommended_plan is present but
     * label.length === 0, the recommended-plan card SHALL NOT be rendered.
     */
    it("does NOT render recommended-plan card when label is empty (length === 0)", () => {
      fc.assert(
        fc.property(
          baseDataArb,
          fc.string({ minLength: 1, maxLength: 20 }),
          (base, code) => {
            cleanup();
            const data: OverviewData = {
              ...base,
              recommended_plan: { code: code as never, label: "" },
            };
            renderOverviewCards(data);

            const heading = screen.queryByText("Recommended Plan");
            cleanup();
            return heading === null;
          },
        ),
        { numRuns: 100 },
      );
    });

    /**
     * For any overview data where recommended_plan is present but
     * label.length > 80, the recommended-plan card SHALL NOT be rendered.
     */
    it("does NOT render recommended-plan card when label.length > 80", () => {
      fc.assert(
        fc.property(
          baseDataArb,
          fc.record({
            code: fc.constantFrom<"free" | "basic" | "family" | "professional">("free", "basic", "family", "professional"),
            label: fc.string({ minLength: 81, maxLength: 200 }),
          }),
          (base, recPlan) => {
            cleanup();
            const data: OverviewData = { ...base, recommended_plan: recPlan };
            renderOverviewCards(data);

            const heading = screen.queryByText("Recommended Plan");
            cleanup();
            return heading === null;
          },
        ),
        { numRuns: 100 },
      );
    });

    /**
     * Combined property: for any overview data, the recommended-plan card
     * renders iff recommended_plan is present AND label.length ∈ [1, 80].
     */
    it("recommended-plan card renders iff recommended_plan present AND label.length ∈ [1, 80]", () => {
      fc.assert(
        fc.property(overviewDataArb, (data) => {
          cleanup();
          renderOverviewCards(data);

          const recPlan = data.recommended_plan;
          const shouldRender =
            recPlan !== undefined &&
            recPlan.label.length >= 1 &&
            recPlan.label.length <= 80;

          const heading = screen.queryByText("Recommended Plan");
          const isRendered = heading !== null;
          cleanup();

          return isRendered === shouldRender;
        }),
        { numRuns: 100 },
      );
    });
  });

  // ── Boundary examples ─────────────────────────────────────────────

  describe("Boundary examples", () => {
    it("recommended-plan card renders when label is exactly 1 character", () => {
      cleanup();
      const data: OverviewData = {
        total_accounts: 0,
        active_users: 0,
        banned_users: 0,
        online_users: 0,
        total_plans: 4,
        active_subscriptions: 0,
        recommended_plan: { code: "free" as never, label: "X" },
      };
      renderOverviewCards(data);
      expect(screen.queryByText("Recommended Plan")).not.toBeNull();
      cleanup();
    });

    it("recommended-plan card renders when label is exactly 80 characters", () => {
      cleanup();
      const label = "a".repeat(80);
      const data: OverviewData = {
        total_accounts: 0,
        active_users: 0,
        banned_users: 0,
        online_users: 0,
        total_plans: 4,
        active_subscriptions: 0,
        recommended_plan: { code: "basic" as never, label },
      };
      renderOverviewCards(data);
      expect(screen.queryByText("Recommended Plan")).not.toBeNull();
      cleanup();
    });

    it("recommended-plan card does NOT render when label is exactly 81 characters", () => {
      cleanup();
      const label = "a".repeat(81);
      const data: OverviewData = {
        total_accounts: 0,
        active_users: 0,
        banned_users: 0,
        online_users: 0,
        total_plans: 4,
        active_subscriptions: 0,
        recommended_plan: { code: "basic" as never, label },
      };
      renderOverviewCards(data);
      expect(screen.queryByText("Recommended Plan")).toBeNull();
      cleanup();
    });
  });
});
