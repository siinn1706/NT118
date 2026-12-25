// GET /api/v1/meals/analyze-photo/:job_id: proxy to Core /v1/meals/analyze-photo/:job_id.

import { NextRequest } from "next/server";
import { coreProxy } from "@/lib/core-api-proxy";

export async function GET(
  req: NextRequest,
  { params }: { params: Promise<{ job_id: string }> }
) {
  const { job_id } = await params;
  return coreProxy(req, `/v1/meals/analyze-photo/${job_id}`);
}
