/**
 * Browser helpers for files streamed through the BFF `/file` routes.
 *
 * The BFF returns the bytes themselves (never a presigned object-storage URL),
 * so the browser materialises them as a same-origin blob URL.
 */

/** Extract the filename from a Content-Disposition header, if present. */
export function filenameFromContentDisposition(header: string | null): string | null {
  if (!header) return null;
  const encoded = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(header);
  if (encoded?.[1]) {
    try {
      return decodeURIComponent(encoded[1].trim());
    } catch {
      // Fall through to the plain filename parameter.
    }
  }
  const plain = /filename\s*=\s*"([^"]*)"|filename\s*=\s*([^;]+)/i.exec(header);
  const value = (plain?.[1] ?? plain?.[2] ?? "").trim();
  return value || null;
}

/** Save a successful `/file` response to disk via a temporary anchor. */
export async function saveResponseAsFile(res: Response, fallbackName: string): Promise<void> {
  const blob = await res.blob();
  const name = filenameFromContentDisposition(res.headers.get("content-disposition")) ?? fallbackName;
  const objectUrl = URL.createObjectURL(blob);
  try {
    const anchor = document.createElement("a");
    anchor.href = objectUrl;
    anchor.download = name;
    anchor.rel = "noopener";
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
  } finally {
    // Give the browser a tick to start the download before revoking.
    setTimeout(() => URL.revokeObjectURL(objectUrl), 1_000);
  }
}

/**
 * Open an empty tab for a file preview. Call it synchronously inside the click
 * handler, before any `await`: popup blockers only allow `window.open` while
 * the click's user activation is still live, and a slow fetch can outlast it.
 *
 * `noopener` is deliberately not passed, because with it `window.open` always
 * returns `null`; the opener link is cut by hand instead.
 */
export function openPendingTab(): Window | null {
  const tab = window.open("about:blank", "_blank");
  if (tab) {
    try {
      tab.opener = null;
    } catch {
      // Some browsers forbid touching `opener`; the tab is same-origin blank.
    }
  }
  return tab;
}

/** Close a tab from {@link openPendingTab} when the file could not be shown. */
export function closePendingTab(tab: Window | null): void {
  if (tab && !tab.closed) tab.close();
}

/** How {@link showResponseInTab} delivered the file. */
export type FileDelivery = "tab" | "download";

/**
 * Show a successful `/file` response (PDF/image preview) in a tab opened by
 * {@link openPendingTab}. When the tab was blocked or already closed, the file
 * is downloaded instead so the click never fails silently.
 */
export async function showResponseInTab(
  res: Response,
  tab: Window | null,
  fallbackName: string,
): Promise<FileDelivery> {
  if (!tab || tab.closed) {
    await saveResponseAsFile(res, fallbackName);
    return "download";
  }
  const blob = await res.blob();
  const objectUrl = URL.createObjectURL(blob);
  tab.location.href = objectUrl;
  // Keep the URL alive long enough for the tab to load it.
  setTimeout(() => URL.revokeObjectURL(objectUrl), 60_000);
  return "tab";
}
