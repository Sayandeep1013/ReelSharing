"""
Search for related research links using Tavily free tier.
Returns list of {title, url, reason} dicts.
"""
import asyncio
import logging
from tavily import TavilyClient
from services import ai_keys

logger = logging.getLogger(__name__)
_clients: dict[str, TavilyClient] = {}


async def find_resources(title: str, summary: str, category: str) -> list[dict]:
    key = ai_keys.current().tavily
    if not key:
        logger.info("Tavily: no key for this job, skipping related links")
        return []
    client = _clients.get(key) or _clients.setdefault(key, TavilyClient(api_key=key))
    query = f"learn more about: {title}"
    if category and category.lower() not in ["other", "entertainment"]:
        query = f"{category} - {title} guide resources"

    logger.info("Tavily: searching with query: %r", query)

    try:
        results = await asyncio.to_thread(
            client.search,
            query=query,
            search_depth="basic",
            max_results=5,
            include_answer=False,
        )

        resources = []
        for r in (results.get("results") or []):
            url = r.get("url", "")
            t = r.get("title", "")
            snippet = (r.get("content") or "")[:200]
            if url and t:
                resources.append({"title": t, "url": url, "reason": snippet or "Related resource."})

        logger.info("Tavily: %d results returned for query %r", len(resources), query)
        return resources

    except Exception as e:
        problem = ai_keys.key_problem(e, "tavily")
        if problem and ai_keys.current().source == "own":
            ai_keys.flag_key(ai_keys.current().user_id, "tavily", problem.code, str(problem))
        logger.error("Tavily FAILED (query=%r): %s", query, e)
        return []
