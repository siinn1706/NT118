import { headers } from "next/headers";
import { bffUrl } from "@/lib/server-bff-url";

/** Answers about what was asked for. Any other failure means that the API could not answer. */
const NOTHING_THERE = new Set([400, 404, 422]);

/**
 * Reads an API answer in a Server Component, as the signed-in user. Null when there is no such thing.
 *
 * Throws when the API cannot answer, so that the route shows its error screen with a retry
 * button. Returning something empty instead tells people that they have no data, or worse,
 * that their results are normal.
 */
export async function serverGet<T>(path: string): Promise<T | null> {
  const reqHeaders = await headers();
  const res = await fetch(bffUrl(reqHeaders, path), {
    cache: "no-store",
    headers: { cookie: reqHeaders.get("cookie") ?? "" },
  });
  if (NOTHING_THERE.has(res.status)) return null;
  if (!res.ok) throw new Error(`GET ${path.split("?")[0]} answered ${res.status}`);
  return (await res.json()) as T;
}
