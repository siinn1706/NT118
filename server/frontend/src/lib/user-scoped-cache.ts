/**
 * Per-session scope for BFF Redis cache keys.
 *
 * The scope is a hash of the access token itself, never the token's `sub` claim. The BFF does not verify JWT
 * signatures, so a hand-made session cookie could name any user and read, or overwrite, that user's cached data.
 * A token hash cannot be produced without the token, and Core still decides whether the token is valid before
 * anything is cached under it.
 */
import { createHash } from "node:crypto";

export function sessionCacheScope(token: string): string {
  return `session:${createHash("sha256").update(token).digest("hex")}`;
}
