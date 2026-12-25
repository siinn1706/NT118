// GET and POST /api/v1/appointments: proxy to Core /v1/appointments.

import { NextRequest } from "next/server";
import { coreProxy } from "@/lib/core-api-proxy";

export async function GET(req: NextRequest) {
  return coreProxy(req, "/v1/appointments");
}

export async function POST(req: NextRequest) {
  return coreProxy(req, "/v1/appointments", { method: "POST" });
}
