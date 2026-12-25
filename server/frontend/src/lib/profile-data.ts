import type { UserProfile } from "@/types/api";
import { serverGet } from "@/lib/server-get";
import { emptyProfile, normalizeProfile } from "@/lib/user-profile-normalize";

export { emptyProfile, normalizeProfile };

export async function getProfileData(): Promise<UserProfile> {
  const json = await serverGet<{ data?: unknown }>("/api/v1/users/me");
  return normalizeProfile(json?.data);
}
