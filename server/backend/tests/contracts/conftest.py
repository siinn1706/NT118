"""Shared fixtures for contract tests."""
from __future__ import annotations

import os
import sys

import pytest
import yaml

from .repo_paths import BACKEND_ROOT, CONTRACT_PATH, missing_paths

_BACKEND_ROOT = BACKEND_ROOT


@pytest.fixture(scope="session")
def committed_contract() -> dict:
    """Load the committed OpenAPI contract (skips when only the backend is present)."""
    missing = missing_paths(CONTRACT_PATH)
    if missing or CONTRACT_PATH is None:
        pytest.skip(f"Core contract is not checked out next to the backend; missing: {', '.join(missing)}")
    with open(CONTRACT_PATH, encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


@pytest.fixture(scope="session")
def live_schema() -> dict:
    """Generate live OpenAPI schema by calling app.openapi() directly (no DB)."""
    if str(_BACKEND_ROOT) not in sys.path:
        sys.path.insert(0, str(_BACKEND_ROOT))

    # Guard against accidental lifespan / DB connection.
    os.environ.setdefault("OPENAPI_DUMP_NO_DB", "1")

    from scripts.dump_openapi import build_schema  # noqa: WPS433
    return build_schema()
