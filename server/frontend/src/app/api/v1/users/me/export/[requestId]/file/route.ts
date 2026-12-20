/**
 * BFF — stream a completed account data export archive (.tar.gz).
 *
 * GET /api/v1/users/me/export/{requestId}/file
 *   → GET /v1/users/me/export/{requestId}/file
 */
import { NextRequest } from "next/server";
import { coreFetchStream } from "@/lib/core-api-proxy";

interface RouteContext {
  params: Promise<{ requestId: string }>;
}

export async function GET(req: NextRequest, ctx: RouteContext) {
  const { requestId } = await ctx.params;
  return coreFetchStream(
    req,
    `/v1/users/me/export/${encodeURIComponent(requestId)}/file`,
    { method: "GET", binary: true, accept: "application/gzip" },
  );
}
