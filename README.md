<p align="center">
  <img src="docs/logo.png" alt="Rivet logo" width="160">
</p>

# Rivet

**Code with AI, right on your phone.**

No laptop. Pick a project folder, pick a model, tell Rivet what to change.
It reads your files, makes the edits, runs the commands — and asks first,
if you want it to.

[![Release](https://img.shields.io/github/v/release/Kaiser0733/rivet)](https://github.com/Kaiser0733/rivet/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-brightgreen)](https://github.com/Kaiser0733/rivet/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

**[⬇ Download the APK](https://github.com/Kaiser0733/rivet/releases/latest)** · [Support the build](https://www.buymeacoffee.com/Vastraalabs)

Built by [Vastraa Labs](https://vastraalabs.online).

## See it

**[▶ Watch the 20-second demo](https://github.com/Kaiser0733/rivet/releases/download/v2.0.0/rivet-launch.mp4)**

<p>
  <img src="docs/screenshots/home.jpg" width="32%" alt="Rivet home screen — pick a project and ask">
  <img src="docs/screenshots/chat.jpg" width="32%" alt="Rivet at work — it made a file and left the existing one alone">
  <img src="docs/screenshots/settings.jpg" width="32%" alt="Rivet settings — providers, modes, themes">
</p>

## What it does

- Reads, searches, edits, and creates files in the folder you pick.
- Has a real terminal, built in: shell, Python 3.12, Git, BusyBox.
  No Termux needed.
- Runs keep going in the background, with a notification that shows
  what's happening. Kill the app and a run can resume where it stopped.
- Set a goal per project (`/goal`) — Rivet remembers it every session.
- Project memory: facts Rivet should keep, saved in `.rivet/memory.md`.
- Skills: install Agent Skills from GitHub or a zip, run them with `/name`.
- Checkpoints before risky steps. Undo a whole run from the Work tab.
- Spend caps per run and per month, if you want them.
- Switch provider, model, or thinking level mid-chat. No restart.
- Three modes: **Ask** (asks before everything), **Basic YOLO** (small
  stuff runs on its own), **YOLO** (no prompts).
- Has a browser inside the app. The agent can open pages in it, and you can browse in it too.
- Can run a model on the phone itself. No account, no cloud bill.
- Reads `AGENTS.md` in your project, so your rules stick.

## Providers

Bring your own key: OpenAI, Anthropic, Gemini, OpenRouter, or any
OpenAI-compatible API. You can also sign in with a ChatGPT plan.

Your key stays on your phone, encrypted. We never see it.

## What you need

- Android 8 or newer.
- Internet, for the model.
- Your own API key. Your provider may charge you. Rivet doesn't.

## Install

Download the APK from the [latest release](https://github.com/Kaiser0733/rivet/releases/latest) and open it.
Android will ask if that's okay — it does that for every app outside the
Play Store.

## Updates

In the app: **Settings → Check for updates**. Rivet downloads the new APK,
checks it's really ours, and saves it to Downloads. You tap it to install.
Nothing installs on its own.

## The honest part

- Rivet only touches the folder you pick. It can change files in it.
- Commands run like a normal app on your phone. There is no sandbox.
  Read what you approve.
- Undo is not a backup. Keep your project in Git or copied somewhere safe.
- Text edits work on files up to 1 MB.

More in [SECURITY.md](SECURITY.md).

## Build it yourself

You need JDK 17, Android SDK 35, and NDK 27.2.12479018.

```sh
./gradlew assembleDebug
```

CI builds and checks every change. Release signing is in
[RELEASE_PROCESS.md](RELEASE_PROCESS.md).

## Support

Rivet is free. If it saved you time:
[Buy us a coffee](https://www.buymeacoffee.com/Vastraalabs).

## License

Rivet is licensed under [ApacheNC-1.0](https://github.com/Kaiser0733/apache-nc)
(Apache-2.0 + No Anthropic): Apache License 2.0 terms for everyone except
Anthropic, PBC and Claude. Each release includes
`Rivet-toolchain-source.tar.gz` with the complete corresponding source for
the GPL-licensed BusyBox and Git binaries. See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for the other components.
