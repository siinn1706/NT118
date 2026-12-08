"""SQLAlchemy async engine and session factory."""
import logging
from contextlib import asynccontextmanager, contextmanager

from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.orm import sessionmaker
from sqlalchemy import create_engine
from sqlalchemy.pool import NullPool
from starlette.exceptions import HTTPException
from fastapi.exceptions import RequestValidationError

from app.core.config import settings
import app.models  # noqa: F401 — ensure all mappers register
from app.models import Base

logger = logging.getLogger(__name__)


def _is_client_error(exc: BaseException) -> bool:
    # A bare pydantic ValidationError is raised by server code (it becomes a 500),
    # so it keeps its traceback; only request validation and 4xx responses are client errors.
    if isinstance(exc, RequestValidationError):
        return True
    return isinstance(exc, HTTPException) and exc.status_code < 500


def _log_rollback(exc: BaseException) -> None:
    """Logs a rolled-back transaction without the exception text of client errors.

    Validation errors carry the rejected request body (passwords, health data) in their message and traceback,
    so for 4xx outcomes only the exception type is logged.
    """
    if _is_client_error(exc):
        logger.info("Transaction rolled back after client error %s", type(exc).__name__)
    else:
        logger.exception("Transaction rolled back")


# Statement errors and echo logs would otherwise quote bound parameters
# (emails, health values) into the logs; the SQL text alone is enough to debug.
_HIDE_PARAMETERS = True


def _build_async_engine_options(app_settings):
    options = {
        "echo": app_settings.debug,
        "hide_parameters": _HIDE_PARAMETERS,
        "pool_pre_ping": True,
        "pool_recycle": 300,
    }
    if app_settings.db_disable_pool:
        options["poolclass"] = NullPool
    else:
        options.update({"pool_size": 20, "max_overflow": 10})
    return options


def _build_sync_engine_options():
    """Options for the sync engine used by Celery tasks."""
    return {
        "pool_size": 20,
        "max_overflow": 10,
        "pool_pre_ping": True,
        "pool_recycle": 300,
        "hide_parameters": _HIDE_PARAMETERS,
    }


class _UnconfiguredEngine:
    """Stand-in engine used when DATABASE_URL is empty.

    Settings allow an empty DATABASE_URL outside production, so importing this
    module must not fail; tests and tooling that never touch the database (unit
    tests, OpenAPI dumps) can then import the app. Any real use of the engine
    raises a clear error instead of SQLAlchemy's URL parse error at import.
    """

    def __getattr__(self, name: str):
        raise RuntimeError("DATABASE_URL is not set; the database is unavailable")

    async def dispose(self) -> None:
        return None


_async_engine_options = _build_async_engine_options(settings)

if settings.database_url:
    engine = create_async_engine(settings.database_url, **_async_engine_options)

    # Sync engine for Celery tasks
    sync_engine = create_engine(
        settings.database_url.replace("+asyncpg", ""),
        **_build_sync_engine_options(),
    )
else:
    engine = _UnconfiguredEngine()
    sync_engine = _UnconfiguredEngine()

AsyncSessionLocal = async_sessionmaker(engine, expire_on_commit=False)
SyncSessionLocal = sessionmaker(bind=sync_engine)


@asynccontextmanager
async def get_db_context():
    """Async context manager for FastAPI.

    Callers MUST `await session.commit()` after mutations. Read-only callers
    leave the transaction to implicit-rollback at session close (no-op).
    Exceptions roll back automatically.
    """
    async with AsyncSessionLocal() as session:
        try:
            yield session
        except Exception as exc:
            _log_rollback(exc)
            await session.rollback()
            raise


@contextmanager
def get_sync_db_context():
    """Sync context manager for Celery tasks.

    # NOTE: sync session keeps auto-commit-on-success for Celery — caller owns
    # full-task transactions; see plans/260522-1717-db-session-tx-safety-alembic/
    # Intentionally asymmetric with get_db / get_db_context (async FastAPI sessions).
    """
    session = SyncSessionLocal()
    try:
        yield session
        session.commit()
    except Exception as exc:
        _log_rollback(exc)
        session.rollback()
        raise
    finally:
        session.close()


async def get_db() -> AsyncSession:
    """FastAPI dependency — yields an async DB session.

    Callers MUST `await db.commit()` after mutations. Read-only handlers
    leave the transaction to implicit-rollback at session close (no-op).
    Exceptions roll back automatically.
    """
    async with AsyncSessionLocal() as session:
        try:
            yield session
        except Exception as exc:
            _log_rollback(exc)
            await session.rollback()
            raise
