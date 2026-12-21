#!/usr/bin/env bash
# One-command deploy of TokenCast Hub to Cloudflare (free plan is enough).
#   1. creates the D1 database if it doesn't exist
#   2. writes its id into wrangler.toml
#   3. applies migrations to the remote database
#   4. deploys the Worker with ADMIN_TOKEN uploaded as a secret
#   5. prints the URL
# Needs `npx -y wrangler@latest login` once. The admin password is read from a file
# outside this repo (HUB_ADMIN_FILE, default ../../tokencast-launch/hub-admin.txt).
set -euo pipefail
cd "$(dirname "$0")"

WRANGLER=(npx -y wrangler@latest)
DB_NAME="tokencast-hub"
ADMIN_FILE="${HUB_ADMIN_FILE:-../../tokencast-launch/hub-admin.txt}"
export CI=true   # no interactive prompts from wrangler

say() { printf '\n== %s\n' "$*"; }

[[ -s "$ADMIN_FILE" ]] || { echo "Admin password file not found: $ADMIN_FILE" >&2; exit 1; }
ADMIN_TOKEN="$(tr -d '\r\n' < "$ADMIN_FILE")"
(( ${#ADMIN_TOKEN} >= 16 )) || { echo "Admin password must be at least 16 characters." >&2; exit 1; }

say "Checking Cloudflare login"
"${WRANGLER[@]}" whoami >/dev/null 2>&1 || { echo "Not logged in. Run: npx -y wrangler@latest login" >&2; exit 1; }

db_id() {
  "${WRANGLER[@]}" d1 list --json 2>/dev/null |
    node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s.slice(s.indexOf("[")));const d=j.find(x=>x.name===process.argv[1]);process.stdout.write(d?d.uuid:"")})' "$DB_NAME"
}

say "D1 database"
ID="$(db_id)"
if [[ -z "$ID" ]]; then
  echo "Creating $DB_NAME"
  "${WRANGLER[@]}" d1 create "$DB_NAME" >/dev/null
  ID="$(db_id)"
fi
[[ "$ID" =~ ^[0-9a-f-]{36}$ ]] || { echo "Could not find the id of D1 database $DB_NAME" >&2; exit 1; }
echo "$DB_NAME = $ID"

# Patch database_id in wrangler.toml (the id is not a secret).
node -e '
  const fs=require("fs"); const f="wrangler.toml";
  const s=fs.readFileSync(f,"utf8").replace(/^database_id\s*=\s*".*"$/m, `database_id = "${process.argv[1]}"`);
  fs.writeFileSync(f,s);' "$ID"

say "Applying migrations (remote)"
"${WRANGLER[@]}" d1 migrations apply "$DB_NAME" --remote

say "Deploying"
SECRETS="$(mktemp)"; trap 'rm -f "$SECRETS"' EXIT
chmod 600 "$SECRETS"
ADMIN_TOKEN="$ADMIN_TOKEN" node -e 'process.stdout.write(JSON.stringify({ADMIN_TOKEN:process.env.ADMIN_TOKEN}))' > "$SECRETS"
OUT="$("${WRANGLER[@]}" deploy --secrets-file "$SECRETS" 2>&1)" || { echo "$OUT" >&2; exit 1; }
echo "$OUT" | grep -v -i "admin_token" || true

URL="$(echo "$OUT" | grep -Eo 'https://[A-Za-z0-9._-]+\.workers\.dev' | head -1)"
say "Done"
if [[ -n "$URL" ]]; then
  echo "Hub:            $URL"
  echo "Admin:          $URL/admin"
  echo "Config:         $URL/v1/config"
  echo "OAuth callback: $URL/oauth/openrouter"
  echo "Privacy:        $URL/privacy"
else
  echo "Deployed. Find the URL in the output above or the Cloudflare dashboard."
fi
