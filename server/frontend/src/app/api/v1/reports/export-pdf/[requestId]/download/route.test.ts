import { describe, expect, it } from "vitest";
import { GET } from "./route";

describe("GET /api/v1/reports/export-pdf/{requestId}/download", () => {
  it("redirects to the BFF file stream next to it", () => {
    const res = GET();
    expect(res.status).toBe(307);
    const location = res.headers.get("location");
    expect(location).toBe("file");
    expect(new URL(location!, "https://app.test/api/v1/reports/export-pdf/abc/download").pathname).toBe(
      "/api/v1/reports/export-pdf/abc/file",
    );
  });
});
