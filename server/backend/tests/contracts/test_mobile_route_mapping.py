"""Android Core call sites must only call operations declared in the Core contract.

The native Android client (``app/src/main/java``) talks to Core directly:

* Retrofit interfaces declare REST calls with ``@GET("v1/...")``-style
  annotations relative to ``BuildConfig.HEALTHOS_BASE_URL``.
* A few calls bypass Retrofit and build the URL by hand for OkHttp, e.g. the
  AI chat SSE stream ``"${BuildConfig.HEALTHOS_BASE_URL}v1/conversations/$id/messages/stream"``.

Both kinds are extracted here and every ``(method, path)`` pair must exist in
``server/contracts/openapi/core-api.yaml``. ``ClimateApi.kt`` is excluded on
purpose: it targets Open-Meteo, not Core. The realtime socket (``/ws``) is a
WebSocket upgrade and is not part of the OpenAPI document.

An annotation the extractor cannot parse (for example a constant instead of a
string literal) fails the test instead of being skipped silently.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path

import pytest
import yaml

from .repo_paths import CONTRACT_PATH, MONOREPO_ROOT, skip_module_unless_present

# Only meaningful inside the full monorepo checkout; a backend-only tree (the API
# container) has no Android project next to it. Inside the monorepo the Android
# sources and the contract are still asserted by test_android_sources_are_present.
skip_module_unless_present(
    MONOREPO_ROOT / "settings.gradle.kts" if MONOREPO_ROOT is not None else None,
    reason="Android project is not checked out next to the backend",
)
assert MONOREPO_ROOT is not None and CONTRACT_PATH is not None

_MONOREPO_ROOT: Path = MONOREPO_ROOT
_ANDROID_SRC = _MONOREPO_ROOT / "app" / "src" / "main" / "java"
_CONTRACT_PATH: Path = CONTRACT_PATH

# Retrofit interfaces that call third-party hosts rather than Core.
_NON_CORE_FILES = frozenset({"ClimateApi.kt"})

_HTTP_METHODS = ("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
_ANY_RETROFIT_ANNOTATION = re.compile(r"@(?:%s|HTTP)\b" % "|".join(_HTTP_METHODS))
_RETROFIT_ANNOTATION = re.compile(
    r'@(%s)\(\s*(?:value\s*=\s*)?"([^"]*)"\s*\)' % "|".join(_HTTP_METHODS)
)
# `@HTTP(method = "DELETE", path = "v1/...", hasBody = true)`: Retrofit's form for a DELETE with a body.
_RETROFIT_HTTP_ANNOTATION = re.compile(
    r'@HTTP\(\s*method\s*=\s*"(%s)"\s*,\s*path\s*=\s*"([^"]*)"[^)]*\)' % "|".join(_HTTP_METHODS)
)
# "${BuildConfig.HEALTHOS_BASE_URL}v1/..." string templates used with OkHttp.
_BASE_URL_TEMPLATE = re.compile(r'"\$\{BuildConfig\.HEALTHOS_BASE_URL\}([^"]+)"')
_OKHTTP_METHOD = re.compile(r"\.(post|put|patch|delete|head)\(")
_OKHTTP_LOOKAHEAD_LINES = 12
# Kotlin string interpolation: ``${expr}`` or ``$name``.
_KOTLIN_INTERPOLATION = re.compile(r"\$\{[^}]+\}|\$[A-Za-z_][A-Za-z0-9_]*")
_PATH_PARAM = re.compile(r"\{[^}]+\}")


@dataclass(frozen=True)
class CallSite:
    file: str
    line: int
    method: str
    path: str
    kind: str


def _line_of(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def _to_contract_path(raw: str) -> str:
    path = raw.split("?", 1)[0]
    return "/" + path.lstrip("/")


def _kotlin_sources() -> list[Path]:
    return sorted(p for p in _ANDROID_SRC.rglob("*.kt") if p.name not in _NON_CORE_FILES)


def _extract_call_sites() -> tuple[list[CallSite], list[str]]:
    sites: list[CallSite] = []
    unparsed: list[str] = []
    for source in _kotlin_sources():
        text = source.read_text(encoding="utf-8")
        rel = source.relative_to(_MONOREPO_ROOT).as_posix()

        parsed_offsets = set()
        for match in (*_RETROFIT_ANNOTATION.finditer(text), *_RETROFIT_HTTP_ANNOTATION.finditer(text)):
            parsed_offsets.add(match.start())
            sites.append(CallSite(
                file=rel,
                line=_line_of(text, match.start()),
                method=match.group(1).lower(),
                path=_to_contract_path(match.group(2)),
                kind="retrofit",
            ))
        for match in _ANY_RETROFIT_ANNOTATION.finditer(text):
            if match.start() not in parsed_offsets:
                unparsed.append(f"{rel}:{_line_of(text, match.start())} {match.group(0)}")

        lines = text.splitlines()
        for match in _BASE_URL_TEMPLATE.finditer(text):
            line = _line_of(text, match.start())
            window = "\n".join(lines[line - 1: line - 1 + _OKHTTP_LOOKAHEAD_LINES])
            method_match = _OKHTTP_METHOD.search(window)
            sites.append(CallSite(
                file=rel,
                line=line,
                method=method_match.group(1) if method_match else "get",
                path=_to_contract_path(_KOTLIN_INTERPOLATION.sub("{param}", match.group(1))),
                kind="okhttp",
            ))
    return sites, unparsed


def _load_contract_operations() -> set[tuple[str, str]]:
    with open(_CONTRACT_PATH, encoding="utf-8") as f:
        schema = yaml.safe_load(f) or {}
    operations: set[tuple[str, str]] = set()
    for path, item in (schema.get("paths") or {}).items():
        for method in item or {}:
            if method.upper() in _HTTP_METHODS:
                operations.add((method.lower(), _PATH_PARAM.sub("{param}", path)))
    return operations


def test_android_sources_are_present() -> None:
    assert _ANDROID_SRC.is_dir(), f"Android sources not found at {_ANDROID_SRC}"
    assert _CONTRACT_PATH.is_file(), f"Core contract not found at {_CONTRACT_PATH}"


def test_extractor_includes_the_chat_sse_stream() -> None:
    sites, _ = _extract_call_sites()
    assert any(
        s.kind == "okhttp" and s.method == "post"
        and s.path == "/v1/conversations/{param}/messages/stream"
        for s in sites
    ), "the OkHttp SSE call in ChatRepository.kt was not extracted"


def test_extractor_includes_delete_with_a_body() -> None:
    sites, _ = _extract_call_sites()
    assert any(s.kind == "retrofit" and s.method == "delete" and s.path == "/v1/users/me" for s in sites)


def test_extractor_excludes_non_core_hosts() -> None:
    sites, _ = _extract_call_sites()
    assert not any(Path(s.file).name in _NON_CORE_FILES for s in sites)


def test_mobile_route_mapping() -> None:
    """Every Android Core call site maps to a declared contract operation."""
    sites, unparsed = _extract_call_sites()
    assert len(sites) > 0, "no Android Core call sites were extracted"

    operations = _load_contract_operations()
    missing = [
        f"{s.file}:{s.line} [{s.kind}] {s.method.upper()} {s.path}"
        for s in sites
        if (s.method, _PATH_PARAM.sub("{param}", s.path)) not in operations
    ]

    messages: list[str] = []
    if unparsed:
        messages.append(
            f"{len(unparsed)} Retrofit annotation(s) the extractor cannot resolve:\n"
            + "\n".join(f"  {u}" for u in unparsed)
        )
    if missing:
        messages.append(
            f"{len(missing)} Android call site(s) use operations missing from core-api.yaml:\n"
            + "\n".join(f"  {m}" for m in missing)
        )
    if messages:
        pytest.fail("\n\n".join(messages))
