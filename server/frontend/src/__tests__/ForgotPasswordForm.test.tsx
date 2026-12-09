import React from "react";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ForgotPasswordForm } from "@/components/shared/auth/ForgotPasswordForm";

const pushMock = vi.fn();
const notifySuccessMock = vi.fn();
const handleApiErrorMock = vi.fn(() => ({}));

vi.mock("@/navigation", () => ({
  Link: ({ href, children, ...props }: { href: string; children: React.ReactNode }) => (
    <a href={href} {...props}>
      {children}
    </a>
  ),
  useRouter: () => ({ push: pushMock }),
}));

vi.mock("@/hooks/use-notification", () => ({
  useNotification: () => ({
    success: notifySuccessMock,
    handleApiError: handleApiErrorMock,
  }),
}));

vi.mock("@/lib/analytics", () => ({
  track: vi.fn(),
}));

vi.mock("@/components/shared/auth/primitives/OtpField", () => ({
  OtpField: ({
    id,
    value,
    onChange,
  }: {
    id?: string;
    value: string;
    onChange: (val: string) => void;
  }) => (
    <input
      data-testid={id ?? "otp"}
      value={value}
      onChange={(e) => onChange(e.target.value)}
    />
  ),
}));

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json" },
  });
}

describe("ForgotPasswordForm", () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    pushMock.mockReset();
    notifySuccessMock.mockReset();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  async function advanceToResetStep(ticket = "reset-ticket-abcdef-123456") {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ data: { sent: true } }, 200))
      .mockResolvedValueOnce(
        jsonResponse(
          { data: { email: "user@example.com", next_step: "reset_password", reset_token: ticket } },
          200,
        ),
      );

    render(<ForgotPasswordForm />);
    fireEvent.change(screen.getByLabelText(/Email/i), { target: { value: "user@example.com" } });
    fireEvent.click(screen.getByRole("button", { name: /Send Code/i }));

    const otpInput = await screen.findByTestId("reset-otp");
    fireEvent.change(otpInput, { target: { value: "123456" } });
    fireEvent.click(screen.getByRole("button", { name: /^Verify$/i }));

    await screen.findByLabelText(/^New Password/i);
  }

  it("includes reset_token in reset-password request and completes MFA step when required", async () => {
    await advanceToResetStep("reset-ticket-with-mfa");

    fetchMock
      .mockResolvedValueOnce(
        jsonResponse(
          { data: { mfa_required: true, challenge_id: "chal-999", expires_in_seconds: 300 } },
          200,
        ),
      )
      .mockResolvedValueOnce(
        jsonResponse({ data: { user_id: "u1", email: "user@example.com" } }, 200),
      );

    fireEvent.change(screen.getByLabelText(/^New Password/i), {
      target: { value: "StrongPassword!1" },
    });
    fireEvent.change(screen.getByLabelText(/Confirm New Password/i), {
      target: { value: "StrongPassword!1" },
    });
    fireEvent.click(screen.getByRole("button", { name: /Reset Password/i }));

    await waitFor(() => {
      expect(fetchMock).toHaveBeenCalledWith(
        "/api/v1/auth/reset-password",
        expect.objectContaining({
          method: "POST",
          body: JSON.stringify({
            email: "user@example.com",
            new_password: "StrongPassword!1",
            reset_token: "reset-ticket-with-mfa",
          }),
        }),
      );
    });

    const mfaInput = await screen.findByLabelText(/Authentication Code/i);
    fireEvent.change(mfaInput, { target: { value: "654321" } });
    fireEvent.click(screen.getByRole("button", { name: /Verify and Reset Password/i }));

    await waitFor(() => {
      expect(fetchMock).toHaveBeenCalledWith(
        "/api/v1/auth/login/mfa",
        expect.objectContaining({
          method: "POST",
          body: JSON.stringify({
            challenge_id: "chal-999",
            code: "654321",
          }),
        }),
      );
    });
    expect(notifySuccessMock).toHaveBeenCalled();
  });

  it("restarts to OTP step with invalid/expired message on 400 RESET_TOKEN_INVALID", async () => {
    await advanceToResetStep("expired-ticket");

    fetchMock.mockResolvedValueOnce(
      jsonResponse(
        { error: { code: "RESET_TOKEN_INVALID", message: "Reset token invalid or expired." } },
        400,
      ),
    );

    fireEvent.change(screen.getByLabelText(/^New Password/i), {
      target: { value: "StrongPassword!1" },
    });
    fireEvent.change(screen.getByLabelText(/Confirm New Password/i), {
      target: { value: "StrongPassword!1" },
    });
    fireEvent.click(screen.getByRole("button", { name: /Reset Password/i }));

    await screen.findByTestId("reset-otp");
    expect(screen.getByText(/Invalid or expired OTP code/i)).toBeInTheDocument();
  });
});
