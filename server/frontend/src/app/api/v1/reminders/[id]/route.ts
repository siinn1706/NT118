// PATCH and DELETE /api/v1/reminders/:id: proxy to Core /v1/reminders/:id.

import { NextRequest } from "next/server";
import { coreProxy } from "@/lib/core-api-proxy";

export async function PATCH(
  req: NextRequest,
  { params }: { params: Promise<{ id: string }> }
) {
  const { id } = await params;
  return coreProxy(req, `/v1/reminders/${id}`, { method: "PATCH" });
}

export async function DELETE(
  req: NextRequest,
  { params }: { params: Promise<{ id: string }> }
) {
  const { id } = await params;
  return coreProxy(req, `/v1/reminders/${id}`, { method: "DELETE" });
}
