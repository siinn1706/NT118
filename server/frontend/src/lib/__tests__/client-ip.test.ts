import { describe, expect, it } from "vitest";
import {
  stripForwardingHeaders,
  visitorIp,
  visitorIpHeaders,
} from "@/lib/client-ip";

describe("client-ip helper", () => {
  it("prefers CF-Connecting-IP over X-Forwarded-For and X-Real-IP", () => {
    const h = new Headers({
      "cf-connecting-ip": "198.51.100.42",
      "x-forwarded-for": "203.0.113.1, 198.51.100.10",
      "x-real-ip": "192.0.2.99",
    });
    expect(visitorIp(h)).toBe("198.51.100.42");
  });

  it("uses the right-most X-Forwarded-For entry rather than a client-supplied first entry", () => {
    const h = new Headers({
      "x-forwarded-for": "1.2.3.4, 203.0.113.9, 198.51.100.77 ",
      "x-real-ip": "192.0.2.5",
    });
    expect(visitorIp(h)).toBe("198.51.100.77");
  });

  it("falls back to X-Real-IP when CF-Connecting-IP and XFF are absent or invalid", () => {
    const h = new Headers({
      "cf-connecting-ip": "   ",
      "x-forwarded-for": " , bad ip , ",
      "x-real-ip": "192.0.2.15",
    });
    expect(visitorIp(h)).toBe("192.0.2.15");
  });

  it("formats X-Forwarded-For and CF-Connecting-IP together when resolved", () => {
    const h = new Headers({ "x-forwarded-for": "9.9.9.9, 203.0.113.25" });
    expect(visitorIpHeaders(h)).toEqual({
      "X-Forwarded-For": "203.0.113.25",
      "CF-Connecting-IP": "203.0.113.25",
    });
    expect(visitorIpHeaders(new Headers())).toEqual({});
  });

  it("strips inbound forwarding headers case-insensitively", () => {
    expect(
      stripForwardingHeaders({
        "X-Forwarded-For": "1.1.1.1",
        "CF-Connecting-IP": "2.2.2.2",
        "X-Real-IP": "3.3.3.3",
        Forwarded: "for=4.4.4.4",
        "X-Custom": "keep-me",
      }),
    ).toEqual({ "X-Custom": "keep-me" });
  });
});
