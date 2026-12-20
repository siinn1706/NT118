/**
 * BFF — stream one prescription asset.
 *
 * GET /api/v1/appointments/{id}/prescription/assets/{assetId}/file
 *   → GET /v1/appointments/{id}/prescription/assets/{assetId}/file
 */
import { NextRequest } from "next/server";
import { coreFetchStream } from "@/lib/core-api-proxy";

interface RouteContext {
  params: Promise<{ id: string; assetId: string }>;
}

export async function GET(req: NextRequest, ctx: RouteContext) {
  const { id, assetId } = await ctx.params;
  return coreFetchStream(
    req,
    `/v1/appointments/${encodeURIComponent(id)}/prescription/assets/${encodeURIComponent(assetId)}/file`,
    { method: "GET", binary: true, accept: "*/*" },
  );
}
