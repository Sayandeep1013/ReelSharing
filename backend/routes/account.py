"""The user's own AI keys (docs/byok.md). Keys go in; only their last 4 characters come out."""
from fastapi import APIRouter, Header, HTTPException
from pydantic import BaseModel, Field

from routes.notes import _get_user_id
from services import ai_keys

router = APIRouter(prefix="/account", tags=["account"])


class KeyIn(BaseModel):
    key: str = Field(min_length=1, max_length=400)


def _provider(provider: str) -> str:
    if provider not in ai_keys.PROVIDERS:
        raise HTTPException(status_code=404, detail="Unknown AI provider")
    return provider


@router.get("/ai")
def ai_overview(authorization: str = Header(...)):
    return ai_keys.overview(_get_user_id(authorization))


# PUT for the website, POST for clients that prefer it (Android's HttpURLConnection).
@router.api_route("/ai/keys/{provider}", methods=["PUT", "POST"])
async def save_ai_key(provider: str, body: KeyIn, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)
    try:
        await ai_keys.save_key(user_id, _provider(provider), body.key)
    except ai_keys.KeyCheckFailed as e:
        raise HTTPException(status_code=502 if e.unreachable else 422, detail=str(e))
    return ai_keys.overview(user_id)


@router.delete("/ai/keys/{provider}")
def delete_ai_key(provider: str, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)
    ai_keys.delete_key(user_id, _provider(provider))
    return ai_keys.overview(user_id)
