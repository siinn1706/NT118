import { z } from "zod";

/* Messages are keys of the `validation` namespace; the forms translate them. */

export const mealIngredientSchema = z.object({
  ingredient_name: z
    .string()
    .min(1, { message: "componentNameRequired" })
    .max(100, { message: "componentNameTooLong" }),
  /**
   * B7 — locale-paired English name (when picked from the catalog) so the
   * meal payload survives a locale switch and ML pipelines can search both.
   * Optional: free-text rows submitted from the VI form leave it blank.
   */
  ingredient_name_en: z.string().max(100).optional(),
  /** Stable ingredient id (UUID) when the row came from the catalog. */
  ingredient_id: z.uuid().optional(),
  grams: z
    .number({ message: "gramInvalid" })
    .min(1, { message: "gramMin" })
    .max(5000, { message: "gramMax" }),
  /** Auto-calculated from ingredient DB, or manually entered */
  manual_calories: z
    .number({ message: "caloriesInvalid" })
    .min(0, { message: "caloriesInvalid" })
    .max(10000, { message: "caloriesInvalid" })
    .optional(),
  /** AI-provided macros preserved when editing photo analysis results. */
  protein_g: z.number().min(0).max(10000).optional(),
  carbs_g: z.number().min(0).max(10000).optional(),
  fat_g: z.number().min(0).max(10000).optional(),
  /** True when ingredient was selected from DB suggestion */
  is_matched: z.boolean().optional(),
});

export const addMealSchema = z.object({
  name: z
    .string()
    .min(2, { message: "mealNameTooShort" })
    .max(100, { message: "mealNameTooLong" }),
  meal_type: z.enum(["breakfast", "lunch", "dinner", "snack"]),
  logged_at: z.string().min(1, { message: "selectTime" }),
  notes: z.string().max(500, { message: "notesTooLong" }).optional(),
  ingredients: z
    .array(mealIngredientSchema)
    .min(1, { message: "addIngredient" }),
});

export const quickMealSchema = z.object({
  name: z
    .string()
    .min(2, { message: "mealNameTooShort" })
    .max(100, { message: "mealNameTooLong" }),
  meal_type: z.enum(["breakfast", "lunch", "dinner", "snack"]),
  ingredients: z
    .array(mealIngredientSchema)
    .min(1, { message: "addIngredient" }),
});

export type AddMealFormValues = z.infer<typeof addMealSchema>;
export type QuickMealFormValues = z.infer<typeof quickMealSchema>;
export type MealIngredientFormValues = z.infer<typeof mealIngredientSchema>;
