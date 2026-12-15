# Mystx Omni, Flow, Lens Vision and Smart Router (preview)

- Omni: dashboard button, Android selected-text/share menu, and Android 7+ Quick Settings tile (add it manually using the tile editor). Commands run on pasted or explicitly shared text. Vault text is inserted only on selection. Results can be copied manually; the activity does not automatically replace or send messages.
- Flow: choose up to eight enabled AI commands, reorder or remove them, save named recipes, and run sequentially. Stops on error/refusal/cancellation. Only recipes, not input/output, are persisted by this screen. Existing inline triggers are unchanged.
- Lens: open the existing Super Lens (~), choose AI Vision, select a crop and tap Send Selected Image to Gemini. Requires Android 11+ screenshot support, a configured Gemini key/model supporting images, and existing AI access. Protected screenshots are not bypassed. Only cropped JPEG bytes are sent.
- Router: disabled by default. Toggle inside Omni. Uses model-name heuristics to prefer fast or reasoning models within configured failover providers. Explicit model overrides, disabled failover, and paid-cloud priority remain unchanged. It is not live price or latency optimization and may route text to a different configured provider when enabled.

## Manual QA
1. Open Omni from dashboard, Quick Settings, selected text and text sharing. Confirm no AI call until Run.
2. Run two-step Flow, save/load/reorder/delete recipe, cancel and simulate a failed step.
3. Crop a diagram using Lens Vision; confirm protected screens and missing keys fail gracefully.
4. With multiple configured providers, compare routing on/off, explicit model override, and failover disabled.
5. Run unit tests and preview APK build before merging.
