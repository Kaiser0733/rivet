# Rivet limits: auto-detector audit and unified design

Research/design only. No production code, commit, branch, or version change was made.

The brief names `provider/ModelCapabilityLearning.kt`; that file does not exist in this tree. Capability learning lives in `VisionCapability.kt`, `InputCapability.kt`, and `ModelLimitLearningPolicy.kt`. This design treats those as one system.

## Part 1 — Every auto detector

| Detector | What it decides | Code | How it learns | Worst silent degradation |
|---|---|---|---|---|
| Input-window resolution | Final context window and source | `provider/ModelLimits.kt` `ModelLimits.resolve` | Precedence: manual > learned > provider metadata > known table > usage floor > 32,768 default | A guessed, catalog, or usage-floor number becomes the compaction ceiling. Wrong semantics (input-only vs total) also under-plan. Compaction happens with no error to explain it. |
| Usage floor | Raises an assumed/table window from a successful request's reported input | `ModelLimitLearningPolicy.observeUsage`, `ModelLimits.withUsageFloor` | Successful request usage; jumps to the next standard tier (16K…1M) | The trigger sits below the observation, so the next tier can never be proved. A reported 100K raises the tier to 131,072, whose ~7/8 trigger is ~100,800: the very next turn compacts around the size that just succeeded. Without provider usage, estimated usage is deliberately not fed in, so the floor never moves. |
| Overflow evidence parser | Turns a provider error into `reportedLimit` + `attempted` | `provider/ModelLimits.kt` `ModelLimitEvidence`, `provider/Http.kt` `httpError`, `isContextOverflow` | Regex families for OpenAI, Anthropic, Gemini, plus a generic "maximum … tokens" fallback | The generic fallback can capture an unrelated maximum. Input-only errors, total-window errors, and per-request gateway caps are not distinguished. A wrong number is then persisted and lowers planning forever. |
| Learned context cap | Lowers the window after an overflow | `ModelLimitLearningPolicy.observeContext` | Error-driven: first hit provisional 24 h, second consistent hit 90 days; manual guarded; must be lower than the current belief | One transient or misclassified 400 can shrink a correct window for a day or 90 days. The user sees repeated compaction, not the bad observation. |
| Learned output cap | Lowers the requested output limit | `ModelLimitLearningPolicy.observeOutput` | Error-driven, downward only, 90 days | A false output-limit parse silently truncates future answers. There is no same-turn retry: `AgentLoop` records the cap and rethrows. |
| Output planning | Value put on the wire | `ProviderConfig.requestOutputLimit`, `openRouterOutputCeiling`, `anthropicOutputCeiling` + `ModelLimits` output branch | Manual > learned > provider > table > local derivation | A conservative derived cap (OpenRouter's 1/3 window, 12K cap) silently limits answer length. Known-table output is withheld on generic compatible endpoints, which is safe but can under-use a model. |
| Pre-compaction trigger | When to compact automatically | `agent/ContextBudget.kt` `assess`; `chat/ContextPreparation.kt` | ~7/8 of `(window − output reserve)`, plus a learned per-turn cap | It trusts whatever `resolve()` returned, including defaults, catalog rows, and usage floors. This is the early-compaction mechanism. |
| Per-turn learned prompt cap | Caps the compaction target for the rest of the current turn | `chat/ContextPreparation.kt` `learnedPromptCap`, set by `ChatViewModel` / `WorkerRunner` from `observeContext` | Error-driven; only this turn, then the persisted context cap takes over next turn | `ContextPreparation.mergeCheckpoint` calls `ContextBudget.assess` without this cap, so the summarization request can still be sized against the old, wrong window and fail. |
| Session byte trigger | Compacts independently of the model window | `chat/ContextPreparation.kt` `projectionTriggerBytes`; `storage/AgentSessionCodec.kt` | Serialized messages ≥ 7/8 of 512 KiB | A 1M-window model compacts at ~448 KiB (~150K tokens) regardless of its real window. The 512 KiB value is not a storage-format limit (see Part 3). |
| `/models` metadata extraction | Provider-published context, output, vision, modalities | `OpenAiCompatibleClient.extractModelContextWindow/OutputLimit`, `selectListedModel`, `withMatchedLimits`; `AnthropicClient`; `GeminiClient`; `ChatGptPlanClient` | Authoritative only when the endpoint actually returns explicit fields | Arbitrary gateways publish arbitrary fields. An input-only cap can be stored as a total window; a stale snapshot can beat a newer error; `max_tokens` may be an output limit, a context limit, or a legacy alias. Wrong values silently under-plan. |
| Known-model table | Static fallback limits | `provider/KnownModelLimits.kt`, `app/src/main/resources/model-limits.tsv`, `scripts/generate_model_limits.py` | Bundled models.dev snapshot; canonical `*` row uses the smallest context/output across providers; normalized collisions are rejected as ambiguous | A custom alias, an ambiguous normalized id, a missing provider-scoped row, or a stale canonical minimum falls back to 32K. The model is confidently compacted at a fraction of its real window. |
| Model identity matching | Which catalog row's limits to attach | `provider/ModelIdNormalizer.kt` `matchListed` | Exact id first, then normalization; rejects different limits | A decoration/owner/date match can attach the wrong model's metadata. The guard catches differing limits but not a same-limit different snapshot. |
| Vision support | Whether images may be sent | `provider/VisionCapability.kt` `assess`, `learn`, `shotAttachment` | Manual > metadata > learned > table > family regex; error-driven learning | `Unknown` silently drops `browser_shot` attachments before the request, while the chat path treats `Unknown` as supported. A generic 400 containing "image" marks the model text-only for 90 days, so later screenshots are stripped. |
| Image-count cap | How many video frames/images may be sent | `VisionCapability.learnedImageCap`, `imageCountRejection`, `ProviderVisionAttachments.prepare` | Error-driven: one retry at 8, successful count becomes the cap | The detector only fires above 8 images and only understands the hard-coded retry target. A provider limit of 4 never becomes a cap. A false count match makes later videos sample fewer frames with no notice. |
| Input modalities | Audio / video / PDF support | `provider/InputCapability.kt` `resolve`, `learn`, `rejectedInput`; `GeminiClient` | Manual > metadata > learned > table > family regex; Gemini 400s teach support | A transient 400 that names "audio" or "document" can turn that modality off for 90 days. Attachments are then silently omitted. |
| Reasoning support | Which effort levels are offered/sent | `ProviderConfig.offeredReasoning`, `openAiSupportsReasoning`, `anthropicThinkingMode`; `Http.isUnsupportedReasoningError`; `ChatViewModel` fallback notice | Name/metadata guesses; error produces a user-facing downgrade choice, not a persisted observation | Non-default Anthropic-compatible endpoints are guessed as unsupported and all levels except Default are hidden. A custom model that does reason never shows the control. That is silent feature loss. |
| Tool support | Whether the endpoint accepts tool definitions | None | Always sent; rejection is a generic error | A loud 400 per turn, no capability learning and no fallback. It does not silently degrade, but it dead-ends. |
| Local GGUF context | Local training context and device ceiling | `local/GgufMetadata.kt`, `LocalLimitPolicy`, `LocalModelManager` | Authoritative GGUF metadata; device budget clamp; manual cannot raise the physical ceiling | A truncated/malformed header falls back to the device budget. That can under-plan, but it is bounded by physical reality and fails locally/loudly, not at a remote provider. |
| Honesty layer | Whether a number is shown as measured or assumed | `ResolvedModelLimits.windowIsGuessed/inputIsTrusted`, `trustedInputLimitTokens`, `chat/ContextMeter`, `ui/provider/ProviderEditor` | Derived from source | `KnownTable` is reported as trusted, and every non-default source (catalog, usage floor, learned, provider) gets the same "auto-detected" placeholder. A guess is presented as fact; the meter shows a percentage for a window nobody verified. |

Fixed product constants (`MAX_VIDEO_BYTES`, `MAX_VIDEO_FRAMES`, `MAX_INLINE_MEDIA_BYTES`, tool-result caps) are not model detectors and are outside this audit.

### Key findings

1. **The stranding loop is real and is wider than the default.** The usage floor raises a fake window to a tier, then the 7/8 trigger prevents ever reporting enough usage to reach the next tier. A successful 100K request becomes a 131,072 window and a ~100,800 trigger. The next long turn compacts at the size that just worked.
2. **The byte trigger is a second, independent early-compaction system.** It is not protecting SQLite or DataStore; it is a self-imposed 512 KiB projection target.
3. **Capability learning can remove features on a guess or a transient error.** Vision and input learning are 90-day negative caches fed by broad 400 matching. `Unknown` vision is handled two different ways in two call paths.
4. **The honesty flag is too narrow.** Only `Default` and `UsageFloor` are marked guessed. A canonical catalog row and a provisional error cap are treated as facts.

## Part 2 — What the field does

From memory, not web access. Treat exact thresholds as soft evidence; the API-shape claims marked **verifiable in this repo** are stronger because the parsers and tests here encode them.

| Tool / layer | Context-window source for an unknown model | Error-driven learning |
|---|---|---|
| OpenCode | models.dev/provider catalog; explicit per-model config for unknown models; auto-compaction based on that number | I do not know of per-endpoint rejection learning. The common pattern is a user-supplied override. |
| Aider | LiteLLM/model registry plus explicit `--context-window`; unknown models need a manual value | No closed-loop per-endpoint learning; the context setting is configuration. |
| Cline / Roo Code | Per-provider model info and a user-editable context window; auto-condense near a percentage of it | Error handling exists, but I cannot verify a persistent per-model learned cap. Treat claims of sophisticated probing as folklore. |
| Continue | Model config `contextLength` / provider registry | Configuration-first; no universal probe. |
| LiteLLM | `model_prices_and_context_window.json` with `max_input_tokens`/`max_tokens`, plus proxy model config | Proxy can expose model info, but it is still catalog/config data, not a probe. |
| models.dev | Community catalog: `limit.context`, `limit.output`, modalities, cost | Static data, not a runtime detector. Different providers commonly disagree for the same model id. |
| hermes-agent / dsh | The repo's own comment describes a threshold ratio (~.8) plus 64K headroom | That is a compaction policy, not a way to discover an unknown window. |

The practical lesson: mature tools mostly **configure or catalog** unknown models and **compact conservatively**; they do not reliably learn a true endpoint limit from errors. Rivet can do better, but should not pretend the industry has solved it.

### What provider `/models` actually publishes

| Provider family | Typically present | Usually absent / unreliable |
|---|---|---|
| OpenAI | `id`, `object`, `created`, `owned_by` | Context window, output limit, vision (older endpoints: none of these) |
| Anthropic | `id`, `display_name`, `created_at`, `type`; newer metadata may add `max_input_tokens`, `max_tokens`, and `capabilities.thinking` (**verifiable in this repo's parser**) | Consistent semantics across versions; custom-compatible proxies may omit everything |
| Gemini | `name`, `displayName`, `inputTokenLimit`, `outputTokenLimit`, `supportedGenerationMethods` | Input-vs-total semantics; modality truth is often omitted |
| OpenRouter | `context_length`, `top_provider.context_length`, `max_completion_tokens`, `architecture.input_modalities` (**verifiable in parser**) | Agreement between the top-level and route-level numbers |
| vLLM / SGLang | Usually just `id`; sometimes `max_model_len` | Output limit, modalities |
| llama.cpp server / Ollama / NVIDIA NIM | Usually just `id` (Ollama's native API is different) | Any token limit |
| Custom gateways | Anything, if the operator added it | Any guarantee of shape or freshness |

The parser in `OpenAiCompatibleClient` already accepts a wide union of field names. That breadth is useful, but it also means a gateway can accidentally match the wrong field. Metadata must be treated as **published for this endpoint**, not as universal model truth.

### Error-driven learning in practice

Real shapes that carry a true limit:

- OpenAI: `This model's maximum context length is 128000 tokens. However, your messages resulted in 132000 tokens.`
- Anthropic: `prompt is too long: 213462 tokens > 200000 maximum`
- Gemini: `The input token count (213462) exceeds the maximum number of tokens allowed (200000).`
- vLLM: `This model's maximum context length is 4096 tokens. However, you requested 5000 tokens (4000 in the messages, 1000 in the completion).`
- Output limit: `max_tokens is too large: 64000. This model supports at most 16384 completion tokens.` or `max_tokens: 64000 > 8192`.
- OpenRouter/gateways: often pass through one of the above, sometimes with the route's lower cap.

What the error usually means:

- Two numbers: one is the attempted size and one is the true ceiling. The true ceiling is often the smaller, but the message order varies. Parse the wording, not the position.
- "prompt too long" and "input token count" are input-side; "maximum context length" may be a total window. The difference changes the output reserve.
- A 413 is usually bytes, not tokens. A 429 is rate/quota, not a window. A 400 mentioning images/tools/reasoning is a capability error, not a context number.
- Some gateways report a **per-request cap** lower than the model's architecture. For that endpoint, it is still the true usable limit.
- Plenty of endpoints return a number-free "context too long". That is not learnable; it must be reduced once and not cached as a fake number.

Verifiable vs folklore:

- Verifiable: the error strings covered by `ModelLimitEvidenceTest`; the catalog fields in the parser; the generated models.dev table; this repo's `image` screening / count errors.
- Folklore: "`/models` always tells the window"; "a `-32k` suffix is the context"; "chars/4 is fine"; "all routes of a model have the same limit"; "a 400 mentioning the model names the model limit"; "1M model means 1M usable input after output reserve".

## Part 3 — One limits system

### Invariants

1. A number that is not verified for **this provider + endpoint + model** may be displayed, but never triggers pre-emptive compaction, output throttling, or feature stripping.
2. Manual wins. A verified rejection is the only thing allowed to lower a published/table value; it never raises and never touches manual.
3. Unknown means send the real request. The first real rejection is the discovery event. The retry happens in the same turn.
4. Every observation is scoped, dated, and invalidatable. No global "model X is 32K" fact derived from one route.
5. The UI says which kind of number it is showing, or says "unknown".

### Resolution order

Default provenance order, as requested:

1. **Manual** — exact model setting; always wins, with a warning if below a known provider value.
2. **Provider-published** — metadata fetched from this exact base URL + model; explicit context/output fields and known semantics.
3. **Curated table** — provider-scoped row first; canonical models.dev row as a hint. For a custom/gateway endpoint, a canonical row is not evidence about that endpoint.
4. **Learned-from-error** — a parsed hard rejection.
5. **Usage floor** — a lower bound from a successful request, never a full window.
6. **Default** — 32,768 display sentinel, explicitly unknown.

Two refinements make this consistent with "never degrade on a guess":

- A **verified rejection** is a measurement, not a guess. If it is lower than a published/table value, it becomes a hard ceiling: `effective = min(provenance value, verified cap)`, except under manual. Without this, the cached cap would be ignored and every turn would fail again. A provisional (single, unconfirmed) rejection does not get this promotion; it is used only for the same-turn retry.
- A **canonical table row for a custom endpoint** is `HINT`, not `KNOWN`. It can label the editor, but `preCompactAllowed = false`. A provider-scoped row for a first-party host is `KNOWN` and may pre-compact.

This yields the requested order in practice: manual > published > curated > learned > default, with the verified-cap exception that is required by "teach the true limit—once—then cache it".

### What may pre-compact

| Winning source | Pre-compact? | UI label |
|---|---|---|
| Manual | Yes | Manual |
| Provider-published, exact endpoint | Yes | From provider |
| Curated, provider-scoped / first-party | Yes | Catalog (scoped) |
| Verified rejection cap | Yes | Learned from provider limit |
| Curated canonical row for a custom endpoint | **No** | Catalog estimate — not verified for this endpoint |
| Provisional rejection | No (same-turn retry only) | Learning… |
| Usage floor | **No**; show "at least N tokens used successfully" | Lower bound, not a window |
| Default | **No** | Window unknown — Rivet will learn it |

`ContextBudget.assess` must expose `preCompactAllowed` and `windowKnown`; the 7/8 trigger is computed only when `preCompactAllowed` is true. `shouldCompact` stays false for unknown/canonical/floor. `needsReduction` is reserved for the forced retry after a real rejection, not for proactive planning.

### Unknown-model send path

1. Resolve the window as unknown. Do not compact to 32K or to a catalog row.
2. Build and send the real request with the full prompt, tools, images, and output setting that the user's configuration permits.
3. If the provider accepts it, record only the reported usage as a lower bound (and, if it reports > 1M, expand the display floor). Publish no invented window.
4. If the provider rejects it with a hard context/output/capability error, run the learning flow below.
5. If there is no error, the user sees a normal turn. The meter says "~N tokens used · window not known yet", not "100% of 32K".

This is the one behavioral reversal: not compacting early is the point. A model that accepts 1M tokens will actually receive them.

### Learning flow

`LimitObservation` (persist inside `ProviderConfig`, keyed by provider id + normalized base URL + exact model id):

```
kind: CONTEXT | OUTPUT | IMAGE_COUNT | VISION | INPUT(modality) | REASONING | TOOL
value: Int? / Boolean
semantics: INPUT_ONLY | TOTAL | UNKNOWN
source: VERIFIED_ERROR | PROVISIONAL_ERROR | METADATA | TABLE | MANUAL | USAGE_FLOOR
evidence: attemptedTokens?, reportedTokens?, matchedPhrase, status, observedAt
confidence: VERIFIED | PROVISIONAL | HINT | LOWER_BOUND
expiresAt / invalidatedAt
```

Flow:

1. Classify the error before parsing numbers: context, output, bytes/payload, rate/quota, capability, or other.
2. Parse only explicit evidence. Reject 429/5xx, byte/rate text, and capability phrases. Require sane ranges and `attempted`/estimate consistency.
3. Validate against the current belief:
   - manual is never written;
   - a lower value replaces a higher one only with evidence;
   - a higher value never overwrites a verified lower value;
   - the same value increments `confirmations` (first = 24 h provisional, second = verified);
   - a different lower value starts a new provisional observation.
4. Write **before** retrying, so a crash does not lose the lesson. Update the in-memory snapshot synchronously for the current turn.
5. Retry once with the reduced request. On success, mark verified. On failure, keep the observation but surface the provider's honest error.
6. If a later successful request reports input above a verified cap, invalidate the cap (it was wrong) and record only the new lower bound. That is the only upward correction.
7. If the error has no number, reduce once by a conservative fraction of the attempted/estimated input, do not cache a fake window, and say that the true window is still unknown.

```mermaid
flowchart TD
  A[Send real request] --> B{Hard limit rejection?}
  B -- no --> C[Success: record usage lower bound only]
  B -- yes, numeric --> D[Parse + validate]
  D --> E[Persist observation + update in-memory]
  E --> F[Compact/reduce to fit]
  F --> G[Retry once in same turn]
  G -- success --> H[Mark verified; user sees normal turn]
  G -- failure --> I[Show honest provider error; keep observation]
  B -- yes, no number --> J[Reduce once by fraction; do not cache]
  J --> G
```

### Retry matrix

| Error | Same-turn action | Cache |
|---|---|---|
| Context overflow with `reportedLimit` | Compact to `reportedLimit − output reserve` (target ~7/8), resend once | Verified context cap |
| Context overflow with only `attempted` | Compact to half of attempted, resend once | No number cached; "unlearnable" 24 h |
| Output limit | Set `max_tokens` to reported limit, resend once if no visible text yet | Verified output cap |
| Vision unsupported | Remove images, resend once, add a plain note | Vision false |
| Input modality unsupported | Remove that modality, resend once, add a note | Input false |
| Image count | Thin frames to the reported count, else 8, resend once | Image cap = successful count |
| Reasoning unsupported | Drop one level (or Default), resend once, show a notice | Reasoning level ceiling |
| Tool unsupported | Do not silently strip tools; surface once with a "use a tool-capable model" action | Tool false, optional |
| 413 bytes / 429 quota | Treat as its own error; never learn a context window | None |

At most one retry per error class and two retries per request. Never loop.

### One failure per unknown model

- A per-key `Mutex` + `CompletableDeferred` coalesces concurrent first requests: the first sender performs the discovery, others wait briefly for the observation.
- Persist to `ProviderStore` before the retry; update the config snapshot so the next request reads the learned value.
- On app restart the persisted observation is already there.
- "Ever" has three honest exceptions: TTL expiry for provisional/soft observations, endpoint/model edit, and a provider that changes its limit (handled by the verified-contradiction path, one new failure).

### Byte ceiling: replace the trigger, keep a hard guard

**Decision: remove the proactive 7/8 byte trigger; raise the hard serialized cap from 512 KiB to 8 MiB.**

Why:

- `AgentSessionCodec.MAX_SERIALIZED_BYTES` is used by `AgentSessionCodec.fits`, which is only used to rebuild the active projection and to trim legacy DataStore migration. The primary session store is SQLite `events` + `active_events`; a single event row is not subject to a 512 KiB limit.
- `AgentSessionStore.save` does not call `fits`; 512 KiB is not protecting the actual save path.
- 512 KiB / ~3 bytes per token is roughly 150K tokens. That is why a 1M model can be compacted around the complained-about size before the token trigger is anywhere near 1M.
- 8 MiB is above the existing 16 MiB provider-response ceiling's order of magnitude and covers roughly 2.5M tokens of text at 3 bytes/token. It exists only to stop pathological serialization/memory spikes, not to decide model context.
- If the hard guard is ever hit, compact as an emergency and say so. If it cannot be reduced, surface "session projection too large"; never silently truncate a long-context turn.

The format constraint that remains real is the **active projection memory/CPU** cost, not a 512 KiB schema limit. Raise the tests and keep `fits` as a repair invariant, not a model detector.

### Scope, TTL, invalidation

- **Key**: provider id + normalized base URL + exact model id + unit. Do not key on model alone across endpoints. Existing per-model maps stay for decode; new writes include the endpoint fingerprint.
- **Verified context/output**: no TTL while the endpoint/model is unchanged; invalidated by endpoint edit, model rename, a successful request proving more room, newer provider metadata, or "Reset learned limits".
- **Provisional**: 24 hours; confirmed on a second consistent rejection.
- **Usage floor**: 30 days; display only.
- **Vision / input / reasoning / image count**: 90 days or until a success proves the negative wrong; image count can be indefinite because it is tied to a successful retry.
- **Endpoint edit**: existing `withEndpoint` clears measured/learned values; keep that. **Model rename**: starts a new key; do not carry a cap across names. **Manual edit**: leaves the learned record for display/reset but has no planning effect.
- **Migration**: all new fields have defaults; old `modelLimitLearning` decodes. Old `confirmations >= 2` becomes verified, a single record becomes provisional, `observedInputTokens`-only becomes a lower bound. Old vision/input/image records become existing verified observations. No destructive rewrite; old sessions and manual settings are untouched.

### UI honesty

- `ContextMeterReading` gains `windowKnown` and `sourceLabel`; `contextWindow` may be null. For unknown: show `~N tokens used · window unknown` and no ring/percentage. For a canonical hint: "drawer estimate, not verified for this endpoint". For verified: ring + "Provider limit" / "Learned from provider".
- `windowIsGuessed` becomes true for Default, UsageFloor, canonical hints, and provisional observations; false for Manual, Published, scoped table, and verified.
- The provider editor must stop labeling every non-default source "auto-detected". It should say "Unknown — Rivet will learn from the first limit error" or "Catalog estimate — not verified for this endpoint".
- A successful learned retry gets one quiet notice: "The provider's real limit is 100,000 tokens; Rivet adjusted this request." No raw provider error is shown after a successful retry.
- "Reset learned limit" clears both context and output observations for the current model/endpoint.

### Per-detector changes

| Detector | Change |
|---|---|
| `ModelLimits.resolve` | Return `confidence`, `windowKnown`, `preCompactAllowed`; verified cap as a hard ceiling; stop using UsageFloor for planning. |
| `ModelLimitLearningPolicy` | Split verified/provisional; store evidence/semantics; no upward overwrite; no fake number when the error is number-free. |
| `observeUsage` + `withUsageFloor` | Never a window; display lower bound only. Remove tier jumping from the trigger path. |
| `ModelLimitEvidence` | Parse semantics, not just numbers; reject capability/byte/rate bodies; parse output/context ambiguity from wording; support vLLM. |
| `ContextBudget` | No pre-compaction when `preCompactAllowed` is false; output reserve from resolved output, not only manual; same learned cap in `mergeCheckpoint`. |
| `ContextPreparation` | Delete the 7/8 byte trigger; use 8 MiB only as a hard emergency; don't compact unknown models before sending. |
| `AgentLoop` | On context overflow: learn, compact, retry once. On output limit: clamp and retry once if no visible text. Never retry after visible partial output. |
| `OpenAiCompatibleClient` / `GeminiClient` / `AnthropicClient` | Metadata parser whitelist + semantics; exact endpoint scope; fetchedAt freshness. |
| `VisionCapability` | Unknown means attempt/receive images, not strip in `shotAttachment`; only explicit image-unsupported errors learn false; one retry without images. |
| `ImageCountLearning` | Parse reported count when present; retry target = min(reported, 8, current); persist only the successful count; apply at attach and `read_video`. |
| `InputCapability` | Unknown means attempt; explicit modality-unsupported only; one retry without it; success clears a false observation. |
| `Reasoning` | Metadata/manual only; for unknown, show the full ladder and learn from a rejection. Do not guess "unsupported" from a custom base URL. |
| `Tool support` | Add an explicit error observation; no silent stripping; surface a tool-less fallback choice. |
| `ModelIdNormalizer` | Exact id for published metadata; normalization only for table/hints; keep the ambiguity guard. |
| `ContextMeter` / editor | Honest unknown state; labels tied to confidence, not just `windowIsGuessed`. |
| `AgentSessionCodec` | `MAX_SERIALIZED_BYTES = 8 MiB`; `fits` remains for repair; no proactive 7/8 trigger. |

### Build plan

1. **Pure resolver and confidence model** — add `LimitConfidence`, `LimitObservation` defaults, `preCompactAllowed`; unit tests for every source, manual guard, verified ceiling, exact endpoint scope. No UI behavior change yet.
2. **Stop guessed pre-compaction** — `ContextBudget` tests: unknown at 200K does not `shouldCompact`; canonical hint does not; manual/provider do. Remove the 7/8 byte trigger, raise the hard cap, and add a >512 KiB within-window regression test.
3. **Persist and migrate observations** — versioned serialization defaults; old learned/vision/input/image records map to the new kinds; endpoint edit and reset tests. Keep old JSON fixtures.
4. **Context-overflow retry** — fake provider with OpenAI/Anthropic/Gemini/vLLM bodies; assert full first request, parse/learn, compact, single retry, persisted cap, no second retry. Add a number-free case that halves and does not cache.
5. **Output-limit retry** — fake 400; assert `max_tokens` lowered and one retry. Add a partial-output case that does not duplicate text.
6. **Unified capability path** — vision/input/image count/reasoning/tool; optimistic unknown send, one retry, success clears negatives, generic image errors do not mark text-only.
7. **UI honesty** — meter unknown state, source labels, quiet learned notice, reset; Robolectric/state tests.
8. **Device verification** — one real unknown 1M endpoint (the reported step-5 class), one real small endpoint, one no-usage endpoint, one visual model; record actual first-error and retry behavior. Do not claim success from unit tests alone.
9. **Full suite and CI** — all unit tests, plus the repo's Android build; no version/updater changes.

## Plain-English summary

Rivet currently guesses a model's context window, then compacts the chat before the model ever gets a chance to say the guess is wrong.
The worst case is a 1M model assumed to be small: it gets squeezed at around 100K forever, even though it just handled that much.
Another hidden rule compacts when the saved chat reaches 512KB, no matter how large the model's real window is.
This design stops all early squeezing that is based on a guess, a catalog row, or a successful-usage lower bound.
For an unknown model, Rivet sends the real request first and lets the provider's own "too long" error teach the true limit once.
It then shrinks the prompt, saves that limit for this exact provider, endpoint, and model, and retries in the same turn.
If that retry also fails, the app shows a clear message and stops instead of looping.
Only a real rejection may lower a published number; a manual setting always wins, and an old learned value is cleared when the endpoint changes.
The window display will say "unknown" when it is unknown instead of showing a confident percentage built on a guess.
Every learned value is scoped, dated, and resettable, and existing settings, sessions, and learned values migrate safely.
