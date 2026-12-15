# OCR branch build

This branch builds the `v16-ocr-update.zip` source snapshot delivered for the first
OCR/access milestone. It is a separate release line from `master`; newer unrelated
features on `master` are not merged into this source snapshot.

The dedicated `ocr-release.yml` workflow runs Android unit tests and release lint,
builds and verifies an APK with the existing release signing configuration, and
publishes a labelled OCR prerelease to the existing `Mystx-Releases` repository.
It does not promote that APK as the stable latest release.

The application ID remains `com.mystx.app`. The version code must exceed the latest
published APK. Existing signing credentials stay in repository secrets and are
decoded only into the temporary directory of the GitHub runner.

The `VALIDATION.md` file records the original local source-delivery checks. The
GitHub Actions run and its test/lint reports are authoritative for the subsequent
complete Android build. Device OCR quality, OEM-specific shortcut behavior, and
live payment/reward behavior still need device acceptance testing.

The separate-branch instruction from the user takes precedence over the older
master-only build guidance in `GEMINI.md`.
