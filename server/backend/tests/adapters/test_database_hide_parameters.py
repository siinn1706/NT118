"""Database errors must not quote bound parameters (emails, health values) into the logs."""
from __future__ import annotations

from types import SimpleNamespace

from sqlalchemy import create_engine

from app.adapters.database import _build_async_engine_options, _build_sync_engine_options


def test_async_engine_hides_bound_parameters():
    for disable_pool in (False, True):
        options = _build_async_engine_options(SimpleNamespace(debug=False, db_disable_pool=disable_pool))
        assert options["hide_parameters"] is True


def test_sync_engine_hides_bound_parameters():
    assert _build_sync_engine_options()["hide_parameters"] is True


def test_hidden_parameters_stay_out_of_statement_errors():
    engine = create_engine("sqlite://", hide_parameters=_build_sync_engine_options()["hide_parameters"])
    secret = "patient@example.com"
    with engine.connect() as conn:
        try:
            conn.exec_driver_sql("SELECT * FROM missing_table WHERE email = ?", (secret,))
        except Exception as exc:  # noqa: BLE001 - the message is what is checked
            message = str(exc)
        else:
            raise AssertionError("expected a statement error")
    assert secret not in message
    assert "hidden due to hide_parameters" in message
