# TokenCast Hub

A small Cloudflare Worker with a D1 database that backs the TokenCast app: update-email signups, the config the app fetches when it starts, the OpenRouter sign-in relay, and a private admin dashboard. It runs on Cloudflare's free plan.

## Endpoints

| Route | What it does |
|---|---|
| `POST /v1/subscribe` | `{email, app_version, locale, source}` → `{ok:true}`. Validates and lowercases the email, ignores bots that fill the hidden `website` field, allows 5 requests a day per IP (stored only as a keyed hash), and upserts the row. Errors: `400 invalid_email`, `400 bad_json`, `429 rate_limited`. |
| `GET /v1/config` | `{announcement:{id,title,body,url,until}\|null, latest_version, min_version, flags:{}}`, cached for 60 s. Adds one to the day's anonymous open count. |
| `GET /oauth/openrouter?code=…` | `302` to `tokencast://oauth/openrouter?code=<code>`. Only `code` is passed on. The response body is a small "Open TokenCast" page for browsers that can't follow the redirect. |
| `GET /unsubscribe?t=…` | Marks the subscriber unsubscribed and shows a confirmation. `POST` works too, for one-click unsubscribe in mail clients (RFC 8058). |
| `GET /privacy` | Plain privacy page. |
| `/admin` | Dashboard: overview, subscribers (search, delete, CSV export), announcement and versions. |

`until` is a date (`YYYY-MM-DD`); the announcement is served through the end of that day, UTC. Saving the announcement form gives it a new `id` whenever its title, message, link or date changes, so the app can show it again to people who dismissed the old one. Changing only the version fields keeps the id.

The CSV export has an `unsubscribe_url` column for each subscriber, ready to put into update emails.

## Security

- Admin login compares the password with the `ADMIN_TOKEN` secret in constant time. The session is an HMAC-signed cookie (`__Host-tc_admin`, HttpOnly, Secure, SameSite=Strict, 7 days) whose key is derived from `ADMIN_TOKEN`; changing the secret signs everyone out.
- 10 failed logins per IP per hour locks that IP out for the rest of the hour.
- Every admin `POST` must carry an `Origin` header that matches the hub.
- Every response sets a CSP with no script sources at all (the dashboard uses no JavaScript), `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy: no-referrer` and HSTS.
- Raw IPs are never stored. Rate-limit rows hold an HMAC of the IP and expire after their window.

## Deploy

```sh
npx -y wrangler@latest login      # once
bash hub/deploy.sh
```

`deploy.sh` creates the `tokencast-hub` D1 database if it's missing, writes its id into `wrangler.toml`, applies the migrations remotely, deploys with `ADMIN_TOKEN` uploaded as a secret, and prints the URL. The admin password is read from `../../tokencast-launch/hub-admin.txt` (outside this repo); set `HUB_ADMIN_FILE` to use another file. Run it again any time to ship changes.

If the Cloudflare account has never used workers.dev, register a subdomain in the dashboard (Workers & Pages) first.

After the first deploy, use `<hub URL>/oauth/openrouter` as the OpenRouter callback URL in the app.

## Local development

```sh
cd hub
cp .dev.vars.example .dev.vars    # then set ADMIN_TOKEN (16+ characters)
npm install                       # only for the type check
npm run migrate:local
npm run dev                       # http://127.0.0.1:8787
npm test                          # end-to-end checks against the dev server
bash test/reset-local.sh          # wipe the local database
npm run check                     # TypeScript
```
