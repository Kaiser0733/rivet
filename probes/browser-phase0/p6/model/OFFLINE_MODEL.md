# P6 local model (debug probe only)

This is CPU inference from a pinned GGUF file, not a transcript, API provider or browser driver. The phone talks to a USB-connected **Linux x86-64** host. Nothing is downloaded on the phone or during the experiment.

## Prepare online, before starting either attempt

Use a disposable Linux host with Python 3.9+ (3.12 tested), g++ with C++17, glibc, libstdc++, libgomp, libseccomp.so.2, and a working USB ADB installation. Allow at least **5 GB free disk** and **8 GB host RAM recommended**. A Mac, Windows native host or standalone Android/Termux runner is not bundled or validated. A VM's USB and host network isolation need separate verification.

From the folder containing these scripts:

    python3 prepare_model.py --cache "$HOME/p6-model"

This makes **three public downloads**. The largest is 3,808,391,072 bytes (3.55 GiB), not an APK dependency. Existing complete files are verified; a partial download can resume when the server supports HTTP Range. The script checks every pin before use, builds the small native entry locally, and does not contact a model service. Keep the completed cache available locally for both tasks.

- [Qwen2.5-7B-Instruct-GGUF, Q3_K_M, Apache 2.0](https://huggingface.co/Qwen/Qwen2.5-7B-Instruct-GGUF/tree/bb5d59e06d9551d752d08b292a50eb208b07ab1f). SHA-256: `a96b16179dc6cc9afdf0cf7a96a80c199cbd00b9be207c3465be21cb721cca5e`.
- [llama.cpp b5046, MIT](https://github.com/ggml-org/llama.cpp/releases/tag/b5046), commit `74d4f5b041ad837153b0e90fc864b8290e01d8d5`. Official Linux CPU ZIP SHA-256: `10195e6ccc8ef5908e6d5842f9ca34389a22338b0d6ab618cfa0f909b461a28e`; source tar used for matching C headers: `8dd9fcc7c17f972673960ffdcc7521f52de5a9ec594aa6acebd9dfd8c17c0a5c`. The original runtime notices are retained in the cache's bin folder. Record the locally built helper hash from `bin/p6-infer.sha256`; it may differ with compiler or distro.

## Run only after going offline

Disable Wi-Fi, mobile data, wired/VPN network access **and host swap**. Keep the USB data connection; do not expose any server on a LAN, tunnel, reverse proxy or internet address. The host checks Linux interfaces at startup and around every inference; any UP non-loopback interface or unreadable status stops it. A VM, namespace or process sandbox alone is not evidence that the physical host and phone were offline: check both independently. The adapter pre-binds only `127.0.0.1:8766` and then installs a Linux seccomp filter denying new sockets, connects and io_uring throughout this process tree. Missing libseccomp or failure to confirm the filter stops startup. Use the full phone-kit procedure for the signed APKs, ADB reverse and egress witnesses.

For a **host-only smoke**, while no model server is running:

    python3 smoke_model.py --cache "$HOME/p6-model"

It runs invented tasks on synthetic safe snapshots with new random refs, counts and words. A miss is reported; the harness never corrects the model or automatically retries. It also exercises exact transport-to-model buffers and deliberately proves the post-seal guard on its own separate smoke attempts. It does **not** test Gecko, Binder, login, takeover, crash/capture sinks or the target phone.

For a phone attempt, use the per-attempt state file from the kit. It must be mode 0600, with a 16-lowercase-hex `run` and a 32-lowercase-hex `key`. Keep it private in RAM, for example under `/dev/shm`. **Never paste these values in chat, a report, shell arguments or logs.** Start one clean host process per A/B attempt:

    python3 model_host.py --state "$STATE" \
      --model "$HOME/p6-model/qwen2.5-7b-instruct-q3_k_m.gguf" \
      --runtime "$HOME/p6-model/bin"

Wait for **P6 local model ready on USB loopback**. Do not probe the port with curl or a browser. A wrong caller/route is recorded as a gap. After the signed client has rebound, sealed and drained the evidence, stop this process before the next attempt. Use a new state file, profile, run and account. A missing 7B weight, usable USB host, or honest diagnostics is BLOCKED/INCOMPLETE, not PASS.

## What is and is not witnessed

- The only model input is the static task-neutral instruction, owner's task, safe visible nodes/refs and prior safe observations/choices supplied by the client. A generic syntax grammar uses visible opaque refs, never a fixture-target table. On a read-only page with at least two distinct short text lines, the model can answer by choosing **any** whole visible line verbatim, headings and decoys included. No code searches for a receipt, station, prefix or correct value, and nothing repairs a wrong line. Single-line, long or interactive views keep free answer text. This is an extractive two-task probe, not a general browser-answer policy. The CPU model chooses the action and each argument; there is no scripted trace, replay, fallback or hidden correct answer. A new native model context is allocated for each turn; only the explicitly supplied run history crosses turns.
- The client sends `POST /turn` with `{task,snapshot,history}` and gets `{action,ref,value,answer}`. All requests, `POST /seal {}` and `GET /audit?i=N` require the same run and bearer headers. No redirects, tools, arbitrary URL parameters, model endpoints or streaming callbacks. One turn at a time, at most 32. Context overflow, malformed bytes, missing acknowledgement or runtime error is never transparently retried. A late post-seal request cannot invoke the model and makes the receipt incomplete.
- In RAM, the receiver records actual HTTP turn envelopes and bodies, actual final ChatML input, actual grammar input, raw decoded native model output, the enabled native diagnostic pipe and actual serialized client reply. The grammar is **input**, not a decision trace. The native stderr marker proves the log pipe was live; enabled warnings/errors go through that pipe. Native debug/info logging is disabled. No raw prompt, capture, token, private buffer or model transcript is part of the evidence file.
- The signed client retrieves exactly one bounded (at most 24 KiB) sample per audit page and sends it to the companion's local scanner, never the other way around. Audit transport itself is not recursively added back to the model log. Raw data stays in process/memfd memory. Core dumps and swap are disabled; the native process inherits egress denial. A count with zero detector hits does not establish absent OS, phone or third-party sinks. Keep separate independently witnessed network/device coverage in the P6 receipt.

**Status:** a successful model smoke is not a P6 task pass. Only actual phone A and B plus the full sink, origin and control receipts can satisfy the gate.

### Feedback after an unchanged refresh

When the model explicitly asks for a snapshot and the client supplies another full view of the **same task, history, visible roles/labels/values** (references may be reminted), the next model input notes that this requested read happened and the visible content did not change. It does not infer server state, select a different action, hide any option or issue another call. A first turn or ordinary action is unchanged. Only a successful preceding model response can establish this bounded, in-memory witness; it is cleared on errors, sealing or task boundaries. The full supplied prompt is still audited. See [the measured baseline and follow-up](../evidence/model/README.md).
