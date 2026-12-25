/**
 * True when Core will not take another code for this challenge: the challenge is
 * gone or locked (`MFA_*`), or the account is locked, banned or being deleted.
 */
export function endsMfaStep(errorCode: string): boolean {
  return errorCode.startsWith("MFA_") || errorCode.startsWith("ACCOUNT_");
}
