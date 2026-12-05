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
