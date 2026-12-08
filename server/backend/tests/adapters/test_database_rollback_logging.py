"""Rolled-back transactions must not write rejected request bodies (passwords, health data) to the logs."""

import logging

from types import SimpleNamespace

import pytest
from fastapi import HTTPException
from fastapi.exceptions import RequestValidationError
from pydantic import BaseModel, ValidationError
from sqlalchemy import create_engine, text
from sqlalchemy.exc import IntegrityError

from app.adapters import database
from app.exceptions import ApiException

SECRET = "hunter2-do-not-log"


class _Login(BaseModel):
    identifier: str
    password: int


def _pydantic_error() -> ValidationError:
    try:
        _Login.model_validate({"identifier": "someone", "password": SECRET})
    except ValidationError as exc:
        return exc
    raise AssertionError("expected a validation error")


def _api_error_from_validation() -> ApiException:
    try:
        try:
            _Login.model_validate({"identifier": "someone", "password": SECRET})
        except ValidationError as exc:
            raise ApiException(400, "VALIDATION_ERROR", "Invalid JSON body.") from exc
    except ApiException as api_exc:
        return api_exc
    raise AssertionError("expected an api error")


@pytest.mark.parametrize(
    "exc",
    [
        RequestValidationError([{"type": "missing", "loc": ("body", "identifier"), "input": {"password": SECRET}}]),
        _api_error_from_validation(),
    ],
)
def test_client_errors_are_logged_without_request_data(caplog, exc):
    with caplog.at_level(logging.DEBUG, logger=database.logger.name):
        try:
            raise exc
        except Exception as raised:
            database._log_rollback(raised)

    assert SECRET not in caplog.text
    assert all(record.exc_info is None for record in caplog.records)
    assert type(exc).__name__ in caplog.text


@pytest.mark.parametrize(
    "exc_factory",
    [
        _pydantic_error,
        lambda: HTTPException(status_code=500, detail="boom"),
        lambda: ApiException(500, "INTERNAL_ERROR", "boom"),
    ],
)
def test_server_and_bare_validation_errors_keep_traceback(caplog, exc_factory):
    exc = exc_factory()
    assert database._is_client_error(exc) is False

    with caplog.at_level(logging.DEBUG, logger=database.logger.name):
        try:
            raise exc
        except Exception as raised:
            database._log_rollback(raised)

    assert any(record.exc_info is not None for record in caplog.records)


def test_engine_options_hide_bound_sql_parameters():
    async_opts = database._build_async_engine_options(
        SimpleNamespace(debug=True, db_disable_pool=False),
    )
    sync_opts = database._build_sync_engine_options()

    assert async_opts["hide_parameters"] is True
    assert sync_opts["hide_parameters"] is True

    test_engine = create_engine("sqlite:///:memory:", hide_parameters=True)
    try:
        with test_engine.connect() as conn:
            conn.execute(text("CREATE TABLE t (id INTEGER PRIMARY KEY, secret TEXT NOT NULL)"))
            conn.execute(
                text("INSERT INTO t (id, secret) VALUES (:id, :secret)"),
                {"id": 1, "secret": "initial"},
            )
            with pytest.raises(IntegrityError) as exc_info:
                conn.execute(
                    text("INSERT INTO t (id, secret) VALUES (:id, :secret)"),
                    {"id": 1, "secret": SECRET},
                )
        assert SECRET not in str(exc_info.value)
        assert "SQL parameters hidden" in str(exc_info.value)
    finally:
        test_engine.dispose()


def test_server_errors_keep_the_traceback(caplog):
    with caplog.at_level(logging.DEBUG, logger=database.logger.name):
        try:
            raise RuntimeError("database exploded")
        except RuntimeError as raised:
            database._log_rollback(raised)

    assert "database exploded" in caplog.text
    assert any(record.exc_info is not None for record in caplog.records)


def test_bare_pydantic_validation_error_is_a_server_error_with_traceback(caplog):
    # Request bodies are validated by FastAPI (RequestValidationError); a bare
    # ValidationError comes from server code and surfaces as a 500.
    with caplog.at_level(logging.DEBUG, logger=database.logger.name):
        try:
            raise _pydantic_error()
        except ValidationError as raised:
            database._log_rollback(raised)

    assert any(record.levelno == logging.ERROR for record in caplog.records)
    assert any(record.exc_info is not None for record in caplog.records)


def test_http_5xx_is_a_server_error():
    assert database._is_client_error(ApiException(503, "UNAVAILABLE", "down")) is False
    assert database._is_client_error(ApiException(404, "NOT_FOUND", "missing")) is True
