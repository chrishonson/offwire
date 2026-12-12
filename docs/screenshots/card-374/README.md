# Card 374: MedGemma option

Captured on 2026-12-12 on the Pixel 9 Pro (`caiman`, adb `192.168.5.124:36859`) with the debuggable `app.offwire.console` built from commit 8a06e50 and installed with `adb install -r`. `app.offwire.classic` was not touched.

- `pixel-01-setup-models.png`: Setup lists Gemma 4 E2B, Gemma 4 E4B and MedGemma 2 E4B ("4.7 GB download. Requires Hugging Face token"). Gemma 4 E4B is selected and Ready.
- `pixel-02-terms-dialog.png`: tapping MedGemma opens the Health AI Developer Foundations terms dialog with Decline and I agree. Gemma 4 E4B is still selected behind it.
- `pixel-03-after-agreement-medgemma-loading.png`: after agreement, MedGemma is selected and loads the existing 4,692,606,976-byte file from card 372 with no download.

Not captured on the phone: the decline step, the dialog's notice and disclaimer (scrolling the dialog body with `input swipe` did not move it), and a MedGemma conversation with its logcat. See the card-374 report.
