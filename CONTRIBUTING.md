# Contributing to Mystx

Thanks for wanting to contribute! Here's everything you need to know.

## Project Philosophy

- **Zero external dependencies** for networking/JSON — use `HttpURLConnection` and `org.json`
- **APK size** — compare builds of the same variant and explain any significant increase
- **API 23+ compatibility** — every feature must work on Android 6.0+
- **Privacy first** — document every destination, minimize shared data, and preserve consent, pause and per-app controls. See the [privacy and Play review](docs/privacy-and-play-review.md).

## Development Setup

```bash
git clone https://github.com/YOUR_USERNAME/Mystx.git
cd Mystx
```

Open in Android Studio (latest stable), sync Gradle, and build:

```bash
./gradlew assembleDebug
```

You'll need a real device to test — the Accessibility Service doesn't work properly in emulators.

## What You Can Contribute

| Area | What's needed |
|:-----|:-------------|
| **Commands** | New built-in AI commands with useful prompts |
| **Providers** | Integrations with OpenAI-compatible endpoints |
| **Translations** | New language strings in `app/src/main/res/values-XX/strings.xml` |
| **Bug fixes** | Especially around text replacement edge cases in specific apps |
| **UI** | Material 3 improvements that respect both AMOLED dark and light themes |

## Architecture Overview

```
service/AssistantService.kt  → Core accessibility event handling
service/CommandRunner.kt     → Shared request policy (key rotation, rate limits, errors),
                                used by both the accessibility flow and the popup below
ui/processtext/*.kt          → ACTION_PROCESS_TEXT entry point (the text-selection popup) —
                                same setup gate and commands, with explicit selection as input
api/*Client.kt               → AI provider communication
manager/KeyManager.kt        → Encrypted key storage + rotation
manager/CommandManager.kt    → Command CRUD + trigger matching
ui/*Screen.kt                → Jetpack Compose screens
```

Key behaviors to understand before touching core code:
- **Trigger detection** uses a fast-exit optimization (last character check) before full scan
- **Longest match** wins when multiple triggers could match
- **Text replacement** tries `ACTION_SET_TEXT` first, falls back to clipboard paste
- **Spinner animation** runs inline in the text field during AI processing
- **The text-selection popup** shares `CommandRunner` with the accessibility flow, but has no
  live text field of its own — it can only offer Insert/Copy on the popup's own result, not the
  built-in clipboard/undo commands

## Testing Guidelines

Add unit tests under `app/src/test/` for logic you can test without a device (see the existing
suite for patterns). For anything touching the accessibility service or the text-selection popup,
manual testing on a real device is still essential:

1. **Test required setup.** Close before agreeing and verify no app content opens. Then accept the disclosure, turn on Mystx Accessibility and notifications and exempt the app from battery optimization. Revoke each setting separately, check that only the missing step returns, and restore it.
2. **Test trigger detection** — type triggers in WhatsApp, Gmail, Notes, and Chrome
3. **Verify password fields are skipped** — type a trigger in a password field, nothing should happen
4. **Test the available command types.** Try an offline snippet, an AI command using a configured provider and built-in text AI with an eligible Pro test account. Built-in text AI requires no personal API key.
5. **Check the undo command** — `?undo` should restore previous text
6. **Test the text-selection popup** — select text in an app, tap Mystx in the Copy/Share
   menu, run a command, and confirm Insert/Copy work when active and when paused. Turning off the Android service should return the popup to setup.
7. **Verify on API 23** — if you use any newer API, guard it with a version check
8. **Check the privacy dashboard.** Test pause, app blocks, shortcuts only, consent withdrawal and optional screen context with synthetic text. Follow the [release checks](docs/privacy-and-play-review.md#verification-before-distribution).

## Code Style

- Kotlin, following the existing conventions in the codebase
- No auto-formatting tools — just match what's already there
- Compose UI follows the existing component patterns in `ui/components/`
- Keep functions focused and small

## Submitting a PR

1. Fork and create a branch: `feature/your-thing` or `fix/the-bug`
2. Make your changes
3. Test on a real device with the Accessibility Service enabled
4. Run `./gradlew assembleDebug` — it must build cleanly
5. Open a PR against `master` — fill in the template

## What I Won't Merge

- PRs that add third-party networking/JSON libraries
- Changes that break API 23 compatibility without version guards
- Features that collect user data or add telemetry
- Code that doesn't build cleanly

## Questions?

Open a Discussion on the repo or reach out to me directly. Happy coding!
