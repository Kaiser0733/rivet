# Logo regeneration report (`fix/logo-regen-hq`)

Base commit: `b6e7ba1e` (`origin/main`).
Masters used:
- `rivet-logo-hq-master.png` (2048x2048 RGB): Rivet main app circular white-ring portrait with red earring on pure `#000000`.
- `rivet-browser-hq-master.png` (2048x2048 RGBA): Rivet Browser rounded black browser window with 3 dots, address bar, horizontal divider, and portrait inside; exterior white masked out via 4x supersampled rounded-rectangle alpha mask (`left=87, top=87, right=1962, bottom=1961, radius=185`) so corners are transparent with no white halo and the horizontal white divider stays opaque.

## Changes
- Replaced all main app launcher, adaptive foreground/background/monochrome, sidebar mark, and `docs/logo.png` assets from `rivet-logo-hq-master.png`.
  - `app/src/main/res/drawable/ic_launcher_background.xml`: `#000000`.
  - `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`: wired `@drawable/ic_launcher_monochrome` (high-res PNG, legacy `ic_launcher_monochrome.xml` stays absent).
- Replaced all `rivet-browser` companion launcher, adaptive foreground/background/monochrome, portrait, and badge assets from `rivet-browser-hq-master.png`.
  - Removed old `rivet-browser/app/src/main/res/drawable/browser_monochrome.xml` and `browser_frame.xml`.
  - `rivet-browser/app/src/main/res/drawable/browser_background.xml`: `#FFFFFF` so the dark browser window stays crisp and legible on all launcher mask shapes.
  - `rivet-browser/app/src/main/res/drawable/browser_badge.xml`: renders `@drawable/browser_portrait` directly without the old vector frame overlay.
  - `rivet-browser/app/src/main/java/com/kaiser/rivet/browser/companion/BrowserStyle.kt`: removed circle clip and 1.48x zoom from `portrait()` so the browser window displays unclipped (`FIT_CENTER`).
  - `rivet-browser/app/src/qualified/AndroidManifest.xml`: `android:roundIcon="@mipmap/browser_launcher_round"` with matching `mipmap-anydpi-v26/browser_launcher_round.xml`.
  - `rivet-browser/qa/verify-pair.py` and `rivet-browser/qa/test_browser_art.py`: updated SHA-256 artwork pins and copied `mipmap-*` folders in the art test.
- Added stdlib-only JiT test `scripts/test_logo_assets.py` (no Pillow required in CI) and updated `scripts/test_github_limits_batch_jit.py`, `app/src/test/java/com/kaiser/rivet/ui/LauncherIconTest.kt`, and `app/src/test/java/com/kaiser/rivet/ui/GitHubLimitsIconJiTTest.kt`.

## Generated dimensions

| Path | Dimensions | Size |
|---|---|---|
| `docs/logo.png` | 2048x2048 | 512229 B |
| `app/src/main/res/drawable-nodpi/ic_launcher_adaptive_foreground.png` | 1080x1080 | 160275 B |
| `app/src/main/res/drawable-nodpi/ic_launcher_foreground.png` | 1080x1080 | 160275 B |
| `app/src/main/res/drawable-nodpi/ic_launcher_monochrome.png` | 1080x1080 | 65837 B |
| `app/src/main/res/mipmap-mdpi/ic_launcher.png` | 48x48 | 3553 B |
| `app/src/main/res/mipmap-hdpi/ic_launcher.png` | 72x72 | 6403 B |
| `app/src/main/res/mipmap-xhdpi/ic_launcher.png` | 96x96 | 9073 B |
| `app/src/main/res/mipmap-xxhdpi/ic_launcher.png` | 144x144 | 14568 B |
| `app/src/main/res/mipmap-xxxhdpi/ic_launcher.png` | 192x192 | 20862 B |
| `app/src/main/res/mipmap-mdpi/ic_launcher_round.png` | 48x48 | 4953 B |
| `app/src/main/res/mipmap-hdpi/ic_launcher_round.png` | 72x72 | 8745 B |
| `app/src/main/res/mipmap-xhdpi/ic_launcher_round.png` | 96x96 | 12219 B |
| `app/src/main/res/mipmap-xxhdpi/ic_launcher_round.png` | 144x144 | 19886 B |
| `app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png` | 192x192 | 28304 B |
| `app/src/main/res/drawable-ldpi/sidebar_rivet_mark.png` | 24x24 | 1679 B |
| `app/src/main/res/drawable-mdpi/sidebar_rivet_mark.png` | 32x32 | 2701 B |
| `app/src/main/res/drawable-tvdpi/sidebar_rivet_mark.png` | 43x43 | 4165 B |
| `app/src/main/res/drawable-hdpi/sidebar_rivet_mark.png` | 48x48 | 4871 B |
| `app/src/main/res/drawable-xhdpi/sidebar_rivet_mark.png` | 64x64 | 7377 B |
| `app/src/main/res/drawable-xxhdpi/sidebar_rivet_mark.png` | 96x96 | 12067 B |
| `app/src/main/res/drawable-xxxhdpi/sidebar_rivet_mark.png` | 128x128 | 16690 B |
| `rivet-browser/app/src/main/res/drawable-nodpi/browser_launcher_foreground.png` | 1080x1080 | 123755 B |
| `rivet-browser/app/src/main/res/drawable-nodpi/browser_monochrome.png` | 1080x1080 | 46838 B |
| `rivet-browser/app/src/main/res/drawable-nodpi/browser_portrait.png` | 1024x1024 | 329270 B |
| `rivet-browser/app/src/main/res/mipmap-mdpi/browser_launcher.png` | 48x48 | 3669 B |
| `rivet-browser/app/src/main/res/mipmap-hdpi/browser_launcher.png` | 72x72 | 6710 B |
| `rivet-browser/app/src/main/res/mipmap-xhdpi/browser_launcher.png` | 96x96 | 10263 B |
| `rivet-browser/app/src/main/res/mipmap-xxhdpi/browser_launcher.png` | 144x144 | 18834 B |
| `rivet-browser/app/src/main/res/mipmap-xxxhdpi/browser_launcher.png` | 192x192 | 28934 B |
| `rivet-browser/app/src/main/res/mipmap-mdpi/browser_launcher_round.png` | 48x48 | 3037 B |
| `rivet-browser/app/src/main/res/mipmap-hdpi/browser_launcher_round.png` | 72x72 | 5489 B |
| `rivet-browser/app/src/main/res/mipmap-xhdpi/browser_launcher_round.png` | 96x96 | 8521 B |
| `rivet-browser/app/src/main/res/mipmap-xxhdpi/browser_launcher_round.png` | 144x144 | 15286 B |
| `rivet-browser/app/src/main/res/mipmap-xxxhdpi/browser_launcher_round.png` | 192x192 | 22838 B |

## Safe zone metrics (Android 66/108 = `maxR/w <= 0.3056`)
- `ic_launcher_adaptive_foreground.png`: center `(539.5, 539.5)`, `maxR/w = 0.3023`
- `ic_launcher_monochrome.png`: center `(539.5, 539.5)`, `maxR/w = 0.3020`
- `browser_launcher_foreground.png`: center `(539.5, 540.0)`, `maxR/w = 0.3019`
- `browser_monochrome.png`: center `(539.0, 539.5)`, `maxR/w = 0.3019`

## Verification
- Parent-red: `scripts/test_logo_assets.py` run against `b6e7ba1e` failed with 13 failures (missing browser mipmaps, legacy `browser_monochrome.xml` still present, `docs/logo.png` 432x432, background not `#000000`).
- Branch tests:
  - `python3 -m unittest discover -s scripts -p 'test_*.py'` — 205 tests OK (2 skipped).
  - `python3 -m unittest rivet-browser/qa/test_browser_art.py` — 2 tests OK.
  - `python3 -m unittest -v scripts/test_logo_assets.py` (stdlib-only) — 4 tests OK.
- Visual preview rendered and checked across circle, rounded-square, monochrome, checkerboard transparency, and legacy mipmaps for both apps.

## Not verified locally
- Gradle Android unit tests, lint, and resource merge were not run locally; pushed branch CI run will verify those.
- No APK built, no device install, no merge, no zip.
