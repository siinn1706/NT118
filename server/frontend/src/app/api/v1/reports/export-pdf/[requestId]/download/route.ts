/**
 * BFF — PDF report download.
 *
 * GET /api/v1/reports/export-pdf/{requestId}/download
 *   → 307 to ./file, the BFF route that streams the PDF.
 *
 * The core route now answers with a redirect to its own /file stream, which a
 * JSON proxy cannot pass on, so this route redirects to the BFF stream instead.
 * The relative Location keeps the browser on the public origin.
 */
export function GET() {
  return new Response(null, { status: 307, headers: { Location: "file" } });
}
