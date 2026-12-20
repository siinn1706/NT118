"""Repo-level paths read by the contract tests.

The contract tests read files that live outside ``server/backend``: the
committed OpenAPI contract, the Next.js BFF routes and the Android sources.
When only the backend directory is present (for example inside the API
container, where it is mounted at ``/app``) those ancestors are missing or too
shallow, so modules that need them skip instead of failing at import time.
"""
from __future__ import annotations

from pathlib import Path

import pytest

_PARENTS = Path(__file__).resolve().parents

# tests/contracts -> tests -> backend -> server -> monorepo root
BACKEND_ROOT: Path = _PARENTS[2]
SERVER_ROOT: Path | None = _PARENTS[3] if len(_PARENTS) > 3 else None
MONOREPO_ROOT: Path | None = _PARENTS[4] if len(_PARENTS) > 4 else None

CONTRACT_PATH: Path | None = (
    SERVER_ROOT / "contracts" / "openapi" / "core-api.yaml" if SERVER_ROOT is not None else None
)


def missing_paths(*paths: Path | None) -> list[str]:
    """Return a printable entry for every path that is unknown or does not exist."""
    return [str(path) if path is not None else "<outside repository>" for path in paths if path is None or not path.exists()]


def skip_module_unless_present(*paths: Path | None, reason: str) -> None:
    """Skip the calling test module when any required repo-level path is absent."""
    missing = missing_paths(*paths)
    if missing:
        pytest.skip(f"{reason}; missing: {', '.join(missing)}", allow_module_level=True)
