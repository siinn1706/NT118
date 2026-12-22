"""Contract checks for `/v1/meals` detail/update/ingredients endpoints."""
from __future__ import annotations

import datetime
import uuid
from types import SimpleNamespace
from unittest.mock import MagicMock

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from pydantic import ValidationError
from sqlalchemy import delete, func, select

from app.adapters.database import AsyncSessionLocal, engine
from app.adapters.redis_client import get_redis
from app.api.v1.endpoints import meals as meals_endpoint
from app.core.security import get_current_user
from app.main import app
from app.models.core import Meal, MealStatusEnum, User
from app.schemas.meals import MealCreateBody, MealUpdateBody
from app.services import meals as meal_service
from app.tasks.meal_analysis import (
    _ai_worker_error_payload,
    _build_ai_worker_payload,
    _meal_analysis_timeout_seconds,
    _validate_nutrition,
)


class _MemoryRedis:
    def __init__(self) -> None:
        self.values: dict[str, str] = {}

    async def get(self, key: str):
        return self.values.get(key)

    async def set(self, key: str, value: str, *, nx: bool = False, ex: int | None = None):
        _ = ex
        if nx and key in self.values:
            return None
        self.values[key] = value
        return True

    async def delete(self, key: str):
        existed = key in self.values
        self.values.pop(key, None)
        return int(existed)

    async def eval(self, _script: str, _numkeys: int, key: str, _window_seconds: str):
        count = int(self.values.get(key, "0")) + 1
        self.values[key] = str(count)
        return count


@pytest_asyncio.fixture
async def anonymous_client():
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


@pytest_asyncio.fixture
async def meal_api_state():
    user_id = uuid.uuid4()
    async with AsyncSessionLocal() as db:
        db.add(
            User(
                id=user_id,
                email=f"meals-{user_id.hex[:8]}@local",
                username=f"meals_{user_id.hex[:8]}",
                display_name="Meals Test User",
                hashed_password="x",
            )
        )
        await db.commit()

    fake_user = SimpleNamespace(id=user_id, email="meals@local", hashed_password="x")
    redis = _MemoryRedis()

    async def override_user():
        return fake_user

    app.dependency_overrides[get_current_user] = override_user
    app.dependency_overrides[get_redis] = lambda: redis
    try:
        yield SimpleNamespace(user=fake_user, redis=redis)
    finally:
        app.dependency_overrides.clear()
        async with AsyncSessionLocal() as db:
            await db.execute(delete(Meal).where(Meal.user_id == user_id))
            await db.execute(delete(User).where(User.id == user_id))
            await db.commit()
        await engine.dispose()


@pytest_asyncio.fixture
async def authed_client(meal_api_state):
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        yield client


async def _load_meal(meal_id: uuid.UUID) -> Meal | None:
    async with AsyncSessionLocal() as db:
        return await db.get(Meal, meal_id)


def _manual_meal_payload() -> dict:
    return {
        "name": "Brown rice chicken bowl",
        "meal_type": "lunch",
        "logged_at": "2026-05-28T06:30:00+00:00",
        "notes": "Less salt",
        "ingredients": [
            {
                "ingredient_name": "Brown rice",
                "ingredient_name_en": "Brown rice",
                "grams": 150,
                "manual_calories": 165,
                "is_matched": True,
            },
            {
                "ingredient_name": "Chicken breast",
                "grams": 120,
                "manual_calories": 198,
            },
        ],
    }


@pytest.mark.asyncio
async def test_meal_detail_requires_auth(anonymous_client: AsyncClient):
    res = await anonymous_client.get(f"/v1/meals/{uuid.uuid4()}")
    assert res.status_code == 401


@pytest.mark.asyncio
async def test_meal_patch_requires_auth(anonymous_client: AsyncClient):
    res = await anonymous_client.patch(f"/v1/meals/{uuid.uuid4()}", json={"name": "Updated"})
    assert res.status_code == 401


@pytest.mark.asyncio
async def test_meal_delete_requires_auth(anonymous_client: AsyncClient):
    res = await anonymous_client.delete(f"/v1/meals/{uuid.uuid4()}")
    assert res.status_code == 401


@pytest.mark.asyncio
async def test_meal_ingredients_requires_auth(anonymous_client: AsyncClient):
    res = await anonymous_client.get(f"/v1/meals/{uuid.uuid4()}/ingredients")
    assert res.status_code == 401


@pytest.mark.asyncio
async def test_unknown_meal_returns_404(authed_client: AsyncClient):
    meal_id = uuid.uuid4()
    res_detail = await authed_client.get(f"/v1/meals/{meal_id}")
    assert res_detail.status_code == 404
    res_patch = await authed_client.patch(f"/v1/meals/{meal_id}", json={"name": "Updated"})
    assert res_patch.status_code == 404
    res_delete = await authed_client.delete(f"/v1/meals/{meal_id}")
    assert res_delete.status_code == 404
    res_ing = await authed_client.get(f"/v1/meals/{meal_id}/ingredients")
    assert res_ing.status_code == 404


@pytest.mark.asyncio
async def test_patch_rejects_empty_name(authed_client: AsyncClient):
    res = await authed_client.patch(f"/v1/meals/{uuid.uuid4()}", json={"name": ""})
    assert res.status_code == 422


@pytest.mark.asyncio
async def test_patch_rejects_blank_name(authed_client: AsyncClient):
    res = await authed_client.patch(f"/v1/meals/{uuid.uuid4()}", json={"name": "   "})
    assert res.status_code == 422


@pytest.mark.asyncio
async def test_multipart_create_rejects_blank_name(authed_client: AsyncClient):
    res = await authed_client.post("/v1/meals", data={"name": " \u00a0 "})
    assert res.status_code == 400
    assert res.json()["error"]["code"] == "VALIDATION_ERROR"


@pytest.mark.asyncio
async def test_json_create_persists_after_request_close(
    authed_client: AsyncClient,
    meal_api_state,
):
    logged_at = "2026-05-28T06:30:00+00:00"
    res = await authed_client.post(
        "/v1/meals",
        json={"name": "Persistence bowl", "logged_at": logged_at, "notes": "Fresh session proof"},
    )

    assert res.status_code == 201
    meal_id = uuid.UUID(res.json()["data"]["id"])

    row = await _load_meal(meal_id)
    assert row is not None
    assert row.user_id == meal_api_state.user.id
    assert row.name == "Persistence bowl"
    assert row.logged_at == datetime.datetime.fromisoformat(logged_at)


@pytest.mark.asyncio
async def test_manual_payload_persists_nutrition_and_ingredients(
    authed_client: AsyncClient,
):
    res = await authed_client.post("/v1/meals", json=_manual_meal_payload())

    assert res.status_code == 201
    meal_id = uuid.UUID(res.json()["data"]["id"])

    row = await _load_meal(meal_id)
    assert row is not None
    nutrition = row.nutrition_result
    assert nutrition is not None
    assert nutrition["source"] == "manual"
    assert nutrition["dish_name"] == "Brown rice chicken bowl"
    assert nutrition["meal_type"] == "lunch"
    assert nutrition["serving_type"] == "lunch"
    assert nutrition["notes"] == "Less salt"
    assert nutrition["calories"] == 363
    assert nutrition["ingredients"][0]["name"] == "Brown rice"
    assert nutrition["ingredients"][0]["calories"] == 165

    ing_res = await authed_client.get(f"/v1/meals/{meal_id}/ingredients")
    assert ing_res.status_code == 200
    assert ing_res.json()["data"] == [
        {
            "name": "Brown rice",
            "grams": 150.0,
            "kcal": 165.0,
            "carbs_g": 20.625,
            "protein_g": 6.1875,
            "fat_g": 6.416666666666666,
        },
        {
            "name": "Chicken breast",
            "grams": 120.0,
            "kcal": 198.0,
            "carbs_g": 24.75,
            "protein_g": 7.425,
            "fat_g": 7.699999999999999,
        },
    ]


@pytest.mark.asyncio
async def test_patch_persists_confirmed_portion_nutrition(
    authed_client: AsyncClient,
):
    create_res = await authed_client.post("/v1/meals", json=_manual_meal_payload())
    assert create_res.status_code == 201
    meal_id = create_res.json()["data"]["id"]

    patch_res = await authed_client.patch(
        f"/v1/meals/{meal_id}",
        json={
            "nutrition_result": {
                "dish_name": "Brown rice chicken bowl",
                "serving_type": "lunch",
                "source": "ai",
                "calories": 702,
                "calorie_min": 636,
                "calorie_max": 814,
                "protein_g": 41,
                "carbs_g": 74,
                "fat_g": 18,
                "portion_estimate": "large",
                "portion_options": [
                    {"value": "small", "label": "Ít", "scale": 0.75},
                    {"value": "medium", "label": "Vừa", "scale": 1},
                    {"value": "large", "label": "Nhiều", "scale": 1.25, "calories": 702},
                ],
                "warnings": ["Confirm portion"],
            }
        },
    )

    assert patch_res.status_code == 200
    row = await _load_meal(uuid.UUID(meal_id))
    assert row is not None
    assert row.nutrition_result == {
        "dish_name": "Brown rice chicken bowl",
        "serving_type": "lunch",
        "source": "ai",
        "calories": 702.0,
        "calorie_min": 636.0,
        "calorie_max": 814.0,
        "protein_g": 41.0,
        "carbs_g": 74.0,
        "fat_g": 18.0,
        "portion_estimate": "large",
        "portion_options": [
            {"value": "small", "label": "Ít", "scale": 0.75},
            {"value": "medium", "label": "Vừa", "scale": 1.0},
            {"value": "large", "label": "Nhiều", "scale": 1.25, "calories": 702.0},
        ],
        "warnings": ["Confirm portion"],
    }


@pytest.mark.asyncio
async def test_calories_summary_static_route_returns_daily_totals(
    authed_client: AsyncClient,
):
    res = await authed_client.post("/v1/meals", json=_manual_meal_payload())
    assert res.status_code == 201

    summary = await authed_client.get(
        "/v1/meals/calories-summary",
        params={"date_from": "2026-05-28", "date_to": "2026-05-28"},
    )

    assert summary.status_code == 200
    assert summary.json()["data"] == [{"date": "2026-05-28", "total_calories": 363.0}]


@pytest.mark.asyncio
async def test_delete_owned_meal_removes_detail_and_list_entry(
    authed_client: AsyncClient,
):
    res = await authed_client.post("/v1/meals", json=_manual_meal_payload())
    assert res.status_code == 201
    meal_id = uuid.UUID(res.json()["data"]["id"])

    delete_res = await authed_client.delete(f"/v1/meals/{meal_id}")

    assert delete_res.status_code == 204
    assert delete_res.content == b""
    assert await _load_meal(meal_id) is None

    detail_res = await authed_client.get(f"/v1/meals/{meal_id}")
    assert detail_res.status_code == 404

    list_res = await authed_client.get("/v1/meals", params={"page": 1, "per_page": 100})
    assert list_res.status_code == 200
    listed_ids = {item["id"] for item in list_res.json()["data"]}
    assert str(meal_id) not in listed_ids


@pytest.mark.asyncio
async def test_create_idempotency_replay_returns_committed_row_once(
    authed_client: AsyncClient,
    meal_api_state,
):
    key = str(uuid.uuid4())
    headers = {"Idempotency-Key": key}
    payload = _manual_meal_payload()

    first = await authed_client.post("/v1/meals", json=payload, headers=headers)
    replay = await authed_client.post("/v1/meals", json=payload, headers=headers)

    assert first.status_code == 201
    assert replay.status_code == 201
    assert replay.json()["data"]["id"] == first.json()["data"]["id"]

    async with AsyncSessionLocal() as db:
        count = (
            await db.execute(
                select(func.count()).select_from(Meal).where(Meal.user_id == meal_api_state.user.id)
            )
        ).scalar_one()
    assert count == 1


@pytest.mark.asyncio
async def test_photo_create_still_persists_job_id(
    authed_client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
):
    async def _ready():
        return None

    monkeypatch.setattr(meals_endpoint, "assert_ai_worker_ready_for_meal_analysis", _ready)
    monkeypatch.setattr(meals_endpoint, "upload_file", lambda **kwargs: "meals/test-photo.png")
    monkeypatch.setattr(
        meals_endpoint.analyze_meal_image,
        "apply_async",
        MagicMock(return_value=SimpleNamespace(id="job-photo-1")),
    )

    png_bytes = b"\x89PNG\r\n\x1a\n" + b"\x00" * 32
    res = await authed_client.post(
        "/v1/meals",
        data={"name": "Photo meal", "notes": "Photo note"},
        files={"image": ("meal.png", png_bytes, "image/png")},
    )

    assert res.status_code == 201
    assert res.json()["data"]["status"] == "processing"
    meal_id = uuid.UUID(res.json()["data"]["id"])
    assert res.json()["data"]["image_url"] == f"/v1/meals/{meal_id}/image"
    row = await _load_meal(meal_id)
    assert row is not None
    assert row.image_url == "meals/test-photo.png"
    assert row.job_id == "job-photo-1"
    assert row.status == MealStatusEnum.PROCESSING
    assert row.nutrition_result is not None
    assert row.nutrition_result["notes"] == "Photo note"


@pytest.mark.asyncio
async def test_update_meal_result_preserves_existing_notes_when_ai_payload_drops_them(
    meal_api_state,
):
    async with AsyncSessionLocal() as db:
        meal = await meal_service.create_meal(
            db=db,
            user_id=meal_api_state.user.id,
            name="Seeded photo meal",
            logged_at=None,
            nutrition_result={"dish_name": "Seeded photo meal", "notes": "Keep this note", "source": "manual"},
        )
        await db.commit()
        updated = await meal_service.update_meal_result(
            db=db,
            meal_id=meal.id,
            nutrition_result={"dish_name": "Analyzed meal", "calories": 900},
        )
        await db.commit()

    assert updated is not None
    assert updated.nutrition_result is not None
    assert updated.nutrition_result["dish_name"] == "Analyzed meal"
    assert updated.nutrition_result["notes"] == "Keep this note"


@pytest.mark.asyncio
async def test_analyze_photo_persists_processing_status(
    authed_client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
):
    async def _ready():
        return None

    monkeypatch.setattr(meals_endpoint, "assert_ai_worker_ready_for_meal_analysis", _ready)
    monkeypatch.setattr(meals_endpoint, "upload_file", lambda **kwargs: "meals/analyze-photo.png")
    monkeypatch.setattr(
        meals_endpoint.analyze_meal_image,
        "apply_async",
        MagicMock(return_value=SimpleNamespace(id="job-analyze-1")),
    )

    png_bytes = b"\x89PNG\r\n\x1a\n" + b"\x00" * 32
    res = await authed_client.post(
        "/v1/meals/analyze-photo",
        data={"name": "Analyze photo meal"},
        files={"image": ("meal.png", png_bytes, "image/png")},
    )

    assert res.status_code == 202
    payload = res.json()
    assert payload["job_id"] == "job-analyze-1"
    assert payload["status"] == "processing"
    meal_id = uuid.UUID(payload["meal_id"])
    row = await _load_meal(meal_id)
    assert row is not None
    assert row.job_id == "job-analyze-1"
    assert row.status == MealStatusEnum.PROCESSING


@pytest.mark.asyncio
async def test_analyze_photo_accepts_image_without_preanalysis_name(
    authed_client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
):
    async def _ready():
        return None

    monkeypatch.setattr(meals_endpoint, "assert_ai_worker_ready_for_meal_analysis", _ready)
    monkeypatch.setattr(meals_endpoint, "upload_file", lambda **kwargs: "meals/analyze-photo.png")
    monkeypatch.setattr(
        meals_endpoint.analyze_meal_image,
        "apply_async",
        MagicMock(return_value=SimpleNamespace(id="job-analyze-no-name")),
    )

    png_bytes = b"\x89PNG\r\n\x1a\n" + b"\x00" * 32
    res = await authed_client.post(
        "/v1/meals/analyze-photo",
        files={"image": ("meal.png", png_bytes, "image/png")},
    )

    assert res.status_code == 202
    payload = res.json()
    assert payload["job_id"] == "job-analyze-no-name"
    meal_id = uuid.UUID(payload["meal_id"])
    row = await _load_meal(meal_id)
    assert row is not None
    assert row.name == "Photo meal"
    assert row.status == MealStatusEnum.PROCESSING


@pytest.mark.asyncio
async def test_photo_create_enqueue_failure_does_not_commit_pending_row(
    meal_api_state,
    monkeypatch: pytest.MonkeyPatch,
):
    async def _ready():
        return None

    monkeypatch.setattr(meals_endpoint, "assert_ai_worker_ready_for_meal_analysis", _ready)
    monkeypatch.setattr(meals_endpoint, "upload_file", lambda **kwargs: "meals/enqueue-failed.png")
    monkeypatch.setattr(
        meals_endpoint.analyze_meal_image,
        "apply_async",
        MagicMock(side_effect=RuntimeError("broker unavailable")),
    )

    png_bytes = b"\x89PNG\r\n\x1a\n" + b"\x00" * 32
    transport = ASGITransport(app=app, raise_app_exceptions=False)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        res = await client.post(
            "/v1/meals",
            data={"name": "Failed queued meal"},
            files={"image": ("meal.png", png_bytes, "image/png")},
        )

    assert res.status_code == 500
    async with AsyncSessionLocal() as db:
        count = (
            await db.execute(
                select(func.count()).select_from(Meal).where(Meal.user_id == meal_api_state.user.id)
            )
        ).scalar_one()
    assert count == 0


def test_ai_nutrition_validation_preserves_valid_ingredients():
    nutrition = _validate_nutrition(
        {
            "dish_name": "Chicken bowl",
            "calories": 512,
            "calorie_min": 460,
            "calorie_max": 590,
            "portion_estimate": "medium",
            "portion_options": [
                {
                    "value": "small",
                    "label": "Ít",
                    "scale": 0.75,
                    "calories": 384,
                    "calorie_min": 345,
                    "calorie_max": 442.5,
                    "protein_g": 28,
                    "unexpected": "drop",
                },
                {"value": "", "scale": "large"},
            ],
            "warnings": ["CalorieCLIP unavailable", "", {"bad": True}],
            "ingredients": [
                {
                    "name": "Chicken breast",
                    "grams": 120,
                    "kcal": 198,
                    "protein_g": 37.2,
                    "carbs_g": 0,
                    "fat_g": 4.3,
                    "confidence": 0.88,
                    "unexpected": {"nested": "drop"},
                },
                "invalid",
                {"name": None, "grams": "many"},
            ],
        }
    )

    assert nutrition["dish_name"] == "Chicken bowl"
    assert nutrition["calories"] == 512.0
    assert nutrition["calorie_min"] == 460.0
    assert nutrition["calorie_max"] == 590.0
    assert nutrition["portion_estimate"] == "medium"
    assert nutrition["warnings"] == ["CalorieCLIP unavailable"]
    assert nutrition["portion_options"] == [
        {
            "value": "small",
            "label": "Ít",
            "scale": 0.75,
            "calories": 384.0,
            "calorie_min": 345.0,
            "calorie_max": 442.5,
            "protein_g": 28.0,
        }
    ]
    assert nutrition["ingredients"] == [
        {
            "name": "Chicken breast",
            "grams": 120.0,
            "kcal": 198.0,
            "protein_g": 37.2,
            "carbs_g": 0.0,
            "fat_g": 4.3,
            "confidence": 0.88,
        }
    ]


def test_ai_worker_payload_uses_presigned_download_url(monkeypatch: pytest.MonkeyPatch):
    raw_url = "http://localhost:9000/meals/user/photo.jpg"
    signed_url = f"{raw_url}?X-Amz-Signature=test-signature"
    presigned_inputs: list[str] = []

    def fake_presign(url: str) -> str:
        presigned_inputs.append(url)
        return signed_url

    monkeypatch.setattr("app.tasks.meal_analysis.presign_storage_url", fake_presign)

    payload = _build_ai_worker_payload("meal-1", raw_url)

    assert presigned_inputs == [raw_url]
    assert payload == {"meal_id": "meal-1", "image_url": signed_url}


def test_meal_analysis_uses_cpu_friendly_timeout_floor(monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr("app.tasks.meal_analysis.settings.ai_worker_timeout_seconds", 30.0)
    monkeypatch.setattr("app.tasks.meal_analysis.settings.meal_analysis_worker_timeout_seconds", 120.0)

    assert _meal_analysis_timeout_seconds() == 120.0


def test_meal_analysis_preserves_explicit_longer_ai_timeout(monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr("app.tasks.meal_analysis.settings.ai_worker_timeout_seconds", 240.0)
    monkeypatch.setattr("app.tasks.meal_analysis.settings.meal_analysis_worker_timeout_seconds", 120.0)

    assert _meal_analysis_timeout_seconds() == 240.0


def test_ai_worker_timeout_error_payload_uses_timeout_code():
    import httpx

    payload = _ai_worker_error_payload(httpx.ReadTimeout("timed out"))

    assert payload == {
        "__error__": {
            "code": "AI_WORKER_TIMEOUT",
            "message": "AI worker timed out while analyzing the image",
        }
    }


@pytest.mark.asyncio
async def test_manual_payload_rejects_invalid_ingredient_numbers(
    authed_client: AsyncClient,
):
    payload = _manual_meal_payload()
    payload["ingredients"][0]["grams"] = -1

    res = await authed_client.post("/v1/meals", json=payload)

    assert res.status_code in {400, 422}


@pytest.mark.asyncio
async def test_create_idempotency_key_reused_with_different_body_is_rejected(
    monkeypatch: pytest.MonkeyPatch,
):
    """Same key + same body replays; same key + different body is 422, never the first meal."""
    from app.adapters.database import get_db

    user = SimpleNamespace(id=uuid.uuid4(), email="meals@local", hashed_password="x")
    redis = _MemoryRedis()
    created: list[str] = []

    class _Db:
        async def commit(self):
            return None

        async def rollback(self):
            return None

    async def override_db():
        yield _Db()

    async def fake_create_meal(*, name, logged_at, nutrition_result, **_kwargs):
        created.append(name)
        now = datetime.datetime.now(datetime.timezone.utc)
        return SimpleNamespace(
            id=uuid.uuid4(),
            name=name,
            image_url=None,
            job_id=None,
            status="completed",
            nutrition_result=nutrition_result,
            logged_at=logged_at or now,
            created_at=now,
        )

    monkeypatch.setattr(meal_service, "create_meal", fake_create_meal)
    app.dependency_overrides[get_current_user] = lambda: user
    app.dependency_overrides[get_redis] = lambda: redis
    app.dependency_overrides[get_db] = override_db
    try:
        transport = ASGITransport(app=app)
        async with AsyncClient(transport=transport, base_url="http://test") as client:
            headers = {"Idempotency-Key": str(uuid.uuid4())}
            payload = _manual_meal_payload()
            first = await client.post("/v1/meals", json=payload, headers=headers)
            replay = await client.post("/v1/meals", json=payload, headers=headers)
            # An offline retry that serializes the same meal slightly differently still replays.
            reserialized = await client.post(
                "/v1/meals",
                json={
                    **payload,
                    "name": f"{payload['name']} ",
                    "logged_at": "2026-05-28T13:30:00+07:00",
                    "ingredients": [{**item, "ingredient_id": None} for item in payload["ingredients"]],
                },
                headers=headers,
            )
            other = await client.post(
                "/v1/meals", json={**payload, "name": "Pho bo"}, headers=headers
            )
    finally:
        app.dependency_overrides.clear()

    assert first.status_code == 201
    assert replay.status_code == 201
    assert replay.json()["data"]["id"] == first.json()["data"]["id"]
    assert reserialized.status_code == 201
    assert reserialized.json()["data"]["id"] == first.json()["data"]["id"]
    assert other.status_code == 422
    assert other.json()["error"]["code"] == "IDEMPOTENCY_KEY_REUSED"
    assert created == [payload["name"]]


@pytest.mark.parametrize("blank", ["", "   ", "\t\n"])
def test_manual_meal_name_must_have_text(blank: str):
    from pydantic import ValidationError

    from app.schemas.meals import MealCreateBody

    with pytest.raises(ValidationError):
        MealCreateBody.model_validate({"name": blank})
    assert MealCreateBody.model_validate({"name": "  Pho bo "}).name == "Pho bo"


@pytest.mark.parametrize(
    "blank", ["   ", "\t\n", "\u00a0", "\u3000", "\u200b", " \ufeff ", "\u2800", "\u00ad", "\u3164 \u200d", "\u034f", " \u0301 "]
)
def test_meal_bodies_reject_blank_names(blank: str):
    with pytest.raises(ValidationError):
        MealCreateBody.model_validate({"name": blank})
    with pytest.raises(ValidationError):
        MealUpdateBody.model_validate({"name": blank})


def test_meal_bodies_trim_names():
    assert MealCreateBody.model_validate({"name": "\u200b Che \u00a0"}).name == "Che"
    assert MealUpdateBody.model_validate({"name": " Bun bo "}).name == "Bun bo"
    assert MealCreateBody.model_validate({"name": " Bun\u200b rieu\u00ad "}).name == "Bun rieu"
    # "Phở" typed with combining marks is stored in its composed form.
    assert MealCreateBody.model_validate({"name": "Pho\u031b\u0309"}).name == "Ph\u1edf"
    assert MealCreateBody.model_validate({"name": "\u0301Pho"}).name == "Pho"
    assert MealUpdateBody.model_validate({}).name is None


def test_meal_bodies_reject_names_longer_than_the_column_after_nfc():
    # U+FB2C composes to three characters under NFC, so 255 of them become 765.
    with pytest.raises(ValidationError):
        MealCreateBody.model_validate({"name": "\ufb2c" * 255})
    with pytest.raises(ValidationError):
        MealUpdateBody.model_validate({"name": "\ufb2c" * 255})
    assert len(MealCreateBody.model_validate({"name": "a" * 255}).name) == 255


def test_meal_bodies_reject_lone_surrogates():
    with pytest.raises(ValidationError):
        MealCreateBody.model_validate({"name": "a\ud800"})
    with pytest.raises(ValidationError):
        MealCreateBody.model_validate({"name": "Pho", "notes": "\udfff"})
    with pytest.raises(ValidationError):
        MealCreateBody.model_validate(
            {"name": "Pho", "ingredients": [{"ingredient_name": "x\ud800", "grams": 1}]}
        )


def test_fingerprint_of_a_lone_surrogate_does_not_raise():
    from app.services import idempotency as idem_svc

    assert len(idem_svc.fingerprint_payload({"json": {"name": "a\ud800"}})) == 64
    # Valid text hashes exactly as before (UTF-8 of the non-ASCII JSON).
    assert idem_svc.fingerprint_payload({"name": "Phở"}) == (
        __import__("hashlib").sha256('{"name":"Phở"}'.encode()).hexdigest()
    )


@pytest.mark.asyncio
async def test_json_create_with_lone_surrogate_and_idempotency_key_is_rejected(authed_client: AsyncClient):
    res = await authed_client.post(
        "/v1/meals",
        content='{"name":"a\\ud800"}',
        headers={"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())},
    )
    assert res.status_code == 400


@pytest.mark.asyncio
async def test_multipart_create_rejects_a_name_too_long_after_nfc(authed_client: AsyncClient):
    res = await authed_client.post("/v1/meals", data={"name": "\ufb2c" * 255})
    assert res.status_code == 400
