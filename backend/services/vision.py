"""
Analyze video frames with a Groq vision model, on the job's vision key (services/ai_keys.py).
"""
import base64
import asyncio
import logging
import re
from config import settings
from services import ai_keys

logger = logging.getLogger(__name__)

_FRAME_PROMPT = (
    "You are analyzing a frame from a video. Answer in exactly two parts.\n"
    "TEXT: every word and number written on screen, copied exactly, including names on labels, scoreboards and "
    "overlays, separated by ' | '. Write NONE if there is no text.\n"
    "SCENE: describe everything visible in specific detail. "
    "Cover all that apply: the setting and location; people, their actions, expressions, and body language; "
    "diagrams, charts, graphs, or data visualizations; "
    "code, formulas, or technical content; ingredients, products, or objects shown; "
    "steps, techniques, or demonstrations being performed; and the overall mood or atmosphere. "
    "Be concrete — name what you actually see. Keep the SCENE part under 130 words."
)
_PARTS = re.compile(r"^\W*TEXT\W*:\W*?(.*?)^\W*SCENE\W*:(.*)", re.S | re.M | re.I)


def split_reply(reply: str) -> tuple[str, str]:
    """(on-screen text, description). A reply without the two parts is all description."""
    match = _PARTS.search(reply)
    if not match:
        return "", reply.strip()
    text, scene = (part.strip().strip("*").strip() for part in match.groups())
    if re.fullmatch(r"\W*none\W*", text, re.I):
        text = ""
    return text[:1500], scene


def _encode_image(image_path: str) -> str:
    with open(image_path, "rb") as f:
        return base64.b64encode(f.read()).decode("utf-8")


async def analyze_frame(frame_info: dict) -> dict:
    idx = frame_info["index"]
    ts = frame_info["timestamp_seconds"]
    logger.info("Vision: analyzing frame %d at t=%.1fs  (model=%s)", idx, ts, settings.groq_vision_model)

    try:
        b64 = _encode_image(frame_info["path"])
        # Sync SDK call → worker thread, so the API stays responsive while frames are analysed.
        response = await asyncio.to_thread(
            ai_keys.groq_vision().chat.completions.create,
            model=settings.groq_vision_model,
            messages=[{
                "role": "user",
                "content": [
                    {"type": "image_url", "image_url": {"url": f"data:image/jpeg;base64,{b64}"}},
                    {"type": "text", "text": _FRAME_PROMPT},
                ],
            }],
            max_tokens=450,
            temperature=0.2,
        )
        ocr_text, description = split_reply(response.choices[0].message.content or "")
        logger.info("Vision: frame %d → %d chars of description, %d of on-screen text",
                    idx, len(description), len(ocr_text))
        return {**frame_info, "description": description, "ocr_text": ocr_text}

    except Exception as e:
        ai_keys.raise_if_rejected(e, ai_keys.vision_provider())
        logger.error(
            "Vision API FAILED for frame %d at t=%.1fs (model=%s): %s",
            idx, ts, settings.groq_vision_model, e,
        )
        return {**frame_info, "description": "", "ocr_text": ""}


async def analyze_frames(frames: list[dict]) -> list[dict]:
    """
    Analyze frames sequentially with a 2.1s delay between calls to respect
    the Groq vision rate limit of ~30 RPM.
    """
    logger.info("Vision: starting analysis of %d frames", len(frames))
    results = []
    for i, frame in enumerate(frames):
        if i > 0:
            await asyncio.sleep(2.1)
        result = await analyze_frame(frame)
        results.append(result)
    logger.info("Vision: completed all %d frames", len(results))
    return results
