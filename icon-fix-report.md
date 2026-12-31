# Launcher icon fix (Rivet + Rivet Browser)

Branch: `fix/icon-sharp-colour` · base `main` at `5ed43531` · PR #94.
Not merged: Misty reviews, merges and signs.

## Root cause found from the evidence

Screenshot `bug-icons.jpg` shows One UI's Color palette themed icons enabled:
Phone, Play Store, Play Console, Settings and My Files are all grey tiles, while
Notebook and NetSpeed stay full colour. Both Rivet icons declared an adaptive
`<monochrome>` layer, so One UI replaced their colour with the palette grey/duotone
rendering of that layer:

- `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`
  pointed at `ic_launcher_monochrome.png`.
- `rivet-browser/app/src/main/res/mipmap-anydpi-v26/browser_launcher.xml` and
  `browser_launcher_round.xml` pointed at `browser_monochrome.png`.

The screenshot's Rivet tile (grey background, dark line-art portrait) is exactly the
old monochrome layer, not the full-colour foreground. Any monochrome layer, however
detailed, is recoloured by One UI, so the only way to keep the icons full colour
under that setting is to stop opting into themed icons.

The second complaint (soft/low quality at launcher size) was real too. Measured in
the 2048px masters:

- Rivet outer ring stroke: 15px at 2048 → **0.37px** at a 48px launcher tile.
- Browser linework: ~10px at 2048 → **~0.17px** at 48px (browser window is also
  narrower than the round portrait because its square corners must stay inside the
  66dp safe circle).

Both sets of linework were sub-pixel at 48–72px, so they blurred into grey mush.

## What changed

### 1. Full colour: removed adaptive monochrome layers

- Removed `<monochrome>` from all four adaptive icon XMLs (main `ic_launcher`,
  `ic_launcher_round`; browser `browser_launcher`, `browser_launcher_round`) and
  left a short XML comment explaining why.
- Deleted the now-unused `app/src/main/res/drawable-nodpi/ic_launcher_monochrome.png`
  (main notifications use the vector `ic_rivet_notification`).
- Kept `rivet-browser/app/src/main/res/drawable-nodpi/browser_monochrome.png` only
  because `BrowserWarmService` uses it as the foreground-service notification small
  icon (`R.drawable.browser_monochrome`). It is no longer referenced by any
  adaptive icon XML and cannot grey the launcher icon.
- `browser_background.xml` stays `#FFFFFF` and `ic_launcher_background.xml` stays
  `#000000`, matching the 2048px masters.

### 2. Sharp at launcher size: regenerated from the 2048px masters

Regenerated both apps directly from `rivet-logo-hq-master.png` (2048 RGB) and
`rivet-browser-hq-master.png` (2048 RGBA), not from smaller intermediates:

- Target-aware linework boldening at 2048px: binary opening isolates thin strokes
  from large white fills, then dilates only the thin white strokes and the thin
  black features (eyes/nose/mouth/hair gaps) so strokes thicken without filling in
  the face. Red earring colour is preserved from the masters (`#C30203` main,
  `#EC1819` browser) and slightly strengthened.
- Main adaptive foreground (`ic_launcher_adaptive_foreground.png`, and the identical
  `ic_launcher_foreground.png` used in-app): 1080×1080 RGBA, ring diameter 652px,
  `maxR/w = 0.3022`, centred `(539.5, 539.5)`.
- Browser adaptive foreground: 1080×1080 RGBA, `maxR/w = 0.3018`, centred
  `(539.5, 539.5)`.
- Legacy mipmaps regenerated at 48/72/96/144/192 for both square and round icons.
  Browser legacy square now uses the master's white surround with the dark window
  (previously dark full-bleed, inconsistent with the white adaptive tile) and round
  icons use the matching white circle / black circle shapes.
- `browser_portrait.png`, `browser_badge.xml`, sidebar marks and `docs/logo.png`
  were left unchanged (not launcher layers; already from the HQ master).

### 3. Padding and safe zone checked, not assumed

All adaptive foregrounds remain centred inside Android's 66dp safe circle
(`maxR/w <= 0.3056`): main `0.3022` (was `0.3023`), browser `0.3018` (was `0.3019`),
centres within 0.5px. The browser window is limited to 68% of the visible tile
because it is a square whose corners touch the safe circle; enlarging it further
would clip on circular masks, so the fix was bolder ink rather than unsafe padding.
Masks rendered: circle, squircle, rounded-square, teardrop (no art clipped).

## Visual proof (rendered and inspected)

- `docs/icon-fix/launcher-sizes.png` — both icons at actual 48/72/96/144/192px
  launcher tiles, 4× nearest zoom at 48/72/96px, and circle/squircle/rounded/teardrop
  mask proof at 144px.
- `docs/icon-fix/before-after.png` — old themed grey rendering (simulated from the
  old monochrome layers using One UI palette colours), old full-colour thin ink, and
  new full-colour bold ink at 72px with 2× zoom.

Inspected results: Rivet's ring, hair lines, eyes and red earring are legible from
48px upward; Browser's window border, top-bar dots/address pill and portrait are
legible from 48px upward, with no colour loss or grey theming.

## Tests (JiT + regression)

Updated/added:

- `app/src/test/java/com/kaiser/rivet/ui/LauncherIconTest.kt`: all four adaptive XMLs
  must have foreground/background and **no `<monochrome>`**; main monochrome assets
  gone; browser monochrome bitmap kept only for the notification path.
- `app/src/test/java/com/kaiser/rivet/ui/IconQualityJiTTest.kt`: safe zone/centre
  checks plus `launcherArtKeepsBoldLineworkAndFullColourForSmallSizes` (white ink
  coverage ≥ 0.255 main / ≥ 0.16 browser; red earring pixels ≥ 180 / ≥ 120).
  Before values: main 0.2465 white / 173 red, browser 0.1399 white / 92 red;
  after: main 0.2655 / 254, browser 0.1814 / 162.
- `app/src/test/java/com/kaiser/rivet/ui/GitHubLimitsIconJiTTest.kt`: notification
  icon still present; launcher `ic_launcher_monochrome` resolves to 0.
- `scripts/test_logo_assets.py`: asserts no `<monochrome>` in all four adaptive XMLs,
  main monochrome PNG absent, browser notification-only monochrome present,
  resolution/safe-zone/centring and ink coverage thresholds for both foregrounds.
- `scripts/test_github_limits_batch_jit.py`: adaptive XML wiring/no-monochrome test
  and updated browser hash-pin expectation.
- `rivet-browser/qa/verify-pair.py` and `test_browser_art.py`: refreshed SHA-256 pins
  for changed browser resources and added an explicit no-monochrome adaptive XML test.

Parent-red proof (new tests run against base `5ed43531` assets in a clean archive):

- `scripts/test_logo_assets.py`: 2 failures (`<monochrome>` present in both apps).
- `scripts/test_github_limits_batch_jit.py LogosTest`: 2 failures (`<monochrome>`
  present and stale browser pins).
- `rivet-browser/qa/test_browser_art.py`: 1 failure (monochrome layer present) and
  1 error (stale pinned resource hash).

Branch results:

- `python3 -m unittest discover -s scripts -p 'test_*.py'` — 205 tests OK (2 skipped).
- `python3 -m unittest discover -s rivet-browser/qa -p 'test_*.py'` — 29 tests OK.
- GitHub Actions `Android Build` on PR #94: green on final branch head
  (`python-checks` + `build`). Earlier attempts hit unrelated CI flakes: Maven
  Central HTTP 429 while Robolectric fetched `android-all-instrumented` (base
  `main` run 53021516682 failed the same way), then one pre-existing
  `PluginCoordinatorTest` timing flake. On the rerun that fetched the SDK jar, all
  new/updated icon tests passed (0 failures) and the only failure was that
  unrelated test.

## Skipped / left

- Merge, signing and release: intentionally left to Misty (per brief and AGENTS).
- No physical phone install was possible here; rendering was done from the exact
  adaptive layer geometry and masks at launcher densities. One UI themed-icon
  behaviour was verified from the bug screenshot and Android's `<monochrome>` contract.
- `browser_monochrome.png` remains in repo as the notification icon only; `browser_portrait.png`
  is unchanged UI art, not a launcher asset.
- User-walkthrough equivalent: launcher icons are static assets; verified the home
  tile at 48/72/96/144/192px and under circle/squircle/rounded/teardrop masks, with
  no app screen, chat/model switch or session flow changed by this fix.
