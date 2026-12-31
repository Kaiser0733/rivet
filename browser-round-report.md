# Browser round report — model report 2026-12-31

Branch: `fix/browser-model-round` · base `main` at `d76829bc` · **not merged**.
Commits:
- `1248c1d0` Add browser canvas capture, hard reload, frozen status, shader and console diagnostics
- `e972de86` Fix browser round test compile errors
- `5113409e` Keep browser schema within prompt budget and log wire baselines
- `4d5688c9` Update pinned wire baselines for the reviewed browser prefix change

CI:
- Run 1 `53031290371` failed at test compile (fixed in `e972de86`).
- Run 2 `53031948320` compiled main + tests; all 18 new tests passed; only 8 pinned wire-baseline assertions failed because the intentional browser schema prefix changed (total 3,589 unit tests).
- Run 3 `53033732997` confirmed the trimmed schema sizes/token numbers and failed only on the old pinned wire hashes; those measured hashes are now pinned in `4d5688c9`.
- **Run 4 `53035448571` on code/test head `4d5688c9`: success** — all steps green (Python identity/network checks, unit tests including all 18 new JiTTests and 3,589 total tests, lint, manifest/network/process boundary checks). Branch is not merged; a report-only commit follows this green code/test head.

## Scope shipped (the 9 items from tonight-plan step 2)

1. **Canvas/WebGL capture.** `browser_shot` now captures visible canvases with `canvas.toDataURL('image/png')` inside a `requestAnimationFrame` callback and composites them onto the viewport bitmap at the CSS→device DPR rect before encoding. Tainted/blank/failed canvases are skipped with `canvas_warning` instead of silently losing the scene. New optional `save_path` writes the capture into the project (PNG/WebP by extension, MIME matches bytes) through the same turn checkpoint gate used by `phone_shot`; result adds `project_path`/`project_mime`, `canvas_count`, `canvases_captured`. New optional `frames` (0..120) steps rAF frames before capture and returns `frames_requested`/`frames_rendered`/`frozen`.
2. **Hard reload / module cache.** Re-opening the already-loaded URL with `browser_open` now performs a fresh GET instead of silently returning the old document; explicit `hard_reload: true` does the same for any URL. Both clear the WebView cache (`clearCache(true)`), set `LOAD_NO_CACHE` for the load (loopback previews always use `LOAD_NO_CACHE`; remote pages restore `LOAD_DEFAULT` after finish), and detect stale scripts via `PerformanceResourceTiming` (`encodedBodySize > 0 && transferSize === 0` for `.js/.mjs`). Result adds `stale_modules` and a plain `stale_module_warning`; the browser Reload button also clears cache/bypasses cache and raises the warning as a notice. `browser_reset` already clears cache and reopens through the same no-cache path.
3. **Frozen preview status / frame stepping.** Shared document-start page hook tracks visibility, a rAF counter/last-frame timestamp and page frame age. `browser_status` now probes the live page (read-only, never starts a renderer) and reports `frozen`, `document_hidden`, `visibility_state`, `frame_count`, `last_frame_ms`, `since_last_frame_ms`; a frozen/hidden page is `healthy:false` with a plain hint. `browser_shot(frames=N)` waits for N rAF callbacks deterministically and reports timeout as `frozen:true` with partial `frames_rendered`.
4. **Shader diagnostics.** Shared WebGL hook wraps `compileShader`, `linkProgram`, `getError` and `webglcontextlost`; the first shader compile/link error is pinned, compile/link/context counts and WebGL error counts are tracked, and each unique WebGL error code logs once (avoiding a 200-warning flood). WebGL console warnings (`INVALID_OPERATION`, shader compile/link, etc.) are promoted to `Error` so `error_count` is no longer 0. `browser_status` and `browser_console` return `shader_diagnostics` (`first_error`, `errors`, `compile_errors`, `link_errors`, `webgl_error_count`, `context_lost`) plus top-level `first_shader_error`.
5. **Console isolation.** Per-document isolation: every navigation start clears the console buffer, shader tracker and cached page probe and bumps a page generation carried in `browser_console` (`page`); session reset/clear/bind also reset diagnostics. Synthetic/previous-page logs can no longer leak into the next page or status error count. Companion console uses its own per-document buffer and now resets an old cursor when a new page's ids restart (`since >= next` → 0) and uses strict `id > since` pagination.
6. **DPR metadata.** `browser_open`, `browser_status` and `browser_shot` expose `viewport.width/height` (device pixels) together with `css_width`, `css_height` and `device_pixel_ratio` (plus top-level CSS/DPR on shot). The 1200x1920 vs 800x1280 DPR 1.5 case is pinned by tests.
7. **read_image subfolders.** `presentablePath` normalizes leading `./`; `projectImageRead` no longer rejects a file before sniffing solely because the provider reports a non-image MIME or no extension, so PNG bytes in `_tmp/` (including `.png`, no-extension `capture`, and `./_tmp/...`) decode and attach; non-images remain “not an image”. Per-file cap raised 8 MiB → 16 MiB. Saved input path is the normalized project path.
8. **browser_reset approval under YOLO.** `browser_reset(clear_storage=true)` no longer sets `requiresNativeConsent` in the built-in tool or companion runner. Under YOLO it auto-authorizes; Ask and BasicYolo still show the approval card. This removes the YOLO `approval_expired` path for reset.
9. **Favicon noise.** Standard favicon URLs (`favicon.ico`, `favicon-*.png/ico/svg`, `apple-touch-icon*`) are excluded from HTTP-error/network-error console entries and noisy favicon 404 console messages are filtered; real script/network errors remain. Shared companion console wrapper applies the same filter.

Screenshot extension mismatch is also aligned on the new project-save path: `.png` paths encode PNG bytes and report `image/png`, `.webp` paths encode WebP and report `image/webp`; the existing app-local shot remains `.webp`/`image/webp`.

## Port to Rivet Browser app (same round, or N/A named)

| Item | Rivet Browser (Gecko companion) | Notes |
|---|---|---|
| Canvas/WebGL capture | **Ported** | Shared `BrowserDomScripts.canvasCapture()` + `BrowserCanvasComposer` in `CompanionBrowserRunner.shot`; composited capture saved to app/project (`save_path`) with metadata. |
| Hard reload module cache | **N/A** | Rivet Browser only opens HTTPS pages and has no local preview/module workflow or agent reload op; `hard_reload=true` returns `invalid_arguments` naming built-in project previews only. |
| Frozen status / frame stepping | **Ported** | Companion status reply carries shared `BrowserDomScripts.probe` as `page_probe`; runner maps frozen/hidden/frame metadata and supports `browser_shot(frames=N)` via shared `stepFrames`/`stepState`. Limitation: extension hooks install after the first probe/script call (no document-start API), so pre-load frames are not counted; `document.hidden`/current frames still surface. |
| Shader diagnostics | **Ported (post-load hook)** | Shared WebGL hook in `BrowserDomScripts.hook`, console wrapper promotes WebGL errors and returns shader diagnostics; companion `browser_console`/`browser_status` map `shader_diagnostics` and `first_shader_error`. Early startup compile errors before the first probe/console call are N/A on Gecko extension injection; main WebView uses document-start injection. |
| Console isolation | **Ported** | Per-document buffer + cursor reset fix in shared console script. |
| DPR metadata | **Ported** | `readDom` returns `dpr`/CSS viewport; open/shot/status map CSS dimensions and `device_pixel_ratio`; companion status page probe supplies CSS/DPR. |
| read_image subfolders | **N/A** | `read_image` is a main-app project-workspace tool; Rivet Browser owns no project workspace. Fixed app-side. |
| Reset approval YOLO | **Ported** | `CompanionBrowserRunner.prepareReset` no longer requires native consent; same YOLO/Ask/Basic behavior as built-in. |
| Favicon noise | **Ported (console filter)** | Companion console script filters favicon 404 console noise; Gecko extension does not expose HTTP 404 events separately (N/A). |

## Cache / prompt-prefix cost (flagged)

The stable tool-definition prefix changed once because `browser_open` gained `hard_reload` and `browser_shot` gained `frames`/`save_path` (descriptions + schema). No system-prompt, guidance, tool order, or other tool definition changed.

Measured by the repo's pinned wire tests:
- Browser tool schema/description delta: **+200 UTF-8 bytes** after trimming the new wording (`browser_shot` description shortened to keep the 16k-window fixture under half used).
- `CoordinatorBudgetTest` empty-cloud fixture: tool bytes `17,986 → 18,186` (+200 B); estimated request tokens `7,932 → 7,998` (+66) for `test-model`, `7,939 → 8,005` (+66) for `deepseek-ai/DeepSeek-V4.1-Flash`. The `< 8,000` half-window assertion for the synthetic fixture still passes (`7,998`).
- Ordinary wire request normalized bytes: `23,910 → 24,110` and `24,291 → 24,491` (+200 each); chat-only attachment request unchanged at `1,371` bytes. Loopback chat bodies: `22,618/22,698 → 22,818/22,898` (+200 each).
- This is a single cacheable prefix growth at the start of a session; continuation turns remain byte-stable. Per-turn tool result payloads grow with the new status/shot/console fields (listed above), which are not cached prompt prefix.

## Tests added (18)

- `BrowserCanvasCaptureJiTTest` (3): canvas compositor at DPR-scaled rect, failed/blank canvas warnings, full `browser_shot` with `frames=2`, canvas composite, PNG project save, DPR metadata, frame counters.
- `BrowserHardReloadJiTTest` (2): same-URL reopen hard-reloads with `clearCache`/`LOAD_NO_CACHE` + stale-module warning; explicit `hard_reload` and chrome reload cache bypass/notice.
- `BrowserFrozenStatusJiTTest` (1): status surfaces hidden/frozen/document_hidden/visibility/frame timestamps/last-frame, DPR/CSS viewport, `healthy:false`, pinned first shader error, WebGL error count.
- `BrowserConsoleRoundJiTTest` (3): WebGL warning promoted to error, first shader error pinned, compile count; favicon 404/console noise filtered while real errors remain; console cleared per navigation and old cursor still sees only the new page.
- `BrowserDiagnosticsRoundTest` (5): probe/DPR/frozen/cached-script/shader parser, frozen thresholds, shared script hooks, WebGL/favicon rules, frame-step parser.
- `BrowserResetApprovalJiTTest` (1): clear-storage reset auto-authorized under YOLO, still asks in Ask/BasicYolo, no native consent flag.
- `ProjectImageReadSubfolderTest` (3): `_tmp/` PNG, `./_tmp/` normalized path, extensionless/generic-MIME PNG bytes sniffed as image in `_tmp/`, text file remains not an image.

Existing suite: run 4 ran all 3,589 unit tests with 0 failures; the only prior failures were the pinned wire-baseline assertions caused by the intentional schema change, updated to the measured hashes/sizes above.

## Not verified / skipped (named)

- No physical device test in this lane: real WebView GPU/WebGL `toDataURL` capture, real GeckoView companion build, and on-device YOLO tap path are unit-verified only. GeckoView qualified module is not compiled by main CI; companion files were updated but not built on a device.
- Skipped from the report's broader wish list (not in tonight-plan step 2): managed preview-server lifecycle/UI, background-process cap vs preview servers, trusted input simulation, artifact read plumbing, preview lifecycle/cleanup UI, dedicated frozen-`browser_tap` copy, external-grant/inbox image support in `read_image`. Named here rather than silently claimed.
- No merge, tag, release, PR, signing or APK/zip build performed; branch pushed for review.
