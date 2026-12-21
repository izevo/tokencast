export interface Env {
  DB: D1Database;
  ADMIN_TOKEN: string;
}

// ---------- HTML ----------

export class Raw {
  constructor(public s: string) {}
}
export const raw = (s: string) => new Raw(s);

export function esc(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
}

function renderValue(v: unknown): string {
  if (v instanceof Raw) return v.s;
  if (Array.isArray(v)) return v.map(renderValue).join("");
  if (v === null || v === undefined || v === false) return "";
  return esc(String(v));
}

/** Tagged template: every interpolation is escaped unless wrapped in raw() or produced by h``. */
export function h(strings: TemplateStringsArray, ...vals: unknown[]): Raw {
  let out = strings[0];
  for (let i = 0; i < vals.length; i++) out += renderValue(vals[i]) + strings[i + 1];
  return new Raw(out);
}

// ---------- responses ----------

const CSP =
  "default-src 'none'; style-src 'self'; img-src 'self' data:; form-action 'self'; " +
  "frame-ancestors 'none'; base-uri 'none'";

/** Applied to every response the worker returns. */
export function withSecurityHeaders(res: Response): Response {
  const r = new Response(res.body, res);
  const hd = r.headers;
  hd.set("Content-Security-Policy", CSP);
  hd.set("X-Frame-Options", "DENY");
  hd.set("X-Content-Type-Options", "nosniff");
  hd.set("Referrer-Policy", "no-referrer");
  hd.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
  hd.set("Permissions-Policy", "camera=(), microphone=(), geolocation=(), interest-cohort=()");
  hd.set("Cross-Origin-Opener-Policy", "same-origin");
  hd.set("Cross-Origin-Resource-Policy", "same-origin");
  if (!hd.has("Cache-Control")) hd.set("Cache-Control", "no-store");
  return r;
}

export function json(data: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...headers },
  });
}

export function html(body: Raw | string, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(body instanceof Raw ? body.s : body, {
    status,
    headers: { "Content-Type": "text/html; charset=utf-8", ...headers },
  });
}

export function redirect(location: string, status = 303, headers: Record<string, string> = {}): Response {
  return new Response(null, { status, headers: { Location: location, ...headers } });
}

// ---------- crypto ----------

const enc = new TextEncoder();
const keyCache = new Map<string, Promise<CryptoKey>>();

/** HMAC key derived from ADMIN_TOKEN for one purpose: HMAC-SHA256(ADMIN_TOKEN, label). */
export function derivedKey(secret: string, label: string): Promise<CryptoKey> {
  const id = label + "\u0000" + secret;
  let k = keyCache.get(id);
  if (!k) {
    k = (async () => {
      const base = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
      const bytes = await crypto.subtle.sign("HMAC", base, enc.encode("tokencast-hub/" + label));
      return crypto.subtle.importKey("raw", bytes, { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
    })();
    keyCache.set(id, k);
  }
  return k;
}

export function b64url(buf: ArrayBuffer | Uint8Array): string {
  const bytes = buf instanceof Uint8Array ? buf : new Uint8Array(buf);
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function b64urlDecode(s: string): Uint8Array | null {
  if (!/^[A-Za-z0-9_-]*$/.test(s)) return null;
  const pad = s.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((s.length + 3) % 4);
  try {
    return Uint8Array.from(atob(pad), (c) => c.charCodeAt(0));
  } catch {
    return null;
  }
}

export function randomToken(bytes = 24): string {
  return b64url(crypto.getRandomValues(new Uint8Array(bytes)));
}

export async function hmac(key: CryptoKey, data: string): Promise<string> {
  return b64url(await crypto.subtle.sign("HMAC", key, enc.encode(data)));
}

/** Keyed, non-reversible hash of the client IP. The raw IP is never stored. */
export async function ipHash(env: Env, request: Request): Promise<string> {
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  return (await hmac(await derivedKey(env.ADMIN_TOKEN, "ip"), ip)).slice(0, 22);
}

/** Constant-time string comparison (both sides hashed first so lengths match). */
export async function safeEqual(a: string, b: string): Promise<boolean> {
  const [ha, hb] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(a)),
    crypto.subtle.digest("SHA-256", enc.encode(b)),
  ]);
  return crypto.subtle.timingSafeEqual(ha, hb);
}

// ---------- rate limits ----------

/** Adds one hit to a bucket and returns the new count. */
export async function hit(db: D1Database, bucket: string, expiresAt: number): Promise<number> {
  const row = await db
    .prepare(
      "INSERT INTO rate_limits (bucket, count, expires_at) VALUES (?1, 1, ?2) " +
        "ON CONFLICT(bucket) DO UPDATE SET count = count + 1 RETURNING count",
    )
    .bind(bucket, expiresAt)
    .first<{ count: number }>();
  return row?.count ?? 1;
}

export async function hits(db: D1Database, bucket: string): Promise<number> {
  const row = await db.prepare("SELECT count FROM rate_limits WHERE bucket = ?1").bind(bucket).first<{ count: number }>();
  return row?.count ?? 0;
}

export function pruneRateLimits(db: D1Database): Promise<unknown> {
  return db.prepare("DELETE FROM rate_limits WHERE expires_at < ?1").bind(Math.floor(Date.now() / 1000)).run();
}

// ---------- misc ----------

export const nowIso = () => new Date().toISOString();
export const today = () => new Date().toISOString().slice(0, 10);

export function dayOffset(days: number): string {
  return new Date(Date.now() + days * 86400_000).toISOString().slice(0, 10);
}

/** Trimmed, control-char-free string capped at max characters; null when empty or not a string. */
export function clean(v: unknown, max: number): string | null {
  if (typeof v !== "string") return null;
  const s = [...v.replace(/[\u0000-\u001f\u007f]/g, "").trim()].slice(0, max).join("");
  return s || null;
}

export function charLen(s: string): number {
  return [...s].length;
}
