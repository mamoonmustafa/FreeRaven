# FreeRaven architecture

This page follows a message from the chat box to the reply, then covers the pieces around that path. File links
point at the main class for each step.

## 1. A message becomes a reply

```mermaid
sequenceDiagram
    participant UI as ChatScreen
    participant CS as ChatService
    participant AR as AgentRunner
    participant BE as ChatBackend (local / cloud)
    participant G as Tool checks
    participant T as Tool
    UI->>CS: send(text, files, photos)
    CS->>CS: pick model, bot tools, skills; plan context
    CS->>AR: run(AgentRequest)
    loop up to maxSteps
        AR->>BE: stream(system prompt + turns)
        BE-->>AR: text / thinking / finish reason
        alt reply contains a tool call
            AR->>G: check → guardrails → approval → permission
            G->>T: run(args)
            T-->>AR: ToolResult (text, sources, images)
        else plain answer
            AR-->>CS: Finished(answer, sources, steps)
        end
    end
    CS->>UI: live draft every ~150 ms, then the saved message
```

1. **[`ChatService.startReply`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/ChatService.kt)** resolves the
   model (the chat's own pick, then the bot's, then the app default, then the first installed model, then the first
   cloud model). It builds the history, including OCR text from photos. It picks the tools the bot may use (only those
   that can work right now) and the 1–3 skills that match the request, and summarises older turns when the context
   gets full. Replies run in an app-wide scope, so leaving the screen does not stop them.
2. **[`AgentRunner`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/AgentRunner.kt)** is the loop that
   chats and agents share. Each model turn streams. If it ends in a tool call, the tool runs and its result goes back
   as a `<tool_response>` block. It runs one tool per step (small models stay on track) and has a step limit. An
   unreadable call gets one retry with a precise reason. A call that already failed is not run again. "Do rules"
   (fact-check, summary, answer format) cost at most one extra turn, and an optional strict check reviews the answer
   against the guardrails.
3. **[`ToolProtocol`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/ToolProtocol.kt)** is text-based
   tool calling that works with every model. It reads Qwen `<tool_call>{json}</tool_call>`, Qwen3.5
   `<function=…><parameter=…>` XML, Mistral `[TOOL_CALLS]`, fenced or bare JSON, and LFM's Python-style calls. Markup
   is never shown to the user, not even half-received while streaming.

### The system prompt

[`PromptBuilder`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/Rules.kt) always builds it in this order:
built-in safety → your guardrails → your do rules → the bot's persona → skills for this request → today's date →
tools. The date has no time of day, so the prompt only changes once a day; a prompt that changed every minute would
make the on-device model re-read the whole chat. `time_now` gives the exact time.

## 2. Every tool call goes through the same checks

The order is fixed in code (`AgentRunner.execute`), and the model can't skip a step:

1. **Check:** is the capability turned on, and its special access, Shizuku or shared folder in place? See
   [`CapabilityGate.check`](../capabilities/src/main/kotlin/app/freeraven/capabilities/CapabilityGate.kt). This has
   no side effects.
2. **Guardrails:** enforced rules can block the call, or force an approval
   ([`RuleGuardrails`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/Guardrails.kt)). A rule that
   can't be read blocks every tool until it is fixed.
3. **Approval:** `SENSITIVE` always asks; `REVERSIBLE` asks if the setting says so; personal data asks before it
   goes to a cloud model. An approval nobody answers within 2 minutes counts as "no".
4. **Permission:** Android's permission dialog appears only now, after the call was allowed.
5. **Run**, with a per-tool time limit (none for tools that wait for you or for another agent).
6. **Audit:** one entry in the audit log, whatever the outcome (kept 30 days, at most 5000 rows).

Guardrails are parsed without a model
([`GuardrailParser`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/Guardrails.kt)), so the same words
always give the same rule. "Never call anyone between 10 pm and 7 am" becomes `phone_call`, 22:00–07:00, block. The
rule editor shows how a sentence was understood before it is enforced.

### Tool reference

| Tool | Risk | | Tool | Risk |
| --- | --- | --- | --- | --- |
| `web_search`, `web_read`, `web_screenshot` | READ | | `alarm_set`, `timer_start`, `flashlight_toggle` | REVERSIBLE |
| `time_now`, `calculator` | READ | | `apps_launch`, `settings_open`, `maps_navigate` | REVERSIBLE |
| `memory_search` | READ | | `memory_save`, `calendar_create_event` | REVERSIBLE |
| `agent_delegate`, `ask_bot` | READ | | `camera_capture`, `media_control`, `web_open` | REVERSIBLE |
| `contacts_search`, `calendar_read`, `location_get` | READ | | `youtube_search`, `spotify_search`, `telegram_share` | REVERSIBLE |
| `notifications_read`, `sms_read`, `files_search` | READ | | `wifi_set`, `bluetooth_set`, `mobile_data_set`, `settings_write` | REVERSIBLE |
| `gallery_search`, `screen_read`, `device_status` | READ | | `phone_call`, `sms_send`, `whatsapp_send_message` | SENSITIVE |
| `image_generate` | READ | | `screen_act`, `input_inject`, `apps_manage`, `shell_run` | SENSITIVE |

MCP tools are named `mcp_<server>_<tool>`: read-only ones run directly, and every other one asks first.

## 3. Context management for small models

- **Budget:** on-device chats use about 55 % of the context window (4k / 8k / 16k, a setting) for history; cloud chats
  use 60k tokens. [`ContextManager`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/ContextManager.kt)
  folds the oldest turns into a running summary stored with the conversation.
- **Tool shortlist:** only the tools that fit the request (default 6), plus the ones its skills need. Web search,
  time, calculator and memory are always offered when the bot has them.
- **Replay:** llama.cpp keeps one conversation in memory. When the next request continues the same conversation, only
  the new message is processed. After switching chats, regenerating or editing, the history is replayed
  ([`ReplayPlan`](../inference/llm/src/main/kotlin/app/freeraven/inference/llm/LocalChatBackend.kt)).
- **Thinking:** Qwen3 gets `/no_think`; Qwen3.5, Nemotron 3 and LFM2.5 get an empty think block in the reply prefix,
  so replies start at once. A chat's Thinking switch turns this off and shows the thought live.
- **Prompt injection:** chat-template control tokens such as `<|im_start|>` are stripped from message text, so a web
  page or file can't open a fake system turn.

## 4. The on-device engine

- [`LlamaEngine`](../inference/llm/src/main/kotlin/app/freeraven/inference/llm/LlamaEngine.kt) runs every native call
  on one dedicated thread. Generation is pull-based (`nextToken()` in a loop), so stopping is just not asking for the
  next token. Tokens come back as bytes and are decoded to UTF-8 in Kotlin, because a token can end in the middle
  of a character.
- The JNI bridge, [`llama_jni.cpp`](../inference/llm/src/main/cpp/llama_jni.cpp), loads the `armv8.6` ggml CPU
  variant explicitly. The SVE2/SME builds that ggml picks by default crashed on the Snapdragon 8 Gen 3 and are about
  2× slower there, so they are not packaged. Every entry point catches C++ exceptions, because one escaping into
  Java would kill the app.
- The **heat guard** ([`ThermalGuard`](../inference/llm/src/main/kotlin/app/freeraven/inference/llm/Performance.kt))
  adds short pauses between tokens when the phone is very hot and stops cleanly when it is critical. The **speed
  test** picks 4 or 6 threads per model.

### Who may hold RAM

Only one big model is in memory at a time.
[`ModelLifecycle`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/ModelLifecycle.kt) loads the default
chat model when the app opens and keeps it while the app is minimised. It frees the model when the app is closed,
when Android is short of memory, or after an optional idle timer; a running reply finishes first. Image generation
frees the chat model before it loads (`LocalChatBackend.withChatUnloaded`), and the next chat message frees the image
model (`freeBeforeLoading`). The locks are always taken in the order chat → image.

## 5. Agents, tasks and the emergency stop

- [`AgentService`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/AgentService.kt) runs tasks with the same
  `AgentRunner`, stores every step, and builds a report from the answer: summary, findings, sources, steps, and what
  was not verified. Bots hand work over with `agent_delegate`; agents cannot delegate further.
- [`ApprovalBroker`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/AgentService.kt) holds approval
  cards until you answer, in chat, on the task screen, by voice, or from a notification when the app is in the
  background.
- [`RunSupervisor`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/RunSupervisor.kt) drives the red Stop
  bar and the emergency stop. It cancels replies, tasks and picture generation, and denies pending approvals.
  Actions already handed to Android (a sent text) can't be undone, so the task log shows which steps completed.
- A foreground service keeps work alive while anything runs (OxygenOS freezes background apps); **Routines** run
  through WorkManager, also with the app closed.

## 6. Phone capabilities

Each phone tool is a [`PhoneTool`](../orchestrator/src/main/kotlin/app/freeraven/orchestrator/agent/Phone.kt) with a
`CapabilitySpec`: how it works (native API, intent, official API, MCP, accessibility, shell), what access it needs
(none, runtime permissions, notification access, a shared folder, Shizuku), and its risk. Tools that could only fail
are not offered to the model. Anything that opens another app or a permission dialog needs FreeRaven on screen; a
background task then waits (a notification asks you to open the app). Shizuku tools fall back to opening the right
Settings page when Shizuku is not running, and their results are read back, because shell commands report success
even when ignored.

## 7. Image generation (Jeveration)

[`imagegen`](../imagegen) implements Jeveration's text-to-image path
([arXiv 2611.24738](https://arxiv.org/abs/2611.24738)):

1. The prompt goes in Qwen3.5's chat template; a seed makes the random state, which gives 128 decision-token
   embeddings (`decision_embed` ONNX).
2. **One backbone pass** on llama.cpp (`jevForward`): the prompt causal, then the 128 decision tokens bidirectional
   in one micro-batch. Its output is the hidden states after the final norm. The same function takes image embeddings
   and spatial positions, for image-to-image and dense prediction later.
3. The image head (ONNX) gives 128 × 8192 code logits. All 128 codes are sampled at once with Gumbel-max, using noise
   fixed by the seed, so the same seed with an edited prompt changes the picture smoothly.
4. The TA-TiTok decoder (ONNX) turns the codes plus CLIP text features into a 512 × 512 picture.

The seeded RNG and the CLIP tokenizer are unit-tested against reference values. `JeverationEndToEndTest` runs the
whole pipeline on a PC when the model files are available.

## 8. Data

Room database [`FreeRavenDatabase`](../core/data/src/main/kotlin/app/freeraven/core/data/db/FreeRavenDatabase.kt)
(schema v3, exported to `core/data/schemas`, migrations tested). It has tables for bots, conversations and
participants, messages, agents, tasks, reports, memories, rules, skills and skill overrides, capabilities, the audit
log, models and the photo index. API keys and MCP tokens live in Android Keystore-backed storage
([`SecretStore`](../security/src/main/kotlin/app/freeraven/security/SecretStore.kt)), never in the database. The in-app
log (Settings → Logs) records sizes, timings and errors, never the text of your messages.

## 9. Tests

`gradlew testDebugUnitTest` runs about 300 JVM tests, including:
- Room through Robolectric;
- the tool-call parser against every model format;
- the guardrail parser;
- the catalog's pins and checksums;
- the cloud clients against a mock server;
- the MCP client;
- SigLIP and CLIP tokenizers against reference ids;
- the speech segmenter.

`tools/check_android_regex.py` catches regular expressions that desktop Java accepts but Android's ICU engine rejects.
That kind of bug once made every chat reply vanish: the parser failed to initialise on the phone only.
