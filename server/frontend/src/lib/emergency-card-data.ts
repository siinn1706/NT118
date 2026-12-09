/**
 * Emergency Health Card — server-side data fetchers.
 *
 * Mirrors the cookie-forwarding pattern in `profile-data.ts` so the dashboard
 * page can fetch via the BFF using the caller's session cookie.
 *
 * Public-page fetcher (`getPublicEmergencyCard`) does NOT forward any
 * cookies — the upstream BFF route refuses to read the session and the
 * Core endpoint accepts unauthenticated calls. Keeping the helper cookie-
 * less on the FE side too means a logged-in owner viewing their own card
 * URL sees exactly what a responder sees.
 */
import { headers } from "next/headers";

import { visitorIpHeaders } from "@/lib/client-ip";
import { fetchWithTimeout } from "@/lib/bff-fetch-utils";
import { CORE_API_URL } from "@/lib/env";
import type {
  EmergencyProfileOwnerView,
  PublicEmergencyCard,
} from "@/lib/emergency-card-types";

const APP_URL = process.env.NEXT_PUBLIC_APP_URL ?? "http://localhost:3000";

const EMPTY_OWNER_VIEW: EmergencyProfileOwnerView = {
  is_published: false,
  assistance_needed: [],
  equipment_notes: null,
  communication_notes: null,
  field_visibility: {},
  nkda_confirmed: false,
  preferred_language: null,
  last_published_at: null,
  card: {
    full_name: null,
    age_years: null,
    gender: null,
    preferred_language: null,
    blood_type: null,
    nkda_confirmed: false,
    allergies: [],
    chronic_conditions: [],
    medications: [],
    assistance_needed: [],
    equipment_notes: null,
    communication_notes: null,
    emergency_contacts: [],
    last_updated_at: null,
  },
  completeness_score: 0,
  missing_critical_fields: [],
  nudges: [],
  tokens: [],
  active_token_count: 0,
  max_active_tokens: 5,
};

export async function getEmergencyOwnerView(): Promise<{
  view: EmergencyProfileOwnerView;
  ok: boolean;
}> {
  try {
    const reqHeaders = await headers();
    const res = await fetch(`${APP_URL}/api/v1/users/me/emergency-profile`, {
      cache: "no-store",
      headers: { cookie: reqHeaders.get("cookie") ?? "" },
    });
    if (!res.ok) return { view: EMPTY_OWNER_VIEW, ok: false };
    const json = await res.json().catch(() => null);
    const view = (json?.data as EmergencyProfileOwnerView | undefined) ?? null;
    return view ? { view, ok: true } : { view: EMPTY_OWNER_VIEW, ok: false };
  } catch {
    return { view: EMPTY_OWNER_VIEW, ok: false };
  }
}

export type PublicCardResult =
  | { kind: "ok"; card: PublicEmergencyCard }
  | { kind: "gone" }
  | { kind: "rate_limited"; retry_after_s: number }
  | { kind: "error" };

/**
 * Server-side fetcher for the public `/e/<token>` page.
 *
 * Calls Core directly over the internal origin (CORE_API_URL) with the
 * visitor IP forwarded explicitly and credentials omitted so the request never
 * leaves through the public Cloudflare tunnel or carries any session cookie.
 */
export async function getPublicEmergencyCard(
  token: string,
  clientIp?: string | null,
): Promise<PublicCardResult> {
  if (!token) return { kind: "gone" };
  try {
    const upstreamUrl = new URL(
      `/v1/public/emergency/${encodeURIComponent(token)}`,
      CORE_API_URL,
    );
    const res = await fetchWithTimeout(upstreamUrl.toString(), {
      cache: "no-store",
      credentials: "omit",
      headers: {
        Accept: "application/json",
        ...visitorIpHeaders(clientIp ?? null),
      },
    });
    if (res.status === 410 || res.status === 404) {
      return { kind: "gone" };
    }
    if (res.status === 429) {
      const json = await res.json().catch(() => null);
      const retry =
        Number(
          (json?.error?.details?.retry_after_s as number | undefined) ??
            (json?.detail?.details?.retry_after_s as number | undefined) ??
            res.headers.get("retry-after") ??
            60,
        ) || 60;
      return { kind: "rate_limited", retry_after_s: retry };
    }
    if (!res.ok) return { kind: "error" };
    const json = await res.json().catch(() => null);
    const card = (json?.data as PublicEmergencyCard | undefined) ?? null;
    return card ? { kind: "ok", card } : { kind: "error" };
  } catch {
    return { kind: "error" };
  }
}
