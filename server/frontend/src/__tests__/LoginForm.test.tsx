import React from "react";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LoginForm } from "@/components/shared/auth/LoginForm";

const pushMock = vi.fn();
let query = "";

vi.mock("next/navigation", async (importOriginal) => ({
  ...(await importOriginal<typeof import("next/navigation")>()),
  useSearchParams: () => new URLSearchParams(query),
}));

vi.mock("@/navigation", () => ({
  Link: ({ href, children, ...props }: { href: string; children: React.ReactNode }) => (
    <a href={href} {...props}>
      {children}
    </a>
  ),
  useRouter: () => ({ push: pushMock }),
}));

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  });
}

describe("LoginForm MFA step", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    query = "";
    pushMock.mockReset();
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  function submitCode(code: string) {
    fireEvent.change(screen.getByLabelText(/Authentication Code/i), { target: { value: code } });
    fireEvent.click(screen.getByRole("button", { name: /Verify and Sign In/i }));
  }

  it("asks for the code after a password sign-in and then opens the dashboard", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ data: { mfa_required: true } }))
      .mockResolvedValueOnce(jsonResponse({ data: { onboarding_status: "completed", roles: [], permissions: [] } }));
    const { container } = render(<LoginForm />);

    fireEvent.change(container.querySelector("#login-identifier")!, { target: { value: "user@example.com" } });
    fireEvent.change(container.querySelector("#login-password")!, { target: { value: "secret" } });
    fireEvent.submit(container.querySelector("form")!);

    await screen.findByLabelText(/Authentication Code/i);
    expect(pushMock).not.toHaveBeenCalled();
    submitCode(" 123456 ");

    await waitFor(() => expect(pushMock).toHaveBeenCalledWith("/dashboard"));
    expect(fetchMock).toHaveBeenLastCalledWith(
      "/api/v1/auth/login/mfa",
      expect.objectContaining({ body: JSON.stringify({ code: "123456" }) }),
    );
  });

  it("starts at the code step after an OAuth callback and keeps the requested page", async () => {
    query = "mfa=required&from=/dashboard/settings";
    fetchMock.mockResolvedValueOnce(jsonResponse({ data: { onboarding_status: "completed" } }));
    render(<LoginForm />);

    submitCode("123456");

    await waitFor(() => expect(pushMock).toHaveBeenCalledWith("/dashboard/settings"));
  });

  it("stays on the code step after a wrong code and returns to sign-in when the challenge is gone", async () => {
    query = "mfa=required";
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ error: { code: "INVALID_TOTP_CODE", message: "Invalid." } }, 401))
      .mockResolvedValueOnce(jsonResponse({ error: { code: "MFA_CHALLENGE_INVALID", message: "Gone." } }, 401));
    render(<LoginForm />);

    submitCode("000000");
    expect(await screen.findByText(/Invalid authentication code/i)).toBeInTheDocument();
    submitCode("111111");

    expect(await screen.findByText(/verification session expired/i)).toBeInTheDocument();
    expect(screen.queryByLabelText(/Authentication Code/i)).not.toBeInTheDocument();
    expect(pushMock).not.toHaveBeenCalled();
  });

  it.each([
    ["MFA_CHALLENGE_LOCKED", /temporarily locked/i],
    ["ACCOUNT_PENDING_DELETION", /scheduled for deletion/i],
    ["ACCOUNT_BANNED", /has been banned/i],
  ])("closes the code step on %s and says why", async (code, text) => {
    query = "mfa=required";
    fetchMock.mockResolvedValueOnce(jsonResponse({ error: { code, message: "raw upstream text" } }, 403));
    render(<LoginForm />);

    submitCode("123456");

    expect(await screen.findByText(text)).toBeInTheDocument();
    expect(screen.queryByLabelText(/Authentication Code/i)).not.toBeInTheDocument();
  });

  it("never shows the raw upstream message", async () => {
    query = "mfa=required";
    fetchMock.mockResolvedValueOnce(
      jsonResponse({ error: { code: "RATE_LIMIT_EXCEEDED", message: "raw upstream text" } }, 429),
    );
    render(<LoginForm />);

    submitCode("123456");

    expect(await screen.findByText(/Too many attempts/i)).toBeInTheDocument();
    expect(screen.queryByText(/raw upstream text/i)).not.toBeInTheDocument();
  });
});
