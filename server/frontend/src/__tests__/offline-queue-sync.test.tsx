import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { render, waitFor } from "@testing-library/react";
import { OfflineQueueSync } from "@/components/providers/offline-queue-sync";
import { __TESTING__, enqueue, getQueue, setScope } from "@/lib/offline-queue";
import { flushMultipart, type MultipartQueueEntry } from "@/lib/offline-queue-multipart";

const toast = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }));
const photos = vi.hoisted(() => ({ queue: [] as unknown[] }));

vi.mock("sonner", () => ({ toast }));
vi.mock("next-intl", () => ({ useTranslations: () => (key: string) => key }));
vi.mock("@/lib/user-scoped-storage", async (original) => ({
  ...(await original<typeof import("@/lib/user-scoped-storage")>()),
  resolveAuthUserId: () => Promise.resolve("user-1"),
}));
vi.mock("@/lib/offline-queue-multipart", () => ({
  getMultipartQueue: () => Promise.resolve(photos.queue),
  subscribeMultipart: () => () => {},
  flushMultipart: vi.fn(() => Promise.resolve(0)),
}));

const meal = { url: "/api/v1/meals", method: "POST" as const, body: { name: "Phở" } };

function answerWith(...statuses: number[]) {
  const fetcher = vi.fn();
  for (const status of statuses) fetcher.mockResolvedValueOnce(new Response(null, { status }));
  vi.stubGlobal("fetch", fetcher);
  return fetcher;
}

describe("OfflineQueueSync", () => {
  beforeEach(() => {
    localStorage.clear();
    photos.queue = [];
    vi.clearAllMocks();
    setScope("user-1");
  });

  afterEach(() => {
    __TESTING__.resetScope();
    vi.unstubAllGlobals();
  });

  it("sends a meal saved offline without the meal form being open", async () => {
    const fetcher = answerWith(201);
    enqueue(meal);

    render(<OfflineQueueSync />);

    await waitFor(() => expect(getQueue()).toHaveLength(0));
    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(toast.success).toHaveBeenCalledWith("sentTitle", expect.anything());
  });

  it("sends the photos saved offline", async () => {
    photos.queue = [{ id: "photo-1" } as MultipartQueueEntry];

    render(<OfflineQueueSync />);

    await waitFor(() => expect(flushMultipart).toHaveBeenCalled());
  });

  it("tells the user when the server refuses a saved meal", async () => {
    answerWith(422);
    enqueue(meal);

    render(<OfflineQueueSync />);

    await waitFor(() => expect(toast.error).toHaveBeenCalledWith("rejectedTitle", expect.anything()));
    expect(getQueue()).toHaveLength(0);
  });

  it.each([401, 429])("keeps every saved meal when the answer is %i", async (status) => {
    const fetcher = answerWith(status);
    enqueue(meal);
    enqueue(meal);

    render(<OfflineQueueSync />);

    await waitFor(() => expect(fetcher).toHaveBeenCalled());
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(getQueue().map((entry) => entry.attempts)).toEqual([0, 0]);
    expect(toast.error).not.toHaveBeenCalled();
  });
});
