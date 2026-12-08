from __future__ import annotations

from types import SimpleNamespace

from sqlalchemy.pool import NullPool

import pytest

from app.adapters.database import (
    _build_async_engine_options,
    _build_sync_engine_options,
    _UnconfiguredEngine,
)


def test_debug_true_keeps_async_pooling_enabled_by_default():
    options = _build_async_engine_options(
        SimpleNamespace(debug=True, db_disable_pool=False),
    )

    assert options["echo"] is True
    assert options["pool_pre_ping"] is True
    assert options["pool_recycle"] == 300
    assert options["hide_parameters"] is True
    assert options["pool_size"] == 20
    assert options["max_overflow"] == 10
    assert "poolclass" not in options


def test_db_disable_pool_uses_null_pool_without_pool_size_options():
    options = _build_async_engine_options(
        SimpleNamespace(debug=False, db_disable_pool=True),
    )

    assert options["echo"] is False
    assert options["pool_pre_ping"] is True
    assert options["pool_recycle"] == 300
    assert options["hide_parameters"] is True
    assert options["poolclass"] is NullPool
    assert "pool_size" not in options
    assert "max_overflow" not in options


def test_sync_engine_options_hide_parameters():
    options = _build_sync_engine_options()

    assert options["pool_pre_ping"] is True
    assert options["pool_recycle"] == 300
    assert options["hide_parameters"] is True


async def test_unconfigured_engine_raises_on_use_and_disposes_quietly():
    engine = _UnconfiguredEngine()

    with pytest.raises(RuntimeError, match="DATABASE_URL is not set"):
        engine.connect()
    with pytest.raises(RuntimeError, match="DATABASE_URL is not set"):
        engine.sync_engine

    await engine.dispose()
