# Free provider list

[`providers.json`](providers.json) is the list of free AI API tiers the TokenCast Router can use. Every TokenCast phone downloads it from this repo at most every 12 hours, so a merged pull request reaches everyone without an app update. The app also ships a copy for its first run.

## Rules for adding a provider

- **An official free tier only.** The provider must give a free API key to anyone who signs up, under its own terms. No shared or scraped keys, browser cookies, web-chat sessions, subscription logins or several accounts per person.
- **OpenAI-compatible.** It must accept `POST {base_url}/chat/completions` with `Authorization: Bearer <key>`.
- **Sources for every number.** Link the provider's own rate-limit or pricing page in your pull request.
- **Conservative `tokens_per_day`.** Use the published daily limit, or published requests a day × about 2,000 tokens. If the provider publishes no daily cap, say so in `limits.notes` and keep the estimate cautious.

## Fields

| Field | Meaning |
| --- | --- |
| `version` | Raise it by one in every change. Phones only take a list with a higher version. |
| `quick_setup` | Provider ids for **Quick setup**: no card, key on one page. |
| `id`, `name`, `color` | Short id (also the model prefix, as in `groq/openai/gpt-oss-120b`), display name, and the colour of its letter mark. |
| `base_url` | Up to and including `/v1` (or the provider's equivalent). `{account_id}` is replaced with an account id the user enters. |
| `signup_url` | The page where the user creates a key. |
| `blurb`, `steps` | One line on what you get, and how to get the key. |
| `trains` | `yes`, `no` or `unknown`: whether free-tier prompts may be used for training. |
| `privacy` | Anything else users should know (regions, evaluation-only use). |
| `tokens_per_day` | Conservative free tokens a day for one key. |
| `limits` | `rpm`, `rpd` (0 when unknown, so the router learns from 429 answers) and a plain-language `notes`. |
| `headers` | Extra request headers the provider asks for. |
| `models` | Best first. `id` as the API expects it, `name`, `context` and `tools` (tool calling works). |

A provider changing its `base_url` is treated with suspicion: phones that already hold a key for it ask the user before sending the key to the new address.
