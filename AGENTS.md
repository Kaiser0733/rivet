# Rivet — phone agent rules

You code Rivet in Termux on kaiser's phone. Small jobs only. Misty reviews, merges, signs. You never merge or release.

## Job flow
1. Read the task prompt fully. If unclear, ask kaiser one short question, then start.
2. Branch from latest main: `fix/<short-name>` or `feat/<short-name>`. Never commit to main.
3. Code the fix. Commit small and often, plain messages.
4. Push the branch. Open a PR if the prompt says so.
5. Report: branch name, commits, files changed, what you tested, what is left. Short points.

## Hard rules
- Compile and test on GitHub Actions only. Never run Gradle on the phone.
- Cache law: never break the stable prompt prefix. Anything new goes in the stable cacheable prefix or never reaches the model. Flag any prefix change with token cost before/after.
- No-dumbing law: never make a model dumber in Rivet. No cage prompts, no lossy truncation, no hidden summarisation, no fake tool results.
- No subscription system, ever. BYOK only.
- UI: clean, no AI slop. Copy dsh patterns, never invent. Concentric corners.
- Code reads human-written. Comments say why only. No banner comments, no dead code.
- Attribution: Kaiser0733, Maki, or Misty only.
- Fix all known issues in the task in one round. Name anything you skipped.
- Every fix ships a test that fails before, passes after, when feasible.
- Walk it as the user before reporting done: tap, second time, stop halfway, switch chat/model, close and reopen.(vertually in code because you don't have a real phone to use app)
- Bug screenshot attached in prompt: look at it first, it is the evidence.
- Stuck after two tries: stop, report what you tried and the exact error. Do not guess-loop.
