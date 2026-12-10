"""Unit tests for beat jobs whose behaviour changes once Celery beat actually runs.

The database is replaced with small fakes so the suite needs no Postgres.
"""
from __future__ import annotations

import contextlib
import datetime
import uuid
from types import SimpleNamespace

from app.tasks import account_purge
from app.tasks import reminders as reminder_tasks


class _Result:
    def __init__(self, rows):
        self._rows = rows

    def scalars(self):
        return self

    def all(self):
        return self._rows


class _FakeSyncDb:
    def __init__(self, results):
        self._results = list(results)
        self.added: list = []

    def execute(self, _statement):
        return _Result(self._results.pop(0))

    def add(self, obj):
        self.added.append(obj)

    def flush(self):
        pass


def test_materializer_does_not_recreate_a_past_slot_after_snooze(monkeypatch):
    now = datetime.datetime.now(datetime.timezone.utc)
    original_slot = now - datetime.timedelta(minutes=3)  # the dose that was snoozed to a later time
    tomorrow_slot = now + datetime.timedelta(days=1)
    reminder = SimpleNamespace(id=uuid.uuid4(), next_occurrence_at=None)
    db = _FakeSyncDb([[reminder], []])  # active reminders, then existing rows for the future slots

    @contextlib.contextmanager
    def _db_context():
        yield db

    monkeypatch.setattr(reminder_tasks, "get_sync_db_context", _db_context)
    monkeypatch.setattr(reminder_tasks, "compute_next_n", lambda _reminder: [original_slot, tomorrow_slot])

    result = reminder_tasks.materialize_reminders_horizon.run()

    assert [occurrence.scheduled_at for occurrence in db.added] == [tomorrow_slot]
    assert result["occurrences_inserted"] == 1
    assert reminder.next_occurrence_at == tomorrow_slot


def test_purge_writes_a_new_details_dict_and_clears_request_metadata():
    original_details = {"email": "owner@example.com", "username": "owner", "reason": "login_failed"}
    log = SimpleNamespace(details=original_details, ip_address="203.0.113.7", user_agent="okhttp/4.12")
    db = _FakeSyncDb([[log]])
    user = SimpleNamespace(id=uuid.uuid4(), email="Owner@Example.com")

    email_hash = account_purge._anonymize_audit_logs(db, user)

    # A new object is what makes SQLAlchemy emit the UPDATE for a plain JSONB column.
    assert log.details is not original_details
    assert log.details == {
        "email": "[redacted]",
        "username": "[redacted]",
        "reason": "login_failed",
        "email_hash": email_hash,
    }
    assert log.ip_address is None
    assert log.user_agent is None
    assert len(email_hash) == 64
