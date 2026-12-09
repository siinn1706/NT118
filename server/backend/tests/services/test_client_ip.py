from __future__ import annotations

from types import SimpleNamespace

from app.core import rate_limit
from app.core.config import settings


def _make_request(peer: str | None, headers: dict[str, str] | None = None):
    client = SimpleNamespace(host=peer) if peer is not None else None
    normalized = {k.lower(): v for k, v in (headers or {}).items()}
    return SimpleNamespace(client=client, headers=normalized)


def test_untrusted_peer_ignores_spoofed_headers():
    req = _make_request(
        "203.0.113.50",
        {
            "CF-Connecting-IP": "198.51.100.1",
            "X-Forwarded-For": "198.51.100.2, 198.51.100.3",
        },
    )
    assert rate_limit.client_ip(req) == "203.0.113.50"


def test_trusted_peer_prefers_cf_connecting_ip():
    req = _make_request(
        "172.18.0.5",
        {
            "CF-Connecting-IP": "198.51.100.77",
            "X-Forwarded-For": "203.0.113.9, 172.18.0.5",
        },
    )
    assert rate_limit.client_ip(req) == "198.51.100.77"


def test_trusted_peer_uses_rightmost_untrusted_xff_entry():
    req = _make_request(
        "127.0.0.1",
        {
            "X-Forwarded-For": "192.0.2.10, 203.0.113.44, 172.17.0.2, 127.0.0.1",
        },
    )
    assert rate_limit.client_ip(req) == "203.0.113.44"


def test_trusted_peer_ignores_invalid_header_values():
    req = _make_request(
        "192.168.65.2",
        {
            "CF-Connecting-IP": "not-an-ip",
            "X-Forwarded-For": "bogus, 198.51.100.9",
        },
    )
    assert rate_limit.client_ip(req) == "198.51.100.9"


def test_trusted_cidrs_respects_config(monkeypatch):
    monkeypatch.setattr(settings, "trusted_proxy_cidrs", "10.0.0.0/8")
    trusted_req = _make_request("10.2.3.4", {"CF-Connecting-IP": "203.0.113.8"})
    untrusted_req = _make_request("172.18.0.2", {"CF-Connecting-IP": "203.0.113.8"})

    assert rate_limit.client_ip(trusted_req) == "203.0.113.8"
    assert rate_limit.client_ip(untrusted_req) == "172.18.0.2"


def test_missing_client_returns_none():
    assert rate_limit.client_ip(_make_request(None)) is None
