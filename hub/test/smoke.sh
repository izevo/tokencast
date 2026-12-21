#!/usr/bin/env bash
# End-to-end checks against a running local hub.
#   npx -y wrangler@latest d1 migrations apply tokencast-hub --local
#   npx -y wrangler@latest dev          (in another terminal)
#   bash test/smoke.sh                   (reads ADMIN_TOKEN from .dev.vars)
# Writes test rows (all @example.com / example.org). Run test/reset-local.sh afterwards to wipe them.
set -uo pipefail
cd "$(dirname "$0")/.."

BASE="${BASE:-http://127.0.0.1:8787}"
ADMIN_TOKEN="$(grep -E '^ADMIN_TOKEN=' .dev.vars | cut -d= -f2-)"
RUN="$RANDOM$RANDOM"          # unique per run, so fake IPs get fresh rate-limit buckets
ip() { echo "198.51.$((RUN % 200)).$1"; }
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT

pass=0; fail=0
ok()  { pass=$((pass + 1)); printf '  ok    %s\n' "$1"; }
bad() { fail=$((fail + 1)); printf '  FAIL  %s\n        %s\n' "$1" "${2:-}"; }
check() { # name, expected, actual
  if [[ "$3" == "$2" ]]; then ok "$1"; else bad "$1" "expected [$2] got [$3]"; fi
}
has() { # name, needle, haystack
  if [[ "$3" == *"$2"* ]]; then ok "$1"; else bad "$1" "missing [$2]"; fi
}
hasnt() {
  if [[ "$3" != *"$2"* ]]; then ok "$1"; else bad "$1" "unexpected [$2]"; fi
}

# sub IP JSON -> "status body"
sub() { curl -s -o "$TMP/b" -w '%{http_code}' -X POST "$BASE/v1/subscribe" -H "CF-Connecting-IP: $1" \
          -H 'Content-Type: application/json' --data-binary "$2"; printf ' %s' "$(cat "$TMP/b")"; }

echo "Subscribe"
check "valid email"        '200 {"ok":true}' "$(sub "$(ip 1)" '{"email":"  Alice.Test@Example.COM ","app_version":"0.7.0","locale":"en-US","source":"settings"}')"
check "duplicate email"    '200 {"ok":true}' "$(sub "$(ip 1)" '{"email":"alice.test@example.com","app_version":"0.7.1","locale":"en-US","source":"onboarding"}')"
check "invalid email"      '400 {"ok":false,"error":"invalid_email"}' "$(sub "$(ip 2)" '{"email":"not-an-email"}')"
check "no TLD"             '400 {"ok":false,"error":"invalid_email"}' "$(sub "$(ip 2)" '{"email":"a@b"}')"
check "double dot"         '400 {"ok":false,"error":"invalid_email"}' "$(sub "$(ip 2)" '{"email":"a..b@example.com"}')"
lbl="$(printf 'b%.0s' $(seq 1 60))"
long="$(printf 'a%.0s' $(seq 1 64))@$lbl.$lbl.$lbl.ab.com"   # exactly 254 characters, 64-char local part
check "254 chars accepted" '200 {"ok":true}' "$(sub "$(ip 3)" "{\"email\":\"$long\"}")"
check "255 chars refused"  '400 {"ok":false,"error":"invalid_email"}' "$(sub "$(ip 3)" "{\"email\":\"x$long\"}")"
check "bad JSON"           '400 {"ok":false,"error":"bad_json"}' "$(sub "$(ip 4)" 'nope')"
check "honeypot answers ok" '200 {"ok":true}' "$(sub "$(ip 4)" '{"email":"bot@example.com","website":"http://spam.example"}')"
for n in 1 2 3 4 5; do r="$(sub "$(ip 5)" "{\"email\":\"rl$n@example.org\"}")"; done
check "5th signup from one IP allowed" '200 {"ok":true}' "$r"
check "6th signup from one IP limited" '429 {"ok":false,"error":"rate_limited"}' "$(sub "$(ip 5)" '{"email":"rl6@example.org"}')"
check "other IP still allowed" '200 {"ok":true}' "$(sub "$(ip 6)" '{"email":"bob@example.com","source":"site"}')"
check "GET not allowed"    '405' "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/v1/subscribe")"

echo "Config"
cfg_headers="$(curl -s -D - -o "$TMP/cfg" "$BASE/v1/config")"
has "config 200"           "200" "$(head -1 <<<"$cfg_headers")"
has "cache 60 s"           "max-age=60" "$cfg_headers"
python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); assert set(d)=={"announcement","latest_version","min_version","flags"} and isinstance(d["flags"],dict)' "$TMP/cfg" \
  && ok "config shape" || bad "config shape" "$(cat "$TMP/cfg")"

echo "OAuth relay"
o="$(curl -s -D - -o "$TMP/o" "$BASE/oauth/openrouter?code=ab%20c%26d%3D1%2F%23&state=leak&token=leak")"
check "302"                "302" "$(head -1 <<<"$o" | awk '{print $2}')"
check "only code, encoded" "tokencast://oauth/openrouter?code=ab%20c%26d%3D1%2F%23" "$(grep -i '^location:' <<<"$o" | cut -d' ' -f2- | tr -d '\r')"
has "fallback link"        "Open TokenCast" "$(cat "$TMP/o")"
check "missing code 400"   "400" "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/oauth/openrouter?error=access_denied")"

echo "Privacy"
p="$(curl -s "$BASE/privacy")"
has "privacy contact"      "privacy@aerless.ai" "$p"
has "privacy Cloudflare"   "Cloudflare" "$p"

echo "Admin"
code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
has "login form shown"     'name="password"' "$(curl -s "$BASE/admin")"
check "pages need a session" "303" "$(code "$BASE/admin/subscribers")"
check "CSV needs a session"  "303" "$(code "$BASE/admin/subscribers.csv")"
check "login without Origin refused" "403" "$(code -X POST "$BASE/admin/login" -H "CF-Connecting-IP: $(ip 7)" --data-urlencode "password=$ADMIN_TOKEN")"
check "login from other Origin refused" "403" "$(code -X POST "$BASE/admin/login" -H 'Origin: https://evil.example' -H "CF-Connecting-IP: $(ip 7)" --data-urlencode "password=$ADMIN_TOKEN")"
check "wrong password 401" "401" "$(code -X POST "$BASE/admin/login" -H "Origin: $BASE" -H "CF-Connecting-IP: $(ip 7)" --data-urlencode 'password=wrong')"
login="$(curl -s -D - -o /dev/null -X POST "$BASE/admin/login" -H "Origin: $BASE" -H "CF-Connecting-IP: $(ip 7)" --data-urlencode "password=$ADMIN_TOKEN")"
check "right password 303" "303" "$(head -1 <<<"$login" | awk '{print $2}')"
setc="$(grep -i '^set-cookie:' <<<"$login" | tr -d '\r')"
for attr in "HttpOnly" "Secure" "SameSite=Strict" "Max-Age=604800" "__Host-tc_admin="; do has "cookie $attr" "$attr" "$setc"; done
COOKIE="$(sed -E 's/^[Ss]et-[Cc]ookie: ([^;]+);.*/\1/' <<<"$setc")"
A=(-H "Cookie: $COOKIE")
P=(-H "Cookie: $COOKIE" -H "Origin: $BASE")

ov="$(curl -s "${A[@]}" "$BASE/admin")"
has "overview loads"       "New in the last 7 days" "$ov"
has "overview chart"       '<svg class="chart"' "$ov"
hasnt "no script tags"     "<script" "$ov"
tampered="${COOKIE%?}x"
has "tampered cookie rejected" 'name="password"' "$(curl -s -H "Cookie: $tampered" "$BASE/admin")"

hdr="$(curl -s -D - -o /dev/null "${A[@]}" "$BASE/admin")"
has "CSP header"           "content-security-policy: default-src 'none'" "$(tr 'A-Z' 'a-z' <<<"$hdr")"
has "X-Frame-Options DENY" "x-frame-options: deny" "$(tr 'A-Z' 'a-z' <<<"$hdr")"

list="$(curl -s "${A[@]}" "$BASE/admin/subscribers")"
has "list shows subscriber" "alice.test@example.com" "$list"
hasnt "honeypot not stored" "bot@example.com" "$list"
hasnt "rate-limited not stored" "rl6@example.org" "$list"
has "search hit"           "bob@example.com" "$(curl -s "${A[@]}" "$BASE/admin/subscribers?q=BOB")"
hasnt "search filters"     "alice.test@example.com" "$(curl -s "${A[@]}" "$BASE/admin/subscribers?q=bob")"
has "search miss"          "No subscribers match" "$(curl -s "${A[@]}" "$BASE/admin/subscribers?q=zzz-nobody")"
has "LIKE wildcard escaped" "No subscribers match" "$(curl -s "${A[@]}" "$BASE/admin/subscribers?q=%25")"

csvh="$(curl -s -D - -o "$TMP/csv" "${A[@]}" "$BASE/admin/subscribers.csv")"
has "CSV content type"     "text/csv" "$csvh"
has "CSV attachment"       "attachment; filename=" "$csvh"
check "CSV header"         "email,created_at,app_version,locale,country,source,unsubscribed_at,unsubscribe_url" "$(head -1 "$TMP/csv" | tr -d '\r')"
check "duplicate stored once" "1" "$(grep -c '^alice.test@example.com,' "$TMP/csv")"
has "upsert updated fields" "0.7.1,en-US" "$(grep '^alice.test@example.com,' "$TMP/csv")"

echo "Unsubscribe"
uurl="$(grep '^alice.test@example.com,' "$TMP/csv" | tr -d '\r' | awk -F, '{print $NF}')"
upath="/unsubscribe?${uurl#*\?}"
has "unsubscribe page"     "unsubscribed" "$(curl -s "$BASE$upath")"
check "again is still fine" "200" "$(code "$BASE$upath")"
check "bad token 404"      "404" "$(code "$BASE/unsubscribe?t=AAAAAAAAAAAAAAAAAAAAAAAA")"
unsub_at() { curl -s "${A[@]}" "$BASE/admin/subscribers.csv" | grep '^alice.test@example.com,' | awk -F, '{print $7}'; }
has "marked in CSV"        "Z" "$(unsub_at)"
check "resubscribe 200"    '200 {"ok":true}' "$(sub "$(ip 8)" '{"email":"alice.test@example.com"}')"
check "resubscribe clears unsub" "" "$(unsub_at)"

echo "Announcement"
check "too-long title refused" "400" "$(code -X POST "${P[@]}" "$BASE/admin/announcement" --data-urlencode "title=$(printf 'x%.0s' $(seq 1 61))" -d action=save)"
check "http link refused"  "400" "$(code -X POST "${P[@]}" "$BASE/admin/announcement" -d 'title=Hi' -d 'url=http://example.com' -d action=save)"
check "past date refused"  "400" "$(code -X POST "${P[@]}" "$BASE/admin/announcement" -d 'title=Hi' -d 'until=2020-01-01' -d action=save)"
check "min > latest refused" "400" "$(code -X POST "${P[@]}" "$BASE/admin/announcement" -d 'latest_version=0.7.0' -d 'min_version=0.8.0' -d action=save)"
check "save without Origin refused" "403" "$(code -X POST "${A[@]}" "$BASE/admin/announcement" -d 'title=Hi' -d action=save)"
check "save 303"           "303" "$(code -X POST "${P[@]}" "$BASE/admin/announcement" --data-urlencode 'title=TokenCast 0.8 is out' --data-urlencode 'body=Faster Router & a new model picker.' -d 'url=https://github.com/izevo/tokencast/releases' -d 'until=2099-01-31' -d latest_version=0.8.0 -d min_version=0.6.0 -d action=save)"
cfg="$(curl -s "$BASE/v1/config")"
has "config shows title"   '"title":"TokenCast 0.8 is out"' "$cfg"
has "config shows versions" '"latest_version":"0.8.0","min_version":"0.6.0"' "$cfg"
id1="$(sed -E 's/.*"id":([0-9]+).*/\1/' <<<"$cfg")"
code -X POST "${P[@]}" "$BASE/admin/announcement" --data-urlencode 'title=TokenCast 0.8 is out' --data-urlencode 'body=Faster Router & a new model picker.' -d 'url=https://github.com/izevo/tokencast/releases' -d 'until=2099-01-31' -d latest_version=0.8.1 -d min_version=0.6.0 -d action=save >/dev/null
check "same text keeps id" "$id1" "$(curl -s "$BASE/v1/config" | sed -E 's/.*"id":([0-9]+).*/\1/')"
code -X POST "${P[@]}" "$BASE/admin/announcement" --data-urlencode 'title=TokenCast 0.8.1' --data-urlencode 'body=Bug fixes.' -d latest_version=0.8.1 -d min_version=0.6.0 -d action=save >/dev/null
id2="$(curl -s "$BASE/v1/config" | sed -E 's/.*"id":([0-9]+).*/\1/')"
if [[ "$id2" =~ ^[0-9]+$ && "$id2" -gt "$id1" ]]; then ok "new text gets a new id"; else bad "new text gets a new id" "$id1 -> $id2"; fi
check "clear 303"          "303" "$(code -X POST "${P[@]}" "$BASE/admin/announcement" -d action=clear)"
has "config after clear"   '"announcement":null,"latest_version":"0.8.1"' "$(curl -s "$BASE/v1/config")"

echo "Delete"
check "delete without Origin refused" "403" "$(code -X POST "${A[@]}" "$BASE/admin/subscribers/delete" -d email=bob@example.com)"
check "delete 303"         "303" "$(code -X POST "${P[@]}" "$BASE/admin/subscribers/delete" -d email=bob@example.com)"
hasnt "row gone"           "bob@example.com" "$(curl -s "${A[@]}" "$BASE/admin/subscribers.csv")"

echo "Logout"
lo="$(curl -s -D - -o /dev/null -X POST "${P[@]}" "$BASE/admin/logout")"
has "logout clears cookie" "Max-Age=0" "$lo"

echo "Login lockout"
L=$(ip 9)
for n in $(seq 1 9); do code -X POST "$BASE/admin/login" -H "Origin: $BASE" -H "CF-Connecting-IP: $L" -d password=wrong >/dev/null; done
check "10th wrong attempt locks" "429" "$(code -X POST "$BASE/admin/login" -H "Origin: $BASE" -H "CF-Connecting-IP: $L" -d password=wrong)"
check "right password refused while locked" "429" "$(code -X POST "$BASE/admin/login" -H "Origin: $BASE" -H "CF-Connecting-IP: $L" --data-urlencode "password=$ADMIN_TOKEN")"
check "other IP can still sign in" "303" "$(code -X POST "$BASE/admin/login" -H "Origin: $BASE" -H "CF-Connecting-IP: $(ip 10)" --data-urlencode "password=$ADMIN_TOKEN")"

echo
echo "$pass passed, $fail failed"
[[ $fail -eq 0 ]]
