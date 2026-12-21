import { page } from "./layout";
import {
  charLen,
  dayOffset,
  derivedKey,
  Env,
  esc,
  h,
  hit,
  hits,
  hmac,
  html,
  ipHash,
  b64urlDecode,
  randomToken,
  Raw,
  raw,
  redirect,
  safeEqual,
  today,
} from "./lib";
import { Announcement, invalidateConfigCache, readSettings } from "./public";

const COOKIE = "__Host-tc_admin";
const SESSION_TTL = 7 * 86400; // seconds
const LOGIN_MAX_FAILS = 10; // per hashed IP per clock hour
const PAGE_SIZE = 50;

// ---------- session ----------

async function newSession(env: Env): Promise<string> {
  const payload = `${Math.floor(Date.now() / 1000) + SESSION_TTL}.${randomToken(12)}`;
  return `${payload}.${await hmac(await derivedKey(env.ADMIN_TOKEN, "session-v1"), payload)}`;
}

function getCookie(request: Request, name: string): string | null {
  const header = request.headers.get("Cookie") || "";
  for (const part of header.split(";")) {
    const i = part.indexOf("=");
    if (i > 0 && part.slice(0, i).trim() === name) return part.slice(i + 1).trim();
  }
  return null;
}

async function isAuthed(request: Request, env: Env): Promise<boolean> {
  const v = getCookie(request, COOKIE);
  if (!v) return false;
  const parts = v.split(".");
  if (parts.length !== 3) return false;
  const exp = Number(parts[0]);
  const now = Math.floor(Date.now() / 1000);
  if (!Number.isInteger(exp) || exp < now || exp > now + SESSION_TTL + 60) return false;
  const sig = b64urlDecode(parts[2]);
  if (!sig) return false;
  const key = await derivedKey(env.ADMIN_TOKEN, "session-v1");
  return crypto.subtle.verify("HMAC", key, sig, new TextEncoder().encode(`${parts[0]}.${parts[1]}`));
}

const sessionCookie = (value: string, maxAge: number) =>
  `${COOKIE}=${value}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${maxAge}`;

// ---------- shell ----------

type Tab = "overview" | "subscribers" | "announcement";

function shell(title: string, tab: Tab, body: Raw): Raw {
  const link = (t: Tab, href: string, label: string) =>
    h`<a href="${href}"${t === tab ? raw(' aria-current="page"') : ""}>${label}</a>`;
  return page(
    `${title} · TokenCast Hub`,
    h`<header class="top"><div class="wrap">
<a class="brand" href="/admin">TokenCast Hub</a>
<nav class="tabs">${link("overview", "/admin", "Overview")}${link("subscribers", "/admin/subscribers", "Subscribers")}${link(
      "announcement",
      "/admin/announcement",
      "Announcement",
    )}</nav>
<form method="post" action="/admin/logout"><button class="link" type="submit">Sign out</button></form>
</div></header>
<main class="wrap">${body}</main>
<footer class="wrap foot">Times are UTC.</footer>`,
  );
}

function loginPage(error?: string, status = 200): Response {
  return html(
    page(
      "Sign in · TokenCast Hub",
      h`<main class="narrow">
<h1>TokenCast Hub</h1>
${error ? h`<div class="note err" role="alert">${error}</div>` : ""}
<form method="post" action="/admin/login">
<div class="field"><label for="password">Password</label>
<input id="password" name="password" type="password" autocomplete="current-password" required autofocus></div>
<button type="submit">Sign in</button>
</form>
</main>`,
    ),
    status,
  );
}

// ---------- router ----------

export async function handleAdmin(request: Request, env: Env, url: URL): Promise<Response> {
  if (!env.ADMIN_TOKEN || env.ADMIN_TOKEN.length < 16) {
    return html("ADMIN_TOKEN is not set (or shorter than 16 characters).", 503);
  }
  const path = url.pathname.replace(/\/+$/, "") || "/admin";

  if (request.method === "POST") {
    // CSRF: the cookie is SameSite=Strict, and every POST must come from this origin.
    const origin = request.headers.get("Origin");
    const site = request.headers.get("Sec-Fetch-Site");
    const sameOrigin = origin === url.origin || ((origin === null || origin === "null") && site === "same-origin");
    if (!sameOrigin) return html("Cross-origin request refused.", 403);
    if (path === "/admin/login") return login(request, env);
    if (path === "/admin/logout") return redirect("/admin", 303, { "Set-Cookie": sessionCookie("", 0) });
  } else if (request.method !== "GET" && request.method !== "HEAD") {
    return html("Method not allowed", 405);
  }

  if (!(await isAuthed(request, env))) {
    if (request.method === "GET" && path === "/admin") return loginPage();
    return request.method === "GET" ? redirect("/admin", 303) : html("Sign in first.", 401);
  }

  if (request.method === "GET") {
    if (path === "/admin") return overview(env);
    if (path === "/admin/subscribers") return subscribers(env, url);
    if (path === "/admin/subscribers.csv") return csv(env, url);
    if (path === "/admin/announcement") return announcementPage(env, url);
  } else {
    if (path === "/admin/subscribers/delete") return deleteSubscriber(request, env);
    if (path === "/admin/announcement") return saveAnnouncement(request, env);
  }
  return html("Not found", 404);
}

async function login(request: Request, env: Env): Promise<Response> {
  const hour = Math.floor(Date.now() / 3600_000);
  const bucket = `login:${hour}:${await ipHash(env, request)}`;
  if ((await hits(env.DB, bucket)) >= LOGIN_MAX_FAILS) {
    return loginPage("Too many attempts. Try again in an hour.", 429);
  }
  const form = await request.formData().catch(() => null);
  const password = form?.get("password");
  if (typeof password === "string" && (await safeEqual(password, env.ADMIN_TOKEN))) {
    return redirect("/admin", 303, { "Set-Cookie": sessionCookie(await newSession(env), SESSION_TTL) });
  }
  const fails = await hit(env.DB, bucket, (hour + 1) * 3600);
  if (fails >= LOGIN_MAX_FAILS) return loginPage("Too many attempts. Try again in an hour.", 429);
  return loginPage("That password isn't right.", 401);
}

// ---------- overview ----------

const fmt = (n: number) => n.toLocaleString("en-US");
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const shortDay = (d: string) => `${MONTHS[Number(d.slice(5, 7)) - 1]} ${Number(d.slice(8, 10))}`;

function niceMax(v: number): number {
  if (v <= 4) return 4;
  const p = 10 ** Math.floor(Math.log10(v));
  for (const m of [1, 2, 2.5, 5, 10]) if (m * p >= v) return m * p;
  return 10 * p;
}

/** One series, one scale. Each day has a native tooltip (<title>) over a full-height hit area. */
function barChart(days: string[], values: number[], cls: string, noun: [string, string]): Raw {
  const W = 720, H = 150, L = 36, R = 4, T = 10, B = 24;
  const pw = W - L - R, ph = H - T - B, base = T + ph;
  const step = pw / days.length;
  const bw = Math.max(2, Math.min(16, step - 6));
  const max = niceMax(Math.max(0, ...values));
  const y = (v: number) => base - (v / max) * ph;
  let s = "";
  for (const g of [max / 2, max]) {
    s += `<line class="grid" x1="${L}" x2="${W - R}" y1="${y(g)}" y2="${y(g)}"/>`;
    s += `<text x="${L - 8}" y="${y(g) + 4}" text-anchor="end">${fmt(g)}</text>`;
  }
  s += `<text x="${L - 8}" y="${base + 4}" text-anchor="end">0</text>`;
  days.forEach((d, i) => {
    const v = values[i];
    const x = L + i * step + (step - bw) / 2;
    const tip = `${shortDay(d)}: ${fmt(v)} ${v === 1 ? noun[0] : noun[1]}`;
    let bar = "";
    if (v > 0) {
      const top = y(v);
      const r = Math.min(4, bw / 2, base - top);
      bar = `<path class="bar ${cls}" d="M${x},${base}V${top + r}Q${x},${top} ${x + r},${top}H${x + bw - r}Q${x + bw},${top} ${x + bw},${top + r}V${base}Z"/>`;
    }
    s += `<g class="day"><title>${esc(tip)}</title><rect class="hit" x="${L + i * step}" y="${T}" width="${step}" height="${ph}"/>${bar}</g>`;
  });
  s += `<line class="base" x1="${L}" x2="${W - R}" y1="${base}" y2="${base}"/>`;
  for (const i of [0, Math.floor(days.length / 2), days.length - 1]) {
    const anchor = i === 0 ? "start" : i === days.length - 1 ? "end" : "middle";
    const x = i === 0 ? L : i === days.length - 1 ? W - R : L + i * step + step / 2;
    s += `<text x="${x}" y="${H - 6}" text-anchor="${anchor}">${i === days.length - 1 ? "Today" : shortDay(days[i])}</text>`;
  }
  const total = values.reduce((a, b) => a + b, 0);
  return h`<svg class="chart" viewBox="0 0 ${W} ${H}" role="img" aria-label="${`${fmt(total)} ${noun[1]} in the last 30 days`}">${raw(s)}</svg>`;
}

async function overview(env: Env): Promise<Response> {
  const t = today();
  const from30 = dayOffset(-29);
  const from7 = dayOffset(-6);
  const [totals, todayRow, weekRow, opensToday, signupDays, openDays] = await env.DB.batch([
    env.DB.prepare("SELECT COUNT(*) AS n, COALESCE(SUM(unsubscribed_at IS NOT NULL), 0) AS unsub FROM subscribers"),
    env.DB.prepare("SELECT COUNT(*) AS n FROM subscribers WHERE created_at >= ?1").bind(t),
    env.DB.prepare("SELECT COUNT(*) AS n FROM subscribers WHERE created_at >= ?1").bind(from7),
    env.DB.prepare("SELECT COALESCE(SUM(count), 0) AS n FROM opens WHERE day = ?1").bind(t),
    env.DB.prepare("SELECT substr(created_at, 1, 10) AS day, COUNT(*) AS n FROM subscribers WHERE created_at >= ?1 GROUP BY day").bind(from30),
    env.DB.prepare("SELECT day, count AS n FROM opens WHERE day >= ?1").bind(from30),
  ]);
  const one = (r: D1Result) => (r.results[0] as { n: number; unsub?: number }) ?? { n: 0 };
  const total = one(totals);
  const days = Array.from({ length: 30 }, (_, i) => dayOffset(i - 29));
  const toSeries = (r: D1Result) => {
    const m = new Map((r.results as { day: string; n: number }[]).map((x) => [x.day, x.n]));
    return days.map((d) => m.get(d) ?? 0);
  };
  const signups = toSeries(signupDays);
  const opens = toSeries(openDays);
  const sum = (a: number[]) => fmt(a.reduce((x, y) => x + y, 0));

  const stat = (n: number, label: string, sub?: string) =>
    h`<div class="stat"><div class="n">${fmt(n)}</div><div class="l">${label}${sub ? h`<br><span class="tag">${sub}</span>` : ""}</div></div>`;

  return html(
    shell(
      "Overview",
      "overview",
      h`<h1>Overview</h1>
<section class="stats">
${stat(total.n, "Subscribers", total.unsub ? `including ${fmt(total.unsub)} unsubscribed` : undefined)}
${stat(one(todayRow).n, "New today")}
${stat(one(weekRow).n, "New in the last 7 days")}
${stat(one(opensToday).n, "App opens today")}
</section>
<section class="card">
<div class="chart-head"><h2><span class="swatch signups"></span>Signups</h2><span class="muted small">${sum(signups)} in 30 days</span></div>
${barChart(days, signups, "signups", ["signup", "signups"])}
</section>
<section class="card">
<div class="chart-head"><h2><span class="swatch opens"></span>App opens</h2><span class="muted small">${sum(opens)} in 30 days</span></div>
${barChart(days, opens, "opens", ["open", "opens"])}
</section>`,
    ),
  );
}

// ---------- subscribers ----------

interface Sub {
  email: string;
  created_at: string;
  app_version: string | null;
  locale: string | null;
  country: string | null;
  source: string | null;
  unsub_token: string;
  unsubscribed_at: string | null;
}

function searchClause(q: string): [string, string[]] {
  if (!q) return ["", []];
  return [" WHERE email LIKE ?1 ESCAPE '\\'", ["%" + q.toLowerCase().replace(/[\\%_]/g, "\\$&") + "%"]];
}

function listUrl(q: string, p: number): string {
  const sp = new URLSearchParams();
  if (q) sp.set("q", q);
  if (p > 1) sp.set("page", String(p));
  const s = sp.toString();
  return "/admin/subscribers" + (s ? "?" + s : "");
}

async function subscribers(env: Env, url: URL): Promise<Response> {
  const q = (url.searchParams.get("q") || "").trim().slice(0, 100);
  const [where, args] = searchClause(q);
  const countRow = await env.DB.prepare(`SELECT COUNT(*) AS n FROM subscribers${where}`).bind(...args).first<{ n: number }>();
  const count = countRow?.n ?? 0;
  const pages = Math.max(1, Math.ceil(count / PAGE_SIZE));
  const p = Math.min(pages, Math.max(1, parseInt(url.searchParams.get("page") || "1", 10) || 1));
  const { results } = await env.DB.prepare(
    `SELECT * FROM subscribers${where} ORDER BY created_at DESC LIMIT ${PAGE_SIZE} OFFSET ${(p - 1) * PAGE_SIZE}`,
  )
    .bind(...args)
    .all<Sub>();
  const deleted = url.searchParams.get("deleted");

  const rows = results.map(
    (s) => h`<tr>
<td class="email">${s.email}</td>
<td class="num">${s.created_at.slice(0, 10)}</td>
<td class="hide-sm">${s.app_version ?? "—"}</td>
<td class="hide-sm">${s.locale ?? "—"}</td>
<td>${s.country ?? "—"}</td>
<td class="hide-sm">${s.source ?? "—"}</td>
<td>${s.unsubscribed_at ? h`<span class="tag">Unsubscribed</span>` : "Subscribed"}</td>
<td><details class="del"><summary>Delete</summary>
<form method="post" action="/admin/subscribers/delete">
<input type="hidden" name="email" value="${s.email}"><input type="hidden" name="q" value="${q}"><input type="hidden" name="page" value="${p}">
<button class="danger" type="submit">Delete for good</button></form></details></td>
</tr>`,
  );

  const csvHref = "/admin/subscribers.csv" + (q ? "?q=" + encodeURIComponent(q) : "");
  return html(
    shell(
      "Subscribers",
      "subscribers",
      h`<h1>Subscribers</h1>
${deleted ? h`<div class="note ok" role="status">Subscriber deleted.</div>` : ""}
<div class="toolbar">
<form method="get" action="/admin/subscribers" role="search">
<input type="search" name="q" value="${q}" placeholder="Search by email" aria-label="Search by email">
<button class="plain" type="submit">Search</button>
${q ? h`<a class="button plain" href="/admin/subscribers">Clear</a>` : ""}
</form>
<a class="button" href="${csvHref}">Export CSV</a>
</div>
<section class="card">
${
  results.length
    ? h`<table>
<thead><tr><th>Email</th><th>Signed up</th><th class="hide-sm">Version</th><th class="hide-sm">Locale</th><th>Country</th><th class="hide-sm">Source</th><th>Status</th><th></th></tr></thead>
<tbody>${rows}</tbody></table>`
    : h`<p class="empty">${q ? "No subscribers match that search." : "No subscribers yet."}</p>`
}
</section>
<div class="pager">
<span class="muted">${fmt(count)} ${count === 1 ? "subscriber" : "subscribers"}${pages > 1 ? ` · page ${p} of ${pages}` : ""}</span>
<span class="links">
${p > 1 ? h`<a href="${listUrl(q, p - 1)}">Previous</a>` : h`<span class="disabled">Previous</span>`}
${p < pages ? h`<a href="${listUrl(q, p + 1)}">Next</a>` : h`<span class="disabled">Next</span>`}
</span>
</div>`,
    ),
  );
}

function csvCell(v: string | null): string {
  let s = v ?? "";
  if (/^[=+\-@\t\r]/.test(s)) s = "'" + s; // keep spreadsheets from running cell contents as formulas
  return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
}

async function csv(env: Env, url: URL): Promise<Response> {
  const q = (url.searchParams.get("q") || "").trim().slice(0, 100);
  const [where, args] = searchClause(q);
  const { results } = await env.DB.prepare(`SELECT * FROM subscribers${where} ORDER BY created_at ASC`).bind(...args).all<Sub>();
  const lines = ["email,created_at,app_version,locale,country,source,unsubscribed_at,unsubscribe_url"];
  for (const s of results) {
    lines.push(
      [
        s.email,
        s.created_at,
        s.app_version,
        s.locale,
        s.country,
        s.source,
        s.unsubscribed_at,
        `${url.origin}/unsubscribe?t=${s.unsub_token}`,
      ]
        .map(csvCell)
        .join(","),
    );
  }
  return new Response(lines.join("\r\n") + "\r\n", {
    headers: {
      "Content-Type": "text/csv; charset=utf-8",
      "Content-Disposition": `attachment; filename="tokencast-subscribers-${today()}.csv"`,
    },
  });
}

async function deleteSubscriber(request: Request, env: Env): Promise<Response> {
  const form = await request.formData();
  const email = String(form.get("email") || "");
  const q = String(form.get("q") || "").slice(0, 100);
  const p = parseInt(String(form.get("page") || "1"), 10) || 1;
  const r = await env.DB.prepare("DELETE FROM subscribers WHERE email = ?1").bind(email).run();
  const back = new URL(listUrl(q, p), "http://x");
  if (r.meta.changes) back.searchParams.set("deleted", "1");
  return redirect(back.pathname + back.search, 303);
}

// ---------- announcement ----------

const VERSION_RE = /^\d{1,4}(\.\d{1,4}){0,3}(-[0-9A-Za-z.]{1,20})?$/;

function compareVersions(a: string, b: string): number {
  const pa = a.split("-")[0].split(".").map(Number);
  const pb = b.split("-")[0].split(".").map(Number);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const d = (pa[i] ?? 0) - (pb[i] ?? 0);
    if (d) return d;
  }
  return 0;
}

interface FormValues {
  title: string;
  body: string;
  url: string;
  until: string;
  latest_version: string;
  min_version: string;
}

async function announcementPage(env: Env, url: URL, values?: FormValues, error?: string): Promise<Response> {
  const s = await readSettings(env.DB);
  const a = s.announcement;
  const v: FormValues = values ?? {
    title: a?.title ?? "",
    body: a?.body ?? "",
    url: a?.url ?? "",
    until: a?.until ?? "",
    latest_version: s.latest_version ?? "",
    min_version: s.min_version ?? "",
  };
  const expired = a?.until && a.until < today();
  const live = a
    ? expired
      ? h`This announcement expired on ${a.until}. The app isn't showing it.`
      : h`The app is showing this announcement${a.until ? ` until the end of ${a.until}` : ""}.`
    : "No announcement is set.";
  const saved = url.searchParams.get("saved");
  const flash = saved === "cleared" ? "Announcement cleared." : saved ? "Saved." : "";

  return html(
    shell(
      "Announcement",
      "announcement",
      h`<h1>Announcement</h1>
${error ? h`<div class="note err" role="alert">${error}</div>` : ""}
${flash ? h`<div class="note ok" role="status">${flash}</div>` : ""}
<p class="muted">${live}</p>
<form method="post" action="/admin/announcement" class="card">
<div class="field"><label for="title">Title</label>
<input id="title" name="title" maxlength="60" value="${v.title}">
<div class="hint">Up to 60 characters. Leave the title empty and save to remove the announcement.</div></div>
<div class="field"><label for="body">Message</label>
<textarea id="body" name="body" maxlength="200">${v.body}</textarea>
<div class="hint">Up to 200 characters.</div></div>
<div class="row">
<div class="field"><label for="url">Link (optional)</label>
<input id="url" name="url" type="url" placeholder="https://" value="${v.url}"></div>
<div class="field"><label for="until">Show until (optional)</label>
<input id="until" name="until" type="date" value="${v.until}">
<div class="hint">Shown through the end of this day, UTC.</div></div>
</div>
<div class="row">
<div class="field"><label for="latest_version">Latest version</label>
<input id="latest_version" name="latest_version" placeholder="0.7.0" value="${v.latest_version}"></div>
<div class="field"><label for="min_version">Minimum version</label>
<input id="min_version" name="min_version" placeholder="0.6.0" value="${v.min_version}">
<div class="hint">Versions older than this are asked to update.</div></div>
</div>
<div class="actions">
<button type="submit" name="action" value="save">Save</button>
${a ? h`<button class="plain" type="submit" name="action" value="clear">Clear announcement</button>` : ""}
</div>
</form>
<section class="card"><h2>What the app gets</h2><pre>${JSON.stringify(
        {
          announcement: a && !expired ? a : null,
          latest_version: s.latest_version,
          min_version: s.min_version,
          flags: s.flags,
        },
        null,
        2,
      )}</pre></section>`,
    ),
    error ? 400 : 200,
  );
}

async function saveAnnouncement(request: Request, env: Env): Promise<Response> {
  const form = await request.formData();
  const get = (k: string) => String(form.get(k) ?? "").replace(/\r\n/g, "\n").trim();
  const v: FormValues = {
    title: get("title"),
    body: get("body"),
    url: get("url"),
    until: get("until"),
    latest_version: get("latest_version"),
    min_version: get("min_version"),
  };
  const current = await readSettings(env.DB);
  const write = async (stmts: D1PreparedStatement[]) => {
    await env.DB.batch(stmts);
    invalidateConfigCache();
  };
  const set = (k: string, val: string) =>
    env.DB.prepare("INSERT INTO settings (key, value) VALUES (?1, ?2) ON CONFLICT(key) DO UPDATE SET value = excluded.value").bind(k, val);

  if (form.get("action") === "clear") {
    await write([set("announcement", "")]);
    return redirect("/admin/announcement?saved=cleared");
  }

  const fail = (msg: string) => announcementPage(env, new URL(request.url), v, msg);
  if (charLen(v.title) > 60) return fail("The title is longer than 60 characters.");
  if (charLen(v.body) > 200) return fail("The message is longer than 200 characters.");
  if (!v.title && (v.body || v.url || v.until)) return fail("Add a title, or clear the other announcement fields.");
  if (v.url) {
    let u: URL | null = null;
    try {
      u = new URL(v.url);
    } catch {}
    if (!u || u.protocol !== "https:" || v.url.length > 500) return fail("The link must be a full https:// address.");
    v.url = u.toString();
  }
  if (v.until) {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(v.until) || isNaN(Date.parse(v.until + "T00:00:00Z"))) return fail("The date isn't valid.");
    if (v.until < today()) return fail("That date has already passed.");
  }
  for (const [k, label] of [["latest_version", "Latest version"], ["min_version", "Minimum version"]] as const) {
    if (v[k] && !VERSION_RE.test(v[k])) return fail(`${label} should look like 0.7.0.`);
  }
  if (v.latest_version && v.min_version && compareVersions(v.min_version, v.latest_version) > 0) {
    return fail("The minimum version is newer than the latest version.");
  }

  let announcement: Announcement | null = null;
  if (v.title) {
    const next = { title: v.title, body: v.body, url: v.url || null, until: v.until || null };
    const prev = current.announcement;
    const same =
      prev && prev.title === next.title && prev.body === next.body && prev.url === next.url && prev.until === next.until;
    // A new id makes the app show it again to people who dismissed the old one.
    announcement = { id: same ? prev.id : Math.max(Date.now(), (prev?.id ?? 0) + 1), ...next };
  }
  await write([
    set("announcement", announcement ? JSON.stringify(announcement) : ""),
    set("latest_version", v.latest_version),
    set("min_version", v.min_version),
  ]);
  return redirect("/admin/announcement?saved=1");
}
