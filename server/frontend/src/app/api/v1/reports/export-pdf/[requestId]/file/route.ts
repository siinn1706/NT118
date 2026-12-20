/**
 * BFF — stream a completed PDF health report.
 *
 * GET /api/v1/reports/export-pdf/{requestId}/file
 *   → GET /v1/reports/export-pdf/{requestId}/file
 *
 * Bytes flow through the BFF so the browser never receives an internal
 * object-storage URL that is unreachable behind the public tunnel.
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
    `/v1/reports/export-pdf/${encodeURIComponent(requestId)}/file`,
    { method: "GET", binary: true, accept: "application/pdf" },
  );
}
