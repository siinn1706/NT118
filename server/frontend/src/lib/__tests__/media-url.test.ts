import { describe, expect, it } from "vitest";
import { normalizeApiMediaUrl } from "../media-url";

describe("normalizeApiMediaUrl", () => {
  it("rewrites backend /v1/ media paths to same-origin /api/v1/ BFF paths", () => {
    expect(
      normalizeApiMediaUrl("/v1/users/550e8400-e29b-41d4-a716-446655440000/avatar?v=deadbeef1234"),
    ).toBe("/api/v1/users/550e8400-e29b-41d4-a716-446655440000/avatar?v=deadbeef1234");
    expect(
      normalizeApiMediaUrl("/v1/meals/550e8400-e29b-41d4-a716-446655440000/image"),
    ).toBe("/api/v1/meals/550e8400-e29b-41d4-a716-446655440000/image");
  });

  it("leaves already-prefixed /api/v1/ paths and external URLs untouched", () => {
    expect(normalizeApiMediaUrl("/api/v1/users/abc/avatar")).toBe("/api/v1/users/abc/avatar");
    expect(normalizeApiMediaUrl("https://lh3.googleusercontent.com/a/photo.jpg")).toBe(
      "https://lh3.googleusercontent.com/a/photo.jpg",
    );
    expect(normalizeApiMediaUrl("blob:https://app.example.com/123")).toBe(
      "blob:https://app.example.com/123",
    );
  });

  it("returns undefined for empty or nullish inputs", () => {
    expect(normalizeApiMediaUrl(null)).toBeUndefined();
    expect(normalizeApiMediaUrl(undefined)).toBeUndefined();
    expect(normalizeApiMediaUrl("   ")).toBeUndefined();
  });
});
