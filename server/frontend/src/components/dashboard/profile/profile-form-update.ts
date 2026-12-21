import type { ProfileFormValues } from "@/lib/validators/profile-schema";
import type { UserProfileUpdate } from "@/types/api";

/** The PATCH /users/me body for the profile form. */
export function formValuesToUpdate(
  values: ProfileFormValues,
  savedBloodType: string | null | undefined,
): UserProfileUpdate {
  const bloodType = values.blood_type ?? null;
  return {
    full_name: values.full_name,
    date_of_birth: values.date_of_birth ?? null,
    gender: values.gender ?? null,
    // Sent only when changed: a profile saved before blood types were checked may hold a value such as "O" that the
    // server now rejects, and resending it untouched would block every other profile edit.
    ...(bloodType !== (savedBloodType ?? null) ? { blood_type: bloodType } : {}),
    height_cm: values.height_cm ?? null,
    weight_kg: values.weight_kg ?? null,
    phone: values.phone ?? null,
    address: values.address ?? null,
    emergency_contacts: values.emergency_contacts.map((ec) => ({
      name: ec.name,
      relationship: ec.relationship,
      phone: ec.phone ?? "",
    })),
    medical_info: {
      allergies: values.medical_info?.allergies ?? null,
      chronic_conditions: values.medical_info?.chronic_conditions ?? null,
      current_medications: values.medical_info?.current_medications ?? null,
      notes: values.medical_info?.notes ?? null,
    },
  };
}
