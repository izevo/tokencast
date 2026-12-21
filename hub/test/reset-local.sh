#!/usr/bin/env bash
# Wipes every row from the LOCAL dev database (never touches the remote one).
set -euo pipefail
cd "$(dirname "$0")/.."
npx -y wrangler@latest d1 execute tokencast-hub --local --command "
DELETE FROM subscribers; DELETE FROM opens; DELETE FROM rate_limits;
UPDATE settings SET value = '' WHERE key IN ('announcement', 'latest_version', 'min_version');
UPDATE settings SET value = '{}' WHERE key = 'flags';"
