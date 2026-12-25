import { readFileSync, readdirSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

const APP_DIR = path.resolve(__dirname, "../app");

describe("pages under the root layout", () => {
  // The root layout reads the locale from the request headers. A page rendered
  // on demand as static content then fails with DYNAMIC_SERVER_USAGE (HTTP 500).
  it("do not export generateStaticParams", () => {
    const offenders = readdirSync(APP_DIR, { recursive: true, encoding: "utf8" })
      .filter((file) => /(page|layout)\.tsx$/.test(file))
      .filter((file) => /export\s+(async\s+)?(function|const)\s+generateStaticParams/.test(
        readFileSync(path.join(APP_DIR, file), "utf8"),
      ));

    expect(offenders).toEqual([]);
  });
});
