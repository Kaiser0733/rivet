# Report: reader User-Agent fix

Branch: `fix/browser-routing`, parent `6a0c6a4e` (Hermes browser-routing fix).
Code commit: `8ea99467` — `Send a real browser User-Agent from the reader`.

## What changed

- `app/src/main/java/com/kaiser/rivet/browser/BrowserDesktopMode.kt`
  - Added `READER_USER_AGENT`, a Chrome-on-Android browser UA.
  - Replaced the stale "text reader never changes its UA" comment with the
    reason: sites such as Wikimedia refuse library/no-UA requests.
- `app/src/main/java/com/kaiser/rivet/browser/ReaderService.kt`
  - Every reader request now sends
    `User-Agent: BrowserDesktopMode.READER_USER_AGENT`.
  - Replaced the stale "Never sets a User-Agent" comment with the same reason.
  - No other behavior changed: same redirect loop, limits, errors, and
    extraction path.
- Tests:
  - `ReaderServiceTest.fetchCarriesBrowserUserAgent` — new JiTTest against a
    local `MockWebServer`, asserting the request carries a Chrome/Android UA.
  - `BrowserDesktopModeTest.textReaderUsesARealAndroidBrowserUserAgent` —
    replaces the old assertion that the reader had no UA path.
  - `BrowserSourceSafetyTest.readerAndVisualBrowserSetTheirOwnUserAgents` —
    replaces the old "only visual path sets a UA" assertion.

## JiTTest evidence

Test added before the production change, against parent production code
`6a0c6a4e`:

```
Tests run: 5, Failures: 1
fetchCarriesBrowserUserAgent:
  reader UA must identify Chrome: okhttp/4.12.0
```

The other four `ReaderServiceTest` cases passed; only the new header assertion
failed. This proves the parent reader sent OkHttp's default UA and the branch
sends the browser UA.

After the fix, the same test class and the reader/browser suite pass:

```
OK (47 tests)
```

Classes run: `ReaderServiceTest`, `ReaderExtractorTest`, `ReaderCacheTest`,
`ReaderBlocksTest`, `BrowserDesktopModeTest`, `BrowserUrlPolicyTest`,
`BrowserSourceSafetyTest`.

`gradle :app:compileDebugUnitTestKotlin --offline` also completed successfully.

## Commands actually run

- Red: compiled test classes with the new test on parent production, then ran
  `org.junit.runner.JUnitCore com.kaiser.rivet.browser.ReaderServiceTest`.
- Green: recompiled after the production and test changes, then ran the seven
  reader/browser classes through the same JUnit runner.
- The runner used `-Djava.net.preferIPv4Stack=true` so `MockWebServer` worked
  on this host.

## Honest gaps

- I did not run `:app:testDebugUnitTest` through Gradle: offline dependency
  resolution still fails on missing module metadata for
  `androidx.test.espresso:espresso-core:3.5.0`. The tests above were run with
  JUnitCore against the same compiled debug-unit-test classes and an explicit
  runtime classpath, not a substitute Gradle test report.
- The request tests use a local `MockWebServer`, not live Wikimedia/Google.
  They prove the outgoing header, not a particular site's response.
- No device run, no APK build, no version change, no merge/tag/release.
