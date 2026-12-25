"use client";

import { useEffect } from "react";
import { useLocale } from "next-intl";

/** Removed at logout with every other `healthos.` key, so the next account sends its own. */
const STORAGE_KEY = "healthos.locale";

/** Tells the server which language this person reads: it writes their notifications in it. */
export function useSyncLocale(): void {
  const locale = useLocale();

  useEffect(() => {
    let saved: string | null = null;
    try {
      saved = window.localStorage.getItem(STORAGE_KEY);
    } catch {
      /* storage may be blocked: send it again on the next visit */
    }
    if (saved === locale) return;

    void fetch("/api/v1/preferences/me", {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ locale }),
    })
      .then((res) => {
        if (res.ok) window.localStorage.setItem(STORAGE_KEY, locale);
      })
      .catch(() => {
        /* offline: the next visit tries again */
      });
  }, [locale]);
}
