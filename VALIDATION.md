# Mystx OCR update — validation record

Prepared on 15 December 2026 for the first implementation milestone based on `v.16.zip`.

## Delivery status

The source changes for local OCR extraction, OCR-only Edge and Quick Settings shortcuts,
and the accompanying access-control work are implemented. This is a **source delivery**.
No APK was produced, and a complete Android build, Android unit-test run, lint run, or
device acceptance run has **not** passed in this environment.

The attempted build requested:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Dependency resolution was blocked by the execution environment's network policy:

```text
Network access to "https://dl.google.com:443" was blocked by policy.
```

No network workaround was used after this explicit block. Project dependency versions
were not downgraded to make an incomplete environment appear to pass.

## Checks actually completed

| Check | Observed result | What this establishes |
| --- | --- | --- |
| Kotlin PSI syntax parsing | 139 `.kt` / `.kts` files; zero syntax errors | All checked Kotlin files parse. This does not resolve symbols or type-check the whole application. |
| XML parsing | 74 files; all parsed | XML is well-formed. This is not Android resource linking or manifest validation by AGP. |
| Shortcut resource review | All 16 referenced strings and the OCR drawable exist; service resource references resolve | Referenced local resources and service wiring were checked. |
| Pure geometry/text tests | 8/8 test bodies passed | Crop clipping, separate coordinate scales, input bounds, repeated text/operators/line breaks, and adaptive retry selection. |
| Pure access-time tests | 12/12 test bodies passed | Time-budget, boot, elapsed-time, and wall-clock policy logic. |
| Pure Pro-expiry tests | 9/9 test bodies passed | Expiry parsing and legacy/no-expiry distinctions. |
| Pure reward-attempt tests | 5/5 test bodies passed | Matching placement and stale/duplicate callback guards. |
| Pure shortcut-broker tests | 6/6 test bodies passed | OCR-only dispatch, connection ownership, unavailable/busy states, and observer failures. |
| Original archive integrity | SHA-256 unchanged | The supplied archive was retained unchanged. |
| Source comparison | No original source files deleted | Existing files and storage modules remain in the working copy. Runtime compatibility still requires an upgrade test. |

**Total: 40 pure test bodies passed through standalone assertion adapters.** These were
not executed by Gradle/JUnit. The adapters use enforcing assertions, not no-op stubs, and
execute the existing test bodies against the corresponding production helpers. The
adapters and build-environment files are outside the delivered source tree.

The project includes 12 new test files containing 78 test methods in total. The remaining
38 Android/Robolectric test methods were **not run**. Existing project tests also did not
complete under Gradle.

## Partial compilation: scope and limits

These isolated checks used JDK 21.0.2, the installed Android SDK 37 API jar, and the
Kotlin 2.4.0 compiler/standard library bundled with the available Gradle distribution.
Where needed, the available coroutine library was 1.10.2. These are **not** a substitute
for the project's pinned Kotlin 2.4.10 and coroutine 1.11.0 build.

The following checks completed with exit code 0:

- The four production OCR engine/helper files compiled using real Android API signatures.
  Unavailable Google Tasks / ML Kit APIs and the application's `ScreenTextBlock` contract
  were represented by minimal signature stubs outside the project.
- The production Edge preferences, Edge controller, shortcut broker, and tile service
  compiled against the Android API jar. Only generated `R` constants and the
  `RequiresApi` annotation were stubbed.
- The production screen guard compiled against the Android API jar and the capture-context
  contract. This verifies API-level source shape, not the behavior of real window trees.
- The production session controller, selection overlay, screen guard, access manager,
  access-time policy, and Pro-expiry policy compiled together with external app-provider,
  unlock-activity, and OCR engine API signature stubs.

Signature stubs cannot establish vendor binary compatibility or real ML Kit behavior.
These checks did not compile the entire accessibility service, all Compose UI, every
application module, generated Android resources, or the complete dependency graph.
No offline-check stubs or toolchain/proxy files are included in the deliverable.

## Source fixes found during validation

- Corrected malformed multiline strings and an invalid command-result branch while
  replacing the previous Lens launch implementation with the shared session controller.
- Restored missing `Intent` and `MystxVaultStore` imports in the accessibility service.
- Escaped two embedded quoted examples in the existing Quick Start screen. Both caused
  Kotlin syntax errors in the supplied source.

## Behavior that still requires real validation

No measured OCR accuracy, failure percentage, capture-to-copy latency, peak RAM, battery
cost, or APK size is claimed. In particular, the following need a complete dependency
environment and real devices before release:

1. Run all three Gradle tasks above with the project's pinned dependencies and SDK 37.
2. Check Latin and Hindi OCR, repeated numbers, operators, line breaks, dark backgrounds,
   small text, crop boxes, QR, and every existing Lens mode.
3. Test the tile on API 30 and API 31+, including notification shade dismissal, locked
   devices, unavailable accessibility, rapid taps, and OEM-specific behavior.
4. Exercise Edge preferences, dragging, rotation, split-screen, password fields, banking
   screens, and screenshot-restricted windows.
5. Cancel and close during native OCR and AI requests, then reopen and check that no stale
   result appears and that screenshots/crops are released safely.
6. Test free access, reward completion/skip/failure, active/expired Pro, cached AI answers,
   app backgrounding, process recreation, reboot, clock changes, and fresh profile recovery.
7. Verify real ad SDK callbacks, backend time headers, payment verification, configured
   prices, subscription expiry, and daily hosted-AI limits in the intended environment.
8. Test an in-place upgrade from an existing installation with its original signing key
   and a higher versionCode. Confirm commands, Vault, history, accounts, keys, preferences,
   and valid remaining access survive. Do not uninstall the existing app as a workaround.

Client checks reduce ordinary bypass paths but cannot make a modified APK tamperproof.
This milestone does not add server-to-server ad verification or change backend payment
and quota enforcement.

## Scope and provenance

`OCR_UPDATE.md` describes the implemented behavior and resource bounds. Omni, Flow,
Telugu/Tamil OCR engine evaluation, and optional Gemini Vision expansion remain outside
this first milestone. Existing symbol triggers and configured command-prefix settings
are preserved; no database reset or forced prefix migration was added.

The original archive SHA-256 is:

```text
d036033354b4740daf7f09ce850b142d463e12da7a8b85677c80b859a53428ac
```

The source retains the existing application ID, version fields, build configuration,
and release-signing contract. A release version bump and signing belong to the actual
release build. This archive contains no newly generated signing keys, build toolchains,
dependency caches, or environment-specific network settings.
