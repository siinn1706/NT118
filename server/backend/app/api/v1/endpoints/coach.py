from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy.ext.asyncio import AsyncSession

from app.adapters.database import get_db
from app.core.rate_limit import user_rate_limiter
from app.core.security import get_current_user
from app.models.core import User
from app.schemas.coach import CoachNudgeRequest, CoachNudgeResponse
from app.schemas.common import ErrorResponse
from app.services import coach_nudge as coach_nudge_svc

router = APIRouter(prefix="/coach", tags=["Coach"])


@router.post(
    "/nudge",
    response_model=CoachNudgeResponse,
    responses={401: {"model": ErrorResponse}, 429: {"model": ErrorResponse}},
    summary="Write one short Smart Coach nudge for a moment the client already chose",
    dependencies=[Depends(user_rate_limiter(30, 3600, "coach_nudge"))],
)
async def create_coach_nudge(
    body: CoachNudgeRequest,
    current_user: Annotated[User, Depends(get_current_user)],
    db: Annotated[AsyncSession, Depends(get_db)],
) -> CoachNudgeResponse:
    try:
        data = await coach_nudge_svc.get_coach_nudge(db=db, user=current_user, request=body)
    except coach_nudge_svc.InvalidCoachWindow as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
            detail={"code": "INVALID_COACH_WINDOW", "message": str(exc)},
        ) from exc
    return CoachNudgeResponse(data=data)
