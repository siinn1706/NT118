"""Password validation service with complexity requirements and blacklist checking."""
from __future__ import annotations

import re
from typing import Tuple, List, Set

# ─── Common Password Blacklist ────────────────────────────────────────────────
# Vietnamese + English common passwords (top ~500)
PASSWORD_BLACKLIST: Set[str] = {
    # Most common
    "password", "123456", "12345678", "123456789", "1234567", "1234567890",
    "qwerty", "abc123", "monkey", "master", "dragon", "111111", "baseball",
    "iloveyou", "trustno1", "sunshine", "princess", "welcome", "shadow",
    "superman", "michael", "football", "password1", "password123",
    # Vietnamese common
    "matkhau", "matkhau123", "vietnam", "saigon", "hanoi", "vietnam123",
    "saigon123", "hanoi123", "healthos", "health", "benhhan", "bacsi",
    # Year patterns
    "2020", "2021", "2022", "2023", "2024", "2025", "2026", "1234",
    # Simple patterns
    "letmein", "admin", "login", "passw0rd", "hello", "charlie", "donald",
    "admin123", "root", "test", "guest", "master123", "qwerty123",
    # Health-related (for health app)
    "medical", "doctor", "patient", "hospital", "health123", "medicine",
}

# ─── Password Requirements ────────────────────────────────────────────────────
class PasswordRequirements:
    MIN_LENGTH = 8
    MAX_LENGTH = 128
    REQUIRE_UPPERCASE = True
    REQUIRE_LOWERCASE = True
    REQUIRE_DIGIT = True
    REQUIRE_SPECIAL = True
    SPECIAL_CHARS = "!@#$%^&*()_+-=[]{}|;:,.<>?"


def validate_password_strength(password: str) -> Tuple[bool, List[str]]:
    """Validate password against complexity requirements.

    Args:
        password: The password to validate

    Returns:
        Tuple of (is_valid, list of error messages)
    """
    errors: List[str] = []

    # Length checks
    if len(password) < PasswordRequirements.MIN_LENGTH:
        errors.append(f"Password must be at least {PasswordRequirements.MIN_LENGTH} characters long.")
    elif len(password) > PasswordRequirements.MAX_LENGTH:
        errors.append(f"Password must not exceed {PasswordRequirements.MAX_LENGTH} characters.")

    # Character type checks
    if PasswordRequirements.REQUIRE_UPPERCASE and not re.search(r"[A-Z]", password):
        errors.append("Must contain at least 1 uppercase letter (A-Z).")

    if PasswordRequirements.REQUIRE_LOWERCASE and not re.search(r"[a-z]", password):
        errors.append("Must contain at least 1 lowercase letter (a-z).")

    if PasswordRequirements.REQUIRE_DIGIT and not re.search(r"\d", password):
        errors.append("Must contain at least 1 digit (0-9).")

    if PasswordRequirements.REQUIRE_SPECIAL and not re.search(r"[!@#$%^&*()_+\-=\[\]{}|;:,.<>?]", password):
        errors.append(f"Must contain at least 1 special character ({PasswordRequirements.SPECIAL_CHARS}).")

    return len(errors) == 0, errors


def is_password_blacklisted(password: str) -> bool:
    """Check if password is in the blacklist.

    Args:
        password: The password to check

    Returns:
        True if password is blacklisted
    """
    return password.lower() in PASSWORD_BLACKLIST


def validate_password(password: str) -> Tuple[bool, List[str]]:
    """Full password validation including blacklist.

    Args:
        password: The password to validate

    Returns:
        Tuple of (is_valid, list of error messages)
    """
    errors: List[str] = []

    # Check blacklist first
    if is_password_blacklisted(password):
        errors.append("This password is too common. Please choose a different one.")

    # Check complexity
    _, complexity_errors = validate_password_strength(password)
    errors.extend(complexity_errors)

    return len(errors) == 0, errors
