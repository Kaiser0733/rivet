# Rivet 2.0.1 verification

Branch `fix/vision-2.0.1` starts at `2160ff81`.

## Changes

| Plan item | Commit | Files and behavior |
|---|---|---|
| L0 | `d5d16647` | `ProviderConfig.kt`, `ProviderEditor.kt`, `ProvidersViewModel.kt`. The remote model editor stores Auto, On, or Off in that model's saved settings. On and Off take precedence over metadata, catalog data, and learning. Local GGUF remains text-only. |
| L1 | `d5d16647` | `VisionCapability.kt` reads top-level `supports_vision` and `modalities.input` alongside the existing metadata shapes. Anthropic, Gemini, and ChatGPT retain their existing automatic resolution. |
| L2 | `d5d16647`, `57e37362` | `generate_model_limits.py`, `model-limits.tsv`, `KnownModelLimits.kt`, and `test_model_limits.py`. The NVIDIA row takes precedence. A canonical claim requires agreement across normalized catalog rows, including providers without scoped entries. Four-column TSV rows still load. |
| L3 | `d5d16647` | `VisionCapability.kt` recognizes a bounded set of image families. Text and audio variants without established image support fall through. |
| L4 | `d5d16647` | `OpenAiCompatibleClient.kt`, `ProviderVisionAttachments.kt`, `ProviderConfig.kt`, `ProviderRuntimeSource.kt`, `ChatViewModel.kt`, `WorkerRunner.kt`, and `ProviderStore.kt`. A request that can learn sends the image when support is unknown. A matching HTTP 400 stores a rejection and retries as text. A successful image request stores support. Observations expire after 90 days and follow the model and endpoint. A saved manual choice is exempt. |
| L5 | `8bfe9ac8`, `bb001835` | `ReadFileArguments.kt`, `ProjectImageRead.kt`, `AgentToolExecutor.kt`, `AgentToolError.kt`, and `AgentLoop.kt`. Reads tolerate extra keys. Invalid-argument results name the required fields and types. An unsupported image read returns the file path and reported size as a normal result. Three consecutive failures with the same tool and code block repeat attempts for the rest of the run. A later call with a different validation error keeps its own result. |
| Update reminder | `ef74e412`, `9ab8fbb1` | `RivetApplication.kt`, `RivetApp.kt`, `LaunchUpdateReminder.kt`, `AppearanceStore.kt`, `UpdatesSection.kt`, and `ChatViewModel.kt`. The root checks once per cold process start and waits for active runs and background workers to finish before showing the card. Later with the box checked stores the version and local date. Update starts the existing download flow. |

## Audits

- Compared L0–L5 and the reminder with the plan. The parent already passed OpenAI transport errors through `visionRejection` and already made an unsupported `read_image` a normal result. The missing pieces were the initial attachment, learning and text retry, and file size in the result.
- Regenerated the TSV from models.dev. The November snapshot lacked the NVIDIA Inkling row. The December feed changed 312 token rows it shared with the old snapshot and omitted 650 existing rows. Generation kept all 5,188 previous context and output pairs and added 352 rows. A second generation matched byte for byte. The NVIDIA Inkling 2 Small row is `1048576 / 131072 / 1`. The feed lists the text-only Arcee ID as `thinkingmachines/inkling-small`, a different normalized ID from NVIDIA's `inkling-2-small`. The split-vote tests use conflicting aliases of a single normalized ID. [models.dev API](https://models.dev/api.json)
- Walked the request paths for NVIDIA with a bare model listing, OpenRouter with architecture metadata, an unknown gateway that rejects or accepts an image, local GGUF, ChatGPT, Auto/On/Off, and project image reads with supported, rejected, and unknown vision. The current request's observation takes precedence over the catalog and heuristics so a real rejection can suppress the next image in the same turn. Manual settings and explicit provider metadata retain priority.
- Reviewed the reminder for a failed check, active coordinator runs, background workers, rotation, both Later choices, a newer release, and crossing the local calendar day. The launch and Settings surfaces share the update view model and its download flow. Version fields and the updater implementation were outside the work.

## Verification

- Python generator tests ran with `python3 -B -m unittest discover -s scripts -p test_model_limits.py` and passed all 4. The parent generator failed the same scoped-vision expectation because its output ended after the token limits.
- The direct JUnit run against Kotlin classes compiled from a clean archive of `2160ff81` ran 13 tests. Eleven regression assertions failed and two existing project-image checks passed. The parent returned Unknown for NIM and the VL family, had no provider vision vote, ignored the manual overrides and stored rejection, omitted required arguments from tool errors and size from the text-only image result, rejected the extra `read_image` key, and executed the fourth failing call. The portable parent fixtures used the existing serialized and transport surfaces where the branch added APIs.
- The focused branch JUnit run passed all 17 resolution, image-read, tool-failure, and reminder tests. Two additional Robolectric transport tests passed on the branch. On the parent the success test showed no image on the wire and the rejection test threw the original HTTP 400 without a text retry.
- The focused A3 run passed all 110 agent-loop, executor, and read-argument tests. The new extra-key parser test failed on the parent while its two existing offset and type checks passed.
- Gradle 8.13 ran the full `:app:testDebugUnitTest` suite at `bb001835`. `BUILD SUCCESSFUL` in 7m 49s. JUnit XML reports 2,050 passed, zero failed, and zero skipped across 338 classes. This includes 283 provider tests, 384 agent tests, and 46 update and reminder tests.
- Earlier Gradle attempts exposed missing AndroidX, Kotlin, and Hamcrest test dependencies and exhausted the 512 MiB system temporary filesystem. The successful run used the published jars through a local Gradle init script and a workspace scratch directory for Robolectric. Gradle reused the compiled app after the runtime restart.

## Unverified

The NVIDIA catalog row was checked against models.dev. The request and retry cases used a simulated provider, and the reminder and update flow used mocked release responses. An authenticated NVIDIA chat request, the reminder on physical Android hardware, and a live update download and save remain unverified.

## Phase 2

Phase 2 starts at `b61bfd12`.

| Work | Commit | Files and behavior |
|---|---|---|
| Input modalities | `52b8d3cb`, `753f3e63` | `InputCapability.kt`, `ProviderConfig.kt`, `ProviderClient.kt`, `KnownModelLimits.kt`, `ProviderStore.kt`, the provider clients, and the models.dev generator and TSV. Text, image, audio, video, and PDF resolve independently. Older image settings, observations, and TSV rows still decode. Gemini retries a rejected provisional media input once and stores the result for that model, endpoint, and modality. |
| Attachment typing and video | `753f3e63`, `10964355`, `e4f0c601`, `784d4438` | `AttachmentType.kt`, `AttachmentIntake.kt`, `ShareIntake.kt`, `SharedFileCopy.kt`, `VideoInput.kt`, `ProjectVideoRead.kt`, `AgentProtocol.kt`, `AgentToolExecutor.kt`, and the provider attachment serializers. Picker and share intake inspect file bytes and keep refusals in the session inbox. The video path samples up to 20 JPEG frames at 768 px or less and sends their timeline with the images. Gemini can carry supported inline audio, PDF, and native video formats. The frames route can remux AAC audio without re-encoding when the model takes audio and the track fits. `read_video` uses the same pipeline and tool breaker. |
| Conversation models | `52b8d3cb`, `753f3e63`, `e4f0c601`, `219920d1` | `AgentSessionStore.kt`, `CodingSessions.kt`, `ProviderRuntimeSource.kt`, `ChatViewModel.kt`, `SessionRun.kt`, `ProvidersViewModel.kt`, `ModelSheet.kt`, and `ChatScreen.kt`. Conversation rows store a provider ID and model ID. New chats and conversations without a saved model adopt the last-used choice. A missing saved choice falls back to the global one. Catalog refreshes mark previously listed models unavailable when they disappear. |
| Archive recall | `753f3e63` | `ArchiveRecall.kt`, `CodingSessions.kt`, and `ChatViewModel.kt`. Empty history skips recall. Empty results reach the model, and ordinary recall questions pass archive evidence as context. An anchored code-word, pinned-number, or goal question can answer directly when a matching archived assertion exists. |
| UI consistency | `753f3e63`, `6642c39e` | `ProviderEditor.kt` uses the existing provider choice chips and header spacing for all five rows. The attach refusal uses the chat's existing notice row. `LaunchUpdateReminder.kt` uses the app's default alert dialog, outlined primary button, and text secondary action. The buttons sit above the checkbox and away from the dialog corners. |
| Request budget | `b4e55008` | `CoordinatorBudgetTest.kt` measured and pinned the 90-token cost of the new tool declaration. Both tested coordinator requests remain below 8,000 tokens. |

### Verification

- The four Python generator tests passed. The scoped and split-vote fixture failed on the phase 1 generator because it had no non-image input columns. Compared all 5,540 TSV rows against phase 1 and verified that every context, output, and image cell was preserved. [models.dev API](https://models.dev/api.json)
- Three integration regressions ran against phase 1 classes from `b61bfd12` with the phase 2 test fixtures. The disguised PDF produced a staged image without a refusal, the pasted prompt returned the canned archive answer, and reopened session A used session B's model. Each assertion failed as expected.
- The first completed foreground Gradle run reported six failures among 2,067 tests. The corrections preserve the model selection in the live projection, allow older SQLite schemas to upgrade to the model-selection schema, include `read_video` in the tool catalog assertion, and check the retained PDF bytes independently of the document provider's display name. A focused run verified the projection correction.

- The final foreground Gradle 8.13 run, `:app:testDebugUnitTest` at `219920d1`, finished with `BUILD SUCCESSFUL` in 14m 47s. JUnit XML reports 2,067 passed, zero failed, and zero skipped across 343 classes. The provider, agent, chat, and storage suites passed 288, 388, 249, and 104 tests respectively. This includes the three older-database migration fixtures, the sampling and attachment decision matrices, the read-video breaker, and the simulated Gemini audio and PDF requests.
- A second generation matched the committed TSV byte for byte. The four generator tests passed again.

### Unverified on a device

Android video decoding, AAC track extraction with the platform muxer, the reminder and editor appearance on physical hardware, and live provider requests remain unverified. The 50 MiB video limit runs after the existing 64 MiB shared-file copy limit. Gemini inline media is capped at 8 MiB per request.

## Follow-on

The plan ends during A3's test note. A1–A3 use the available plan, and A4 and B1–B4 use the fallback requirements in the brief. A5 and A6 were derived from the verified eval failure path because their original plan text was lost.

| Item | Commits | Change |
|---|---|---|
| A1 | `3ddf2fcc`, `504a99ef` | Reads and finds reuse the extracted document for the active URL and visibility setting. Navigation and browser interactions dirty the document. |
| A2 | `22294578`, `817c1b7f`, `17f9bc07`, `fbc21314` | A `browser_find` offset overrides the supplied read chunk. Offsets outside the text select the nearest readable chunk. |
| A3 | `16f79a6c` | Browser error results include the page URL and title. The fixture exercises origin mismatch and script exceptions through the tool. |
| A4 | `39f911af` | The sign-in handoff carries the interrupted tool, last read URL and chunk, and browser run marker. The recovery line carries those details into the agent's tool transcript. |
| A5 | `683d6a68` | Eval checks for cross-origin navigation or handoff before interpreting an unreliable callback. An origin mismatch identifies the starting page so the agent can reopen it and check its state before retrying. |
| A6 | `6a4f403d` | Oversized objects retain a serialized value preview. Clipping preserves complete Unicode characters at the cutoff. |
| B1 | `b09d4102`, `62369b8f`, `817c1b7f` | The transcript gives visible process parts their own lazy rows. An earlier reply keeps its row key when new activity follows it. |
| B2 | `114c1892` | Opening a different process part during a live turn closes the previous one. |
| B3 | `61d8ee73` | Scrolling up latches the running turn's follow state. Jump to latest restores it. |
| B4 | `d669e3e8` | Reasoning previews use an 80 ms window and flush when the answer starts and when the provider stream ends. |

### Verification

- Ten regression methods failed against `4f19da23` with the expected behavioral assertions across A1–A6 and B1–B4. This includes the real `browser_read` tool path for A2 and both fake WebView and Compose transcript fixtures. A2's direct offset mapping test covers new surface.
- The row-key fixture failed against `d669e3e8`. Adding a process part changed the earlier reply key from `reply-0-0` to `process-0-1`. The focused test passed with stable keys.
- The standalone JavaScript fixture failed against `4f19da23` with a preview of `[object Object]`. The updated wrapper retained the object's checkpoint and body prefix.
- The first full app run passed 2,073 of 2,076 tests, including all ten regression methods. It failed the source assertion for the previous reader behavior and the two coordinator-budget snapshots. The new read schema adds 31 tokens to each measured request, bringing the device and synthetic estimates to 7,766 and 7,752 tokens.
- The next run caught the rounded device context meter crossing from 48% to 49%. I stopped that run after the failure and verified both budget fixtures passed with the updated rounding expectation.
- The final foreground Gradle 8.13 run at `fbc21314` finished with `BUILD SUCCESSFUL` in 10m 43s. JUnit XML reports 2,078 app tests and two terminal-emulator tests passed, with zero failures and zero skips. The toolchain module had no unit-test sources. All eleven regression methods and the direct offset boundary test passed.
- Python generator tests passed all four with `python3 -B -m unittest discover -s scripts -p test_model_limits.py`.

### Unverified on a device

The original device transcript was not inspected, so the observed eval error mix and the number of repeated handoff errors remain unknown. Physical-device WebView handoff and scrolling during a long live run were not exercised.
