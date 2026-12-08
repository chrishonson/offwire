# Lean runtime: router on int8 LiteRT-LM, VAD on sherpa-onnx, no standalone ONNX Runtime (card 369)

> **Owner decision needed at acceptance: bundled `.litertlm` exception.** This change commits one `.litertlm` file,
> the 25.2 MB router encoder `core/src/androidMain/assets/router/all-MiniLM-L6-v2-router-int8.litertlm` (Git LFS,
> `.gitattributes`). Until now no `.litertlm` was allowed in the repo or the APK. The change adds a `.gitignore`
> negation for that one path and makes `NoModelFileTest` skip it (by path, and by name inside merged `assets/`
> folders), with a new `theRouterModelIsSmall` test capping it at 50 MB. Gemma stays download-only. This exception is
> not yet approved.

Run on the Mac and emulator-5554 on 2026-12-06, branch `agent/card-369`. Follows `eval/studies/2026-11-27-router-quant`
(#14), whose candidate D' this ships, with the shipped fine-tuned MiniLM instead of the stock one.

**Result: no release eval row changed.** R1 284/304 and R5 92/105 (shipped 91) with 0/41 requests left with no tool;
R2 and R3 equal v0.5.0 on every row for both Gemma models. The release APK is 103 MB smaller and the Play download
75 MB smaller. Every timing below is from emulator-5554, not the Pixel 9 Pro. The owner accepted emulator timings
for this card (escalation esc_5MXSAMzd71BCEU8ARYkY), with Pixel timing as a follow-up.

## What changed

| | Before (v0.6.2, origin/main f6392a2) | After |
|---|---|---|
| Router encoder | fine-tuned MiniLM, fp32 ONNX, 90.4 MB, onnxruntime-android 1.31.1 | the same weights int8 (dynamic_wi8_afp32), `all-MiniLM-L6-v2-router-int8.litertlm`, 25.2 MB, LiteRT-LM EmbeddingEngine 0.19.1 |
| Router head | `embed-all-MiniLM-L6-v2-router-mlp.json`, thresholds SAVE 1.0, ACTION 1.3 | refitted on the int8 vectors with the same recipe (`refit_head.py`: head words 3, l2 0.01, out-of-fold thresholds): SAVE 1.3, ACTION 1.05 |
| VAD | Silero v5 on onnxruntime-android | Silero v5 on sherpa-onnx 2.0.1 `Vad.compute`, same `silero_vad.onnx` |

- `export_litertlm.py --base ~/models/all-MiniLM-L6-v2-router --int8 --name all-MiniLM-L6-v2-router` reads the
  weights out of the fine-tuned ONNX (`finetune_router.bert_from_onnx`, now accepting its own export's `model.`
  prefix; rebuilt encoder within 1.4e-7 of the ONNX vectors). The export is not byte-for-byte repeatable.
- **Truncation.** The Android EmbeddingEngine API has no input-overflow option and fails on more than 128 tokens
  (Python's TRUNCATE is not reachable). `WordPieceTokenizer.truncate` keeps the words that make up a long message's
  first 126 word pieces, as normalized text: whole words as they are, a word cut partway as its kept pieces. A word
  with no piece stays that word, so it is one [UNK] again; it is never written as the text "[UNK]" (review round 1).
  On the 78 R5 messages over 128 tokens and two tokenizer edge cases, one with 18 [UNK] words in the part kept, the
  engine accepts the cut text without TRUNCATE and returns its own TRUNCATE vector (cosine at least 0.9999996).
  `RouterParityTest` holds the Kotlin cut to Python's on all of them, and `WordPieceTokenizerTest`
  (`truncateKeepsAWordWithNoPieceSoItStaysOneToken`) checks that the cut text is still within the limit.
- **VAD context.** The #14 write-up said sherpa-onnx keeps Silero v5's 64-sample context inside. It does not:
  `SileroVadModel::RunV5` runs exactly the samples it is given and keeps only the model state, and its own detector
  passes 576 samples. Passing 512 gave about 0.0005 on every frame, speech included. `SileroVad` keeps the context
  and passes 576. `SileroVadTest` holds it to the ONNX Runtime probabilities: max difference 0.0 (5 decimals) over
  1121 frames, 463 speech frames on both.

## Accuracy

R1 and R5: `router_heldout.py --split test [--file eval/router/long.jsonl]` (r1-*.json, r5-*.json). Rerun after the
rebase onto af59941: int8 scores identical to r1-int8.json and r5-int8.json.

| Row | fp32 ONNX (shipped) | int8 LiteRT-LM |
|---|---|---|
| R1 right intent (of 304) | 284 | 284 |
| R1 request with no tool (of 179) | 10 | 10 |
| R1 tool on a no-tool sentence (of 125) | 4 | 4 |
| R1 save request with no save (of 101) | 1 | 1 |
| R5 right intent (of 105) | 91 | 92 |
| R5 request with no tool (of 41) | 0 | 0 |
| R5 tool on a no-tool message (of 64) | 10 | 8 |
| R5 save_note on a no-tool message (of 64) | 6 | 4 |

The app's own router gives the same labels on the emulator (`RouterVadBenchmarkTest`, bench-emulator-*.log):
R1 284/304 before and after, R5 91/105 before and 92/105 after, 0/41 requests with no tool in both. After the
truncation fix (bench-emulator-after-truncate-fix.log): R1 284/304, R5 92/105, 0/41. Python R5 is 92/105, 0/41 too.

R2 and R3: `router_eval.py --setups embed_mlp --runs 3 [--fixture eval/fixtures/tool-eval-holdout.json]`, tag
`lean-runtime-int8`, against `eval/releases/v0.5.0` (fixtures, prompts and Gemma files unchanged since).

| Row | v0.5.0 E4B | int8 E4B | v0.5.0 E2B | int8 E2B |
|---|---|---|---|---|
| R2 pass (of 144) | 139 | 139 | 141 | 141 |
| R2 tool on a no-tool turn (of 87) | 0 | 0 | 0 | 0 |
| R2 save cases (of 27) | 27 | 27 | 27 | 27 |
| R2 router intent match | 1.0 | 1.0 | 1.0 | 1.0 |
| R3 pass (of 72) | 71 | 71 | 69 | 69 |
| R3 tool on a no-tool turn (of 30) | 0 | 0 | 0 | 0 |

The #14 risk did not come back: save-brakes routes to SAVE, and R2 lost no rows. Mac time to first token is not
compared: gradle builds ran beside these evals. R6 was not run.

## Size

`./gradlew :app-classic:assembleRelease` and, separately, `:app-classic:bundleRelease` (one invocation with both
turns on the asset-pack split and leaves the models out of the APK). Download: bundletool 1.18.3 `get-size total`
with an arm64, SDK 35, 480 dpi device spec; gzip -9 of the APK as a second proxy.

| | Before | After | Change |
|---|---|---|---|
| Release APK | 364,974,858 | 261,634,346 | -103,340,512 (-28.3%) |
| Release bundle (.aab) | 237,664,762 | 163,166,672 | -74,498,090 (-31.3%) |
| Download, bundletool get-size | 237,450,624 | 162,944,321 | -74,506,303 (-31.4%) |
| APK, gzip -9 | 237,395,799 | 162,919,935 | -74,475,864 (-31.4%) |
| `lib/arm64-v8a/libonnxruntime.so` + `libonnxruntime4j_jni.so` | 34,208,680 + 122,576 | absent | |
| `ai/onnxruntime` class references in classes*.dex | 113 | 0 | |

`:app-classic:dependencies --configuration releaseRuntimeClasspath` lists `com.microsoft.onnxruntime:onnxruntime-android:1.31.1`
before; after, the only onnx entry is the sherpa-onnx AAR, which links its own ONNX Runtime statically. Debug builds
still carry `lib/x86/libonnxruntime.so` from that AAR's x86 build; release builds are arm64 only.

## Speed

`RouterVadBenchmarkTest` (core instrumented, run with `-e bench true`): router decide() per message, fastest of 3
passes; VAD speechProbability() per 512-sample frame over 1121 frames. Same test file built against both trees.

All numbers are emulator-5554 numbers (Pixel 3a AVD, arm64, on the Mac), not Pixel 9 Pro numbers. The owner
accepted them for the speed line of the definition of done (esc_5MXSAMzd71BCEU8ARYkY).

### DoD 3 (speed): met by owner decision

The owner's decision, quoted verbatim as recorded on card-369 by admin:

> Escalation esc_5MXSAMzd71BCEU8ARYkY: Owner: "Yes, do both" (Dec 7, 11:44 PM CT). Accept emulator timings for DoD 3
> and finish. Label them as emulator numbers in the PR and list Pixel 9 Pro timing as a follow-up. The .litertlm router
> exception (NoModelFileTest/.gitignore) is not approved yet: call it out at the top of the PR so the owner decides at
> acceptance.

DoD 3 is met by this owner decision with the emulator-5554 timings below. Pixel 9 Pro timing stays a follow-up (see
Follow-up).

| emulator-5554 | Before | After |
|---|---|---|
| Router first load (emulator-5554) | 1923 ms | 915 ms |
| Router per message, R1 median / p90 (emulator-5554) | 14.3 / 59.6 ms | 5.4 / 20.2 ms |
| Router per message, R5 median / p90 (emulator-5554) | 132.8 / 229.8 ms | 55.7 / 82.3 ms |
| VAD per frame, median / p90 (emulator-5554) | 1.09 / 1.89 ms | 0.145 / 0.236 ms |

**Pixel 9 Pro: not measured** (see Follow-up). `adb devices -l` listed only emulator-5554 for the whole session, and again at
review round 1. To run it, with the
phone's serial: `./gradlew :core:assembleAndroidTest` in each tree, then
`adb -s <serial> install -r -t core/build/outputs/apk/androidTest/debug/core-debug-androidTest.apk` and
`adb -s <serial> shell am instrument -w -e bench true -e class com.chrishonson.gemmavoice.RouterVadBenchmarkTest com.chrishonson.gemmavoice.core.test/androidx.test.runner.AndroidJUnitRunner`,
reading `adb -s <serial> logcat -d -s RouterVadBench`. The test package is `com.chrishonson.gemmavoice.core.test`, so
the app and its model are not touched.

## Gates

Rerun on 2026-12-08 after rebasing onto main af59941 (#22), `python3 scripts/run-gate.py <gate>`. The script prints no summary of
its own, so these are Gradle's and Xcode's last lines and the exit code.

| Gate | Command | Result |
|---|---|---|
| quality | `python3 scripts/run-gate.py quality` (detekt, assembleDebug, testDebugUnitTest, koverVerify) | each step `BUILD SUCCESSFUL`, exit 0 |
| device | `ANDROID_SERIAL=emulator-5554 python3 scripts/run-gate.py device` | `Finished 289 tests` (core), `Finished 69 tests` and `Finished 70 tests` (the two apps) on emulator-5554, Pixel_3a_API_34_extension_level_7_arm64-v8a(AVD) - 14, `BUILD SUCCESSFUL`, exit 0 |
| ios | `python3 scripts/run-gate.py ios` | Kotlin iOS compile and tests `BUILD SUCCESSFUL`, xcodebuild `** BUILD SUCCEEDED **`, exit 0 |

The device run includes `PackagedModelsTest.routerLoadsItsModelAndRoutesASaveRequest` and
`SileroVadTest.givesTheProbabilitiesOfTheOnnxRuntimeVad`. `RouterVadBenchmarkTest` is skipped there unless run with
`-e bench true`.

## Follow-up

- Pixel 9 Pro router and VAD timing not yet measured. Run `RouterVadBenchmarkTest` on the phone with the commands in
  "Speed" and add the numbers beside the emulator-5554 ones.
