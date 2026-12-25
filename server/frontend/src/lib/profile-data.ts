import { headers } from "next/headers";
import type { UserProfile, UserProfileUpdate } from "@/types/api";
import { serverGet } from "@/lib/server-get";
import { emptyProfile, normalizeProfile } from "@/lib/user-profile-normalize";

const APP_URL = process.env.NEXT_PUBLIC_APP_URL ?? "http://localhost:3000";

export { emptyProfile, normalizeProfile };

export async function getProfileData(): Promise<UserProfile> {
  const json = await serverGet<{ data?: unknown }>("/api/v1/users/me");
  return normalizeProfile(json?.data);
}

export async function updateProfileData(update: UserProfileUpdate): Promise<UserProfile> {
  const reqHeaders = await headers();
  const res = await fetch(`${APP_URL}/api/v1/users/me`, {
    method: "PATCH",
    headers: {
      "Content-Type": "application/json",
      cookie: reqHeaders.get("cookie") ?? "",
    },
    body: JSON.stringify(update),
    cache: "no-store",
  });
  if (!res.ok) {
    const errorJson = await res.json().catch(() => null);
    const message = errorJson?.error?.message ?? errorJson?.detail ?? `Save failed (${res.status})`;
    throw new Error(message);
  }
  const json = await res.json().catch(() => null);
  return normalizeProfile(json?.data);
}
