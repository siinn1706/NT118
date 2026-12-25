// GET /api/v1/nutrition/suggestions: proxy to Core /v1/nutrition/suggestions.

import { NextRequest } from "next/server";
import { coreProxy } from "@/lib/core-api-proxy";

export async function GET(req: NextRequest) {
  return coreProxy(req, "/v1/nutrition/suggestions");
}
