/**
 * Session lookup shared by the OAuth link/init + link/callback BFF routes.
 *
 * The link flow runs while the user is already signed in: we need the
 * current `user_id` to bind the OAuth link state cookie at init time, then on
 * callback check it still matches before posting to Core's
 * `/v1/auth/oauth/links/attach`. Core trusts the `user_id` the BFF sends there,
 * so it must come from Core itself, never from the unverified JWT payload: a
 * browser can hand-craft a session cookie carrying any `sub`.
 */
import { NextRequest } from "next/server";
import { SESSION_COOKIE_NAME } from "@/lib/bff-auth-cookie";
import { readCoreSessionSnapshot } from "@/lib/bff-auth-session";
import { fetchWithTimeout } from "@/lib/bff-fetch-utils";
import { CORE_API_URL } from "@/lib/env";

const AUTH_ME_TIMEOUT_MS = 5_000;

/**
 * Resolve the signed-in user's id by asking Core `/v1/auth/me` with the
 * session token. Returns null when there is no session, Core rejects the
 * token, or Core cannot be reached.
 */
export async function getVerifiedUserIdFromSession(req: NextRequest): Promise<string | null> {
  const token = req.cookies.get(SESSION_COOKIE_NAME)?.value;
  if (!token) return null;
  try {
    const res = await fetchWithTimeout(
      // no-direct-core-ok: server-only helper, reads the httpOnly session cookie from the request
      `${CORE_API_URL}/v1/auth/me`,
      {
        method: "GET",
        headers: { Authorization: `Bearer ${token}` },
        cache: "no-store",
      },
      AUTH_ME_TIMEOUT_MS,
    );
    if (!res.ok) return null;
    const userId = readCoreSessionSnapshot(await res.json())?.user_id;
    return userId && userId.length > 0 ? userId : null;
  } catch {
    return null;
  }
}
