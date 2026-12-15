# Keyboard-free OCR
- Android 11+ and connected Mystx accessibility service. Add Mystx OCR via Quick Settings edit; or enable Mystx Edge in Settings (off by default). Both open OCR-only mode; no AI command palette or automatic field replacement.
- The tile uses Android's collapse-and-launch API and a private no-display activity. Capture is delayed until it finishes, with a second foreground/lock/sensitive-package check. Edge uses a small fixed right-side accessibility overlay and hides during Lens.
- Existing Lens access gate remains unchanged. Protected screenshots are not bypassed. The original ~ and ~~ Lens entry points retain all modes.
- Test physical devices for shade collapse timing, overlay lifecycle, keyboard visibility, sensitive and locked screens, service disconnect/reconnect and screenshot availability. No build/device tests performed in this environment.
