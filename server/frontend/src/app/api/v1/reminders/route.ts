// GET and POST /api/v1/reminders: proxy to Core /v1/reminders.

import { NextRequest } from "next/server";
import { coreProxy } from "@/lib/core-api-proxy";

export async function GET(req: NextRequest) {
  return coreProxy(req, "/v1/reminders");
}

export async function POST(req: NextRequest) {
  return coreProxy(req, "/v1/reminders", { method: "POST" });
}
