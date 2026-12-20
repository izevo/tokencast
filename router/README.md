# Free provider list

[`providers.json`](providers.json) is the list of free AI API tiers the TokenCast Router can use. Every TokenCast phone downloads it from this repo at most every 12 hours, so a merged pull request reaches everyone without an app update. The app also ships a copy for its first run.

## Rules for adding a provider

- **An official free tier only.** The provider must give a free API key to anyone who signs up, or offer free access with no key at all, under its own terms. No shared or scraped keys, browser cookies, web-chat sessions, subscription logins or several accounts per person.
- **OpenAI-compatible.** It must accept `POST {base_url}/chat/completions` with `Authorization: Bearer <key>` (or with no `Authorization` header, for `"auth": "none"`).
- **Sources for every number.** Link the provider's own rate-limit or pricing page in your pull request.
- **Conservative `tokens_per_day`.** Use the published daily limit, or published requests a day × about 2,000 tokens. If the provider publishes no daily cap, use `0` and say so in `limits.notes`: the app only adds up published numbers.

## Fields

| Field | Meaning |
| --- | --- |
| `version` | Raise it by one in every change. Phones only take a list with a higher version. |
| `quick_setup` | Provider ids for **Quick setup**: no card, key on one page. |
| `id`, `name`, `color` | Short id (also the model prefix, as in `groq/openai/gpt-oss-120b`), display name, and the provider's colour (logo tint, quota ring, letter mark). The app shows the logo from `res/drawable/prov_<id>.xml` when it has one, else the letter mark. |
| `short` | Name for tight spots, such as the Router tab's mesh (`Gemini`, `NVIDIA`). Optional. |
| `auth` | `key` (the user brings a free key) or `none` (works with no key: live on first launch, no unlock, and the router sends no `Authorization` header). Missing means `key`. |
| `key_url` | Deep link to the page where the user creates a key. The Unlock button opens it. Falls back to `signup_url`. |
| `key_pattern` | A regular expression for the whole key, such as `^gsk_[A-Za-z0-9]{52}$`. After the user taps Unlock and comes back, the app reads the clipboard once and keeps the text only if it matches. Leave it empty when the format is not documented; the user then taps Paste. |
| `try_last` | `true` puts the provider after every other cloud provider, whatever order the user picked (slow or volunteer-run services). |
| `base_url` | Up to and including `/v1` (or the provider's equivalent). `{account_id}` is replaced with an account id the user enters. |
| `signup_url` | The provider's sign-up or key page. Required, also for `"auth": "none"` (older apps need it). |
| `blurb`, `steps` | One line on what you get, and how to get the key. |
| `trains` | `yes`, `no` or `unknown`: whether free-tier prompts may be used for training. |
| `privacy` | Anything else users should know (regions, evaluation-only use). |
| `tokens_per_day` | Conservative free tokens a day for one key. |
| `limits` | `rpm`, `rpd` (0 when unknown, so the router learns from 429 answers) and a plain-language `notes`. |
| `headers` | Extra request headers the provider asks for. |
| `models` | Best first. `id` as the API expects it, `name`, `context` and `tools` (tool calling works). |

A provider changing its `base_url` is treated with suspicion: phones that already hold a key for it ask the user before sending the key to the new address.

Older apps ignore fields they don't know, so new fields are always optional. An app older than `auth` shows a no-key provider as one that needs a key and never sends it traffic.
