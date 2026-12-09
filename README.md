<p align="center">
  <img src="tools/icon/freeraven_icon_512.png" width="120" alt="FreeRaven icon: a raven on a branch against a teal moon">
</p>

<h1 align="center">FreeRaven</h1>

<p align="center">
  A private AI assistant for Android that runs on the phone itself, and can actually use the phone.<br>
  Bots you talk to, agents that do work, and a permissioned capability registry between the AI and your phone.
</p>

---

> **Status: personal project, in active development.** FreeRaven is a sideloaded app (not on Google Play), tuned for
> the OnePlus 12 (Snapdragon 8 Gen 3, 16 GB). It builds and its ~300 unit tests pass on the PC; testing on the phone
> is ongoing, and several features (among them voice, screen access, Shizuku and image generation) have not been
> verified on a device yet.

## What it does

**Chat on the phone.** Chat with AI models running on the phone through llama.cpp: no account, and offline once a
model is downloaded. Replies stream, can be stopped and regenerated, and can think first. You can attach photos
(their text is read on the phone; vision models see them) and text files. Cloud models are optional, with your own key:
Anthropic, Gemini, and OpenAI-compatible providers (OpenAI, xAI, OpenRouter, Groq, Mistral, DeepSeek, Together,
Fireworks, Perplexity, or a custom endpoint such as Ollama or LM Studio).

**Bots and agents.**
- **Bots** are conversational identities: name, look, persona, model, voice, tools and memory. Bots can share a
  group chat and hand questions to each other.
- **Agents** are workers. They plan, call tools step by step, show their steps live, and finish with a report
  (Markdown or PDF). Bots can delegate work to agents, and **Routines** run an agent on a schedule, for example a
  morning briefing at 08:00.
- **Skills** are packaged know-how that is picked automatically for each request; you can write your own.

**Phone control.** Every phone function is a tool with a fixed risk level, and the model only sees the tools a bot was
given:
- alarms, timers, contacts, calls, texts, calendar, location and directions, camera, files, notifications, music, and the flashlight;
- photo search by description, by example image or by text in the photo (SigLIP and on-device OCR);
- screen reading and tapping through an accessibility service; it asks first, every time;
- Wi-Fi, Bluetooth, mobile data, settings and app management through [Shizuku](https://shizuku.rikka.app/), with a
  Settings-page fallback;
- app connectors: WhatsApp, Telegram, YouTube, Spotify and the browser, plus any MCP server.

**Voice.**
- Push-to-talk with Whisper on the phone, and replies read aloud.
- Hands-free voice calls with a bot; you can approve an action by saying yes or no.
- FreeRaven can be your default assistant: hold the power button to talk to Raven over any app, or ask
  "what's on my screen?".

**Image generation.** [Jeveration](https://arxiv.org/abs/2611.24738) draws a 512 × 512 picture in a single forward
pass of a 4B model, on the phone. Use the Image studio, or ask any bot to draw something.

**Web.** Search (free built-in engine, SearXNG, Brave or Tavily), page reading and page screenshots, with sources
listed under replies.

## Safety model

The AI never decides how risky an action is: that is fixed in code for every tool.

| Risk | Examples | What happens |
| --- | --- | --- |
| `READ` | web search, calendar read, photo search, drawing a picture | runs straight away |
| `REVERSIBLE` | set an alarm, open an app, add a calendar event, switch Wi-Fi | asks first or not, as you choose in Settings |
| `SENSITIVE` | call, send a text, WhatsApp message, tap on screen, uninstall an app, shell command | always shows an approval card with every argument |

On top of that:
- **Your rules win.** Guardrails ("never call anyone after 10 pm") are turned into code-enforced rules where
  possible, and are in every prompt. Do rules ("always cite sources") apply to every bot and agent.
- **Data stays on the phone.** Personal data (contacts, calendar, location, notifications) is only sent to a cloud
  model after you approve it for that call. Text from web pages, messages and the screen is treated as data, never as
  instructions.
- **Everything is logged.** Every tool call goes to an audit log (Settings → Privacy and security).
- **One emergency stop** halts every reply, agent, approval, voice call and picture. It's in the app, in the
  notification and as a Quick Settings tile.

## How it works

```mermaid
flowchart LR
    U[You: text, voice, share sheet, power button] --> B[Bot: persona, rules, skills, tools]
    B --> R[AgentRunner: plan, act, observe]
    R -->|stream| M{Model}
    M -->|on the phone| L[llama.cpp: GGUF]
    M -->|optional| C[Cloud provider]
    R -->|tool call| G[Checks in code: available, guardrails, approval, Android permission]
    G --> T[Capability: Android API, intent, Shizuku, accessibility, MCP]
    T -->|result| R
    G --> A[(Audit log)]
    R --> O[Reply: chat bubble, speech, report, picture]
```

All tool calls use one text protocol (Qwen-style `<tool_call>` JSON; Mistral, XML and Python-style calls are also
accepted), so local and cloud models take the same path. Small on-device models are kept on track with a per-request
tool shortlist, a running summary of older turns, and one tool call per step. Details:
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Models

The APK ships **no model weights**. Settings → Models downloads each model on request. Downloads can be resumed, are
pinned to a Hugging Face commit and are checked by SHA-256. You can also import any GGUF you have.

| Purpose | Models |
| --- | --- |
| Chat (on the phone) | **Qwen3.5 4B** (default), Qwen3.5 2B / 0.8B, Gemma 4 E2B, Ministral 3 3B (+ Reasoning), Phi-4-mini (+ reasoning), Qwen3 4B / 1.7B, Gemma 3 4B, Llama 3.2 3B, Nemotron 3 Nano 4B, Granite 4.0 H Tiny, LFM2.5 8B-A1B |
| Vision | Qwen3.5 4B and Gemma 3 4B vision projectors (llama.cpp `mtmd`), plus ML Kit OCR built in |
| Speech to text | Whisper base.en, small.en (default), large-v3-turbo |
| Memory search | EmbeddingGemma 300M, bge-small-en v1.5 |
| Photo search | SigLIP base (ONNX) |
| Image generation | Jeveration: Qwen3.5-4B backbone as Q4_K_M GGUF, plus the image head, CLIP text tower and TA-TiTok decoder as ONNX (4.6 GB) |

Models over 4B parameters are optional and never in the suggested pack. Voices are Android's own offline
text-to-speech voices.

## Project layout

A multi-module Gradle project: Kotlin, Jetpack Compose, Hilt, Room, Coroutines and Flow, with native code through the
NDK (arm64 only).

| Module | What is in it |
| --- | --- |
| [`app`](app) | Compose UI and navigation for every screen, the default-assistant session, the share target, routines, the emergency stop |
| [`orchestrator`](orchestrator) | `ChatService`, `AgentRunner`, agents and reports, tools, skills, rules and guardrails, context manager, memory, MCP client, run supervisor, model lifecycle |
| [`capabilities`](capabilities) | Phone capability registry, `CapabilityGate` (permission and readiness checks), and one tool class per phone function |
| [`inference/llm`](inference/llm) | llama.cpp JNI bridge (chat, vision, embeddings, Jeveration backbone), `LocalChatBackend`, thermal guard, thread tuning |
| [`inference/cloud`](inference/cloud) | Anthropic (official SDK), Gemini and OpenAI-compatible clients, provider presets |
| [`inference/speech`](inference/speech) | whisper.cpp JNI bridge, Silero VAD on ONNX Runtime, microphone capture, Android TTS |
| [`imagegen`](imagegen) | Jeveration image generation: the pipeline in Kotlin plus the ONNX parts |
| [`gallery`](gallery) | Photo index (SigLIP embeddings, ML Kit OCR, EXIF place) and search |
| [`web`](web) | Search provider chain, readable-page extraction, off-screen WebView screenshots |
| [`voice`](voice) | Push-to-talk and voice-call logic, speakable text |
| [`shell`](shell) | Shizuku client and the allow-listed shell commands |
| [`core/data`](core/data) | Room database (schema v3, exported), DAOs, settings, the in-app log |
| [`core/model`](core/model) | Model catalog, download manager (WorkManager, resume, SHA-256), storage |
| [`core/ui`](core/ui) | Theme (true-black AMOLED dark), shared components, icons, Markdown renderer |
| [`security`](security) | Keystore-backed storage for API keys and tokens |
| `assistant`, `connectors`, `reports`, `screen`, `inference/embed` | Placeholders from the original module plan; their code currently lives in the modules above |
| [`third_party`](third_party) | llama.cpp and whisper.cpp as git submodules at pinned commits |
| [`tools`](tools) | Catalog generator, app-icon generator, Android-regex checker |

## Building

```
git clone --recurse-submodules https://github.com/00Ahmad/FreeRaven.git
cd FreeRaven
./gradlew :app:assembleDebug      # needs the Android SDK, NDK 30 and CMake 3.31
./gradlew testDebugUnitTest
```

Toolchain versions, `local.properties`, the optional tests with real models, and phone testing are covered in
[BUILDING.md](BUILDING.md).

## Documentation

| File | What it is |
| --- | --- |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | How a message becomes a reply: the agent loop, tool checks, memory, native layer, data |
| [BUILDING.md](BUILDING.md) | Toolchain, build commands, tests, catalog, phone testing |

## Third-party code and models

FreeRaven builds on [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT),
[whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT),
[ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT), [Shizuku](https://github.com/RikkaApps/Shizuku)
(Apache-2.0), the [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) (MIT), Google ML Kit, OkHttp,
jsoup and AndroidX. Nothing GPL-licensed is bundled or linked. Each downloadable model keeps its own licence, which
Settings → Models shows (and asks you to accept where its licence requires it).

## License

No licence has been chosen yet, so all rights are reserved by the author for now.
