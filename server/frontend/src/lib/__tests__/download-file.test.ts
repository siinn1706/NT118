// Node's Response reads Blob bodies through stream(), which the jsdom Blob does not have.
import { Blob } from "node:buffer";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  closePendingTab,
  filenameFromContentDisposition,
  openPendingTab,
  showResponseInTab,
} from "@/lib/download-file";

describe("filenameFromContentDisposition", () => {
  it("reads quoted, bare and RFC 5987 encoded filenames", () => {
    expect(filenameFromContentDisposition('attachment; filename="healthos-export-1.tar.gz"')).toBe(
      "healthos-export-1.tar.gz",
    );
    expect(filenameFromContentDisposition("inline; filename=scan.pdf")).toBe("scan.pdf");
    expect(filenameFromContentDisposition("attachment; filename*=UTF-8''b%C3%A1o-c%C3%A1o.pdf")).toBe(
      "báo-cáo.pdf",
    );
  });

  it("returns null when no filename is present", () => {
    expect(filenameFromContentDisposition(null)).toBeNull();
    expect(filenameFromContentDisposition("attachment")).toBeNull();
  });
});

type FakeTab = {
  opener: unknown;
  closed: boolean;
  location: { href: string };
  close: ReturnType<typeof vi.fn>;
};

function fakeTab(): FakeTab {
  const tab: FakeTab = {
    opener: window,
    closed: false,
    location: { href: "about:blank" },
    close: vi.fn(() => {
      tab.closed = true;
    }),
  };
  return tab;
}

function asWindow(tab: FakeTab): Window {
  // The helpers only touch opener, closed, location and close().
  return tab as unknown as Window;
}

describe("view file in a new tab", () => {
  const createObjectURL = vi.fn(() => "blob:http://localhost/file-1");
  const revokeObjectURL = vi.fn();

  beforeEach(() => {
    vi.useFakeTimers();
    createObjectURL.mockClear();
    revokeObjectURL.mockClear();
    Object.defineProperty(URL, "createObjectURL", { value: createObjectURL, configurable: true });
    Object.defineProperty(URL, "revokeObjectURL", { value: revokeObjectURL, configurable: true });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it("opens a blank tab with a usable handle and cuts the opener link", () => {
    const tab = fakeTab();
    const open = vi.spyOn(window, "open").mockReturnValue(asWindow(tab));

    expect(openPendingTab()).toBe(tab);
    expect(open).toHaveBeenCalledWith("about:blank", "_blank");
    expect(open.mock.calls[0]?.[2] ?? "").not.toContain("noopener");
    expect(tab.opener).toBeNull();
  });

  it("navigates the pending tab to the blob and revokes it later", async () => {
    const tab = fakeTab();
    const res = new Response(new Blob(["%PDF-1.7"], { type: "application/pdf" }));

    await expect(showResponseInTab(res, asWindow(tab), "scan.pdf")).resolves.toBe("tab");

    expect(tab.location.href).toBe("blob:http://localhost/file-1");
    expect(revokeObjectURL).not.toHaveBeenCalled();
    vi.advanceTimersByTime(60_000);
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:http://localhost/file-1");
  });

  it("downloads the file when the popup was blocked", async () => {
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    vi.spyOn(window, "open").mockReturnValue(null);
    const tab = openPendingTab();
    const res = new Response(new Blob(["img"], { type: "image/png" }), {
      headers: { "content-disposition": 'inline; filename="rx.png"' },
    });

    await expect(showResponseInTab(res, tab, "prescription")).resolves.toBe("download");

    expect(click).toHaveBeenCalledTimes(1);
    const anchor = click.mock.contexts[0] as HTMLAnchorElement;
    expect(anchor.download).toBe("rx.png");
    vi.advanceTimersByTime(1_000);
    expect(revokeObjectURL).toHaveBeenCalledWith("blob:http://localhost/file-1");
  });

  it("downloads instead when the user already closed the pending tab", async () => {
    const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    const tab = fakeTab();
    tab.closed = true;

    await expect(
      showResponseInTab(new Response(new Blob(["x"])), asWindow(tab), "prescription"),
    ).resolves.toBe("download");
    expect(click).toHaveBeenCalledTimes(1);
    expect(tab.location.href).toBe("about:blank");
  });

  it("closes the pending tab when the file could not be fetched", () => {
    const tab = fakeTab();
    closePendingTab(asWindow(tab));
    expect(tab.close).toHaveBeenCalledTimes(1);

    closePendingTab(asWindow(tab));
    closePendingTab(null);
    expect(tab.close).toHaveBeenCalledTimes(1);
  });
});
