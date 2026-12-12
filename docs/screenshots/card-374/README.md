# Card 374: MedGemma option

## Pixel 9 Pro, round 0 (2026-12-12 00:38, `app.offwire.console` built from 8a06e50)

- `pixel-01-setup-models.png`: Setup lists Gemma 4 E2B, Gemma 4 E4B and MedGemma 2 E4B ("4.7 GB download. Requires Hugging Face token"). Gemma 4 E4B is selected and Ready.
- `pixel-02-terms-dialog.png`: tapping MedGemma opens the Health AI Developer Foundations terms dialog. Gemma 4 E4B is still selected behind it.
- `pixel-03-after-agreement-medgemma-loading.png`: MedGemma is selected after the agreement and loads card 372's existing 4,692,606,976-byte file with no download. The agreement was recorded during an adb scroll gesture that never touched the buttons, so it is not clean evidence of an explicit "I agree" tap.

## Emulator, font scale 2.0 (Android 14's largest), 960x2142 at 360 dpi like the Pixel, built from c23adc0's dialog

The dialog was hosted in a plain activity so recomposition ran on the real frame clock, and it was driven with `adb shell input swipe` and `input tap`.

- `emulator-font2-01-agree-disabled-before-scroll.png`: the body overflows and "I agree" is disabled. A tap on it fired nothing.
- `emulator-font2-02-scrolled-to-disclaimer-agree-enabled.png`: after five swipes the disclaimer and terms link are on screen, the buttons stay pinned, and "I agree" is enabled. A tap logged `TermsProbe: AGREE`.

## Not captured

Round 1's phone run (decline, download, conversation) did not run. The phone stayed locked from 01:09 to 01:40 and there is no Hugging Face token on the build Mac.
