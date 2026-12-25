"use client";

import { useTranslations } from "next-intl";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import type { OnboardingStepProps } from "./onboarding-types";

export function OnboardingStep3({ data, updateData, fieldErrors = {}, clearFieldError }: OnboardingStepProps) {
  const t = useTranslations("onboarding");

  return (
    <div className="space-y-6">
      <div className="text-center mb-6">
        <h2 className="text-2xl font-bold text-foreground">{t("step3.title")}</h2>
        <p className="text-muted-foreground">{t("step3.subtitle")}</p>
      </div>

      {/* Phone */}
      <div className="space-y-2">
        <Label htmlFor="phone">
          {t("step3.phone")} <span className="text-destructive">*</span>
        </Label>
        <Input
          id="phone"
          type="tel"
          placeholder={t("step3.phonePlaceholder")}
          value={data.phone || ""}
          onChange={(e) => {
            updateData({ phone: e.target.value });
            clearFieldError?.("phone");
          }}
          required
          aria-invalid={!!fieldErrors.phone}
        />
        {fieldErrors.phone && (
          <p className="text-xs text-destructive" role="alert">
            {fieldErrors.phone}
          </p>
        )}
      </div>

      {/* Address */}
      <div className="space-y-2">
        <Label htmlFor="address">{t("step3.address")}</Label>
        <Textarea
          id="address"
          placeholder={t("step3.addressPlaceholder")}
          value={data.address || ""}
          onChange={(e) => updateData({ address: e.target.value })}
          rows={3}
        />
      </div>
    </div>
  );
}
