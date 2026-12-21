import { page } from "./layout";
import { clean, Env, h, hit, html, ipHash, json, nowIso, pruneRateLimits, randomToken, today } from "./lib";

// ---------- POST /v1/subscribe ----------

const EMAIL_RE =
  /^[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/;

export function normalizeEmail(v: unknown): string | null {
  if (typeof v !== "string") return null;
  const e = v.trim().toLowerCase();
  if (e.length === 0 || e.length > 254) return null;
  const at = e.lastIndexOf("@");
  if (at < 1 || at > 64) return null; // local part is at most 64 characters
  return EMAIL_RE.test(e) ? e : null;
}

const SUBSCRIBE_LIMIT = 5; // per hashed IP per UTC day

export async function subscribe(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
  const len = Number(request.headers.get("Content-Length") || "0");
  if (len > 4096) return json({ ok: false, error: "too_large" }, 413);
  const text = await request.text();
  if (text.length > 4096) return json({ ok: false, error: "too_large" }, 413);

  let body: Record<string, unknown>;
  try {
    const parsed = JSON.parse(text);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error();
    body = parsed;
  } catch {
    return json({ ok: false, error: "bad_json" }, 400);
  }

  // Honeypot: bots fill every field. Pretend it worked, store nothing.
  if (typeof body.website === "string" && body.website.trim() !== "") return json({ ok: true });

  const day = today();
  const endOfDay = Math.floor(Date.parse(day + "T00:00:00Z") / 1000) + 86400;
  const count = await hit(env.DB, `sub:${day}:${await ipHash(env, request)}`, endOfDay);
  ctx.waitUntil(pruneRateLimits(env.DB));
  if (count > SUBSCRIBE_LIMIT) return json({ ok: false, error: "rate_limited" }, 429, { "Retry-After": "3600" });

  const email = normalizeEmail(body.email);
  if (!email) return json({ ok: false, error: "invalid_email" }, 400);

  const cf = (request as Request & { cf?: { country?: string } }).cf;
  const country = typeof cf?.country === "string" && /^[A-Z0-9]{2}$/.test(cf.country) ? cf.country : null;

  await env.DB.prepare(
    `INSERT INTO subscribers (email, created_at, app_version, locale, country, source, unsub_token)
     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
     ON CONFLICT(email) DO UPDATE SET
       app_version = COALESCE(excluded.app_version, app_version),
       locale = COALESCE(excluded.locale, locale),
       country = COALESCE(excluded.country, country),
       source = COALESCE(excluded.source, source),
       unsubscribed_at = NULL`,
  )
    .bind(email, nowIso(), clean(body.app_version, 32), clean(body.locale, 35), country, clean(body.source, 40), randomToken(24))
    .run();

  return json({ ok: true });
}

// ---------- GET /v1/config ----------

export interface Announcement {
  id: number;
  title: string;
  body: string;
  url: string | null;
  until: string | null; // YYYY-MM-DD, shown through the end of that UTC day
}

export interface Settings {
  announcement: Announcement | null;
  latest_version: string | null;
  min_version: string | null;
  flags: Record<string, unknown>;
}

function parseJson<T>(s: string | undefined, fallback: T): T {
  if (!s) return fallback;
  try {
    return JSON.parse(s) as T;
  } catch {
    return fallback;
  }
}

export async function readSettings(db: D1Database): Promise<Settings> {
  const { results } = await db.prepare("SELECT key, value FROM settings").all<{ key: string; value: string }>();
  const m = new Map(results.map((r) => [r.key, r.value]));
  const flags = parseJson<Record<string, unknown>>(m.get("flags"), {});
  return {
    announcement: parseJson<Announcement | null>(m.get("announcement"), null),
    latest_version: m.get("latest_version") || null,
    min_version: m.get("min_version") || null,
    flags: flags && typeof flags === "object" && !Array.isArray(flags) ? flags : {},
  };
}

// Per-isolate cache so a burst of app starts costs one settings read a minute.
let cached: { at: number; settings: Settings } | null = null;
export function invalidateConfigCache() {
  cached = null;
}

export async function config(env: Env, ctx: ExecutionContext): Promise<Response> {
  ctx.waitUntil(
    env.DB.prepare("INSERT INTO opens (day, count) VALUES (?1, 1) ON CONFLICT(day) DO UPDATE SET count = count + 1")
      .bind(today())
      .run(),
  );
  if (!cached || Date.now() - cached.at > 60_000) cached = { at: Date.now(), settings: await readSettings(env.DB) };
  const s = cached.settings;
  const a = s.announcement && (!s.announcement.until || s.announcement.until >= today()) ? s.announcement : null;
  return json(
    { announcement: a, latest_version: s.latest_version, min_version: s.min_version, flags: s.flags },
    200,
    { "Cache-Control": "public, max-age=60" },
  );
}

// ---------- GET /oauth/openrouter ----------

export function oauthRelay(url: URL): Response {
  const code = url.searchParams.get("code");
  if (!code || code.length > 2048) {
    return html(
      page(
        "Sign-in didn't finish",
        h`<main class="narrow"><h1>Sign-in didn't finish</h1>
<p class="muted">OpenRouter didn't send a sign-in code. Go back to TokenCast and try again.</p></main>`,
      ),
      400,
    );
  }
  const target = "tokencast://oauth/openrouter?code=" + encodeURIComponent(code);
  // The body only shows if the redirect can't be followed (the app isn't installed).
  return html(
    page(
      "Open TokenCast",
      h`<main class="narrow"><h1>Back to TokenCast</h1>
<p class="muted">You're signed in to OpenRouter. If TokenCast didn't open by itself, tap the button.</p>
<p><a class="button" href="${target}">Open TokenCast</a></p>
<p class="muted small">Don't have the app yet? Get it from <a href="https://github.com/izevo/tokencast/releases">github.com/izevo/tokencast</a>.</p></main>`,
    ),
    302,
    { Location: target },
  );
}

// ---------- /unsubscribe ----------

export async function unsubscribe(request: Request, url: URL, env: Env): Promise<Response> {
  const t = url.searchParams.get("t") || "";
  let changed = 0;
  if (/^[A-Za-z0-9_-]{16,128}$/.test(t)) {
    const r = await env.DB.prepare(
      "UPDATE subscribers SET unsubscribed_at = COALESCE(unsubscribed_at, ?1) WHERE unsub_token = ?2",
    )
      .bind(nowIso(), t)
      .run();
    changed = r.meta.changes ?? 0;
  }
  // RFC 8058 one-click unsubscribe from mail clients posts here.
  if (request.method === "POST") return new Response(changed ? "unsubscribed\n" : "not found\n", { status: changed ? 200 : 404 });

  if (!changed) {
    return html(
      page(
        "Link not valid",
        h`<main class="narrow"><h1>This link isn't valid</h1>
<p class="muted">It may have been copied only in part. To be removed by hand, email <a href="mailto:privacy@aerless.ai">privacy@aerless.ai</a>.</p></main>`,
      ),
      404,
    );
  }
  return html(
    page(
      "Unsubscribed",
      h`<main class="narrow"><h1>You're unsubscribed</h1>
<p class="muted">You won't get any more emails from TokenCast. Nothing else changes in the app.</p>
<p class="muted small"><a href="/privacy">Privacy</a></p></main>`,
    ),
  );
}

// ---------- GET /privacy ----------

export function privacy(): Response {
  return html(
    page(
      "TokenCast privacy",
      h`<main class="prose">
<h1>Privacy</h1>
<p class="muted">TokenCast is an open-source Android app made by Aerless AI. This page covers the small server behind its update emails and in-app notices.</p>

<h2>What we store</h2>
<ul>
<li>If you sign up for emails: your email address, the app version, your language setting, your country (worked out from the connection, not your exact location), and when you signed up.</li>
<li>A count of how many times the app was opened each day. It's a single number per day, with no device IDs and no IP addresses.</li>
</ul>

<h2>Why</h2>
<p>To email you about updates and early-access offers. We never sell your data or share it for advertising.</p>

<h2>How to remove it</h2>
<p>Every email has an unsubscribe link. To have your address deleted completely, email <a href="mailto:privacy@aerless.ai">privacy@aerless.ai</a>.</p>

<h2>Where it's kept</h2>
<p>The data is held on Cloudflare, which runs this server and its database.</p>

<p class="muted small sig">Aerless AI</p>
</main>`,
    ),
    200,
    { "Cache-Control": "public, max-age=3600" },
  );
}
