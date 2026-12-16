# H · usage limits in chat

## Behaviour

- Send on an active account. A recognized usage or spend code on HTTP 429, 402, 400, a JSON refusal instead of a stream, or a stream error ends the turn. Preserve the conversation. Show **Usage limit reached**, not a broken response or a temporary throttle. Don't post again, change the billing route, or renew credentials for a quota refusal.
- If the provider supplies `limit_window_minutes` of 300 or 10080, show **5-hour window** or **weekly**. Show a device-local reset with date, seconds and UTC offset only for a valid future `resets_at` (Unix seconds), else a positive `resets_in_seconds`. Bound both to the reported window, or 31 days for an unknown window. Otherwise omit reset time. Retry-After isn't a quota reset.
- The ChatGPT plan dialog shows the same message, with Manage usage and Close. Dismissal doesn't resend. Another chat, provider or later failure can't inherit this dialog. The provider setup path also distinguishes quota from busy.
- Preserve billing evidence from a failed terminal event. A redundant error frame must not replace its quota with a parse failure or trigger a tool call. Never copy error text, plan identifiers or secrets into the quota message. Don't infer a plan-wide block, window, or reset from message wording alone.
- A short throttle still follows its existing bounded policy. Capacity, authentication, context overflow, unrelated codes and malformed data aren't proof of exhausted account quota. A model reply mentioning a quota code is still a reply.

For the ChatGPT sign-in route, [OpenAI's error guidance](https://developers.openai.com/siwc/token-sharing-open-source/errors-and-recovery) distinguishes usage-limit and usage-unavailable errors and warns against guessing either a reset or a plan-wide limit from the code alone.

## Reproduction and checks

Copy only the changes to `QuotaFailureJiTTest`, `PlanCacheJiTTest` and `QuotaDialogJiTTest` onto `1a191ed1`. Run those classes through `:app:testDebugUnitTest`. Repeat on the candidate. The loopback fixture carries a fake token, redirects the serialized native request to localhost, and queues a sentinel second response to catch a hidden retry. The Compose fixture uses a fake client and never opens the external usage link.

The parent produced 9 failures in 31 tests. A failed subscription event followed by an error frame gave “The provider returned a response Rivet could not parse.” A five-hour HTTP 429 became two POSTs. A code-only JSON refusal became a non-stream warning. The plan dialog didn't display the reported window or reset.

The candidate passed 31/31 including the 360dp API 28 Compose case and 140/140 provider controls. The host used the H app classpath, K2 with the changed sources, JUnit and Robolectric. No provider accounts, actual limits, API quota, phone, APK or release were involved. The handset's original raw error isn't available; these are reproduced failure paths, not a diagnosis of its exact wire payload.
