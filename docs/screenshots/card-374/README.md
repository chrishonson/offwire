# Card 374: Console-only, sideload-only MedGemma 2 E4B

## Emulator (`emulator-5554`, `Pixel_3a_API_34_extension_level_7_arm64-v8a`)

Captured from the `app-console` UI components rendered on `emulator-5554`:

- `emulator-01-setup-picker.png`: Console Setup lists `GEMMA 4 E2B` (`2.6 GB download`), `GEMMA 4 E4B` (`3.7 GB download`, selected), and `MEDGEMMA 2 E4B` (`4.7 GB, sideload via adb`). No Hugging Face token UI or download prompt is shown for MedGemma.
- `emulator-02-terms-agree-disabled.png`: `ModelTermsDialog` at font scale 2.0 before scrolling. The body overflows and `I agree` is disabled while `Decline` remains enabled.
- `emulator-03-terms-scrolled-agree-enabled.png`: `ModelTermsDialog` at font scale 2.0 after scrolling to the end. The health disclaimer and terms link are visible above the pinned buttons, and `I agree` is enabled.
- `emulator-04-sideload-missing.png`: Console Setup with MedGemma 2 E4B selected and the file absent. Shows `"Sideload required. Not downloaded in-app."`, the `adb push` destination path with expected size (`4,692,606,976 bytes`), the HAI-DEF and health notice, a `"Check again"` button, and no `"Download"` button.
- `emulator-05-console-licenses.png`: Console `LicensesSheet` showing `Gemma 4 E2B and E4B` (Apache License 2.0) and `MedGemma 2 E4B` (Health AI Developer Foundations Terms of Use, required HAI-DEF notice, and health disclaimer).
- `emulator-06-console-limits.png`: Console `LimitsSheet` showing the MedGemma health notice inside the scrollable body.

## Pixel 9 Pro (`4C041FDAP001SH`, Android 17, `app.offwire.console`)

Model verified on device at `/sdcard/Android/data/app.offwire.console/files/models/medgemma-2-e4b-it.litertlm` (`4,692,606,976` bytes).

- `pixel-01-setup-picker.png`: Console Setup listing `GEMMA 4 E2B` (`2.6 GB download`), `GEMMA 4 E4B` (`3.7 GB download`), and `MEDGEMMA 2 E4B` (`4.7 GB, sideload via adb`, selected and `Ready`).
- `pixel-02-terms-dialog.png`: `ModelTermsDialog` opened when tapping `MEDGEMMA 2 E4B` before scrolling. `I agree` is disabled while `Decline` is enabled. Tapping `Decline` kept `gemma-4-E4B-it` selected with no `model_terms.xml`.
- `pixel-02b-terms-scrolled.png`: `ModelTermsDialog` scrolled to the end, showing the health disclaimer, terms link, and enabled `I agree` button. Tapping `I agree` persisted `accepted_medgemma-2-e4b-it=true` (`version_medgemma-2-e4b-it=2024-11-15`) and switched to MedGemma.
- `pixel-03-medgemma-reply.png`: Live `MainActivity` 4-turn conversation (`ChatStore` + `LiteRtLlmEngine` + `AndroidIntentRouter`, including `save_note` tool call and post-tool `initialMessages` rebuild) producing clean English with zero raw special tokens (`The capital of France is Paris.`, `The Seine river runs through Paris.`, `I saved the note that you took ibuprofen at 3pm.`, `Two plus two is four.`).

### Dec 12 special-token root cause and fix

Reproducing the live 4-turn flow on the Pixel 9 Pro emitted the exact Dec 12 token corruption on Turn 4 (`[multimodal]<unused41><unused5><unused18>...<tool_call|>...`), even with `multimodal = false`:

- Unlike Gemma 4 E2B/E4B, `medgemma-2-e4b-it.litertlm` exposes two prefill signatures: `prefill_128` and `prefill_1024`.
- Isolated single-engine probes proved that on LiteRT-LM `0.19.1` with `Backend.GPU()` on Tensor G4, any single prefill large enough to trigger `prefill_1024` (either a ~600-token single user turn or Turn 4's `routedSystemInstruction` + replayed `initialMessages` after `save_note`) logs `Failed to get buffer requirements for tensor kv_cache_{k,v}_{5,11,17,23}` and permanently poisons that GPU `Engine` instance so every subsequent conversation emits deterministic NaN-logit `topK=64` tokens starting with `[multimodal]<unused41>...`.
- Incremental multi-turn growth staying inside `prefill_128` stayed clean on GPU, and `Backend.CPU()` passed all 5 turns (including `save_note`, `initialMessages` rebuild, and the ~600-token prompt) cleanly with faster warm load (`1.6 s` vs `6.9 s` GPU) and lower peak PSS (`3.88 GB` vs `4.65 GB`).
- **Fix**: added `ModelSpec.gpuBackend` (default `true`, `false` for `MEDGEMMA_2_E4B`) and `gpuBackendFor(modelPath)` so `buildEngineConfig` forces `Backend.CPU()` for MedGemma while keeping Gemma 4 E2B/E4B on GPU, and guarded `ChatStore.sendToModel` so `LlmPrompt.Audio` is never sent to a `multimodal = false` model.
