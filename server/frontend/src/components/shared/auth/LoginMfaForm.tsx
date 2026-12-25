"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { ShieldCheck } from "lucide-react";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { AuthShell } from "./primitives/AuthShell";
import { AuthBanner } from "./primitives/AuthBanner";
import { PendingButton } from "./primitives/PendingButton";
import { track } from "@/lib/analytics";
import { endsMfaStep } from "@/lib/mfa-step";

const MIN_CODE_LENGTH = 6;

export interface SignedInUser {
  roles?: string[];
  permissions?: string[];
  onboarding_status?: string;
}

/**
 * Second sign-in step for accounts with MFA. The challenge itself stays in an
 * httpOnly cookie, so this form only sends the code.
 */
export function LoginMfaForm({
  onSuccess,
  onEnded,
  onCancel,
}: {
  onSuccess: (user: SignedInUser | undefined) => void;
  /** No further code will be accepted; the user has to sign in again. */
  onEnded: (errorCode: string) => void;
  onCancel: () => void;
}) {
  const t = useTranslations("auth");
  const tErrors = useTranslations("errors");
  const [code, setCode] = useState("");
  const [isLoading, setIsLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function handleSubmit(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const trimmed = code.trim();
    if (isLoading || trimmed.length < MIN_CODE_LENGTH) return;

    setError(null);
    setIsLoading(true);
    track("auth.login.submitted", { stage: "mfa" });
    try {
      const res = await fetch("/api/v1/auth/login/mfa", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ code: trimmed }),
      });
      const data = await res.json().catch(() => null);
      if (res.ok) {
        onSuccess(data?.data);
        return;
      }

      const errorCode: string = data?.error?.code ?? "UNKNOWN";
      track("auth.login.failed", { stage: "mfa", code: errorCode });
      if (endsMfaStep(errorCode)) {
        onEnded(errorCode);
        return;
      }
      setError(
        errorCode === "INVALID_TOTP_CODE"
          ? t("mfaInvalidCode")
          : errorCode === "RATE_LIMIT_EXCEEDED"
            ? t("mfaLoginRateLimited")
            : tErrors("genericTryAgain"),
      );
    } catch {
      setError(tErrors("genericTryAgain"));
      track("auth.login.errored");
    } finally {
      setIsLoading(false);
    }
  }

  return (
    <AuthShell
      title={t("mfaLoginTitle")}
      titleAs="h1"
      subtitle={t("mfaLoginSubtitle")}
      brand={
        <div className="mx-auto flex size-12 items-center justify-center rounded-full bg-primary/10">
          <ShieldCheck className="size-6 text-primary" aria-hidden="true" />
        </div>
      }
      banner={error ? <AuthBanner variant="destructive" description={error} /> : undefined}
      footer={
        <button
          type="button"
          onClick={onCancel}
          className="text-sm text-muted-foreground hover:text-foreground transition-colors duration-200"
        >
          ← {t("backToLogin")}
        </button>
      }
    >
      <form onSubmit={handleSubmit} noValidate className="space-y-4">
        <div className="space-y-1.5">
          <Label htmlFor="login-mfa-code">{t("mfaCodeLabel")}</Label>
          <Input
            id="login-mfa-code"
            type="text"
            autoComplete="one-time-code"
            placeholder={t("mfaCodePlaceholder")}
            value={code}
            onChange={(e) => setCode(e.target.value)}
            required
            disabled={isLoading}
            autoFocus
          />
        </div>

        <PendingButton
          type="submit"
          className="w-full"
          size="lg"
          pending={isLoading}
          disabled={isLoading || code.trim().length < MIN_CODE_LENGTH}
        >
          {t("mfaLoginButton")}
        </PendingButton>
      </form>
    </AuthShell>
  );
}
