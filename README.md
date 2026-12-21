<p align="center">
  <img src="docs/media/hero.svg" alt="TokenCast: up to 11.3M free AI tokens a day. 16 free AI providers stream tokens into one phone, behind one key. $0." width="100%">
</p>

<!-- DAILY -->
<h1 align="center">Stop juggling API keys.<br>Your phone is the router.</h1>

<p align="center">
  <b>16 free AI providers. One key. Up to 11.3M free tokens a day<a href="#how-we-count">*</a>. $0.</b><br>
  TokenCast turns an Android phone into an always-on, OpenAI-compatible AI server. One APK, one tap.
</p>

<p align="center">
  <a href="https://github.com/izevo/tokencast/releases/latest/download/TokenCast.apk"><img alt="Download TokenCast.apk" src="docs/media/download.svg" width="400"></a>
</p>

<p align="center">
  <img alt="16 providers" src="https://img.shields.io/badge/providers-16-19E28C?style=flat-square&labelColor=1C1C1E">
  <img alt="2 with no sign-up" src="https://img.shields.io/badge/no_sign--up-2-19E28C?style=flat-square&labelColor=1C1C1E">
  <img alt="Price: $0" src="https://img.shields.io/badge/price-%240-19E28C?style=flat-square&labelColor=1C1C1E">
  <img alt="Android 9 and newer" src="https://img.shields.io/badge/android-9%2B-8A9199?style=flat-square&labelColor=1C1C1E">
  <a href="LICENSE"><img alt="MIT License" src="https://img.shields.io/badge/license-MIT-8A9199?style=flat-square&labelColor=1C1C1E"></a>
  <img alt="Open source" src="https://img.shields.io/badge/open-source-8A9199?style=flat-square&labelColor=1C1C1E">
  <a href="https://github.com/izevo/tokencast/stargazers"><img alt="Star TokenCast on GitHub" src="https://img.shields.io/badge/Star_on_GitHub-1C1C1E?style=flat-square&logo=github&logoColor=white"></a>
</p>

<p align="center">
  <img src="docs/media/screens.png" alt="Four TokenCast screens side by side. Home: tap the core and it's a server. Router: 16 providers behind one key, with a live mesh. Chat: the phone answers when quota runs out. Models: bigger and uncensored models via Aerless AI." width="100%">
</p>

<p align="center">
  <a href="#the-10-keys-and-a-router-config-era-is-over"><b>Why</b></a>&nbsp;&nbsp;·&nbsp;&nbsp;
  <a href="#60-seconds-to-your-first-token"><b>Start</b></a>&nbsp;&nbsp;·&nbsp;&nbsp;
  <a href="#16-providers-one-key"><b>Providers</b></a>&nbsp;&nbsp;·&nbsp;&nbsp;
  <a href="#scan-a-qr-start-coding"><b>CastCode</b></a>&nbsp;&nbsp;·&nbsp;&nbsp;
  <a href="#everything-else-tap-to-open"><b>Details</b></a>
</p>

## The 10-keys-and-a-router-config era is over

Other routers promise free tokens, then hand you a setup guide. This one hands you a button.

<table>
<tr>
<td width="33%" valign="top"><h3>16 → 1</h3><b>One key in. Sixteen providers out.</b><br><sub>Ask for model <code>auto</code>. TokenCast picks a provider that still has free quota.</sub></td>
<td width="33%" valign="top"><h3>0 sign-ups</h3><b>Works before you sign up for anything.</b><br><sub>Kilo Gateway and AI Horde answer the moment the app opens.</sub></td>
<td width="33%" valign="top"><h3>52 tok/s</h3><b>Quota gone? The phone answers.</b><br><sub>Its own model, on the phone: 52 tok/s for one request, 93 tok/s with 4 at once. Measured<a href="#how-we-count">*</a>.</sub></td>
</tr>
<tr>
<td valign="top"><h3>1 tap</h3><b>No desktop. No config file. No terminal.</b><br><sub>Tap the core and the server is up. It restarts itself and updates itself.</sub></td>
<td valign="top"><h3>1 scan</h3><b>Scan a QR. Start coding.</b><br><sub>CastCode finds the phone on its own: USB, Wi-Fi or the internet.</sub></td>
<td valign="top"><h3>$0</h3><b>No card. No subscription. No bill.</b><br><sub>MIT licensed and open source. Runs on a phone you already own.</sub></td>
</tr>
</table>

## 60 seconds to your first token

1. **Install.** On your phone, tap [Download](https://github.com/izevo/tokencast/releases/latest/download/TokenCast.apk) and open the file.
2. **Tap the core.** The server starts and picks a model that fits your phone.
3. **Point any OpenAI client at it.** Tap **Copy address**, use the key from Settings, ask for model `auto`.

```bash
curl http://192.168.1.42:8080/v1/chat/completions \
  -H "Authorization: Bearer sk-tc-your-key" \
  -H "Content-Type: application/json" \
  -d '{"model": "auto", "messages": [{"role": "user", "content": "Hello from my laptop"}]}'
```

## 16 providers. One key.

Two work with no sign-up. The rest take one tap each: tap **Unlock**, copy the key on the provider's page, come back. TokenCast catches it.

<table align="center">
<tr>
<td align="center" width="25%"><b>Google Gemini</b><br><sub>1.1M a day</sub></td>
<td align="center" width="25%"><b>NVIDIA NIM</b><br><sub>500K a day ¹</sub></td>
<td align="center" width="25%"><b>Z.ai GLM</b><br><sub>500K a day ¹</sub></td>
<td align="center" width="25%"><b>Requesty</b><br><sub>400K a day</sub></td>
</tr>
<tr>
<td align="center"><b>Cloudflare Workers AI</b><br><sub>240K a day</sub></td>
<td align="center"><b>Groq</b><br><sub>200K a day</sub></td>
<td align="center"><b>OpenRouter</b><br><sub>100K a day</sub></td>
<td align="center"><b>OrcaRouter</b><br><sub>100K a day</sub></td>
</tr>
<tr>
<td align="center"><b>KiosAPI</b><br><sub>100K a day</sub></td>
<td align="center"><b>SambaNova</b><br><sub>80K a day</sub></td>
<td align="center"><b>Opper</b><br><sub>free, not counted ²</sub></td>
<td align="center"><b>Typhoon</b><br><sub>free, not counted ²</sub></td>
</tr>
<tr>
<td align="center"><b>SEA-LION</b><br><sub>free, not counted ²</sub></td>
<td align="center"><b>Mixlayer</b><br><sub>free, not counted ²</sub></td>
<td align="center"><b>Kilo Gateway</b><br><sub>no sign-up ²</sub></td>
<td align="center"><b>AI Horde</b><br><sub>no sign-up ²</sub></td>
</tr>
</table>

<sub>About 3.3M free tokens a day in published free tiers, each counted once. ¹ ² and the privacy notes for each provider are in the <a href="#full-provider-table">full table</a>.</sub>

## Scan a QR. Start coding.

<a href="https://github.com/izevo/castcode"><img src="https://raw.githubusercontent.com/izevo/castcode/main/docs/media/castcode-mark.svg" alt="CastCode" width="56" align="left" hspace="14"></a>

[CastCode](https://github.com/izevo/castcode) is a terminal coding agent made for TokenCast. Tap **Pair**, point the phone at your terminal, done.

<br clear="left">

```bash
curl -fsSL https://github.com/izevo/castcode/releases/latest/download/install.sh | sh
castcode pair
```

## Everything else (tap to open)

<a id="how-we-count"></a>
<details>
<summary><b>* How we count: the math behind "up to 11.3M"</b></summary>

<br>

**Up to 11.3M free AI tokens a day = about 3.3M from free cloud tiers + 8.0M from the phone itself.**

- **Free cloud tiers: about 3.3M tokens a day** across the keyed providers, each quota counted once. Kilo Gateway and AI Horde need no key and add more, but publish no daily cap, so they count as 0.
- **The phone itself: 8.0M a day.** Measured 93 tok/s with 4 requests at once (Qwen3 0.6B Turbo, OnePlus 9 / Snapdragon 888) × 86,400 s = 8.0M a day, running 24/7.
- **52 tok/s** is one request on the same phone, in the app.
- Faster phones and smaller models go higher.

The cloud figure is the sum of each provider's published free limits (list checked 2026-12-20); limits change.

**How we count:** each provider's quota is counted once and never multiplied by extra accounts or keys, and the phone's speed is measured in the app, not estimated. Every number here is one you can check.

It is "up to" because you reach the daily number only by using every quota in full and keeping the phone serving all day. The number on your own Home screen uses the same free tiers plus your phone's measured speed with the model it is running, so it differs by phone and model (the screenshot above is from an earlier build).

</details>

<a id="full-provider-table"></a>
<details>
<summary><b>Full provider table: limits, cards and privacy notes</b></summary>

<br>

You never manage keys. Tap a provider, copy the key on its page, come back. TokenCast catches the key, tests it and adds that provider's tokens to your total. Keys are encrypted with the Android Keystore and only ever sent to their own provider.

| Provider | About free tokens a day | Card needed? | Notes |
| --- | ---: | --- | --- |
| Google Gemini | 1.1M | No | Gemini Flash and Flash-Lite, 1M-token context. Free-tier prompts may be used for training; not for use in the EEA, UK or Switzerland. |
| NVIDIA NIM | 500K ¹ | No (may ask for a phone number) | Nemotron 3 Ultra, Kimi, GLM and Qwen |
| Z.ai GLM | 500K ¹ | Check at sign-up | GLM Flash models |
| Cloudflare Workers AI | 240K | Check at sign-up | GPT-OSS 120B, Gemma 4, GLM |
| Groq | 200K | No | Very fast GPT-OSS and Qwen |
| OpenRouter | 100K | No | Free Nemotron, GLM and Gemma models |
| SambaNova | 80K | No | GPT-OSS 120B, Gemma 4 |
| Requesty | 400K | No | Free models through one gateway |
| OrcaRouter | 100K | No | Free models through one gateway |
| KiosAPI | 100K | No | Free models through one gateway |
| Opper, Typhoon, SEA-LION, Mixlayer | not counted ² | No | Free tiers with no published daily cap |
| **Kilo Gateway** | not counted ² | **No sign-up** | Works the moment the app opens. Free models may log prompts. |
| **AI Horde** | not counted ² | **No sign-up** | Run by volunteers, slower, tried last. Volunteers' machines see prompts: nothing private. |
| **All 16** | **about 3.3M** | | |

<sub>From [`router/providers.json`](router/providers.json), checked 2026-12-20: each provider's published free limit for one key, or published requests a day × about 2,000 tokens. ¹ NVIDIA and Z.ai publish no daily cap; 500K is our own cautious estimate. ² No published daily cap, so we count 0 rather than guess.</sub>

Phones download that list from this repo every 12 hours, so a new free provider shows up without an app update.

</details>

<details>
<summary><b>Use the API: models, Python, OpenCode</b></summary>

<br>

Any OpenAI client works. Ask for model `auto` to use the router (free cloud tiers first, the phone as backup), `local` to stay on the phone, or a specific cloud model such as `groq/openai/gpt-oss-120b`. `GET /v1/models` lists them all.

```bash
curl http://192.168.1.42:8080/v1/chat/completions \
  -H "Authorization: Bearer sk-tc-your-key" \
  -H "Content-Type: application/json" \
  -d '{"model": "auto", "messages": [{"role": "user", "content": "Hello from my laptop"}]}'
```

```python
from openai import OpenAI

client = OpenAI(base_url="http://192.168.1.42:8080/v1", api_key="sk-tc-your-key")
reply = client.chat.completions.create(
    model="auto",
    messages=[{"role": "user", "content": "Write a haiku about a charging phone"}],
)
print(reply.choices[0].message.content)
```

Supported: `/v1/chat/completions`, `/v1/completions` and `/v1/models`, with streaming and tool calls. Each answer carries an `X-TokenCast-Provider` header naming the provider that wrote it.

**OpenCode config.** **Copy OpenCode config** in the Connect sheet fills in your phone's address, key, current model and context size. Paste it into `opencode.json`:

```json
{
  "$schema": "https://opencode.ai/config.json",
  "provider": {
    "tokencast": {
      "npm": "@ai-sdk/openai-compatible",
      "name": "TokenCast (phone)",
      "options": { "baseURL": "http://192.168.1.42:8080/v1", "apiKey": "sk-tc-your-key" },
      "models": { "qwen3-0.6b-q4_0": { "name": "Qwen3 0.6B", "tool_call": true, "limit": { "context": 16384, "output": 2048 } } }
    }
  },
  "model": "tokencast/qwen3-0.6b-q4_0"
}
```

</details>

<details>
<summary><b>Connect: USB, Wi-Fi, internet and the QR</b></summary>

<br>

- **Same network.** Tap **Copy address** and use it as the base URL of any OpenAI client, with the key from Settings.
- **Internet.** One tap on **Internet** in the Connect sheet opens a tunnel, so the phone answers from anywhere.
- **QR pairing.** Tap **Pair** on Home and point the camera at your terminal. The QR carries every address the phone has, and CastCode uses the first one that answers: USB cable, then Wi-Fi. When your Wi-Fi keeps devices apart (common in offices and hotels), the phone reaches CastCode over the internet instead, with nothing to set up.

The QR holds this phone's address and key. Show it only to your own devices.

</details>

<details>
<summary><b>CastCode: coding on your phone's tokens</b></summary>

<br>

Scan one QR and a coding agent on your computer runs on your phone's tokens. [CastCode](https://github.com/izevo/castcode) is a terminal coding agent built on OpenCode and made for TokenCast.

```bash
curl -fsSL https://github.com/izevo/castcode/releases/latest/download/install.sh | sh
castcode pair
```

In TokenCast, tap **Pair** on Home and point the camera at your terminal.

With providers unlocked, CastCode gets model `auto` and its full agent, coding on free cloud models such as GPT-OSS 120B, Gemini Flash and Nemotron 3 Ultra. In our test the same "hi" took 4 seconds through the router and 54 on a 0.6B phone model. Phone-only coding needs a model of 4B or more for tool calls: Qwen3.5 4B on 8 GB phones, Qwen3.5 9B on 12 GB, Qwen3 Coder 30B-A3B on 24 GB.

</details>

<details>
<summary><b>Watch your tokens move: reading the mesh</b></summary>

<br>

The Router tab is a live map of every request: out to a provider, across to the next one when it is rate limited, and back as tokens.

| You see | It means |
| --- | --- |
| A blue dot leaving the phone | a request going out |
| Dots in a provider's colour coming back | that provider answering, token by token |
| An orange arc between two nodes | a provider ran out, and the next one took over |
| Emerald | this phone answering with its own model |

Nothing on it moves for show: no request, no dots. Each answer also carries an `X-TokenCast-Provider` header naming the provider that wrote it.

</details>

<details>
<summary><b>The phone is the safety net: measured speeds</b></summary>

<br>

Cloud quota used up, Wi-Fi down, on a plane: the model on the phone answers. **52 tok/s measured on a 2021 flagship**, and model `local` keeps a request on the phone from start to finish.

| Phone | Model | Speed | Source |
| --- | --- | --- | --- |
| OnePlus 9 (Snapdragon 888, 2021) | Qwen3 0.6B Turbo | **52 tok/s** one request, **93 tok/s** total with 4 at once | measured in the app |
| Realme 9 Pro+ (Dimensity 920, 2022) | Qwen3 0.6B | **30 tok/s** | measured |
| Realme 9 Pro+ (Dimensity 920, 2022) | mini-coder 1.7B | **9 tok/s** | measured |
| A 2026 flagship (Galaxy S26 class) | not stated | 200+ tok/s | **viewer report, not verified** |

Got a fast phone? In **Models**, tap **Test speed**, then **Copy result**, and [post it here](../../issues/new?title=Speed%20report) so it can go in this table.

</details>

<details>
<summary><b>Chat: context meter, compaction, who answered</b></summary>

<br>

**Chat** runs on the same server, so you can try a model on the phone before connecting anything, and every reply says which model or provider wrote it.

A context meter shows how much of the model's context the conversation has used, and compaction makes room when it fills up, so a long chat keeps going.

</details>

<details>
<summary><b>Models: 22 on the phone, uncensored via Aerless AI</b></summary>

<br>

22 models, from 326 MB for any phone to 30B for 24 GB flagships. **Models** reads your phone's RAM, marks the best pick and warns you before you download something too big. Any other `.gguf` works too: paste a Hugging Face link or import a file.

| Tier | Models | Phone RAM |
| --- | --- | --- |
| **Fast** | Qwen3 0.6B Turbo (326 MB, the fastest) · Qwen3 0.6B · Qwen3.5 0.8B · Gemma 3 1B · Llama 3.2 1B · Qwen2.5 Coder 1.5B · Qwen3 1.7B · mini-coder 1.7B · Qwen3.5 2B | 2 to 6 GB |
| **Balanced** | Qwen3 4B Instruct 2507 · Qwen3 4B · Phi-4 mini 3.8B · Qwen3.5 4B · Gemma 4 E2B | 8 GB |
| **Flagship** | Gemma 4 E4B · Qwen3 8B · Qwen3.5 9B | 12 GB |
| **Big** | Gemma 4 12B · gpt-oss 20B (3.6B active) · Qwen3 30B-A3B Instruct · Qwen3 Coder 30B-A3B | 16 to 24 GB |

Settings has **Cool**, **Balanced** and **Max** presets, plus threads, context length, parallel requests and speculative decoding for answers that repeat text, such as code edits.

**Uncensored models** are listed in **Models** and come via [Aerless AI](https://aerless.ai). They open aerless.ai in your browser and run on Aerless, not on the phone. 18+ only.

</details>

<details>
<summary><b>TokenCast next to a typical desktop router</b></summary>

<br>

Routers that pool free AI tiers already exist. Most want a computer that stays on, a runtime to install, a config file to write and a terminal to keep an eye on.

| | A typical desktop router | TokenCast |
| --- | --- | --- |
| Runs on | a computer you keep switched on | a phone on a charger |
| Install | a runtime, packages and a config file | one APK |
| Add a provider | usually: edit the config, paste a key, restart | tap **Unlock**, copy the key, come back |
| When the free tiers run out | up to you to set up a fallback | the phone's own model answers |
| Start | a terminal command | one tap |

</details>

<details>
<summary><b>Privacy and the honest part</b></summary>

<br>

- **Free tiers are for personal use, and they change.** Groq and Cerebras cut theirs in 2026; the free API tiers at Mistral, GitHub Models and Cerebras are gone. Don't share your key or address with other people.
- **Cloud providers see the prompts they answer.** Gemini's free tier may train on them, and it is not for use in the EEA, UK or Switzerland. Kilo Gateway's free models may log prompts. AI Horde is run by volunteers, and their machines see prompts: nothing private. Model `local`, or **Phone only** on Home, keeps everything on the phone.
- **Your email is optional.** On first open the app asks for an email for update news; Skip works. If you give one, it is stored on our Cloudflare server with app version, locale and country, never sold, and every email has an unsubscribe link. Opening the app adds 1 to an anonymous daily counter, with no ID. [Privacy](https://tokencast-hub.tokencast-hub.workers.dev/privacy).
- **One-tap OpenRouter sign-in** uses OpenRouter's official PKCE flow. Our server only relays the one-time code back to the app; the key is created between your phone and OpenRouter.
- **Small models are small.** A 0.6B model on a phone is good at short answers, summaries, simple edits and tool calls. It is not a frontier model, and neither is anything a phone can hold.
- **The totals are estimates** from published limits and one measured phone. You reach the daily number only by using every quota in full and keeping the phone serving all day.

</details>

<details>
<summary><b>Security</b></summary>

<br>

- Every request needs the API key. TokenCast makes a random one on first launch; replace it in **Settings → API key**.
- The server speaks plain HTTP on your local network. Don't forward its port to the internet; to reach it from outside, use the app's own **Internet** switch or a VPN such as Tailscale or WireGuard.
- Router keys are encrypted with a key held in the Android Keystore and only ever sent to their own provider. If a provider-list update changes a provider's address, the app asks before sending your key there.
- With cloud providers on, a request for `auto` or a cloud model goes to that provider. Model `local`, or **Phone only**, keeps everything on the phone. Chat follows the same rule and says which provider answered.

Found a security problem? Please don't post the details in a public issue: open one asking for a private contact and we will reach out.

</details>

<details>
<summary><b>Install, updates and checking a download</b></summary>

<br>

**Install the APK.** On your phone, tap [Download](https://github.com/izevo/tokencast/releases/latest/download/TokenCast.apk) and open the file. If Android asks, allow installs from your browser. Android 9 and newer.

**First start.** Tap the core. The server starts, and TokenCast picks an offline model that fits your phone's memory and downloads it by itself. It keeps itself running from then on: it restarts the server if it stops, comes back after a reboot, and updates itself from GitHub releases.

**Updates.** TokenCast updates itself from GitHub releases. Android asks once to allow that. With **Update automatically** on, an update installs when no request has come in for 5 minutes; on Android 12 and newer, later updates need no tap at all.

**Check a download.** Run `apksigner verify --print-certs TokenCast.apk` and compare the SHA-256 certificate digest with the one below.

<!-- CERT: release signing certificate SHA-256 goes here -->

</details>

<details>
<summary><b>Keeping it on</b></summary>

<br>

TokenCast is meant for a phone that sits on a charger and does nothing else. It runs in a foreground service with wake and Wi-Fi locks, restarts `llama-server` if it crashes or stops answering, and starts again after a reboot. **Settings → Needs attention** appears whenever battery optimisation or notifications are in the way.

Some phone makers stop background apps harder than stock Android. On Realme, OPPO and OnePlus phones, also open App info → Battery usage, turn on **Allow auto launch**, and lock TokenCast in Recents. [dontkillmyapp.com](https://dontkillmyapp.com) covers other brands.

</details>

<details>
<summary><b>Build from source</b></summary>

<br>

You need JDK 17, the Android SDK with NDK r29 and CMake, and about 2 GB of free disk space.

```bash
git clone --recursive https://github.com/izevo/tokencast.git
cd tokencast
./scripts/build-llama-server.sh           # cross-compiles llama-server into the app's jniLibs
cd android && ./gradlew assembleRelease   # APK lands in app/build/outputs/apk/release/
```

`llama-server` is built for ARMv8.2 with dot-product and FP16, which covers most phones from 2019 on. Set `TOKENCAST_ARM_ARCH` to target something else, such as `armv8.6-a+dotprod+fp16+i8mm`. `scripts/bench.py` tests a running phone from your computer: API checks, prefill and generation speed, tool calls and a long soak run, with temperatures logged over adb.

**Inside the app.** `llama-server` from [llama.cpp](https://github.com/ggml-org/llama.cpp) ships as a native library (`libllama_server.so`) so Android unpacks it somewhere it may run. `ServerService` starts it as a child process, watches its health endpoint and restarts it when needed. The interface is plain Android Views and Kotlin with no extra libraries; the core and the mesh are drawn with AGSL shaders on Android 13 and newer, with simpler fallbacks on older phones.

</details>

<details>
<summary><b>FAQ</b></summary>

<br>

**Is it really free?**<br>
The app is MIT licensed and costs nothing. The cloud tokens come from each provider's own free tier, which is for personal use and can change.

**Will I get 11.3M tokens every day?**<br>
That is the ceiling, which is why it says "up to". You reach it only by using every free quota in full and keeping the phone serving all day. See [how we count](#how-we-count).

**Do I need a computer?**<br>
No. The phone is the server. A computer is only for the apps you point at it.

**Do I need to sign up anywhere?**<br>
No. Kilo Gateway and AI Horde work with no sign-up, and the phone's own model needs no account at all. The other 14 providers each need their own free key, which TokenCast catches when you copy it.

**Does it work offline?**<br>
Yes. Model `local`, or **Phone only** on Home, keeps every request on the phone.

**How fast is the phone's own model?**<br>
52 tok/s for one request and 93 tok/s total with 4 at once, measured in the app with Qwen3 0.6B Turbo on a OnePlus 9 (Snapdragon 888). One viewer reported 200+ tok/s on a 2026 flagship; that report is not verified.

**Who sees my prompts?**<br>
With cloud providers on, the provider that answers sees the prompt. See [Privacy and the honest part](#everything-else-tap-to-open). **Phone only** keeps everything on the phone.

**Which phones run it?**<br>
Android 9 and newer. The bundled server covers most phones from 2019 on, and **Models** picks a model that fits your RAM.

</details>

<details>
<summary><b>Contributing</b></summary>

<br>

**Know a free AI API we're missing, or a limit that changed?** Edit [`router/providers.json`](router/providers.json) and send a pull request with a link to the provider's own limits page. Every TokenCast phone picks the list up within 12 hours. The rules and fields are in [router/README.md](router/README.md).

Bug reports with your phone model and Android version help a lot, and so do measured speeds for models not yet tested on real hardware. For larger changes, please open an issue first.

</details>

<details>
<summary><b>Licence</b></summary>

<br>

TokenCast is released under the [MIT License](LICENSE). It is built on [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT) and bundles the Inter and JetBrains Mono typefaces (SIL Open Font License 1.1). Models are downloaded from their publishers and stay under their own licences, including the Gemma Terms of Use and the Llama 3.2 Community License. Provider names and logos belong to their owners and are used only to identify the services you connect to.

</details>

## Made 100% by Aerless AI

<a href="https://aerless.ai"><img src="docs/media/made-by-aerless.svg" alt="Made by Aerless AI" height="56"></a>

Every line of TokenCast was written by **[Aerless AI](https://aerless.ai)**. Aerless AI also runs a pay-as-you-go, OpenAI-compatible API, including uncensored open-weight models, for when you need bigger models than a phone can hold.

<br>

<h2 align="center">One key in. Sixteen providers out.</h2>

<p align="center">
  <a href="https://github.com/izevo/tokencast/releases/latest/download/TokenCast.apk"><img alt="Download TokenCast.apk" src="docs/media/download.svg" width="300"></a>
</p>

<p align="center">
  <a href="https://github.com/izevo/tokencast/stargazers"><img alt="Star TokenCast on GitHub" src="https://img.shields.io/badge/Star_on_GitHub-1C1C1E?style=for-the-badge&logo=github&logoColor=white"></a>
</p>

<p align="center">
  <a href="https://aerless.ai"><img src="docs/media/tokencast-mark.svg" alt="TokenCast" height="28"></a><br>
  <sub>Made by <a href="https://aerless.ai">Aerless AI</a></sub>
</p>
