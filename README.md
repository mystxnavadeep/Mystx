<div align="center">

<br>

<img src="playstore-icon.png" width="140" alt="Mystx Icon" />

<br>

# Mystx

### Write, translate and get answers inside Android apps

For a correction, type **`can we met at 3? ?fix`**. For an answer, try **`What is 15% of ₹800? ?ask`**.
You can also select text and choose Mystx in supported apps.

<br>

[![Android](https://img.shields.io/badge/Android-3DDC84?style=for-the-badge&logo=android&logoColor=white)](#-getting-started)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](#%EF%B8%8F-tech-stack)
[![License: MIT](https://img.shields.io/badge/MIT-blue?style=for-the-badge&logo=opensourceinitiative&logoColor=white)](LICENSE)

[![Latest Release](https://img.shields.io/github/v/release/mystxnavadeep/Mystx?style=flat-square&label=Latest&color=brightgreen)](https://github.com/mystxnavadeep/Mystx/releases/latest)
[![Build](https://img.shields.io/github/actions/workflow/status/mystxnavadeep/Mystx/build.yml?branch=master&style=flat-square&label=CI)](https://github.com/mystxnavadeep/Mystx/actions/workflows/build.yml)

<br>

[<img src="https://img.shields.io/badge/⬇_Download_APK-282828?style=for-the-badge" alt="Download APK" height="36">](https://github.com/mystxnavadeep/Mystx/releases/latest)

<br>

</div>

## 🚀 Getting Started

1. Install the APK from [Releases](https://github.com/mystxnavadeep/Mystx/releases/latest). Complete required setup, then continue as a guest to try an offline example and choose a Quick Explain language.
2. Choose an AI mode. Free access uses a six-hour rewarded video pass and your configured provider, such as [Gemini](https://aistudio.google.com/api-keys), Sarvam, OpenCode, B.ai or a compatible endpoint such as Groq. Provider costs and limits may apply. Signed-in Pro users can use a daily allowance of Mystx AI for text. Image analysis uses your own Gemini key.
3. Select a message and tap **Mystx Commands** to preview an edit, or **Mystx Explain** for an explanation and follow-up questions. You can share text or an image to Mystx from the Android share sheet.
4. For inline typing, put a trigger at the **end** of your message. The examples use the default `?` prefix. Change it in Settings. Some editors do not support replacement.

## ⚙️ Shortcuts

| Trigger | Action |
|---------|--------|
| `?ask` | Answer a question |
| `?fix` | Correct grammar and spelling without answering a question |
| `?improve`, `?shorten`, `?expand` | Edit for clarity or length |
| `?formal`, `?casual`, `?human`, `?emoji` | Change tone or add emojis |
| `?reply` | Draft one reply to an incoming message |
| `?en`, `?te`, `?hi` | Translate to English, Telugu or Hindi |
| `?teng`, `?heng` | Translate to conversational Telugu or Hindi in Latin letters |
| `?translate:es` | Translate to Spanish using a language code |
| `?undo` | Restore the previous replacement in the same field |

Create commands, offline text snippets and multi-step flows in Studio. Open Community to review and add client, study or multilingual reply packs. Check AI-generated details before sending. See [answer quality checks](docs/ai-quality.md) for sample requests and expected results.

## Privacy and controls

Use **Home → Privacy dashboard** or **Settings → Writing & privacy**. Review the [data flow audit and Google Play release checks](docs/privacy-and-play-review.md) before distributing a build.

- **Required setup** checks Mystx Accessibility and in-app agreement, Android app notifications, and the battery optimization exemption. The battery setting helps shortcuts stay available in the background and may increase battery use. If access changes, reopening or resuming Mystx shows only the next missing step. This includes PDF, selection and share entry points. Close or Back exits setup. Contacts, the UPI shortcut and Firebase announcements remain separate.
- Mystx checks permission before reading Accessibility events, including on upgrade. While active it checks foreground apps and reads changing fields for shortcuts, even before you type a trigger. Lens reads visible text on request. Fields marked as passwords and known sensitive apps are excluded. No app can detect every sensitive field.
- **Pause access** stops shortcuts and Lens. It leaves the Android permission in place. Choose **Block access** or **Shortcuts only** for individual apps. Shortcuts only prevents Lens and additional screen context. Explicit selection and sharing remain available while paused. Withdrawing consent in the dashboard returns the app to setup. Use Android settings to revoke the service grant.
- AI requests carry instructions and input. The dashboard lists possible recipients based on provider settings. Built-in text requests use Mystx AI. Your own provider can be a custom server. Optional backups may also receive the request. Shared images go to Google Gemini. Explain asks before sending. Follow-ups include recent conversation text.
- **Include screen context** is off by default. If enabled, typed Reply and `{screen_text}` templates can send up to 4,000 extra characters from the same app. Local history is on by default and stores up to 100 inputs and answers. Disabling it stops new entries and reuse. Clear saved history separately.
- Unity rewarded videos, online account and community services, update checks and optional Firebase messages have separate data flows. Firebase announcements, device account email suggestions and provider usage reporting start off. Enabling provider reports sends the provider name and key mode to Mystx, linked to the account when signed in. Published prompts and chat can be public.
- New keys, saved sessions and Vault text use Android Keystore. When secure storage fails, new sessions stay in memory and new Vault saves fail. Imported Vault files use app-private storage. Do not include passwords or other secrets in messages, shared packs, snippets or backups.

## 🛠️ Building from Source

```bash
git clone https://github.com/mystxnavadeep/Mystx.git
cd Mystx
# JDK 21, Android SDK Platform 37.0 and Build Tools 36.0.0
./gradlew test lint
./gradlew assembleDebug        # debug APK
./gradlew assemblePreview      # side-by-side Mystx Preview APK
./gradlew assembleRelease      # needs signing secrets (CI does this)
```

Mystx Preview installs separately from the regular app. It uses Unity test ads and skips updates for the stable package. Google sign-in and Firebase messaging require a separate `app/src/preview/google-services.json` registered for `com.mystx.app.preview`. The guest demo works without those services.

Or open the project in **Android Studio**. Every push to `master` runs the CI pipeline,
which builds a signed APK and publishes it to [Releases](https://github.com/mystxnavadeep/Mystx/releases).


## 📄 License

[MIT](LICENSE)
