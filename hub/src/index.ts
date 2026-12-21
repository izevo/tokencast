import { handleAdmin } from "./admin";
import { CSS, page } from "./layout";
import { Env, h, html, json, withSecurityHeaders } from "./lib";
import { config, oauthRelay, privacy, subscribe, unsubscribe } from "./public";

async function route(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname;
  const m = request.method;

  if (path === "/v1/subscribe") return m === "POST" ? subscribe(request, env, ctx) : json({ ok: false, error: "method" }, 405);
  if (path === "/v1/config") return m === "GET" ? config(env, ctx) : json({ ok: false, error: "method" }, 405);
  if (path === "/oauth/openrouter" && m === "GET") return oauthRelay(url);
  if (path === "/unsubscribe" && (m === "GET" || m === "POST")) return unsubscribe(request, url, env);
  if (path === "/privacy" && m === "GET") return privacy();
  if (path === "/admin" || path.startsWith("/admin/")) return handleAdmin(request, env, url);
  if (path === "/assets/hub.css") {
    return new Response(CSS, { headers: { "Content-Type": "text/css; charset=utf-8", "Cache-Control": "public, max-age=3600" } });
  }
  if (path === "/") return html(page("TokenCast", h`<main class="narrow"><h1>TokenCast</h1><p class="muted"><a href="/privacy">Privacy</a></p></main>`));
  if (path === "/robots.txt") return new Response("User-agent: *\nDisallow: /\n", { headers: { "Content-Type": "text/plain" } });
  if (path === "/favicon.ico") return new Response(null, { status: 204 });
  return html(page("Not found", h`<main class="narrow"><h1>Not found</h1></main>`), 404);
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    let res: Response;
    try {
      res = await route(request, env, ctx);
    } catch (err) {
      console.error(err);
      res = request.url.includes("/v1/") ? json({ ok: false, error: "server" }, 500) : html("Something went wrong.", 500);
    }
    return withSecurityHeaders(res);
  },
} satisfies ExportedHandler<Env>;
