"""Type-specific extraction schema and deterministic validation."""
import math

CATEGORIES = ("Education", "Cooking", "Fitness", "Tech/Coding", "Finance", "Travel",
              "Entertainment", "Health", "Design", "Business", "Gaming", "Other")
SCHEMAS = {
    "recipe": ("ingredients", "steps", "timing", "servings", "substitutions"),
    "massage": ("target_areas", "techniques", "timing", "cautions"),
    "gaming": ("game", "mode_or_map", "strategy", "settings", "mistakes"),
    "tutorial": ("tools", "prerequisites", "steps", "pitfalls"),
    "travel": ("places", "tips", "best_time", "costs"),
    "product": ("products", "where_to_buy", "prices", "alternatives"),
    "ideas": ("ideas", "facts", "explore_next"),
    "general": ("practical_details",),
}
CATEGORY_BY_KIND = {"recipe": "Cooking", "massage": "Health", "gaming": "Gaming", "travel": "Travel"}
DETAILS_KEY = "reelsharing_content_v1"


def as_seconds(value):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    if not 0 <= value <= 7 * 24 * 3600 or not math.isfinite(value):
        return None
    return int(value)


def media_duration(metadata):
    """Use source/file duration, never a transcript endpoint."""
    duration = as_seconds(metadata.get("duration"))
    if duration is None:
        return None
    return max(1, duration) if metadata["duration"] > 0 else None


def evidence_records(records, seconds_field, text_field, limit, char_limit):
    if not isinstance(records, list):
        return []
    evidence = []
    for item in records[:limit]:
        if not isinstance(item, dict):
            continue
        text = item.get(text_field)
        if isinstance(text, str) and text.strip():
            evidence.append((as_seconds(item.get(seconds_field)), text.strip()[:char_limit]))
    return evidence


def normalize_details(raw, evidence, duration=None):
    if not isinstance(raw, dict) or not evidence:
        return None
    kind = raw.get("type")
    source = raw.get("fields")
    if not isinstance(kind, str) or kind not in SCHEMAS or not isinstance(source, dict):
        return None
    stamps = {seconds for seconds, _ in evidence if seconds is not None}
    fields = {}
    for name in SCHEMAS[kind]:
        raw_entries = source.get(name)
        if not isinstance(raw_entries, list):
            continue
        items, seen = [], set()
        for entry in raw_entries[:12]:
            if not isinstance(entry, dict) or not isinstance(entry.get("text"), str):
                continue
            text = entry["text"].strip()[:360]
            key = text.casefold()
            if not text or key in seen:
                continue
            seen.add(key)
            stamp = entry.get("timestamp_seconds")
            stamp = stamp if type(stamp) is int and stamp in stamps else None
            if duration is not None and stamp is not None and stamp > duration:
                stamp = None
            items.append({"text": text, "timestamp_seconds": stamp})
        if items:
            fields[name] = items
    return {"version": 1, "type": kind, "fields": fields} if fields else None


def normalize_category(value, details):
    if details and details["type"] in CATEGORY_BY_KIND:
        return CATEGORY_BY_KIND[details["type"]]
    return value if value in CATEGORIES else "Other"
