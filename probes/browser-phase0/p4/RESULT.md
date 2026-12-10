# P4 handset record (blank)

**Verdict: BLOCKED-ON-DEVICE; no physical runs recorded.** Keep this template blank in source. Copy to the private evidence folder before measuring. Preserve unsuccessful trials, not just the three best.

**Locked before trial 1**

- Date/time/time zone, operator; owner-designated weakest handset, reason, physical RAM/SKU, OS/build, ABI:
- Approved strict combined PSS ceiling (KiB), approval source/date, locked `plan.json` SHA-256: **UNSET**
- Real Rivet source commit/build type/signing provenance, installed base + split hashes/bytes:
- P1 shell commit, pinned Gecko revision/ABI, `measure` build provenance, hashes/bytes:
- Rivet approved provider/model label (no key); identical one-tab/workload/settings, free storage, battery/thermal/power saver/baseline:
- Evidence files: `plan.json`, `fixture.jsonl`, `run-{1,2,3}.jsonl`, `launch-{1,2,3}.txt`, `summary.txt`; scoped exit-info deltas, if available. Optional Android app/data/cache sizes separately:

| Required observation | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Attempt UTC start/end; completed? | not run | not run | not run |
| Cold activity launch; first usable page latency (measure separately) | | | |
| Page ID pre/post; one load; correct server result; hide/show/return | | | |
| Worker-start/end bracket + increasing counters during foreground Gecko samples; Rivet tool result; same chat | | | |
| Foreground/background/return timestamps and complete samples | | | |
| Stable main PIDs; identified active Gecko renderer and Rivet Python PID; other children | | | |
| Peak combined PSS KiB, sample timestamp/window | | | |
| Per-PID split at that same sample (Rivet, companion, native/isolated children; de-duplicate) | | | |
| Kill/restart/ANR/renderer reload or lost progress? supporting event/exit reason | | | |
| Missing intervals/processes/Android telemetry? | | | |
| Strictly below locked ceiling? (equal fails); result/reason | | | |

**Decision**: ___ of three complete. Worst observed combined PSS ___ KiB vs predeclared strict ceiling ___ KiB. PASS / FAIL / BLOCKED-ON-DEVICE: ___. First failure/instrumentation gap and retained artifact + timestamp: ___. Proposed adjustment and scope of re-test, if needed: ___.

**Limits**: sampled PSS is not a continuous peak. Fixture/stock shell costs and handset behavior do not automatically carry over to a production companion, complex sites, a different ABI or a different phone. No P1 sign-in conclusion is implied.
