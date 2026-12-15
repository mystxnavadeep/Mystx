# Super Lens OCR upgrade (preview)
- Existing ~ suggestions and ~~ shortcut remain. New OCR Copy mode in the same overlay extracts text without invoking an AI provider; the existing Lens access gate still applies.
- On-device bundled Latin and Devanagari OCR. Tap the OCR script chip to change source script; translation target is separate. Hindi script adds APK size (roughly 4 MB per architecture). Telugu image OCR is not supported by ML Kit; visible accessibility text may still be extracted when available.
- Adaptive crop resolution up to 2200px, bounded 2x scaling for small regions, empty-result inverted grayscale retry, independent bitmap ownership and per-axis bounding boxes. Upscaling cannot reconstruct missing source pixels.
- Keep line breaks and repeated labels in different positions. Raw OCR no longer silently truncates to 24 blocks. In-place translation reports a limit of 28 blocks.
- Accessibility fallback accepts only fully contained node bounds. No new cloud image uploads, no new permissions.
## QA
Run preview build and unit tests. Test dark-mode screenshots, tiny text, repeated labels, equations, long selections, Hindi and mixed text, QR scans, protected screens, crop edges, full-screen crops, rotation and low-memory devices. Compare accuracy, latency, APK size against master before merging.
