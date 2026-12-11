"""
Living collections routes (docs/collections.md).
Changes are plain do_* functions, shared with POST /sync/ops (routes/sync.py).
"""
import asyncio
import uuid
from typing import Optional

from fastapi import APIRouter, BackgroundTasks, Header, HTTPException
from pydantic import BaseModel, Field

from database import supabase
from routes.notes import _get_user_id, _owned
from services import ai_keys
from services import collections as store
from services.collections import COLLECTION_NOT_FOUND, MAX_COLLECTIONS

router = APIRouter(prefix="/collections", tags=["collections"])
# Save-level routes. Their paths have a literal "collections" segment, so they never
# clash with /notes/{note_id} or its other sub-routes.
notes_router = APIRouter(prefix="/notes", tags=["collections"])

NEEDS_KEY_MESSAGE = "Add your own free Groq key in Settings → AI keys to do this."


def _is_uuid(value) -> bool:
    try:
        return isinstance(value, str) and str(uuid.UUID(value)) == value.lower()
    except ValueError:
        return False


def _not_found() -> HTTPException:
    return HTTPException(status_code=404, detail=COLLECTION_NOT_FOUND)


def _with_count(user_id: str, collection_id: str) -> dict:
    """The GET /collections shape of one collection."""
    found = next((c for c in store.list_collections(user_id) if c["id"] == collection_id), None)
    if found is None:
        raise _not_found()
    return found


def _owned_collection(user_id: str, collection_id: str) -> dict:
    # A malformed id would make Postgres reject the query (a 500), so it is simply unknown.
    collection = store.get(user_id, collection_id) if _is_uuid(collection_id) else None
    if collection is None:
        raise _not_found()
    return collection


def _clash(user_id: str, existing: dict) -> HTTPException:
    return HTTPException(status_code=409, detail={
        "message": f'You already have a collection called "{existing["name"]}".',
        "collection": _with_count(user_id, existing["id"]),
    })


def _needs_key(code: str = ai_keys.NEEDS_KEY, message: str = NEEDS_KEY_MESSAGE) -> HTTPException:
    return HTTPException(status_code=402, detail={"code": code, "message": message})


# ── Shared changes (REST and sync ops) ─────────────────────────────────────

def do_create(user_id: str, name, emoji=None, description=None,
              collection_id: str | None = None) -> tuple[dict, bool]:
    """(collection, created). A same-named collection comes back with created=False."""
    if not store.normalize_name(name):
        raise HTTPException(status_code=400, detail="A collection needs a name")
    existing = store.rows(user_id)
    if collection_id:
        mine = next((c for c in existing if c["id"] == collection_id), None)
        if mine:  # the phone sent its create again under a new op id
            return mine, False
    collection, created = store.find_or_create(user_id, name, "user", existing, collection_id=collection_id,
                                               emoji=emoji, description=description)
    if collection is None:
        raise HTTPException(status_code=409, detail={"message": f"You can have up to {MAX_COLLECTIONS} collections."})
    return collection, created


def do_update(user_id: str, collection_id: str, changes: dict) -> dict:
    """changes holds name, emoji and/or description (None clears emoji or description)."""
    collection = _owned_collection(user_id, collection_id)
    fields = {}
    if "name" in changes:
        name = store.normalize_name(changes["name"])
        if not name:
            raise HTTPException(status_code=400, detail="A collection needs a name")
        others = [c for c in store.rows(user_id) if c["id"] != collection_id]
        clash = store.find(others, name)
        if clash:
            raise _clash(user_id, clash)
        fields["name"] = name
    if "emoji" in changes:
        fields["emoji"] = store.clean_emoji(changes["emoji"])
    if "description" in changes:
        fields["description"] = store.clean_description(changes["description"])
    if fields:
        try:
            supabase.table("collections").update(fields).eq("id", collection_id).eq("user_id", user_id).execute()
        except Exception:
            # The unique index caught a same-named collection made meanwhile.
            clash = store.find([c for c in store.rows(user_id) if c["id"] != collection_id], fields.get("name"))
            if clash:
                raise _clash(user_id, clash)
            raise
    return _with_count(user_id, collection["id"])


def do_delete(user_id: str, collection_id: str) -> dict:
    _owned_collection(user_id, collection_id)
    # note_collections rows go by ON DELETE CASCADE, which touches every save that was in it.
    supabase.table("collections").delete().eq("id", collection_id).eq("user_id", user_id).execute()
    return {"deleted": True}


def do_note_add(user_id: str, note_id: str, collection_id: str | None = None, name=None) -> dict:
    note_add(user_id, note_id, collection_id, name)
    return {"collection_ids": store.note_collection_ids(note_id)}


def note_add(user_id: str, note_id: str, collection_id: str | None = None, name=None) -> dict:
    """
    Returns the collection the save went into. By id; or, when the id is unknown and a name
    is given, by name (made if missing, with the phone's id when it is free). That lets the
    phone make a collection offline and add to it in one go; the collection that comes back
    may be a same-named one with another id (POST /sync/ops tells the phone).
    """
    _owned(note_id, user_id, "id")
    collection = store.get(user_id, collection_id) if _is_uuid(collection_id) else None
    if collection is None:
        if not store.normalize_name(name):
            if collection_id:
                raise _not_found()
            raise HTTPException(status_code=400, detail="collection_id or name is required")
        collection, _ = store.find_or_create(user_id, name, "user",
                                             collection_id=collection_id if _is_uuid(collection_id) else None)
        if collection is None:
            raise HTTPException(status_code=409, detail={"message": f"You can have up to {MAX_COLLECTIONS} collections."})
    store.link([note_id], collection["id"], "user")
    return collection


def do_note_remove(user_id: str, note_id: str, collection_id: str) -> dict:
    _owned(note_id, user_id, "id")
    collection = _owned_collection(user_id, collection_id)
    store.unlink([note_id], collection["id"])
    return {"collection_ids": store.note_collection_ids(note_id)}


# ── /collections ───────────────────────────────────────────────────────────

class CollectionCreate(BaseModel):
    name: str = Field(min_length=1, max_length=100)  # normalized and capped at 40
    emoji: Optional[str] = Field(default=None, max_length=8)
    description: Optional[str] = Field(default=None, max_length=200)


class CollectionUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=100)
    emoji: Optional[str] = Field(default=None, max_length=8)
    description: Optional[str] = Field(default=None, max_length=200)


class CommandBody(BaseModel):
    text: str = Field(min_length=1, max_length=300)


# "" and "/": a 307 to the slashed path would drop the Authorization header cross-origin.
@router.get("")
@router.get("/", include_in_schema=False)
def list_collections(authorization: str = Header(...)):
    return {"collections": store.list_collections(_get_user_id(authorization))}


@router.post("")
@router.post("/", include_in_schema=False)
def create_collection(body: CollectionCreate, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)
    collection, created = do_create(user_id, body.name, body.emoji, body.description)
    if not created:
        raise _clash(user_id, collection)
    return _with_count(user_id, collection["id"])


# Declared before /{collection_id} so "command" and "organize" are never read as ids.
@router.post("/command")
async def run_command(body: CommandBody, authorization: str = Header(...)):
    """Reorganize in plain words. Runs on the user's own Groq key only."""
    user_id = _get_user_id(authorization)
    text = " ".join(body.text.split())
    if not text:
        raise HTTPException(status_code=400, detail="Say what to change")
    keys = await asyncio.to_thread(ai_keys.own_keys, user_id)
    if not keys:
        raise _needs_key()
    try:
        with ai_keys.using(keys):
            return await store.command(user_id, text)
    except ai_keys.KeyProblem as problem:
        await asyncio.to_thread(ai_keys.flag_key, user_id, problem.provider, problem.code, str(problem))
        raise _needs_key(problem.code, str(problem))
    except store.CommandFailed as exc:
        raise HTTPException(status_code=502, detail=str(exc))


@router.post("/organize")
def organize(background_tasks: BackgroundTasks, authorization: str = Header(...)):
    """File the saves that have no collection now, in the background."""
    user_id = _get_user_id(authorization)
    if not ai_keys.own_keys(user_id):
        raise _needs_key()
    return {"queued": store.start_backfill(user_id, background_tasks, manual=True)}


# POST too: Android's HttpURLConnection cannot send PATCH.
@router.api_route("/{collection_id}", methods=["PATCH", "POST"])
def update_collection(collection_id: str, body: CollectionUpdate, authorization: str = Header(...)):
    user_id = _get_user_id(authorization)
    changes = {name: getattr(body, name) for name in body.model_fields_set}
    if "name" in changes and changes["name"] is None:
        raise HTTPException(status_code=400, detail="A collection needs a name")
    return do_update(user_id, collection_id, changes)


@router.delete("/{collection_id}")
def delete_collection(collection_id: str, authorization: str = Header(...)):
    return do_delete(_get_user_id(authorization), collection_id)


# ── /notes/{note_id}/collections ───────────────────────────────────────────

class NoteCollectionAdd(BaseModel):
    collection_id: Optional[str] = None
    name: Optional[str] = Field(default=None, max_length=100)


@notes_router.post("/{note_id}/collections")
def add_note_to_collection(note_id: str, body: NoteCollectionAdd, authorization: str = Header(...)):
    return do_note_add(_get_user_id(authorization), note_id, body.collection_id, body.name)


@notes_router.delete("/{note_id}/collections/{collection_id}")
def remove_note_from_collection(note_id: str, collection_id: str, authorization: str = Header(...)):
    return do_note_remove(_get_user_id(authorization), note_id, collection_id)
