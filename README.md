<p align="center">
  <img src="docs/media/banner.svg" alt="TokenCast by Aerless AI: your old phone is now an AI server. 30 tok/s on a 2022 mid-range phone, $0 per token, about 2.7M free cloud tokens a day through the Router, runs 24/7." width="100%">
</p>

<p align="center">
  <a href="https://github.com/izevo/tokencast/releases/latest/download/TokenCast.apk"><img alt="Download the APK" src="https://img.shields.io/badge/download-APK-BC82F3?style=for-the-badge&logo=android&logoColor=white&labelColor=1C1C1E"></a>
  <img alt="Android 9 and newer" src="https://img.shields.io/badge/android-9%2B-8D9FFF?style=for-the-badge&labelColor=1C1C1E">
  <img alt="OpenAI-compatible API" src="https://img.shields.io/badge/API-OpenAI--compatible-F5B9EA?style=for-the-badge&labelColor=1C1C1E">
  <a href="LICENSE"><img alt="MIT License" src="https://img.shields.io/badge/license-MIT-64D2FF?style=for-the-badge&labelColor=1C1C1E"></a>
</p>

<p align="center">
  <a href="https://aerless.ai"><img src="docs/media/made-by-aerless.svg" alt="Made by Aerless AI" height="56"></a>
</p>

<p align="center">
  <a href="#get-started"><b>Get started</b></a>&nbsp;&nbsp;&nbsp;&nbsp;
  <a href="#free-tokens-one-key"><b>Router</b></a>&nbsp;&nbsp;&nbsp;&nbsp;
  <a href="#use-it-from-your-computer"><b>Use the API</b></a>&nbsp;&nbsp;&nbsp;&nbsp;
  <a href="#models-and-speed"><b>Models</b></a>&nbsp;&nbsp;&nbsp;&nbsp;
  <a href="#code-with-it-castcode"><b>CastCode</b></a>&nbsp;&nbsp;&nbsp;&nbsp;
  <a href="#build-from-source"><b>Build</b></a>
</p>

<br>

# Stop buying API keys. Your old phone can serve about 2.7M free AI tokens a day.

TokenCast turns the Android phone in your drawer into an always-on AI server: one address, one API key, OpenAI-compatible.
New in 0.6.0, the **Router** pools the free tiers of 7 AI providers behind that one key.
When the free cloud quota runs out, a model on the phone itself answers, so it keeps answering.

**Three steps:** install the APK → paste 3 free keys (about two minutes, no credit card) → point any OpenAI app at the phone.

- **Up to about 2.7M tokens a day.** About 80M a month, about 1 billion a year. [See the math.](#free-tokens-one-key)
- **One key.** Ask for model `auto` and the router picks a provider with free quota left.
- **It keeps answering.** Rate limit? Next provider. Cloud used up? The phone's own model takes over.
- **21 models on the phone**, 0.6B to 30B, matched to your RAM. A 2022 mid-range phone writes about 30 tokens a second.
- **Nothing to install on your computer.** No Node, Docker, Python or config files.
- **Only official free tiers.** No account farming, no cookie scraping, no subscription proxying.

Under the hood is [llama.cpp](https://github.com/ggml-org/llama.cpp)'s `llama-server`, wrapped in an app that is built to stay up for months. It restarts the server when it crashes, comes back after a reboot, and holds off Android's battery saver, so a phone on a charger becomes a quiet, always-on AI box.

<p align="center">
  <img src="docs/media/router.png" alt="The Router tab: about 2.7M free AI tokens a day waiting for your keys, the list of seven free providers, and the Get a free key sheet for Google Gemini" width="100%">
</p>

<p align="center"><sub>The Router tab, new in 0.6.0. Screenshots from the Android emulator.</sub></p>

<p align="center">
  <img src="docs/media/screens.png" alt="TokenCast screens: the server writing at 44.8 tokens per second, a chat reply, the Connect card with base URL and API key, and the model list" width="100%">
</p>

<p align="center"><sub>Server, Chat, Connect and Models. Screenshots from the Android emulator.</sub></p>

## Get started

<p align="center">
  <a href="https://github.com/izevo/tokencast/releases/latest/download/TokenCast.apk"><img alt="Download TokenCast.apk" src="https://img.shields.io/badge/Download-TokenCast.apk-BC82F3?style=for-the-badge&logo=android&logoColor=white&labelColor=1C1C1E" height="44"></a>
</p>

1. On your phone, tap **Download** above and open the file. If Android asks, allow installs from your browser.
2. In TokenCast, open **Models**, download one, and tap **Turn on**.
3. Optional: open **Router**, tap **Quick setup** and paste three free keys (about two minutes).
4. Copy the URL and key from **Connect** into your app, with model `auto`. Done.

## Free tokens, one key

Seven AI providers give away a real free tier. Each is small. Together they add up.

Sign up with each provider and paste your key into TokenCast. Keys are encrypted with Android Keystore and only sent to their own provider.
Then call model `auto`. Each request goes to the first provider with free quota left. On a rate limit the router moves to the next one. When the cloud is out, the phone's model answers.
Usage is counted per provider, per day. Quick setup adds Gemini, Groq and OpenRouter in about two minutes and ends in a card you can share: "1.4M free AI tokens a day from an old phone on a charger".

| Provider | What you get | About tokens a day | Card needed? |
| --- | --- | --- | --- |
| Google Gemini | Gemini Flash and Flash-Lite, 1M-token context | 1.1M | No |
| Groq | Very fast GPT-OSS and Qwen | 200K | No |
| NVIDIA NIM | Nemotron 3 Ultra, Kimi K3.1, Qwen4 | 500K ¹ | No (may ask for a phone number) |
| Z.ai GLM | GLM Flash models | 500K ¹ | Check at sign-up |
| Cloudflare Workers AI | GPT-OSS 120B, Gemma 4, GLM | 240K | Check at sign-up |
| OpenRouter | Free Nemotron, GLM and Gemma models | 100K | No |
| SambaNova | GPT-OSS 120B, Gemma 4 | 80K | No |
| **All 7** | | **about 2.7M** | |

<sub>**The math.** Published free tiers, checked 2026-12-19, at about 2K tokens a request. 2.72M × 30 = about 80M a month. 2.72M × 365 = 993M, about 1 billion a year. These are ceilings: you reach them only by using every quota in full, every day. ¹ NVIDIA and Z.ai publish no daily cap; 500K is our own cautious estimate.</sub>

The app reads the list from [`router/providers.json`](router/providers.json) in this repo, so new free providers show up without an app update. Found one? Send a pull request.

### Code on it with CastCode

[CastCode](https://github.com/izevo/castcode) is our terminal coding agent. Scan one QR code and it codes on the router's free cloud models, with the phone as backup, even when your Wi-Fi keeps devices apart. In our test the same "hi" took 4 seconds through the router and 54 on a 0.6B phone model.

## Why not a desktop router?

| | TokenCast on a spare phone | A router on your computer | Paying per token |
| --- | --- | --- | --- |
| Setup | **Install an APK, paste keys** | Usually Node, Docker or Python, plus config files | Add a card, create a key |
| Cost | **$0 inside the free tiers** | $0 inside the free tiers | Billed per token |
| Works while your laptop is off | **Yes, it is a separate device** | No | Yes |
| When free quota runs out | **The phone's own model answers** | Depends on what else you run | No quota, the bill grows |
| Model quality | Free-tier cloud models, small models on the phone | Free-tier cloud models | The largest models |

TokenCast will not replace a frontier model. It covers the many small jobs that don't need one.

## Why a phone

Most people have a capable computer sitting unused in a drawer. A recent mid-range phone has eight CPU cores and 8 GB of memory, enough to run a small model at reading speed. TokenCast puts it to work.

| | TokenCast on a spare phone | A cloud API | A model on your laptop |
| --- | --- | --- | --- |
| Cost per token | **Nothing** | Billed per token | Nothing |
| Where your prompts go | **Stay on your network** (model `local`) | Sent to the provider | Stay on your laptop |
| Available while your laptop sleeps | **Yes, it's a separate device** | Yes | No |
| Slows down your main computer | **No** | No | Yes, it uses your CPU and RAM |
| Hardware you need to buy | **None, if you have an old phone** | None | None |
| Model quality | 0.6B to 30B on the phone, plus free cloud models through the Router | The largest models | Depends on your laptop |

TokenCast is not trying to replace a frontier model. It's a free, private, always-available model for the many small jobs that don't need one: tab completion, summaries, commit messages, quick questions, tool calls from scripts, and agents that run all night.

## What you get

<table>
<tr>
<td width="33%" valign="top"><b>An always-on server</b><br>A foreground service, a watchdog that restarts <code>llama-server</code> when it stops answering, a restart after reboot, and wake and Wi-Fi locks so it keeps serving with the screen off.</td>
<td width="33%" valign="top"><b>The OpenAI API, unchanged</b><br><code>/v1/chat/completions</code>, <code>/v1/completions</code>, <code>/v1/models</code>, streaming and tool calls. Existing clients work without code changes.</td>
<td width="33%" valign="top"><b>Models in one tap</b><br>21 models from 364 MB to 30B, matched to your phone's RAM, with a built-in speed test. Downloaded straight from Hugging Face, plus import for any <code>.gguf</code> file.</td>
</tr>
<tr>
<td valign="top"><b>Private when you want it</b><br>Model <code>local</code> keeps a request on the phone, and one switch in Router turns the cloud off. Every request needs an API key.</td>
<td valign="top"><b>A live dashboard</b><br>A GPU-drawn orb that reacts to the work, live tokens per second, a one-minute speed graph, memory, temperature and recent requests.</td>
<td valign="top"><b>Tuned for phones</b><br>Pinned to the fast CPU cores, Cool, Balanced and Max presets, speculative decoding for code edits, and a quantized memory cache option for long contexts.</td>
</tr>
</table>

## How it works

<p align="center">
  <img src="docs/media/how-it-works.svg" alt="Your computers send OpenAI API requests with an API key over Wi-Fi to the phone, where the TokenCast app supervises llama-server running a GGUF model. Tokens stream back." width="100%">
</p>

## Use it from your computer

Any OpenAI client works. Use the address and key from the Connect card. Ask for model `auto` to use the Router (free cloud providers first, the phone as backup), `local` to stay on the phone, or a specific cloud model such as `groq/openai/gpt-oss-120b`. `GET /v1/models` lists them all.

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

Each answer from the Router carries an `X-TokenCast-Provider` header that names the provider that wrote it.

### OpenCode

Tap **Copy OpenCode config** on the Connect card and paste it into `opencode.json`. It fills in your phone's address, key, model and context size:

```json
{
  "$schema": "https://opencode.ai/config.json",
  "provider": {
    "tokencast": {
      "npm": "@ai-sdk/openai-compatible",
      "name": "TokenCast (phone)",
      "options": { "baseURL": "http://192.168.1.42:8080/v1", "apiKey": "sk-tc-your-key" },
      "models": { "qwen3-0.6b-q4_0": { "name": "Qwen3 0.6B on my phone", "tool_call": true } }
    }
  },
  "model": "tokencast/qwen3-0.6b-q4_0"
}
```

## Code with it: CastCode

<a href="https://github.com/izevo/castcode"><img src="https://raw.githubusercontent.com/izevo/castcode/main/docs/media/castcode-mark.svg" alt="CastCode" width="72" align="left" hspace="14"></a>

[CastCode](https://github.com/izevo/castcode) is a coding agent for your terminal, built on OpenCode and made to work with TokenCast. One QR code connects them:

<br clear="left">

```bash
curl -fsSL https://github.com/izevo/castcode/releases/latest/download/install.sh | sh
castcode pair
```

In TokenCast, open **Server → CastCode → Scan pairing code** and point the camera at your terminal. CastCode saves the phone as its model, and the phone gets **Open CastCode**, which shows the same coding sessions as your terminal so you can follow along or send prompts from the phone. CastCode comes with a compact agent for small models, six skills and web search built in.

It works even when your Wi-Fi keeps devices apart (common in offices, hotels and some home routers): the phone then reaches CastCode over the internet instead, with nothing to set up.

With providers added in **Router**, pairing gives CastCode the model `auto` and its full coding agent, so it codes on free cloud models such as GPT-OSS 120B, Gemini Flash and Nemotron 3 Ultra, and falls back to the phone when they run out. Without the Router, CastCode uses the phone's own model: keep tasks focused and use 16K context (TokenCast offers to switch when you pair). Tool calls need a model of 4B or more: Qwen3.5 4B on 8 GB phones, Qwen3.5 9B on 12 GB phones, or Qwen3 Coder 30B-A3B on 24 GB phones. The 0.6B model tends to describe code instead of running the tools.

## Watching it work

<img src="docs/media/demo.gif" alt="The orb turns from blue to violet as a request arrives, shows Reading while the prompt is processed, then counts tokens per second as the answer streams" width="280" align="right">

The Server screen shows what the phone is doing at a glance. The orb is grey when the server is off, amber while the model loads, blue when it is ready, and swirls violet and pink while it answers. Speed is counted live from the tokens being written, and a glow runs around the edge of the screen while a request is in progress.

Below the orb are a one-minute speed graph, the phone's memory, temperature and battery, and the last few requests with how much each one read and wrote.

Chat lets you talk to the model on the phone itself, which is handy for checking that a new model works before you connect anything else.

<br clear="right">

## Models and speed

TokenCast now lists 21 models, from 364 MB for any phone up to 30B models for 24 GB flagships. The **Models** tab reads your phone's RAM, marks the **Best for this phone** pick, and warns you before you download something too big to run.

**On flagships it flies.** After our first video, a viewer with a 2026 flagship (Galaxy S26 class) reported **over 200 tokens per second** and asked for bigger models to do real work, like building presentations. That's why the 8B to 30B models below are here. We measured the mid-range numbers ourselves; the flagship number is a viewer report we haven't verified yet. Got a fast phone? Open **Models**, tap **Test speed** on the model you're using, tap **Copy result**, and [post it here](../../issues/new?title=Speed%20report) so it can go in this table.

Speeds below were measured on a Realme 9 Pro+ (Dimensity 920, 8 GB), a 2022 mid-range phone. Recent flagship chips are several times faster.

**Fast, for any phone**

| Model | Download | RAM | Good for |
| --- | --- | --- | --- |
| Qwen3 0.6B | 364 MB | 2 GB+ | Chat and quick tasks. 30 tok/s, measured |
| Qwen3.5 0.8B | 484 MB | 3 GB+ | Newer and smarter than Qwen3 0.6B |
| Qwen3 0.6B (Q8) | 609 MB | 3 GB+ | Same model, more precise |
| Gemma 3 1B | 688 MB | 4 GB+ | Writing |
| Llama 3.2 1B | 737 MB | 4 GB+ | General use |
| Qwen2.5 Coder 1.5B | 1.0 GB | 6 GB+ | Code |
| Qwen3 1.7B | 1.0 GB | 6 GB+ | Smarter answers, still quick |
| mini-coder 1.7B | 1.0 GB | 6 GB+ | Shell-style coding agents. 9 tok/s, measured |
| Qwen3.5 2B | 1.1 GB | 6 GB+ | Best small model for its size |

**Balanced, 8 GB+ phones**

| Model | Download | RAM | Good for |
| --- | --- | --- | --- |
| Qwen3 4B Instruct 2507 | 2.2 GB | 8 GB+ | All-rounder that answers right away |
| Qwen3 4B | 2.2 GB | 8 GB+ | Reasoning; thinks before answering |
| Phi-4 mini 3.8B | 2.3 GB | 8 GB+ | Maths and code |
| Qwen3.5 4B | 2.4 GB | 8 GB+ | Newest 4B |
| Gemma 4 E2B | 2.8 GB | 8 GB+ | Google's phone-first model, natural writing |

**Flagship, 12 GB+ phones**

| Model | Download | RAM | Good for |
| --- | --- | --- | --- |
| Gemma 4 E4B | 4.5 GB | 12 GB+ | Writing, longer answers |
| Qwen3 8B | 4.7 GB | 12 GB+ | Big step up in quality |
| Qwen3.5 9B | 5.0 GB | 12 GB+ | Best for 12 GB phones; good with CastCode |

**Big, 16 to 24 GB phones**

| Model | Download | RAM | Good for |
| --- | --- | --- | --- |
| Gemma 4 12B | 6.3 GB | 16 GB+ | Desktop-class answers |
| gpt-oss 20B | 10.7 GB | 16 GB+ | OpenAI's open model; only 3.6B active, so fast for its size |
| Qwen3 30B-A3B Instruct | 16.2 GB | 24 GB+ | 30B quality at 3B speed |
| Qwen3 Coder 30B-A3B | 16.2 GB | 24 GB+ | The strongest coding model for CastCode |

Any other `.gguf` works too: paste a Hugging Face link or import a file in **Models**.

Small models are good at short answers, summaries, simple edits and tool calls. The 8B to 30B models on a flagship get much closer to hosted models, but none of them replace a frontier model on hard problems.

Settings has three performance presets. **Cool** is gentle enough to run all day, **Balanced** is the default, and **Max** uses every core with a longer memory and will warm the phone up. You can also set threads, context length and how many requests run at once, and turn on speculative decoding, which speeds up answers that repeat text, such as code edits.

## Keeping it on

TokenCast is meant for a phone that sits on a charger and does nothing else. To keep it running:

- The server runs in a foreground service with a wake lock and a Wi-Fi lock, so the screen can be off.
- A supervisor restarts `llama-server` if it crashes or stops answering, and a background job brings the service back if Android stops it.
- It starts again by itself after the phone reboots.
- **Settings → Stay on all the time** walks you through turning off battery optimisation for the app.

Some phone makers stop background apps more aggressively than stock Android. On Realme, OPPO and OnePlus phones, also open App info → Battery usage, turn on **Allow auto launch**, then lock TokenCast in the Recents screen. [dontkillmyapp.com](https://dontkillmyapp.com) has instructions for other brands.

## Honest fine print

- **Free tiers change.** Groq and Cerebras cut theirs in 2026. The free API tiers at Mistral, GitHub Models and Cerebras are gone.
- **Cloud prompts leave the phone.** Model `local` keeps a request on the phone.
- **Gemini's free tier may train on your prompts**, and it is not for use in the EEA, UK or Switzerland.
- **Free tiers are for personal use.** Don't share your key with other people.
- **Speed depends on your phone.** About 30 tokens a second is a Realme 9 Pro+ (2022) with Qwen3 0.6B. A viewer reported 200+ on a 2026 flagship; we have not verified it.

## Security

- Every request needs the API key. TokenCast makes a random key on first launch, and you can replace it in Settings.
- The server uses plain HTTP on your local network. Don't forward its port to the internet. To reach it from outside your home, use a VPN such as Tailscale or WireGuard.
- Turn off **Settings → Network → Reachable on Wi-Fi** to accept connections only from apps on the phone itself.
- Router keys are encrypted with a key held in the Android Keystore and are only ever sent to their own provider. If an update to the provider list changes a provider's address, the app asks before sending your key there.
- With cloud providers on, a request for `auto` or a cloud model goes to that provider. Model `local`, or **Router → Use cloud providers** off, keeps everything on the phone. Chat follows the same rule and says which provider answered.

## Build from source

You need JDK 17, the Android SDK with NDK r29 and CMake, and about 2 GB of free disk space.

```bash
git clone --recursive https://github.com/izevo/tokencast.git
cd tokencast
./scripts/build-llama-server.sh           # cross-compiles llama-server into the app's jniLibs
cd android && ./gradlew assembleRelease   # APK lands in app/build/outputs/apk/release/
```

`llama-server` is built for ARMv8.2 with dot-product and FP16 instructions, which covers most phones from 2019 onwards. Set `TOKENCAST_ARM_ARCH` to target something else, such as `armv8.6-a+dotprod+fp16+i8mm` for newer chips.

`scripts/bench.py` tests a running phone from your computer: API checks, prefill and generation speed, tool calls and a long soak run, with temperatures logged over adb.

### Inside the app

The app ships `llama-server` as a native library (`libllama_server.so`) so that Android unpacks it somewhere it is allowed to run. `ServerService` starts it as a child process with the settings you chose, watches its health endpoint, and restarts it when needed. The interface is plain Android Views and Kotlin with no extra libraries. The orb and the edge glow are AGSL shaders on Android 13 and newer, with a simpler gradient on older phones.

## Contributing

**Know a free AI API we're missing, or a limit that changed?** Edit [`router/providers.json`](router/providers.json) and send a pull request; every TokenCast phone picks the list up within 12 hours, with no app update. See [router/README.md](router/README.md) for the format.

Bug reports with your phone model and Android version are also very useful, along with measured speeds for models not yet tested on real hardware. Pull requests are welcome; please open an issue first for larger changes.

## Credits and license

<a href="https://aerless.ai"><img src="docs/media/aerless-mark.svg" alt="Aerless AI" height="40" align="left" hspace="14"></a>

TokenCast is made by **[Aerless AI](https://aerless.ai)**. Aerless AI also runs a pay-as-you-go, OpenAI-compatible API for when you need bigger models than a phone can hold.

<br clear="left">

TokenCast is released under the [MIT License](LICENSE). It is built on [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT). Models are downloaded from their publishers on Hugging Face and remain under their own licenses, including the Gemma Terms of Use and the Llama 3.2 Community License.

<br>

<p align="center">
  <a href="https://aerless.ai"><img src="docs/media/aerless-mark.svg" alt="Aerless AI" height="28"></a><br>
  <sub>Made by <a href="https://aerless.ai">Aerless AI</a></sub>
</p>
