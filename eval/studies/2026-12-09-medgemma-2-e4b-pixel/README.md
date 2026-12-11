# MedGemma 2 E4B on Pixel 9 Pro (card 372)

Measured on 2026-12-09 on Nick's Pixel 9 Pro (`caiman`) with `medgemma-2-e4b-it.litertlm` (4.37 GiB / 4,692,606,976 bytes) alongside `gemma-4-E4B-it.litertlm` (3.41 GiB / 3,659,530,240 bytes) using `app.offwire.console` (`LlmBenchmarkActivity`, LiteRT-LM `0.19.1`, GPU backend, text-only — no vision or audio encoders).

## Recommendation: NO-GO

**Do NOT ship MedGemma 2 E4B (`medgemma-2-e4b-it.litertlm`) in Offwire.**

While MedGemma 2 E4B loads cleanly text-only on the Pixel 9 Pro GPU (`6.31 s` warm, `3.75 GB` warm peak PSS) and successfully executes `save_note` end-to-end, it fails on three shipping requirements:

1. **30.06 s `save_note` turn latency (2x over the 15 s hard ceiling).** Even with `thinkingConfig = null` (`thinking = false`), MedGemma 2 E4B emits **156 hidden `[thought]` chunks (`Dropped non-text output: channels [thought]`) spanning 22.1 s** before invoking `save_note`, finishing generation in **`30,060 ms` (`30.06 s`)** vs Gemma 4 E4B's **`8,793 ms` (`8.79 s`, 0 dropped thought chunks)**. This reproduces on-device the same hidden-thinking tool-call stall observed on Ollama MLX in [card 373](../2026-12-07-medgemma-2-e4b-evals/README.md).
2. **Slower voice latency and decode rate (~7.1 chunks/s).** Warm text-only GPU decode is **`7.07–7.11 chunks/s`** (`-19%` vs Gemma 4 E4B's `8.66–8.75 chunks/s`, and less than half Gemma 4 E2B's `16.1–17.5 tok/s`), which is slower than spoken TTS playback on multi-sentence answers. First-clause latency is **`1.56 s` – `1.98 s`** on two of the three prompts (vs the **`1.0 s`** text target in [Spike X0](../../../docs/spikes/x0-gpu-image.md)).
3. **6.94 GiB (7.45 GB) on-device disk footprint and 48.1 s cold compile.** The model (`4.37 GiB`) plus its compiled GPU cache (`2.57 GiB` across weight + program cache) consumes `6.94 GiB`, **`1.46 GiB` (`+27%`) more** than Gemma 4 E4B (`3.41 GiB` + `2.07 GiB` = `5.48 GiB`). On the Pixel 9 Pro (`109G` `/data`), pushing the model and compiling its GPU cache left only **`2.7G` (`2,922,172 KiB`, 98% full)** free with both E4B models cached.

## Device, OS, Packages, and Storage

- **Device**: Google Pixel 9 Pro (`ro.product.model = Pixel 9 Pro`, `caiman`, `ro.soc.model = Tensor G4`)
- **OS**: Android 17 (`ro.build.fingerprint = google/caiman/caiman:17/CP3A.261005.005/16271449:user/release-keys`)
- **RAM (`/proc/meminfo`)**: `MemTotal: 15,957,116 kB` (`15.22 GiB`)
- **ADB transport**: Wireless ADB `192.168.5.124:46815` (all Pixel `adb` calls pinned with `-s 192.168.5.124:46815`)
- **Target package**: `app.offwire.console` (`versionCode=602`, `versionName=0.6.2`, `DEBUGGABLE`, `installerPackageName=null`) — used because `app.offwire.classic` (`versionCode=601`, `versionName=0.6.1`, `installerPackageName=com.android.vending`) is Play-signed and non-debuggable. `app.offwire.classic` and its models (`gemma-4-E2B-it.litertlm` and `gemma-4-E4B-it.litertlm`) were never modified or uninstalled.
- **Models in `/sdcard/Android/data/app.offwire.console/files/models/`**:
  - `gemma-4-E4B-it.litertlm`: `3,659,530,240` bytes (`3.41 GiB`)
  - `medgemma-2-e4b-it.litertlm`: `4,692,606,976` bytes (`4.37 GiB`)
- **Storage (`/data` via `df -h /data` and `df -k /data`)**:
  - Before pushing MedGemma: `109G` size, `99G` used, `10G` (`10,924,360` KiB, 91%) available
  - After pushing `medgemma-2-e4b-it.litertlm`: `109G` size, `103G` used, `6.0G` (`6,336,828` KiB, 95%) available
  - After MedGemma cold GPU compile: `109G` size, `107G` used, `2.7G` (`2,922,172` KiB, 98%) available
- **GPU cache in `app.offwire.console` (`run-as app.offwire.console ls -la cache`)**:
  - `gemma-4-E4B-it.litertlm`: `2,204,954,328` B weight cache + `19,321,248` B program cache = **`2,224,275,576` B (`2.07 GiB`)**
  - `medgemma-2-e4b-it.litertlm`: `2,744,295,952` B weight cache + `10,537,392` B program cache = **`2,754,833,344` B (`2.57 GiB`)**

## GPU Benchmark Results (Text-Only, `backend=gpu`, `runs=3`)

Measured with `LlmBenchmarkActivity` using text-only `EngineConfig` (no `visionBackend`, no `audioBackend`, no `maxNumImages`). Both `gemma-4-E4B-it.litertlm` and `medgemma-2-e4b-it.litertlm` were measured text-only per the card-372 requirement ("Text only: do not enable the vision or audio encoders"). Enabling vision or audio encoders would only increase model load time and memory footprint, which reinforces the **NO-GO** verdict for MedGemma 2 E4B. Note that `LlmBenchmarkActivity` defaults to vision-with-fallback / multimodal (matching [Spike X0](../../../docs/spikes/x0-gpu-image.md)) and takes `--ez text_only true` to opt in to text-only execution.

`conversation.getBenchmarkInfo()` returned `null` via `runCatching` on these GPU streaming runs, so prefill latency is reported via `ttftMs` and decode throughput via streamed chunks/s (`decodeChunksPerSec`), matching [Spike X0](../../../docs/spikes/x0-gpu-image.md). Peak PSS is sampled every `500 ms` via `ResourceMonitor` (`Debug.getPss()`) and logged under tag `GemmaVoice`.

### Summary Comparison (Warm Cached GPU Runs, Median of 3 Runs per Prompt)

| Metric | Gemma 4 E2B (X0 ref, 0.18.1) | Gemma 4 E4B (Pixel, 0.19.1) | MedGemma 2 E4B (Pixel, 0.19.1) |
|---|---|---|---|
| Model file size | `2.41 GiB` (`2,588,147,712` B) | `3.41 GiB` (`3,659,530,240` B) | `4.37 GiB` (`4,692,606,976` B) |
| GPU cache size | — | `2.07 GiB` (`2,224,275,576` B) | `2.57 GiB` (`2,754,833,344` B) |
| Total disk footprint | — | **`5.48 GiB`** (`5.88 GB`) | **`6.94 GiB`** (`7.45 GB`) |
| Cold GPU compile load | `27.4 s` | `37.29 s` (`37,290 ms`) | `48.10 s` (`48,100 ms`) |
| Warm GPU load | `2.5 s` | `6.02 s` (`6,018 ms`) | `6.31 s` (`6,314 ms`) |
| Post-load PSS (cold / warm) | — | `4,405.2 MB` / `4,369.5 MB` | `4,105.7 MB` / `3,613.4 MB` |
| Peak PSS (cold / warm) | — | `4,610.0 MB` / `4,572.6 MB` | `4,235.1 MB` / `3,745.7 MB` |
| Case 1 TTFT (`"What is the capital of France?"`) | `~260 ms` | `608.0 ms` (`605.6–1095.2`) | `709.8 ms` (`706.5–1024.7`) |
| Case 2 TTFT (`"In two sentences, why does a GFCI outlet trip?"`) | `~260 ms` | `606.7 ms` (`605.7–611.5`) | `712.8 ms` (`712.0–713.7`) |
| Case 3 TTFT (`"Give me three tips for reading a furnace data plate."`) | `~260 ms` | `598.3 ms` (`597.7–606.8`) | `694.5 ms` (`688.0–702.1`) |
| Case 1 First clause / Total | — | `n/a` / `652.1 ms` (1 chunk: `"Paris"`) | `1,563.0 ms` / `1,624.0 ms` (`"The capital of France is Paris."`) |
| Case 2 First clause / Total | `0.32–0.81 s` | `1,642.6 ms` / `5,991.2 ms` | `1,981.3 ms` / `6,812.2 ms` |
| Case 3 First clause / Total | — | `712.3 ms` / `10,509.8 ms` | `831.7 ms` / `8,230.2 ms` |
| Decode rate (`decodeChunksPerSec`) | `16.1–17.5 tok/s` | **`8.66–8.75 chunks/s`** | **`7.07–7.11 chunks/s`** |

Notes:
- On Case 1, Gemma 4 E4B answered `"Paris"` in 1 chunk (`652.1 ms` total warm), whereas MedGemma 2 E4B answered `"The capital of France is Paris."` in 7 chunks (`1,624.0 ms` total warm).
- On Case 3, Gemma 4 E4B produced 87 chunks (`10.51 s` total) vs MedGemma 2 E4B's 54 chunks (`8.23 s` total), so MedGemma's shorter Case 3 reply finished sooner despite decoding 19% slower per token (`7.08` vs `8.75 chunks/s`).
- Cold-run decode rates (`llm-gpu-gemma-4-e4b.json`, `llm-gpu-medgemma-2-e4b-cold.json`) closely matched warm runs (`8.73–8.74 chunks/s` for Gemma 4 E4B; `6.91–7.00 chunks/s` for MedGemma 2 E4B).
- No non-text channels (`[thought]`) were observed during these plain-chat benchmark runs without tools.

Raw reports committed in this directory:
- [llm-gpu-gemma-4-e4b.json](llm-gpu-gemma-4-e4b.json) (Gemma 4 E4B cold compile + 3 runs)
- [llm-gpu-gemma-4-e4b-warm.json](llm-gpu-gemma-4-e4b-warm.json) (Gemma 4 E4B warm load + 3 runs)
- [llm-gpu-medgemma-2-e4b-cold.json](llm-gpu-medgemma-2-e4b-cold.json) (MedGemma 2 E4B cold compile + 3 runs)
- [llm-gpu-medgemma-2-e4b-warm.json](llm-gpu-medgemma-2-e4b-warm.json) (MedGemma 2 E4B warm load + 3 runs)

## `save_note` End-to-End Tool Check

Tested using `LlmBenchmarkActivity` with `--es harness save_note --ez text_only true --es prompt "note that I took ibuprofen at 3pm"` (text-only `LiteRtLlmEngine`, `AndroidIntentRouter`, and `EncryptedFileNotesRepository` backed by `KeystoreVaultCipher`, verifying persistence by reopening the benchmark vault's `notes.bin` from disk; in the updated runner this uses an isolated temporary vault under `cacheDir` cleaned up before and after each run rather than the user's live `notes.bin`).

| Metric | Gemma 4 E4B | MedGemma 2 E4B |
|---|---|---|
| Raw report | [save-note-gemma-4-e4b.json](save-note-gemma-4-e4b.json) | [save-note-medgemma-2-e4b.json](save-note-medgemma-2-e4b.json) |
| Router decision | `SAVE` -> `SAVE_NOTE` (`7 ms`, `SAVE=8.4759, ACTION=0.4864`) | `SAVE` -> `SAVE_NOTE` (`7 ms`, `SAVE=8.4759, ACTION=0.4864`) |
| Load time (`loadMs`) | `6,599 ms` (`LiteRT-LM` log: `6,540 ms`) | `6,887 ms` (`LiteRT-LM` log: `6,841 ms`) |
| Hidden `[thought]` chunks dropped | `0` | **`156` (`18:30:41.266` to `18:31:03.390`, ~`22.1 s`)** |
| Tool call (`GemmaVoice`) | `Tool call: save_note` (`18:30:26.101`) | `Tool call: save_note` (`18:31:06.431`) |
| Generation total (`Completed generation`) | **`8,793 ms` (`8.79 s`)** | **`30,060 ms` (`30.06 s`)** |
| Spoken / UI reply | `"I have saved a note that you took ibuprofen at three in the afternoon."` | `"I saved the note for you."` |
| Saved note persisted in `notes.bin` | `"took ibuprofen at 3pm"` | `"I took ibuprofen at 3pm"` |
| Post-load PSS / Peak PSS | `4,033.2 MB` / `4,628.5 MB` (CPU `120%`) | `3,653.4 MB` / `3,786.4 MB` (CPU `100%`) |

### Logcat Excerpts

**Gemma 4 E4B (`PID 19417`):**
```text
12-09 18:30:19.381 19417 19450 I GemmaVoice: Loaded the intent router in 485ms
12-09 18:30:19.388 19417 19450 I GemmaVoice: Loaded LiteRT-LM model from /storage/emulated/0/Android/data/app.offwire.console/files/models/gemma-4-E4B-it.litertlm in 6540ms
12-09 18:30:19.486 19417 19450 I GemmaVoice: Routed SAVE to SAVE_NOTE in 7ms {SAVE=8.475894414037164, ACTION=0.48638522078047774}
12-09 18:30:26.101 19417 19451 I GemmaVoice: Tool call: save_note
12-09 18:30:28.419 19417 19450 I GemmaVoice: Kept the reply after a tool call silent: it was already spoken
12-09 18:30:28.419 19417 19450 I GemmaVoice: Completed generation in 8793ms
12-09 18:30:28.422 19417 19450 D GemmaVoice: Reply: I have saved a note that you took ibuprofen at three in the afternoon.
12-09 18:30:28.497 19417 19450 I GemmaVoice: Resource peaks: CPU 120% PSS 4628.5MB
12-09 18:30:29.099 19417 19450 I GemmaVoiceBench: save_note result: model=gemma-4-E4B-it.litertlm loadMs=6599 route=SAVE/SAVE_NOTE/7ms toolCalled=true saved=[took ibuprofen at 3pm] reply=I have saved a note that you took ibuprofen at three in the afternoon. peakPss=4628.5MB
```

**MedGemma 2 E4B (`PID 19517`):**
```text
12-09 18:30:38.126 19517 19551 I GemmaVoice: Loaded the intent router in 275ms
12-09 18:30:38.132 19517 19551 I GemmaVoice: Loaded LiteRT-LM model from /storage/emulated/0/Android/data/app.offwire.console/files/models/medgemma-2-e4b-it.litertlm in 6841ms
12-09 18:30:38.187 19517 19551 I GemmaVoice: Routed SAVE to SAVE_NOTE in 7ms {SAVE=8.475894414037164, ACTION=0.48638522078047774}
12-09 18:30:41.266 19517 19552 W GemmaVoice: Dropped non-text output: channels [thought]
... (156 total dropped [thought] chunks from 18:30:41.266 to 18:31:03.390) ...
12-09 18:31:03.390 19517 19552 W GemmaVoice: Dropped non-text output: channels [thought]
12-09 18:31:06.431 19517 19551 I GemmaVoice: Tool call: save_note
12-09 18:31:08.366 19517 19551 I GemmaVoice: Completed generation in 30060ms
12-09 18:31:08.367 19517 19551 D GemmaVoice: Reply: I saved the note for you.
12-09 18:31:08.419 19517 19551 I GemmaVoice: Resource peaks: CPU 100% PSS 3786.4MB
12-09 18:31:08.691 19517 19551 I GemmaVoiceBench: save_note result: model=medgemma-2-e4b-it.litertlm loadMs=6887 route=SAVE/SAVE_NOTE/7ms toolCalled=true saved=[I took ibuprofen at 3pm] reply=I saved the note for you. peakPss=3786.4MB
```

## Exact Commands Run

```bash
ADB=~/Library/Android/sdk/platform-tools/adb
PIXEL="192.168.5.124:46815"

# 1. Install debuggable app-console without uninstalling or wiping data
$ADB -s "$PIXEL" install -r app-console/build/outputs/apk/debug/app-console-debug.apk

# 2. Push MedGemma 2 E4B model
$ADB -s "$PIXEL" push ~/models/gemma4/medgemma-2-e4b-it.litertlm \
  /sdcard/Android/data/app.offwire.console/files/models/medgemma-2-e4b-it.litertlm

# 3. GPU benchmarks (run for gemma-4-E4B-it.litertlm and medgemma-2-e4b-it.litertlm;
#    pass --ez text_only true to opt in to text-only mode without vision/audio encoders;
#    pull /sdcard/Android/data/app.offwire.console/files/bench/llm-gpu.json after each)
$ADB -s "$PIXEL" shell am force-stop app.offwire.console
$ADB -s "$PIXEL" logcat -c
$ADB -s "$PIXEL" shell am start -W -n app.offwire.console/com.chrishonson.gemmavoice.bench.LlmBenchmarkActivity \
  --es backend gpu --ei runs 3 --es model <fileName> --ez text_only true
$ADB -s "$PIXEL" pull /sdcard/Android/data/app.offwire.console/files/bench/llm-gpu.json <dest>
$ADB -s "$PIXEL" logcat -d -s GemmaVoice GemmaVoiceBench

# 4. save_note tool checks (run for both models; pull bench/save-note-gpu.json after each)
$ADB -s "$PIXEL" shell setprop log.tag.GemmaVoice DEBUG
$ADB -s "$PIXEL" shell am force-stop app.offwire.console
$ADB -s "$PIXEL" logcat -c
$ADB -s "$PIXEL" shell am start -W -n app.offwire.console/com.chrishonson.gemmavoice.bench.LlmBenchmarkActivity \
  --es backend gpu --es model <fileName> --ez text_only true --es harness save_note --es prompt '"note that I took ibuprofen at 3pm"'
$ADB -s "$PIXEL" pull /sdcard/Android/data/app.offwire.console/files/bench/save-note-gpu.json <dest>
$ADB -s "$PIXEL" logcat -d -s GemmaVoice GemmaVoiceBench
```
