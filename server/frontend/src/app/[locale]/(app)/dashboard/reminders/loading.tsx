/**
 * Suspense fallback for the reminders route.
 * Displayed while the client component hydrates (satisfies the Suspense
 * boundary required by useSearchParams in the page component).
 */
export { RouteLoading as default } from "@/components/shared/state/RouteLoading";
