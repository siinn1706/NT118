"use client";

import { useMemo } from "react";
import { useTranslations } from "next-intl";
import { toast } from "sonner";
import { useOfflineQueue } from "@/hooks/useOfflineQueue";
import { useMultipartOfflineQueue } from "@/hooks/useOfflineQueueMultipart";
import { requestMealDiaryRefresh } from "@/lib/meal-diary-refresh";

/**
 * Sends the meals and meal photos that were saved offline, on whichever page
 * the user is when the connection returns or the next time they open the app.
 *
 * Renders nothing. Mounted once at the root of the authenticated layout.
 */
export function OfflineQueueSync() {
  const t = useTranslations("offlineSync");
  const options = useMemo(
    () => ({
      onSuccess: () => {
        requestMealDiaryRefresh();
        toast.success(t("sentTitle"), { id: "offline-sync-sent", description: t("sentBody") });
      },
      onDrop: () => {
        toast.error(t("rejectedTitle"), { id: "offline-sync-rejected", description: t("rejectedBody") });
      },
    }),
    [t],
  );
  useOfflineQueue(options);
  useMultipartOfflineQueue(options);

  return null;
}
