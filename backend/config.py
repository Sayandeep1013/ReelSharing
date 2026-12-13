from datetime import datetime, timezone

from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

# Groq retires models without warning: llama-3.3-70b-versatile and the Llama vision
# models were gone by Dec 2026, which made every summary fail. If an old ID is still
# set (e.g. in the Render dashboard), quietly use its replacement.
RETIRED_GROQ_MODELS = {
    "llama-3.3-70b-versatile": "openai/gpt-oss-120b",
    "llama-3.1-70b-versatile": "openai/gpt-oss-120b",
    "llama3-70b-8192": "openai/gpt-oss-120b",
    "llama-3.1-8b-instant": "openai/gpt-oss-20b",
    "llama-3.2-11b-vision-preview": "qwen/qwen3.8-27b",
    "llama-3.2-90b-vision-preview": "qwen/qwen3.8-27b",
    "meta-llama/llama-4-scout-17b-16e-instruct": "qwen/qwen3.8-27b",
    "meta-llama/llama-4-maverick-17b-128e-instruct": "qwen/qwen3.8-27b",
}


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # Supabase
    supabase_url: str
    supabase_anon_key: str
    supabase_service_role_key: str

    # Groq — two separate keys as requested
    groq_text_api_key: str   # Whisper + LLM
    groq_vision_api_key: str  # vision model (frames)

    # Jina AI (embeddings)
    jina_api_key: str

    # Tavily (research links)
    tavily_api_key: str

    # Processing limits
    max_video_duration_seconds: int = 180   # 3 minutes
    max_upload_size_mb: int = 200
    max_key_frames: int = 10
    free_reels_per_user: int = 5   # reels a user without their own key gets on the app's keys

    # Groq model names
    groq_llm_model: str = "openai/gpt-oss-120b"
    groq_vision_model: str = "qwen/qwen3.8-27b"
    groq_facts_model: str = "openai/gpt-oss-20b"  # its own rate limit, so it never competes with summaries
    groq_whisper_model: str = "whisper-large-v3-turbo"

    @field_validator("groq_llm_model", "groq_vision_model", "groq_facts_model")
    @classmethod
    def _replace_retired(cls, value: str) -> str:
        return RETIRED_GROQ_MODELS.get(value.strip(), value.strip())

    # Muse Ember on OpenRouter while it is free (services/openrouter.py, docs/openrouter-free.md).
    # No key = off. Groq stays the fallback and still transcribes. Off by itself after
    # openrouter_until: Meta's $0 window ends 11:59 pm PT on Dec 15, 2026.
    openrouter_api_key: str = ""
    openrouter_model: str = "meta/muse-ember-1.1:free"
    openrouter_until: datetime = datetime(2026, 12, 16, 7, 59, tzinfo=timezone.utc)

    @field_validator("openrouter_until")
    @classmethod
    def _utc(cls, value: datetime) -> datetime:
        return value if value.tzinfo else value.replace(tzinfo=timezone.utc)

    # Frontend origin (for CORS)
    frontend_url: str = "http://localhost:3000"


settings = Settings()
