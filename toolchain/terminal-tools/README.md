# Android terminal companion toolchain

This folder prepares Rivet-native candidates without assembling an APK. The
workflow is manually dispatched and read-only with respect to the repository.
A definition or a successful host test does **not** mean the binaries ship.

## Build and review

1. On the reviewed `fix/terminal-gh` source branch, dispatch the existing
   **Toolchain git** workflow (`.github/workflows/toolchain-git.yml`). Its
   terminal job runs on that branch with no input required; after integration,
   the `terminal_tools` input also selects it elsewhere. The existing workflow
   can be dispatched before any merge. It uses Android NDK
   r27c (API 26, arm64 only), Go 1.27.5 and Rust 1.96.0. The exact source URLs
   and SHA-256 values are in `sources.tsv`. The URL and hashes follow the
   [Termux package recipes](https://github.com/termux/termux-packages/tree/master/packages);
   the executed recipes are Rivet's and do not install Termux packages.
2. Review the `rivet-terminal-arm64` artifact. It contains ten executable
   candidates, their hashes, per-command installed and raw DEFLATE byte counts,
   dependency locks and original upstream notices. Review the transitive
   license inventory before shipping. Fail closed if a pinned source or notice
   is missing. Each executable must be arm64 Android PIE with 16 KiB load
   alignment, system Bionic dependencies and no Termux prefix.
3. In an isolated clone of the reviewed source, run
   `bash toolchain/terminal-tools/import-candidate.sh /path/to/extracted-artifact`.
   It rechecks every hash and ELF, installs the immutable Zone E files and
   bundles the notice texts. Run `python3 -m unittest discover -s scripts -p
   'test_terminal_tools.py'` and the focused Android unit tests
   `ToolchainTerminalCommandsJiTTest` and `GitHubTerminalLoginJiTTest`.
   The app's independent checks-only CI and hb review still apply to the exact
   resulting commit. No APK is needed for any of these steps.

The terminal receives only actual executable entries from the app's native
library directory, via Rivet's existing farm. A missing file never creates a
fake command or a prompt claim. The normal curl/wget paths, URL checks and TLS
behavior are unchanged. Full curl is deliberately named `rivet-curl`. Its native
build enables HTTP and HTTPS only and uses the normal project shell, network
permission and approval/cancellation route. It is not the app's restricted
download tool. Its capabilities are discoverable through the existing terminal
interface (`command -v`); no model prompt or tool definition is expanded. `tar`
and `gzip` already exist via BusyBox; a new artifact replaces only `tar`
with maintained libarchive and adds libarchive's `unzip`. A prebuilt Termux
prefix, writable executable shim, SSH server and governor changes are not part
of this work. Rust `rg` uses its default regex engine, with no optional PCRE2.

On Android, SSHFP DNS lookups are advisory, including with
VerifyHostKeyDNS enabled. A matching DNS reply does not bypass
known_hosts or strict host key checking.

Installed bytes and raw DEFLATE bytes are measured by the build job. DEFLATE
is only a packaging estimate; actual APK packaging varies and was not measured.
Gzip reuses the already-shipped BusyBox executable (zero additional binary
bytes). Node/npm are deferred: [upstream Linux arm64 Node 24.24.0](https://nodejs.org/download/release/latest-v24.x/)
is already 31 MB compressed as a rough comparison, not an Android artifact.
There is no measured Android/npm fit or accepted size budget for including it.

## GitHub sign-in boundary

Android Settings → Account & providers → GitHub Connect is unchanged: it
stores the encrypted app token for in-app Git pushes. The terminal never gets
that token via command arguments, environment, stdin, config file or a new
helper. Users who want the separate CLI can run `gh auth login` in Rivet's
terminal. Its own config lives in app-private toolchain storage, but commands
that run as Rivet's app user, including the agent's terminal commands, may read
it. It is not the encrypted in-app token store. Do not enter a token into chat.
The user's own explicit `GH_TOKEN` environment variable remains GH CLI's
upstream behavior; Rivet never creates or fills it.

## Later phone check (only after an authorized install)

Open Rivet's built-in terminal from a disposable project and check
`command -v gh curl rivet-curl jq ssh scp ssh-keygen rg zip unzip tar gzip`. Confirm
`gh --version`, `gh api --help`, `rivet-curl --version`, `jq --version`,
`ssh -V`, and `rg --version`. Check an ordinary scratch ZIP create/list/extract
round trip and `tar -czf` followed by `tar -tzf`. In a CLI profile with no
auth, `gh auth status` should report that honestly. Only the account owner
should test actual login and `gh api user` with their own explicitly authorized
account. Test a second terminal open and an install-over to verify link repair
and persistence; never uninstall. These platform/login checks cannot be
claimed from the host or ELF checks.
