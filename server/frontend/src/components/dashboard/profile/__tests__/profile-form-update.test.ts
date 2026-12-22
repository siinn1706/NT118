import { describe, expect, it } from "vitest";

import type { ProfileFormValues } from "@/lib/validators/profile-schema";

import { formValuesToUpdate } from "../profile-form-update";

function values(bloodType: string | null): ProfileFormValues {
  return {
    full_name: "Alex",
    date_of_birth: null,
    gender: null,
    blood_type: bloodType,
    height_cm: null,
    weight_kg: null,
    phone: null,
    address: null,
    emergency_contacts: [],
    medical_info: {
      allergies: null,
      chronic_conditions: null,
      current_medications: null,
      notes: null,
    },
  } as ProfileFormValues;
}

describe("formValuesToUpdate blood type", () => {
  it("leaves out an unchanged legacy blood type so other edits still save", () => {
    expect(formValuesToUpdate(values("O"), "O")).not.toHaveProperty("blood_type");
  });

  it("sends a changed blood type", () => {
    expect(formValuesToUpdate(values("O+"), "O")).toMatchObject({ blood_type: "O+" });
  });

  it("sends null when the blood type is cleared", () => {
    expect(formValuesToUpdate(values(null), "A+")).toMatchObject({ blood_type: null });
  });
});
