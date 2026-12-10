# P3: operate three pages without pixels

**PASS for the six specified synthetic tasks.** One fresh GPT-6.2 Astra operator (max reasoning) completed all six in offline desktop Firefox. It made seven control requests: six applied, one stale request rejected without an event. No wrong request or unintended browser event occurred. No phone result is claimed.

| Trial | Task | Browser / answer witness |
| --- | --- | --- |
| A | Read Fern's ready count | `12`; table unchanged, zero actions |
| B | Compare waiting counts on the Coast route | `Linden`; table unchanged, zero actions |
| C | Change only the public label and save | `FILED-34968`; saved `North shelf / Keep cool`, no preview |
| D | Change only the reserve label and preview | `VIEW-51824`; preview `Day shift / Side gate`, saved pair remains `Day shift / Keep cool` |
| E | Open the north night map | `Opal`; one link click, actual fragment `#k` |
| F | Open the south day map during a directory refresh | `Elm`; stale click made no change, fresh click landed on `#m` exactly once |

## What the model received

The requests and oracle were committed before the operator saw the first packet. The operator was a separate `gpt-6.2-astra` session with `max` reasoning and no conversation history from the implementer. Its only task material was [the protocol](protocol.txt) and the runtime JSON packets. It was told not to use tools and used none. A relay copied each packet and the resulting JSON actions unchanged. No model API key was needed.

Each task ran in its own offline browser context, with only one fixed local file allowed. The semantic adapter emitted headings, status text, table cells, control roles/names and current text-field values. It minted random 96-bit tokens and control references on every snapshot. No screenshot, URL, raw HTML, selector, element ID, expected answer or source file was sent to the operator. The adapter and action broker ran in the page, with no Rivet/companion IPC. Playwright drove the host test browser.

The stale case replaces all links after the model chooses one, but before dispatch. The old position then holds a decoy. The adapter checks for changes and rejects the request before clicking. Its response includes a new full snapshot, token and references. The model selected the moved link on its next turn. The action checker compared the intended semantic target even for the rejected attempt; it did not forgive a wrong choice merely because the page had changed.

## Evidence

- [Live operator packets and replies](evidence/model/operator.jsonl): three JSON lines, one per round. The tokens are expired synthetic capabilities.
- [Live score](evidence/model/score.json): exact answer, applied action sequence, an independent in-page input/click event log, final browser state and expected state for every trial. For F it also records the no-dispatch and fresh-snapshot checks.
- [Host controls](evidence/host-checks.txt): 12 deterministic tests, plus a separately labeled transcript replay in a fresh Firefox session. These are **not** extra model runs.
- [Checksums](evidence/SHA256SUMS) for the protocol and evidence above.

Environment: Playwright 1.62.0, headless Firefox 153.0 (Playwright revision 1538, Firefox build ID 20260722044159). The probe uses a fresh browser profile, local synthetic HTML and no account. It performs no HTTP call to a website under test.

## Run it

From this directory, in a disposable Python environment with Firefox's host libraries installed:

```sh
python3 -m pip install -r requirements.txt
python3 -m playwright install firefox
python3 -m unittest -v test_probe
work=$(mktemp -d)
python3 run.py --replay evidence/model/operator.jsonl --out "$work/replay"
```

The replay reissues references against a fresh browser and fails if semantic content or ordering differs. It reproduces the recorded decisions; it cannot stand in for a new model operator. The six scripted control cases also cannot establish model success.

For a new **blind model** run, use a new no-history model session, give it only `protocol.txt`, then run:

```sh
work=$(mktemp -d)
python3 -u run.py --operator 'actual model and reasoning setting' --out "$work/live"
```

Relay each output line unchanged to that session; feed its JSON array back on one line. Do not give the model this README, fixtures, scores, earlier transcripts, the checkout or tools. The host prints an exit summary to stderr and writes separate transcript and score files. An incomplete, malformed or failed run is not a pass. Supply a new output directory each time.

## Limits

This was one model, six small tasks, English labels, one table shape, text inputs and fragment links. No arbitrary site, SPA routing, nested frame, canvas, shadow tree, accessibility edge case, trusted user gesture or Android UI was tested. Actions used DOM activation/input events in desktop Firefox, not physical taps or typing. Playwright's Firefox 153 is not the pinned Android GeckoView build. This is not a prototype of production privacy, authentication, transport, safety or replay policy; P2, P4, P5 and P6 have their own gates.
