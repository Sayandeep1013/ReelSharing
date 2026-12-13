// Which web pages may call the function from a browser (the website's Ask page).
/** The website may call this from the browser: its own address, its previews, and a local copy. */
export function allowedOrigin(origin: string | null): string | null {
  if (!origin) return null;
  return /^https:\/\/reel-sharing(-[a-z0-9-]+)?\.vercel\.app$/.test(origin) || /^http:\/\/localhost:\d+$/.test(origin) ? origin : null;
}

export function withCors(request: Request, response: Response): Response {
  const origin = allowedOrigin(request.headers.get("Origin"));
  if (origin) {
    response.headers.set("Access-Control-Allow-Origin", origin);
    response.headers.set("Access-Control-Allow-Headers", "authorization, apikey, content-type, x-client-info");
    response.headers.set("Access-Control-Allow-Methods", "POST, OPTIONS");
    response.headers.set("Vary", "Origin");
  }
  return response;
}
