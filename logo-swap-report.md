# Rivet + Rivet Browser logo swap (script r on teal)

Branch: `fix/logo-swap` · base `main` at `b27dc531` · logo brief `LOGO-BRIEF.md`.
Final source: `icon-colour/rivet-logo-final.webp` (1600×1600, sha256
`e6dfedc560f70c61eca7e732564e98d359c79db5efb5ea4b88a5e918affae5c9`), black
handwritten script `r` (`#000000`) on a deep teal rounded square (`#005968`).

## Launcher icon wiring

Both Rivet and Rivet Browser use the same final logo; no distinguishing mark was
added (labels on the home screen separate the two apps). Adaptive icons keep
full colour, with no `<monochrome>` layer so One UI does not grey them.

- Main app (`com.kaiser.rivet`):
  - `drawable-nodpi/ic_launcher_adaptive_foreground.png` — 1080×1080 RGBA black
    script `r` on transparency, max radius `0.2974 × width` (safe circle is
    `33/108 = 0.3056`), sharpened/downsampled from the 1600px source with no
    upscaling.
  - `drawable/ic_launcher_background.xml` — full-bleed teal `#005968`.
  - Legacy mipmaps `mdpi` 48, `hdpi` 72, `xhdpi` 96, `xxhdpi` 144, `xxxhdpi` 192
    for `ic_launcher.png` (rounded teal tile) and `ic_launcher_round.png` (teal
    circle); transparent outside the shape.
- Rivet Browser (`com.kaiser.rivet.browser`):
  - `drawable-nodpi/browser_launcher_foreground.png` — same 1080×1080 foreground
    safe-zone geometry.
  - `drawable/browser_background.xml` — full-bleed teal `#005968`.
  - Legacy mipmaps at the same five densities for `browser_launcher.png` and
    `browser_launcher_round.png`.
- No monochrome adaptive layer in any of the four adaptive-icon XMLs; the
  notification bitmaps are separate from launcher theming.

## In-app logo spots replaced (old girl art)

- Main sidebar header: `drawable-{ldpi,mdpi,tvdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/sidebar_rivet_mark.png`
  (24/32/43/48/64/96/128 px) — now a teal circular badge with the black script `r`.
- Main browser start page: `BrowserScreen.kt` used `R.drawable.ic_launcher_foreground`
  (old circular girl art, scaled/cropped); now renders `R.drawable.rivet_logo`
  (1024px teal rounded tile with `r`) at 104 dp.
- Main notification small icon: `drawable/ic_rivet_notification.xml` — old girl
  silhouette vector replaced with a white script `r` vector path.
- Browser companion home logo: `browser_portrait.png` (used by
  `BrowserStyle.portrait()`) replaced by `browser_logo.png` (1024px teal rounded
  tile with `r`); `BrowserStyle.logo()`/`BrowserChrome` call updated.
- Browser notification small icon: `browser_monochrome.png` replaced by
  `browser_notification.png` (white script `r` silhouette) and
  `BrowserWarmService` updated. The dead `drawable/browser_badge.xml` wrapper was
  removed.
- README/docs mark: `docs/logo.png` regenerated at 2048×2048 from the same logo.

## Old art removed from the current tree (kept only in git history)

- `app/src/main/res/drawable-nodpi/ic_launcher_foreground.png`
- `rivet-browser/app/src/main/res/drawable-nodpi/browser_portrait.png`
- `rivet-browser/app/src/main/res/drawable-nodpi/browser_monochrome.png`
- `rivet-browser/app/src/main/res/drawable/browser_badge.xml`
- `docs/icon-fix/before-after.png`, `docs/icon-fix/launcher-sizes.png`
- All old girl-art launcher PNGs were overwritten in place.

## Visual proof

- `docs/logo-swap/launcher-dark.png` — both icons at 144 px on a dark wallpaper mock.
- `docs/logo-swap/launcher-light.png` — both icons at 144 px on a light wallpaper mock.
- `docs/logo-swap/launcher-sizes.png` — 48/72/96/144/192 px tiles for both apps plus
  circle/squircle/rounded/teardrop adaptive masks at 108 px; no `r` clipping.

Inspected all three renders: the script `r` stays legible from 48 px up, full
teal/black colour is retained on both wallpapers, and no mask crops the glyph.

## Tests

- `scripts/test_logo_assets.py` — decodes every generated PNG (stdlib decoder),
  checks teal/black/full-colour, no white/red old art, safe-zone radius
  `0.29–0.306`, legacy density sizes, 2048px docs logo, background teal, no
  monochrome layer, old-art absence.
- `scripts/test_github_limits_batch_jit.py` — updated safe-zone/colour checks and
  browser pinned-art hashes/names.
- `rivet-browser/qa/verify-pair.py` — refreshed the exact packaged-resource pins
  for the new browser logo, notification icon, and removed badge.
- Kotlin: `LauncherIconTest`, `IconQualityJiTTest`, `GitHubLimitsIconJiTTest`
  updated for the script-r logo, transparent fields, teal tiles, and renamed
  notification/logo resources.

Parent-red proof on base `b27dc531` (files copied into a clean archive):
`test_logo_assets` + `LogosTest` failed 34 assertions (old girl art still
present, old hashes, old white/red pixels, old `browser_badge.xml`), and the
browser QA art test failed (17 assertion failures + 1 error).

Local branch results:
- `python3 -m unittest discover -s scripts -p 'test_*.py'` — 217 tests OK (2 skipped).
- `python3 -m unittest discover -s rivet-browser/qa -p 'test_*.py'` — 29 tests OK.

CI: GitHub Actions `Android Build` on this PR (Kotlin tests run in the unit-test
shards; browser compile/QA and Python checks run in the other jobs).

## Signing

Final test ZIP via the e-owner signing kit, production signer, two APKs, and
versionCode 48 are produced after merge; the signing report records the ZIP
path, size, sha256, versionCode and signer fingerprint.
