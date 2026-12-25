# Card 374: Console-only, sideload-only MedGemma 2 E4B

## Emulator (`emulator-5554`, `Pixel_3a_API_34_extension_level_7_arm64-v8a`)

Captured from the final `app-console` UI components rendered on `emulator-5554`:

- `emulator-01-setup-picker.png`: Console Setup lists `GEMMA 4 E2B` (`2.6 GB download`), `GEMMA 4 E4B` (`3.7 GB download`, selected), and `MEDGEMMA 2 E4B` (`4.7 GB, sideload via adb`). No Hugging Face token UI or download prompt is shown for MedGemma.
- `emulator-02-terms-agree-disabled.png`: `ModelTermsDialog` at font scale 2.0 before scrolling. The body overflows and `I agree` is disabled while `Decline` remains enabled.
- `emulator-03-terms-scrolled-agree-enabled.png`: `ModelTermsDialog` at font scale 2.0 after scrolling to the end. The health disclaimer and terms link are visible above the pinned buttons, and `I agree` is enabled.
- `emulator-04-sideload-missing.png`: Console Setup with MedGemma 2 E4B selected and the file absent. Shows `"Sideload required — not downloaded in-app"`, the `adb push` destination path with expected size (`4,692,606,976 bytes`), the HAI-DEF and health notice, a `"Check again"` button, and no `"Download"` button.
- `emulator-05-console-licenses.png`: Console `LicensesSheet` showing `Gemma 4 E2B and E4B` (Apache License 2.0) and `MedGemma 2 E4B` (Health AI Developer Foundations Terms of Use, required HAI-DEF notice, and health disclaimer).
- `emulator-06-console-limits.png`: Console `LimitsSheet` showing the MedGemma health notice inside the scrollable body.

## Pixel 9 Pro status

Not connected during this run. `adb devices -l` reported only:

```text
List of devices attached
emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1
```

On-device verification of MedGemma 2 E4B in `app.offwire.console` on the Pixel 9 Pro (installing the updated debug APK, confirming clean English output with `multimodal = false`, and capturing Pixel screenshots of the picker, terms dialog, and reply) remains to be run when the phone is connected and unlocked.
