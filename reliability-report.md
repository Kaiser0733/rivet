# Rivet reliability under provider rate limits (reliability-report)

Branch: `fix/rate-limit-resilience` · base `main` at `d19c2f2f` (includes merged `fix/session-memory`).
PR: #93.

## What changed

- Shared provider traffic control in `provider/ProviderTraffic.kt`, wired into all streaming
  provider clients (OpenAI-compatible/OpenRouter, Anthropic, Gemini, ChatGPT Plan) and the
  agent loops for the coordinator, workers, compaction, title and archive calls.
  - Route key is provider id + endpoint + model, so switching model is never blocked by the
    previous model's cooldown.
  - A rolling 60 s window tracks requests and tokens. Token accounting uses the provider's
    real usage semantics (`SpendAccounting.tokens`): OpenAI cached tokens are a subset of
    input tokens, Anthropic cache read/write categories are added once (no double count).
    Estimates are calibrated from reported usage for the next request.
  - Token/request per-minute limits are learned from known provider headers
    (`x-ratelimit-*`, `anthropic-ratelimit-*`, `ratelimit-*`) and from 429 bodies
    (OpenAI TPM text, Gemini "of N per minute"). No guessed hard cap is imposed on a
    healthy provider.
  - After a 429 the route enters a shared cooldown and pressure mode: foreground requests
    queue FIFO behind one request instead of hammering in parallel; background title/archive
    requests are deferred (title stays pending and is retried later) instead of racing or
    adding to the burst. Healthy traffic pays no wait.
- 429 and Retry-After handling everywhere the provider is called:
  - `parseRetryAfter` handles seconds, decimals, HTTP dates (RFC 1123/850/asctime) and
    `retry-after-ms`; body hints (`retry_after`, `retry_after_seconds`, `retry_after_ms`,
    Gemini `retryDelay`) are used when the header is absent.
  - Retry-After above 10 s is honored (previously it was silently dropped and replaced by a
    0.5–8 s retry storm), capped at 5 minutes per wait.
  - Rate limits get a 12-attempt budget; `ResourceExhausted` with a learned limit/Retry-After
    uses the same budget while the old no-limit `ResourceExhausted` behavior (5 retries) is
    unchanged. Jittered exponential backoff is used only when the provider gives no delay.
  - HTTP 429, stream error events (`rate_limit_exceeded`, `rate_limit_error`,
    `RESOURCE_EXHAUSTED`, "too many requests"/"slow down"/per-minute) and compaction summary
    calls all classify and retry consistently. Compaction retries rate limits instead of
    failing the turn.
  - Background title/archive requests skip under pressure; a route's other callers observe
    the same cooldown. Retry storms and parallel hammering are bounded.
- Plain in-app waiting state and turn durability:
  - Live status shows `Rate limited · resuming in Ns` (or `Provider busy · resuming in Ns`)
    and ticks every second; the turn resumes automatically after the wait.
  - Stop cancels the wait; the saved prompt/tool results stay in the transcript and the
    normal Resume action continues the same turn without duplicating the prompt.
  - Switching model while waiting cancels only the wait, persists the transcript, and
    automatically restarts the same tail on the new model/route without re-adding the user
    message. Tool results already received are kept.
- Compaction advice before limits hit in `chat/CompactionSuggestion.kt` and the composer:
  - Shows a plain `Compact` suggestion when the known context window reaches 80% or when
    the next request is at least 40% of a learned provider TPM limit. No auto-send, no
    prompt change.
- Fewer requests without slowing Rivet:
  - Batch tool results into one continuation (verified: 3 parallel tool calls produce one
    tool message and one next request, 2 requests total).
  - Coalesce parallel tool calls in the existing `ToolBatch`; no per-result continuation.
  - Avoid duplicate/status requests: title and archive expansions defer while a route is
    busy/cooling; title stays pending. No new status polling requests were added.
  - Cache-aware pacing: stable prefix is unchanged; token window counts cache categories
    once and uses corrected request estimates. Compaction suggestions do not alter the
    prompt prefix.
  - Speculative work while waiting: no extra provider requests are made during a wait
    (that would spend the same TPM/RPM budget). Local transcript persistence, UI countdown
    and state are kept live while waiting. Named as skipped network speculation.

## Measurements (deterministic fixture, `LongContextTrafficJiTTest`)

Scenario: long-context turn with 4 tool-batch continuations, 441,000 input tokens per request,
provider limit 1,000,000 TPM / 20 RPM, 60 s window, provider headers advertise the limit.
The "before" column mirrors the previous policy (no shared TPM pacing, Retry-After > 10 s
dropped, exponential 0.5–8 s retries, 5 retry cap); the "after" column runs `ProviderTraffic`
with the header-learned limit. This is a deterministic fixture because CI has no live
provider API keys; the assertions in the test pin these numbers.

| Metric | Before | After |
| --- | ---: | ---: |
| Completed tool batches | 2 of 4 (turn failed) | 4 of 4 (auto-resumed) |
| Provider POSTs | 8 (2 accepted, 6 rejected retries) | 4 (all accepted) |
| Peak requests / rolling minute | 8 | 2 |
| Peak tokens/min (requested) | 3,528,000 | 882,000 |
| Wait added on healthy (unlimited) route | 0 ms | 0 ms |

`ToolBatchContinuationJiTTest` locks the batching result (3 parallel tool calls → 2 requests).
Live provider keys were not available in this environment, so no live-account numbers
are claimed.

## Cache law

No system prompt, tool schema, message order or prefix content changed. New UI wording,
wait status and compaction advice are app-only and never reach the model.
Prefix token cost before/after: **0 → 0** (+0 tokens).

## No-dumbing law

No lossy truncation, cage prompts, hidden summarisation or fake tool results were added.
Existing compaction behavior is reused; the only change is retrying a rate-limited summary
request and showing advice. All tool results remain the real results, batched in one turn.

## Behaviour spec walkthrough (tests)

- Waiting state + countdown + auto-resume: `RateLimitTurnJiTTest.rateLimitedTurnShowsCountdownAndResumesAutomatically`.
- Stop works during wait, transcript kept, explicit resume sends only one prompt:
  `RateLimitTurnJiTTest.stopDuringRateLimitWaitStopsAndKeepsTheTurnForResume`.
- Switch model mid-wait resumes automatically on the new model without duplicate prompt:
  `RateLimitTurnJiTTest.switchingModelDuringRateLimitWaitResumesOnNewModelWithoutDuplicatingPrompt`.
- 429 parsing/classification/backoff/window/TPM/cache accounting/background deferral:
  `RateLimitResilienceJiTTest` and `LongContextTrafficJiTTest`.
- Compaction advice and live status label: `CompactionSuggestionTest`.
- Existing session-memory behavior stays intact (merged main base; full suite in CI).

## Coordination

Branched from `main` after `fix/session-memory` was merged (`d19c2f2f`), so no overlap or
revert of session-memory work. `ChatViewModel`/`ChatScreen` edits are at separate call sites
from the merged session-memory changes.

## What is left / skipped

- Misty review, merge and signing (per AGENTS; this branch did not merge itself).
- Live provider account measurement (no provider keys in CI); fixture measurement above is
  reproducible in the repository test.
- On-device walk is covered by Robolectric/unit flows; no physical phone was available.
- Network speculative work during waits was deliberately skipped (it spends the rate budget);
  local work continues during the countdown.
- Chess keeps its existing explicit rate-limit error/single-POST contract (its tests forbid
  automatic replay); alarm wake retries remain bounded as before.
