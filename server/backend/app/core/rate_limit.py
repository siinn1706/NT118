"""IP-based fixed-window rate limiting dependency for FastAPI endpoints."""
import ipaddress
import logging
from typing import NamedTuple, Optional

from fastapi import Depends, HTTPException, Request, status
from redis.asyncio import Redis

from app.adapters.redis_client import get_redis
from app.core.config import settings
from app.core.security import get_current_user
from app.models.core import User

logger = logging.getLogger(__name__)

IpAddr = ipaddress.IPv4Address | ipaddress.IPv6Address
IpNet = ipaddress.IPv4Network | ipaddress.IPv6Network


def _parse_ip(raw: str | None) -> IpAddr | None:
    """Parse an IP literal, unwrapping IPv4-mapped IPv6 addresses."""
    if not raw:
        return None
    cleaned = raw.strip()
    if not cleaned or any(ch.isspace() for ch in cleaned):
        return None
    try:
        addr = ipaddress.ip_address(cleaned)
    except ValueError:
        return None
    if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped is not None:
        return addr.ipv4_mapped
    return addr


def _trusted_networks() -> list[IpNet]:
    nets: list[IpNet] = []
    for entry in (settings.trusted_proxy_cidrs or "").split(","):
        cidr = entry.strip()
        if not cidr:
            continue
        try:
            net = ipaddress.ip_network(cidr, strict=False)
        except ValueError:
            logger.warning("Ignoring invalid TRUSTED_PROXY_CIDRS entry: %s", cidr)
            continue
        nets.append(net)
    return nets


def _is_trusted(addr: IpAddr, networks: list[IpNet]) -> bool:
    return any(addr.version == net.version and addr in net for net in networks)


def client_ip(request: Request) -> str | None:
    """Resolve the visitor IP, trusting forwarding headers only from trusted peers."""
    peer = request.client.host if request.client else None
    logger.debug("client_ip peer=%s", peer)
    if not peer:
        return None

    peer_addr = _parse_ip(peer)
    if peer_addr is None:
        # Non-IP peer hosts such as Starlette TestClient ("testclient") are untrusted.
        return peer

    networks = _trusted_networks()
    if not _is_trusted(peer_addr, networks):
        return str(peer_addr)

    cf_ip = _parse_ip(request.headers.get("cf-connecting-ip"))
    if cf_ip is not None:
        return str(cf_ip)

    xff_raw = request.headers.get("x-forwarded-for") or ""
    if xff_raw:
        parsed_xff = [
            addr for part in xff_raw.split(",") if (addr := _parse_ip(part)) is not None
        ]
        for addr in reversed(parsed_xff):
            if not _is_trusted(addr, networks):
                return str(addr)
        if parsed_xff:
            return str(parsed_xff[0])

    return str(peer_addr)

# Atomic INCR + EXPIRE on first count (and self-heal if a key lost its TTL).
_INCR_WITH_WINDOW_TTL_LUA = """
local c = redis.call('INCR', KEYS[1])
if c == 1 or redis.call('TTL', KEYS[1]) < 0 then
  redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
end
return c
"""

# Atomic quota check + increment with guaranteed TTL. A negative limit only
# counts (never rejects). Returns {allowed (0|1), current_or_next_count, ttl_seconds}.
_TAKE_QUOTA_WITH_TTL_LUA = """
local key = KEYS[1]
local limit = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local cost = tonumber(ARGV[3])
local current = tonumber(redis.call('GET', key) or '0')
local ttl = redis.call('TTL', key)
if current > 0 and ttl < 0 then
  redis.call('EXPIRE', key, window)
  ttl = window
end
if limit >= 0 and current + cost > limit then
  if ttl < 0 then
    ttl = window
  end
  return {0, current, ttl}
end
local next_val = redis.call('INCRBY', key, cost)
if next_val == cost or redis.call('TTL', key) < 0 then
  redis.call('EXPIRE', key, window)
  ttl = window
else
  ttl = redis.call('TTL', key)
end
return {1, next_val, ttl}
"""

# Atomic release: only decrement if the key exists, deleting when it reaches 0
# so a missing/expired key is never recreated without a TTL.
_RELEASE_QUOTA_IF_EXISTS_LUA = """
local key = KEYS[1]
local cost = tonumber(ARGV[1])
if redis.call('EXISTS', key) == 0 then
  return 0
end
local current = tonumber(redis.call('GET', key) or '0')
if current <= cost then
  redis.call('DEL', key)
  return 0
end
return redis.call('DECRBY', key, cost)
"""


class WindowQuota(NamedTuple):
    allowed: bool
    # Units used in the window after this call (unchanged when rejected).
    count: int
    retry_after_s: int


async def take_window_quota(
    redis: Redis,
    key: str,
    *,
    max_count: Optional[int],
    window_seconds: int,
    cost: int = 1,
) -> WindowQuota:
    """Atomically reserve `cost` units from a fixed-window quota key with TTL.

    ``max_count=None`` counts the units without ever rejecting them.
    """
    if max_count is not None and max_count < 0:
        raise ValueError("max_count must be non-negative")
    raw = await redis.eval(
        _TAKE_QUOTA_WITH_TTL_LUA,
        1,
        key,
        str(-1 if max_count is None else max_count),
        str(window_seconds),
        str(cost),
    )
    ttl = int(raw[2])
    return WindowQuota(
        allowed=int(raw[0]) == 1,
        count=int(raw[1]),
        retry_after_s=max(1, ttl if ttl > 0 else window_seconds),
    )


async def release_window_quota(
    redis: Redis,
    key: str,
    *,
    cost: int = 1,
) -> None:
    """Atomically return `cost` units to an existing quota key without creating it."""
    await redis.eval(
        _RELEASE_QUOTA_IF_EXISTS_LUA,
        1,
        key,
        str(cost),
    )


def ip_rate_limiter(max_requests: int, window_seconds: int, route_key: str):
    """Return a FastAPI dependency that enforces per-IP rate limits.

    Uses a Redis fixed-window counter keyed by route + client IP.
    Note: fixed-window — up to 2× the limit is possible across a window boundary.
    """

    async def _check_rate_limit(
        request: Request,
        redis: Redis = Depends(get_redis),
    ) -> None:
        resolved_ip = client_ip(request) or "unknown"
        key = f"rate:{route_key}:{resolved_ip}"
        try:
            count = int(
                await redis.eval(
                    _INCR_WITH_WINDOW_TTL_LUA,
                    1,
                    key,
                    str(window_seconds),
                )
            )
            if count > max_requests:
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail={
                        "code": "RATE_LIMIT_EXCEEDED",
                        "message": "Too many requests. Please try again later.",
                    },
                )
        except HTTPException:
            raise
        except Exception:
            # Fail-closed: deny the request when Redis is unavailable to prevent
            # an attacker from exploiting the outage to bypass rate limits.
            logger.error("Rate limit Redis check failed for %s — denying request (fail-closed)", key)
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail={
                    "code": "SERVICE_UNAVAILABLE",
                    "message": "Service temporarily unavailable. Please try again later.",
                },
            )

    return _check_rate_limit


def user_rate_limiter(max_requests: int, window_seconds: int, route_key: str):
    """Same fixed-window logic as `ip_rate_limiter`, but keyed by the
    authenticated user's id rather than the source IP. Used for routes
    where IP-based throttling would unfairly contend across users behind
    shared NAT (e.g. school wifi, mobile carriers) and where the request
    is unambiguously authenticated."""

    async def _check(
        current_user: User = Depends(get_current_user),
        redis: Redis = Depends(get_redis),
    ) -> None:
        key = f"rate:{route_key}:user:{current_user.id}"
        try:
            count = int(
                await redis.eval(
                    _INCR_WITH_WINDOW_TTL_LUA,
                    1,
                    key,
                    str(window_seconds),
                )
            )
            if count > max_requests:
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail={
                        "code": "RATE_LIMIT_EXCEEDED",
                        "message": "Too many requests. Please try again later.",
                    },
                )
        except HTTPException:
            raise
        except Exception:
            logger.error(
                "Rate limit Redis check failed for %s — denying request (fail-closed)", key
            )
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail={
                    "code": "SERVICE_UNAVAILABLE",
                    "message": "Service temporarily unavailable. Please try again later.",
                },
            )

    return _check


# Pre-built dependencies used in auth endpoints
rate_limit_login = ip_rate_limiter(
    max_requests=10, window_seconds=60, route_key="login"
)
rate_limit_otp_request = ip_rate_limiter(
    max_requests=5, window_seconds=60, route_key="otp_request"
)
# Availability checks (check-email, check-username) are tightened to 20/min to
# slow automated enumeration while remaining comfortable for normal signup flows.
rate_limit_availability = ip_rate_limiter(
    max_requests=20, window_seconds=60, route_key="availability"
)
# Stricter limit for MFA verify — 5 attempts per 5-minute window to resist TOTP brute-force
rate_limit_mfa = ip_rate_limiter(
    max_requests=5, window_seconds=300, route_key="mfa_verify"
)
# OTP verify — 10 attempts per minute per IP to limit brute-force against 6-digit codes
rate_limit_otp_verify = ip_rate_limiter(
    max_requests=10, window_seconds=60, route_key="otp_verify"
)
# Password reset — 5 attempts per minute per IP
rate_limit_password_reset = ip_rate_limiter(
    max_requests=5, window_seconds=60, route_key="password_reset"
)
# HIBP range proxy — 60 lookups per minute per IP. Each signup/password form
# only needs a handful; the cap stops the endpoint being used as a free,
# unauthenticated outbound proxy.
rate_limit_pwned_check = ip_rate_limiter(
    max_requests=60, window_seconds=60, route_key="pwned_check"
)

# Signed-in password change — 5 attempts per 10 minutes per user, so a stolen session cannot brute-force the
# current password.
rate_limit_password_change = user_rate_limiter(
    max_requests=5, window_seconds=600, route_key="password_change"
)

# Account deletion checks the password too, so it gets the same cap as a password change.
rate_limit_account_delete = user_rate_limiter(
    max_requests=5, window_seconds=600, route_key="account_delete"
)

# Write-path rate limits — user-keyed so shared NAT does not penalise multiple users
rate_limit_meal_create = user_rate_limiter(
    max_requests=30, window_seconds=60, route_key="meal_create"
)
rate_limit_conversation_create = user_rate_limiter(
    max_requests=20, window_seconds=60, route_key="conversation_create"
)
rate_limit_health_metric_create = user_rate_limiter(
    max_requests=60, window_seconds=60, route_key="health_metric_create"
)
# Friend requests — 20 per hour per user to curb request spam.
rate_limit_friend_request = user_rate_limiter(
    max_requests=20, window_seconds=3600, route_key="friend_request"
)
# User lookup — 30 per minute per user across both chat lookup routes.
rate_limit_user_lookup = user_rate_limiter(
    max_requests=30, window_seconds=60, route_key="user_lookup"
)
# Friend search — 30 per minute per user to slow username directory enumeration.
rate_limit_friend_search = user_rate_limiter(
    max_requests=30, window_seconds=60, route_key="friend_search"
)
