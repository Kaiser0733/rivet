# AGENTS.md — rules for anyone working in this repo

## How the code must read (owner's law)

This codebase must read like a human wrote it. Not
AI-generated. The owner reads this code, and so will other
people — code that looks machine-written is a defect, same
as a bug.

- Comments are allowed. Over-explaining is not.
  - A comment earns its place only if it says something
    the code can't: WHY a choice was made, an invariant, a
    platform quirk, a workaround's reason, a warning.
  - Never narrate what the next line does. `// Create the
    file` above `createFile()` is banned. So are doc
    blocks that restate the function name or signature in
    prose.
  - If deleting a comment loses no information, delete it.
  - One line is the default. A comment block longer than
    about three lines needs a genuinely hard reason behind
    it.
- No filler words in comments or user-visible strings:
  "simply", "just", "easily", "robust", "seamless",
  "leverage", "utilize", "in order to", "it is important
  to note". Write plain.
- No section banners, divider comments, decorative ASCII,
  or emoji in code or comments.
- No commented-out code. Dead code gets deleted — git
  remembers it.
- Names carry the explanation. Prefer a clear name over a
  comment that explains a bad one.
- User-visible strings: plain, short, human. No corporate
  cheer, no padding, no AI voice. A string that explains
  an error states the real cause or says less — never
  invent a cause.
- Keep functions and files at a size a person can hold in
  their head. Readability beats cleverness, every time.

When you edit existing code, leave its comments at least
as lean as you found them — and trim any narration you
touch.

## Worker rules (binding on every run)

- Work only on the branch named in your prompt. Never
  merge, open a PR, tag, release, or build an APK.
- Never touch versionName / versionCode or the
  self-updater.
- Every fix ships a JiTTest: a test that FAILS on the
  parent commit and passes on yours. A fix whose test
  can't fail on the parent is a claim, not a fix.
- Stage files by name. Never `git add -A`.
- Write report.md at the repo root: what you changed, the
  evidence, and what you did NOT verify.
- Keep tool output small: redirect big logs to files and
  tail them. Never flood your own session.

## Browser identity

Google / SSO sign-in in WebViews is ALLOWED by the owner's direct
order (2026-12-06). Sign-in pages load and the user can log in inside
Rivet's browser like a normal browser. Do not re-add the WebView
sign-in block or the handoff banner.
