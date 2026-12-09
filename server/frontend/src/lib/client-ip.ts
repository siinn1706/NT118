/**
 * Visitor client-IP resolution and forwarding headers for Core API calls.
 *
 * Ports for Core (8000) and the frontend (3000) are bound to loopback only, so
 * only cloudflared or a trusted local reverse proxy sets CF-Connecting-IP and
 * appends the connecting peer to X-Forwarded-For. Preferring CF-Connecting-IP
 * and then the right-most X-Forwarded-For entry prevents clients from
 * spoofing a left-most X-Forwarded-For header to pick their own bucket.
 */

import { isIP } from "node:net";

export type HeaderLookup =
  | Headers
  | Readonly<Headers>
  | { get(name: string): string | null };

const FORWARDING_HEADER_NAMES = new Set([
  "x-forwarded-for",
  "cf-connecting-ip",
  "x-real-ip",
  "forwarded",
]);

/** Returns [raw] trimmed when it is a literal IPv4/IPv6 address, else null (e.g. "unknown", "1.2.3.4:80"). */
function sanitizeIp(raw: string | null | undefined): string | null {
  if (!raw) return null;
  const trimmed = raw.trim();
  return isIP(trimmed) ? trimmed : null;
}

/**
 * Resolve the visitor's IP from inbound request headers:
 *   1. CF-Connecting-IP when present
 *   2. Right-most non-empty X-Forwarded-For entry
 *   3. X-Real-IP fallback
 */
export function visitorIp(headers: HeaderLookup): string | null {
  const cfIp = sanitizeIp(headers.get("cf-connecting-ip"));
  if (cfIp) return cfIp;

  const xffRaw = headers.get("x-forwarded-for");
  if (xffRaw) {
    const parts = xffRaw
      .split(",")
      .map((part) => sanitizeIp(part))
      .filter((part): part is string => part !== null);
    if (parts.length > 0) {
      return parts[parts.length - 1];
    }
  }

  return sanitizeIp(headers.get("x-real-ip"));
}

/**
 * Return forwarding headers for an outbound Core API request using either
 * inbound headers or a previously resolved client IP string.
 */
export function visitorIpHeaders(
  source: HeaderLookup | string | null | undefined,
): Record<string, string> {
  const ip =
    typeof source === "string" || source == null
      ? sanitizeIp(source)
      : visitorIp(source);
  if (!ip) return {};
  return {
    "X-Forwarded-For": ip,
    "CF-Connecting-IP": ip,
  };
}

/**
 * Remove inbound proxy forwarding headers so extraHeaders cannot accidentally
 * re-inject client-controlled forwarding values.
 */
export function stripForwardingHeaders(
  headers: Record<string, string> | undefined,
): Record<string, string> {
  if (!headers) return {};
  const out: Record<string, string> = {};
  for (const [key, value] of Object.entries(headers)) {
    if (!FORWARDING_HEADER_NAMES.has(key.toLowerCase())) {
      out[key] = value;
    }
  }
  return out;
}
