/**
 * BFF User Avatar — binary stream proxy.
 * GET /api/v1/users/[id]/avatar
 *
 * Streams authorized user avatars from Core using the caller's session token
 * after validating the UUID path segment.
 */
import { NextRequest, NextResponse } from "next/server";
import { coreFetchStream } from "@/lib/core-api-proxy";

const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export async function GET(
  req: NextRequest,
  { params }: { params: Promise<{ id: string }> },
) {
  const { id } = await params;

  if (!UUID_RE.test(id)) {
    return NextResponse.json(
      { error: { code: "AVATAR_NOT_FOUND", message: "Avatar not found." } },
      { status: 404 },
    );
  }

  return coreFetchStream(
    req,
    `/v1/users/${encodeURIComponent(id)}/avatar`,
    { method: "GET", binary: true, accept: "*/*" },
  );
}
