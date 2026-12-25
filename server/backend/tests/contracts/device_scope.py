"""Error-code and pending-route constants shared across contract tests."""

# Standard error codes added to contract for documentation completeness.
# FastAPI auto-gen omits these; their presence only in contract is intentional.
CANONICAL_ERROR_CODES: frozenset[str] = frozenset(
    {"400", "401", "403", "404", "409", "422", "429", "500", "503"}
)

# BFF routes that proxy to Core paths not yet implemented in the backend.
# These are documented stubs — BFF calls them but Core returns 404 until shipped.
# Tracked here so they produce a visible warning rather than a test error.
# Remove an entry once the Core endpoint is implemented and appears in the contract.
PENDING_STUB_BFF_PATHS: frozenset[str] = frozenset(
    {
        "/v1/admin/users/{param}/audit",
        "/v1/admin/users/{param}/subscription/history",
    }
)


def is_pending_stub_path(path: str) -> bool:
    return path in PENDING_STUB_BFF_PATHS
