"""Health sync batch: per-chunk savepoints and changes-token safety."""
from __future__ import annotations

import datetime
import uuid

import pytest

from app.models.core import (
    ConnectedDevice,
    MetricTypeEnum,
    WearableProviderEnum,
    WearableSourceEnum,
)
from app.schemas.sync import HealthDeletionIn, HealthIngestBatch, HealthRecordIn
from app.services import health_sync


class _Savepoint:
    def __init__(self, db: "_FakeDb") -> None:
        self.db = db

    async def __aenter__(self):
        self.db.savepoints_opened += 1
        return self

    async def __aexit__(self, exc_type, exc, tb):
        if exc_type is not None:
            self.db.savepoints_rolled_back += 1
        return False


class _FakeDb:
    def __init__(self) -> None:
        self.savepoints_opened = 0
        self.savepoints_rolled_back = 0
        self.statements: list = []

    def begin_nested(self) -> _Savepoint:
        return _Savepoint(self)

    async def execute(self, stmt):
        self.statements.append(stmt)

        class _Result:
            rowcount = 1

        return _Result()


def _device(provider: WearableProviderEnum = WearableProviderEnum.HEALTH_CONNECT) -> ConnectedDevice:
    return ConnectedDevice(id=uuid.uuid4(), user_id=uuid.uuid4(), provider=provider)


def _record(external_id: str, metric_type: MetricTypeEnum, value: float, unit: str) -> HealthRecordIn:
    return HealthRecordIn(
        external_id=external_id,
        external_version=1,
        metric_type=metric_type,
        value=value,
        unit=unit,
        recorded_at=datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(hours=1),
        source=WearableSourceEnum.HEALTH_CONNECT,
    )


@pytest.fixture
def token_writes(monkeypatch):
    written: dict[str, str | None] = {}

    async def fake_token_success(_db, _device_id, record_type, token):
        written[record_type] = token

    monkeypatch.setattr(health_sync, "_upsert_sync_state_success", fake_token_success)
    return written


@pytest.mark.asyncio
async def test_failed_chunk_rolls_back_to_savepoint_and_keeps_its_token(monkeypatch, token_writes):
    monkeypatch.setattr(health_sync, "_UPSERT_CHUNK", 1)

    async def fake_upsert_chunk(_db, chunk):
        if chunk[0].metric_type == "heart_rate":
            raise RuntimeError("simulated constraint failure")
        return 1, 0

    monkeypatch.setattr(health_sync, "_upsert_chunk", fake_upsert_chunk)
    db = _FakeDb()
    device = _device()
    batch = HealthIngestBatch(
        records=[
            _record("steps-1", MetricTypeEnum.STEPS, 1200, "steps"),
            _record("hr-1", MetricTypeEnum.HEART_RATE, 72, "bpm"),
        ],
        next_changes_tokens={"Steps": "steps-token-2", "HeartRate": "hr-token-2"},
    )

    result = await health_sync.upsert_batch(db, device.user_id, device, batch)

    assert db.savepoints_opened == 2
    assert db.savepoints_rolled_back == 1
    assert result.inserted == 1
    assert [e.reason for e in result.errors] == ["UPSERT_FAILED"]
    assert device.last_sync_status == "partial"
    assert token_writes == {"Steps": "steps-token-2"}


@pytest.mark.asyncio
async def test_every_record_type_in_a_failed_chunk_keeps_its_token(monkeypatch, token_writes):
    async def failing_chunk(_db, _chunk):
        raise RuntimeError("chunk failed")

    monkeypatch.setattr(health_sync, "_upsert_chunk", failing_chunk)
    device = _device()
    batch = HealthIngestBatch(
        records=[
            _record("bp-1", MetricTypeEnum.BLOOD_PRESSURE_SYSTOLIC, 120, "mmHg"),
            _record("w-1", MetricTypeEnum.WEIGHT_KG, 60, "kg"),
        ],
        next_changes_tokens={"BloodPressure": "bp", "Weight": "w", "Steps": "s"},
    )

    await health_sync.upsert_batch(_FakeDb(), device.user_id, device, batch)

    assert token_writes == {"Steps": "s"}


@pytest.mark.asyncio
async def test_unmapped_metric_type_failure_freezes_all_tokens(monkeypatch, token_writes):
    async def failing_chunk(_db, _chunk):
        raise RuntimeError("chunk failed")

    monkeypatch.setattr(health_sync, "_upsert_chunk", failing_chunk)
    device = _device()
    batch = HealthIngestBatch(
        records=[_record("spo2-1", MetricTypeEnum.SPO2, 97, "%")],
        next_changes_tokens={"Steps": "s", "HeartRate": "h"},
    )

    await health_sync.upsert_batch(_FakeDb(), device.user_id, device, batch)

    assert token_writes == {}


@pytest.mark.asyncio
async def test_deletion_failure_freezes_all_tokens(monkeypatch, token_writes):
    async def ok_chunk(_db, chunk):
        return len(chunk), 0

    async def failing_deletions(*_args, **_kwargs):
        raise RuntimeError("delete failed")

    monkeypatch.setattr(health_sync, "_upsert_chunk", ok_chunk)
    monkeypatch.setattr(health_sync, "_apply_deletions", failing_deletions)
    db = _FakeDb()
    device = _device()
    batch = HealthIngestBatch(
        records=[_record("steps-1", MetricTypeEnum.STEPS, 1200, "steps")],
        deletions=[HealthDeletionIn(external_id="gone-1")],
        next_changes_tokens={"Steps": "s"},
    )

    result = await health_sync.upsert_batch(db, device.user_id, device, batch)

    assert db.savepoints_rolled_back == 1
    assert token_writes == {}
    assert any(e.reason == "DELETE_FAILED" for e in result.errors)


@pytest.mark.asyncio
async def test_successful_batch_advances_every_token(monkeypatch, token_writes):
    async def ok_chunk(_db, chunk):
        return len(chunk), 0

    monkeypatch.setattr(health_sync, "_upsert_chunk", ok_chunk)
    device = _device()
    batch = HealthIngestBatch(
        records=[_record("steps-1", MetricTypeEnum.STEPS, 1200, "steps")],
        next_changes_tokens={"Steps": "s", "HeartRate": "h"},
    )

    result = await health_sync.upsert_batch(_FakeDb(), device.user_id, device, batch)

    assert result.errors == []
    assert token_writes == {"Steps": "s", "HeartRate": "h"}


@pytest.mark.asyncio
async def test_deletions_target_the_devices_own_source():
    db = _FakeDb()
    await health_sync._apply_deletions(
        db, uuid.uuid4(), ["ext-1"], WearableSourceEnum.GOOGLE_HEALTH
    )
    compiled = db.statements[0].compile()
    assert WearableSourceEnum.GOOGLE_HEALTH in compiled.params.values()
    assert WearableSourceEnum.HEALTH_CONNECT not in compiled.params.values()


def test_metric_mapping_only_targets_declared_hc_record_types():
    from app.schemas.devices import _HC_RECORD_TYPES

    assert set(health_sync.METRIC_TYPE_TO_HC_RECORD_TYPE.values()) <= _HC_RECORD_TYPES
    metric_values = {m.value for m in MetricTypeEnum}
    assert set(health_sync.METRIC_TYPE_TO_HC_RECORD_TYPE) <= metric_values
