/**
 * BFF Chat Attachment — binary stream proxy.
 * GET /api/v1/conversations/[id]/attachments/[...key]
 *
 * Streams authorized chat-image attachments from Core using the caller's
 * session token after validating UUID and key shape.
 */
import { NextRequest, NextResponse } from "next/server";
import { coreFetchStream } from "@/lib/core-api-proxy";

const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SEGMENT_RE = /^[A-Za-z0-9._-]+$/;
const SAFE_KEY_RE =
  /^chat-images\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?:\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})?\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.(?:jpg|jpeg|png|webp)$/i;

export async function GET(
  req: NextRequest,
  { params }: { params: Promise<{ id: string; key: string[] }> },
) {
  const { id, key } = await params;

  if (
    !UUID_RE.test(id) ||
    !Array.isArray(key) ||
    key.length === 0 ||
    key[0] !== "chat-images" ||
    key.some((segment) => !segment || segment === ".." || segment.includes("%") || !SEGMENT_RE.test(segment))
  ) {
    return NextResponse.json(
      { error: { code: "NOT_FOUND", message: "Attachment not found." } },
      { status: 404 },
    );
  }

  const safeKey = key.join("/");
  if (!SAFE_KEY_RE.test(safeKey)) {
    return NextResponse.json(
      { error: { code: "NOT_FOUND", message: "Attachment not found." } },
      { status: 404 },
    );
  }

  return coreFetchStream(
    req,
    `/v1/conversations/${encodeURIComponent(id)}/attachments/${safeKey}`,
    { method: "GET", binary: true, accept: "*/*" },
  );
}
