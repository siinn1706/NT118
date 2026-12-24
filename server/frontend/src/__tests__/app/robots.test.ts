import { describe, expect, it } from "vitest";

import robots from "@/app/robots";

describe("robots metadata route", () => {
  it("allows the public site and keeps private areas out of the index", () => {
    const { rules, sitemap } = robots();
    const [rule] = Array.isArray(rules) ? rules : [rules];

    expect(rule.userAgent).toBe("*");
    expect(rule.allow).toContain("/");
    expect(rule.disallow).toEqual(
      expect.arrayContaining(["/api/", "/*/dashboard/", "/*/admin/", "/*/onboarding/", "/*/e/"]),
    );
    expect(sitemap).toMatch(/\/sitemap\.xml$/);
  });
});
