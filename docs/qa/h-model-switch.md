# H: keep the chat when choosing another model

## Behaviour and walk

- In an unbound chat ask for the Rivet manual. After the skill read, choose another model on the same connection and send again immediately. The same chat should answer on that model with its earlier messages, a single tool result and the usual eligible tools. Reopen and continue.
- In a project chat use the sample project overview pack. Open the model picker, search, back out, reopen, then choose a different provider. The picker explains who gets the history. Browsing and choosing make no model request. Reopen, send one follow-up, then change back. Same chat, same folder, one call/result pair from the pack. Its one-turn read permission does **not** come back. Current tools come from the destination model and live grants, not old approvals.
- Try a different provider and run `/compact` before typing a message. Switch a second time before sending. The first successful summary remains part of the chat. No prior provider's tagged signatures or hidden replay accompany a new recipient's request. Stored messages are not rewritten by the switch.
- Never change the recipient of a pending retry, alarm or dispatched tool call. The previous alarm revocation and shell isolation on model change still apply. Do not re-run previous commands. An old armed plugin or picked skill still needs a fresh selection. A revoked pack, changed skill, changed grant, changed provider endpoint/account or unverified connection must not acquire protected history. Show a refusal without telling the user to abandon the chat.

## Failure and fix

A resource pin covered both the revision list and a digest of the **entire** model route. Matching a live provider and still-valid skill revisions wasn't enough when just the model changed. Manual compaction separately refused a deliberate provider switch.

The picker now records the selected route digest with the session's saved model. Same-provider switches require the previous transport and account fingerprint. A different provider requires that exact picker receipt, not a fallback or restored default. Only an eligible human turn or manual compact can move a protected pin. Validate the resources first, then compare the saved folder stamp, route and revisions before atomically updating the recipient. Preserve the v2 pin format. A bounded local hint covers compaction without an intervening user prompt; it cannot override the protected digest. Unverifiable old pins fail closed. No extra provider calls.

## Offline evidence

Parent `1a191ed1`, candidate `762700a6`. Applied the two updated test classes to unchanged app sources: four expected failures out of 34. Two reproduced the new-chat error, one refused explicit cross-provider compaction, one forwarded an opaque signature. The candidate passed the same tests plus controls:

- 55/55: PluginCoordinatorTest, MovedChatCompactionJiTTest, TaskResourcesTest, ResourceEpochTest, ActionDataEpochStoreTest, CoordinatorRouteJiTTest, RetryScopeJiTTest, StoredProviderRouteJiTTest, UserPromptWireJiTTest, ShellUserFlowJiTTest.
- 211/211: ChatViewModelTest and CodingSessionsTest.
- 43/43: Python test_h_main_ui, test_manual_compact, test_fix_round and test_improvements.

K2 compiled the changed sources against the host app and JUnit/Robolectric test classpath. The tests exercised the picker callback, send, compact, session database, project binding and mock clients. They did not exercise a phone, live provider, paid quota, actual install-over, UI taps or alarm delivery. The existing local-model policy is unchanged; no local model was run.
