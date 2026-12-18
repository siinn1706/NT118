/**
 * Normalize backend-relative authenticated media URLs (e.g. `/v1/users/{id}/avatar?v=...`,
 * `/v1/meals/{meal_id}/image`) to same-origin Next.js BFF paths (`/api/v1/...`)
 * so browser `<img>` tags authenticate via session cookies without touching MinIO.
 */
export function normalizeApiMediaUrl(url: string | null | undefined): string | undefined {
  if (typeof url !== "string") return undefined;
  const trimmed = url.trim();
  if (!trimmed) return undefined;
  if (trimmed.startsWith("/v1/")) {
    return `/api${trimmed}`;
  }
  return trimmed;
}
