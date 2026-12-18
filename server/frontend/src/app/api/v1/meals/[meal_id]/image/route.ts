/**
 * BFF Meal Image — binary stream proxy.
 * GET /api/v1/meals/[meal_id]/image
 *
 * Streams an owned meal's stored image from Core using the caller's session
 * token after validating the UUID path segment.
 */
import { NextRequest, NextResponse } from "next/server";
import { coreFetchStream } from "@/lib/core-api-proxy";

const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export async function GET(
  req: NextRequest,
  { params }: { params: Promise<{ meal_id: string }> },
) {
  const { meal_id } = await params;

  if (!UUID_RE.test(meal_id)) {
    return NextResponse.json(
      { error: { code: "NOT_FOUND", message: "Meal image not found." } },
      { status: 404 },
    );
  }

  return coreFetchStream(
    req,
    `/v1/meals/${encodeURIComponent(meal_id)}/image`,
    { method: "GET", binary: true, accept: "*/*" },
  );
}
