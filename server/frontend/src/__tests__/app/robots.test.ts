import { describe, expect, it } from "vitest";

import robots from "@/app/robots";

describe("robots metadata route", () => {
  const [rule] = [robots().rules].flat();
  const disallow = [rule.disallow ?? []].flat();

  it("allows crawling for the root path", () => {
    expect(rule.userAgent).toBe("*");
    expect([rule.allow].flat()).toContain("/");
    expect(disallow).not.toContain("/");
  });

  it("keeps private areas and emergency cards out of search engines", () => {
    expect(disallow).toEqual(
      expect.arrayContaining(["/api/", "/*/dashboard/", "/*/admin/", "/*/onboarding/", "/*/e/"]),
    );
  });

  it("points crawlers to the sitemap", () => {
    expect(robots().sitemap).toMatch(/\/sitemap\.xml$/);
  });
});
