# Mystx v16 with the OCR upgrade

This branch keeps the original v.16 dashboard, command set and Vault tags.
The only new tools are the OCR controls. The existing pass, account and reward
checks remain in place. Updating does not delete user data. Files saved only
in the temporary Drop tool should be exported before updating.

## User-visible changes

- Super Lens now includes **Extract**, an on-device text extraction and copy mode. Copy
  before a result runs local recognition. Extraction needs no AI key or cloud request.
  The existing premium access policy still applies.
- Existing Translate, Solve, Summary, Reply, QR, single-tilde suggestions, and double-tilde
  activation remain. The tilde suggestion bar also includes Extract.
- The selection surface displays a frozen screenshot. Crop coordinates are mapped to the
  screenshot with independent horizontal/vertical scales, and recognized regions are shown
  over that same image.
- **Read: Latin / Read: Hindi** selects the local recognizer independently from the
  translation target language. Hindi uses the bundled ML Kit Devanagari model.
- Extraction retains recognized line breaks, repeated values, case, and symbol-only text.
  It does not silently cut the result to 18/24 blocks. AI requests have a separate explicit
  input budget. Dense translations use a full scrollable result.
- A processing action can be cancelled. Closing, changing screen, locking, or rotating
  prevents obsolete results from being displayed or copied.
- **Mystx Edge** is an optional OCR-only handle in Settings. It is disabled by default and
  supports side, size, opacity, and drag position. It never opens general AI commands or Vault.
- **Mystx OCR** can be added through Android Quick Settings editing. It unlocks the device
  when necessary, collapses the shade, and requests the same extraction session without
  launching MainActivity.
- Extract scans the full screen. Tap or drag to select words, or use **Select all**
  and **Copy**. Lens highlights visible app text when available.

## Capture, privacy, and lifecycle

The accessibility service now declares screenshot capability and receives window/focus
events. Pixel OCR and the two new shortcuts require Android 11/API 30 or later. Typed Lens
on older supported Android versions retains an explicitly labelled accessibility-text
fallback; it is not presented as image OCR.

Every entry point goes through the same Lens owner. It checks entitlement before capture,
waits for an observed stable application window, and checks entitlement/context again
before a new action. If a recoverable capture failure occurs, Lens can use visible text from the same
verified window and tells the user when it does. A protected window or a denied
screenshot permission blocks that fallback.

Screen checks cover device lock, sensitive packages, password fields, and visible window
context. Secure-window protection is respected. Existing banking/UPI service auto-disable
behavior remains; the tile reports that the service is unavailable until it is re-enabled.
Unknown or incomplete privacy checks are blocked rather than assumed safe.

Screenshots are kept in memory only. Local OCR never uploads them. The frozen preview is
detached before its bitmap is released. One native ML Kit task owns its own independent crop;
cancelling its coroutine does not recycle memory still in use by native recognition.

## OCR resource policy

- Maximum recognizer input long edge: 2,200 pixels.
- Maximum recognizer input area: 3,000,000 pixels.
- Adaptive upscaling: at most 2x, subject to both limits.
- At most one sequential enhancement retry, chosen from small-text/quality/image conditions.
- Contrast or dark-background inversion is conditional, not applied to every input.
- A single selected recognizer is cached; models are not all run on every screenshot.
- No heavy offline multilingual engine was added. Telugu/Tamil remain benchmark work.
- Gemini Vision expansion was not part of this milestone; existing image AI behavior remains.

These are implementation bounds, not measured recognition-accuracy, latency, RAM, or battery
claims. Upscaling cannot reconstruct detail absent from the source image.

## Access and payment compatibility

Existing preference names and legacy pass expiry fields are preserved. A legacy pass is
migrated using its original remaining time, never reset to a new six hours. Monotonic expiry
does not fall back to wall time after the elapsed budget has run out. Boot/clock changes
cannot replenish the recorded budget.

Reward attempts accept only the matching completed placement. Repeated lifecycle/SDK
callbacks cannot grant a second pass for the same attempt. Pro is checked before ad loading
and showing. A six-hour reward is a feature pass, not an unlimited hosted-AI allowance.

Timed Pro plans retain their expiry. Malformed nonblank expiry values do not become lifetime
Pro. Genuine absent/null legacy expiry retains its existing compatibility meaning.

A clock anomaly affecting a timed Pro plan is distinguished from ordinary free access.
Recovery requires corrected device time and a successful profile refresh with usable
HTTPS server time. The dashboard requests a refresh when it resumes. Existing server
prices, payment verification endpoints, plan fields, and hosted quotas are preserved.

Client checks are not cryptographic proof of a reward and cannot make a modified APK
tamperproof. No Unity S2S reward endpoint or backend quota/payment system was invented.
Server-side entitlement and quota enforcement remains the backend's responsibility.

## Existing data and upgrade behavior

The update does not clear commands, Command Studio metadata, Vault, history, provider keys,
accounts, or unrelated settings. The configured command prefix is preserved; installing
this change does not force a prefix migration. Existing local snippets, clipboard actions,
and reading/exporting saved data keep their behavior.

For an in-place production upgrade, build with the existing application ID, the original
release signing key, and a versionCode greater than the installed build. A locally
debug-signed APK cannot replace an app signed with a different release key. Do not uninstall
the existing app as an upgrade workaround.

## Build and verification

Use the project's pinned Gradle/Android plugin/Kotlin versions and Android SDK 37 with JDK 21:

    ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug

The source retains the original release-signing environment contract and server
configuration. No signing keys or build-environment proxy settings are included.

The validation report covers the original source delivery. GitHub Actions runs the
current release checks. Automated tests
cover crop ownership/scales, text retention, cancellation lifetime, stale overlay responses,
OCR-only shortcut dispatch, bounded settings, expiry/boot/clock behavior, and reward callback
deduplication. They do not establish real-device OCR accuracy or live payment/ad correctness.

## Device acceptance checks before a release

1. Enable accessibility and test Extract/Copy on a photo, PDF, web page, and editable app.
   Check repeated numbers, standalone operators, line breaks, small text, and light/dark UI.
2. Switch Latin/Hindi reading scripts; confirm translation target choices remain independent.
3. Exercise single/double tilde, every existing Lens mode, and local QR decode.
4. Add the Quick Settings tile. Verify the underlying application, not the shade/dialog,
   is captured. Test locked/unlocked, service off, rapid taps, API 30, and API 31+.
5. Enable/drag/resize/fade Edge, rotate the device, and confirm sensitive/password/locked
   screens hide it. Check split-screen/floating-window privacy behavior.
6. Cancel/close during recognition and AI work; reopen, change selection, and verify no old
   result copies or renders. Check source-memory cleanup under repeated use.
7. Test free/no pass, rewarded completion/skip/failure, active/expired Pro, pass expiry,
   background/resume, process restart, reboot, clock changes, and verified Pro recovery.
8. Upgrade a copy of an existing installation with its original signing identity and verify
   commands, Vault, keys, history, settings, and valid remaining access before release.
9. Measure capture-to-copy latency, peak memory, APK size, and text/box accuracy on target
   phones/tablets. No observed failure percentage is claimed by this code delivery.
