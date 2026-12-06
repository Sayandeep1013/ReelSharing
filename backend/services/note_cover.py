"""Select a cover already available from the source or stored frames."""


def choose_note_cover(source_url: str | None, frames: list[dict]) -> str | None:
    if isinstance(source_url, str) and source_url.strip():
        return source_url.strip()

    for frame in frames:
        public_url = frame.get("public_url")
        if isinstance(public_url, str) and public_url.strip():
            return public_url.strip()
    return None
