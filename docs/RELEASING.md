# Releasing

A release is a git tag, a version number in the apps, and one file of release notes. The notes record the AI architecture as it stood at that tag and the eval numbers measured on it. Any claim about how the app worked at a version is answered from that file.

## What a release is made of

| Part | Where |
|---|---|
| Tag | `vMAJOR.MINOR.PATCH`, annotated, on `main` |
| App version | `versionName` in `app-classic/build.gradle.kts` and `app-console/build.gradle.kts`, `MARKETING_VERSION` in `iosApp/Configuration/Config.xcconfig` |
| Release notes | `docs/releases/<tag>.md`, written from `docs/releases/TEMPLATE.md` |
| Eval results | `eval/releases/<tag>/`, copied there by `scripts/release-evals.sh` |
| Acceptance log | the last section of the release notes |
| Built apps | `release-artifacts/<tag>/`, built from the tag by `scripts/release-artifacts.sh` |

Between releases the version is the last release with `-dev` added, for example `0.1.0-dev`. A build that shows `-dev` is that release plus changes that are not released yet. A build with no suffix is exactly the tag.

`versionCode` in the two Android apps is MAJOR x 10000 + MINOR x 100 + PATCH, so `0.4.0` is `400`. Android only installs an update whose `versionCode` is higher than the installed one. It stays the same between releases.

Version numbers: PATCH for fixes that leave the AI architecture alone. MINOR when a model, a prompt, the router, a tool or a sampling setting changes. MAJOR is held for the first public build.

## Release artifacts

`release-artifacts/<tag>/` holds the apps as built from the tag, so a release installs without a rebuild or a change of checkout. The folder is not tracked, because one release is about 1.3 GB.

| File | Installs with |
|---|---|
| `offwire-classic-<tag>.apk` | `adb -s <serial> install -r <file>` |
| `offwire-console-<tag>.apk` | `adb -s <serial> install -r <file>` |
| `Offwire-<tag>-ios.zip` | `ditto -x -k <file> .`, then `xcrun devicectl device install app --device <device> GemmaVoice.app` |
| `SHA256SUMS`, `COMMIT` | `shasum -a 256 -c SHA256SUMS` checks the files. `COMMIT` is the commit the tag points at |

`scripts/release-artifacts.sh <tag>` builds the tag in a temporary worktree, so the current checkout and any uncommitted work are left alone. The apps are debug builds. The APKs are signed with this Mac's debug key, so they install over an earlier build from this Mac and as a fresh install anywhere else. The iOS app is signed for development and installs only on devices in the provisioning profile.

## Google Play bundle

Google Play takes an app bundle, not an APK. `./gradlew :app-classic:bundleRelease` writes `app-classic/build/outputs/bundle/release/app-classic-release.aab`, signed like the release APK.

Play caps an app's base module at 200 MB, and the Parakeet and MiniLM models are 162 MB. A bundle build leaves `assets/parakeet` and `assets/router` out of the base module and ships them in the install-time asset pack `:model-pack`. Play installs the pack with the app, and the app opens the files through `AssetManager` at the same paths. APK builds are unchanged and keep the models in the app's own assets. The files stay in `core/src/androidMain/assets`, and `model-pack/src/main/assets` holds symlinks to them.

To check a bundle on a device, install it the way Play does and run `PackagedModelsTest` against it. Use `bundleDebug` on the emulator, which already holds debug-signed installs:

```
./gradlew :app-classic:bundleDebug :app-classic:assembleDebugAndroidTest
java -jar bundletool.jar build-apks --bundle=app-classic/build/outputs/bundle/debug/app-classic-debug.aab --output=debug.apks \
    --ks="$HOME/.android/debug.keystore" --ks-key-alias=androiddebugkey --ks-pass=pass:android --key-pass=pass:android
java -jar bundletool.jar install-apks --apks=debug.apks --device-id=emulator-5554
adb -s emulator-5554 install -r app-classic/build/outputs/apk/androidTest/debug/app-classic-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -e class com.chrishonson.gemmavoice.PackagedModelsTest \
    app.offwire.classic.test/androidx.test.runner.AndroidJUnitRunner
```

`adb shell pm path app.offwire.classic` lists `split_model_pack.apk` when the pack is installed.

## Publishing to Google Play

Gradle Play Publisher 3.13 (`com.github.triplet.play`, the last line for Gradle 8) uploads the classic app with the Google Play Developer API. It signs in as the service account `play-publisher@offwire-play.iam.gserviceaccount.com`, in the Google Cloud project `offwire-play`, with the key in `~/.offwire-signing/play-service-account.json`. Pass `-Poffwire.playCredentials=<path>` to read the key from somewhere else. The key is never committed, and `.gitignore` refuses `*service-account*.json`. The service account can only do what Play Console's Users and permissions page grants it.

The default track is `internal`, and a release is rolled out to everyone on that track (`COMPLETED`).

```
# Upload a bundle that is already built, such as the one published with the tag:
./gradlew :app-classic:publishReleaseBundle --artifact-dir release-artifacts/play-<version>
# Or build the signed bundle from the current checkout and upload it:
./gradlew :app-classic:publishReleaseBundle
# Another track, or a draft to finish in Play Console:
./gradlew :app-classic:publishReleaseBundle --track alpha --release-status draft
```

A build that changes the AI goes to Play only after its router-only evals pass (see "Changing the AI between releases"). Play keeps every versionCode it has seen: 600 and 601 went to the internal track as untagged MobileBERT test builds, so the next release is `0.6.2` or later.

A Play upload counts as a bundle build, so the models go in the asset pack as they do for `bundleRelease`. Play refuses a versionCode it has seen before, so set the version first. Nothing here touches the store listing. `publishReleaseListing` would upload one, but it is not used.

## Release signing

`./gradlew :app-classic:assembleRelease` signs the classic app when `~/.offwire-signing/signing.properties` exists. The file names the keystore and its passwords: `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Pass `-Poffwire.signingProperties=<path>` to read it from somewhere else. Without the file the release APK is built unsigned, so a fresh clone still builds.

The keystore and the properties file are never committed. A phone only accepts an update signed with the same key as the installed copy, so a lost key means installed copies can never be updated. Keep a backup of both files outside this Mac.

## The evals and what each one is for

Four suites live in `scripts/eval`. Three are release evals. One is research.

| Code | Suite | Command | Measures | Runs at release |
|---|---|---|---|---|
| R1 | Router alone | `router_heldout.py --split test` | The embedding router's label against 304 held-out sentences | Yes |
| R2 | Router and Gemma, main set | `router_eval.py --setups embed_mlp` | Tool calls, over-calls, what is spoken, time to first token | Yes, E4B and E2B |
| R3 | Router and Gemma, holdout set | the same with `--fixture eval/fixtures/tool-eval-holdout.json` | The same on cases no prompt was tuned on | Yes, E4B and E2B |
| R4 | No-tools prompt | `notes.py --no-tools` | Honest replies when there is no tool. Every iOS turn and every Android chat turn | Yes, E4B and E2B |
| R5 | Router alone, long messages | `router_heldout.py --file eval/router/long.jsonl --split test` | The router's label on 105 spoken messages of 45 to 160 words: save_note offered on a long chat that asks for nothing, and requests buried in a long message | Yes |
| R6 | Router and Gemma, long messages | `router_eval.py --setups embed_mlp --runs 1 --fixture eval/fixtures/tool-eval-long.json` | The same 105 messages end to end: whether Gemma calls save_note on a long chat | Yes, E4B and E2B |
| B1 | Router and Gemma, brainstorm set | the same with `--fixture eval/fixtures/brainstorm.json` | Brainstorm replies stay under 120 words with at most one real question (offers like "How about X?" don't count), talk about notes saves nothing, and "save the second one" saves the right idea | No. Run with any chat prompt change |
| X1 | Gemma alone | `tool_eval.py` | Gemma choosing tools with no router | No. Comparison only |
| X2 | FunctionGemma | `fg_caller_eval.py` | The 270M model writing phone-action calls | No. Not in the app |
| X3 | Library sets E1 to E6 | `run.py` | The expert and record prompts | Only when the library prompts change |

Add `--app-tools` to R2, R3 and B1 to score Gemma with the tools the Android app gives it today. The app has only save_note: a turn the router sends to ACTION gets the chat prompt with no tools, and SAVE+ACTION gets save_note alone (`turnToolsFor` in `router/TurnRouting.kt`). The flag also skips cases that expect do_action. Without it, ACTION turns get do_action, a prompt the app never uses.

`scripts/release-evals.sh <tag>` runs R1 to R6 and copies the results into `eval/releases/<tag>/`. It took about 55 minutes on the Mac before R6, which adds roughly 25 more. It needs the Gemma files in `~/models/gemma4` and the router models from `scripts/fetch-router-model.sh` (the fine-tuned MiniLM in `~/models/all-MiniLM-L6-v2-router`, both the fp32 `model.onnx` and the int8 `all-MiniLM-L6-v2-router-int8.litertlm` the app ships, which the router evals load by default; the stock one in `~/models/all-MiniLM-L6-v2/onnx`).

The evals run the Python LiteRT-LM build on the Mac with the same prompts and router numbers as the app. `RouterParityTest` holds the app's router to the Python one. They do not measure the phone's speed, speech recognition, speech output or the thinking switch. The acceptance checks cover those.

## Changing the AI between releases

1. State the change and the number it should move, with the last release's value beside it.
2. Make it on a branch. Run only the evals it touches, with `--tag <next version>-<short name>`.
   The evals run before the merge, never after it. A PR whose evals are listed as not run, such as one from a cloud session with no Mac, stays a draft until they are run on the Mac.
3. Compare with the last release's table. A change merges when its target number improves and no release eval row gets worse by more than run-to-run spread.
4. Record the before and after in the commit message. The release notes are built from these.

A prompt change runs R2, R3 and R4. A router change runs R1 and R5, then R2, R3 and R6. A model, sampler or library version change runs all six.

R1 and R5 score the router alone and take seconds. A router change passes both before it merges and before any build with it goes to Google Play, even a test upload made ahead of the slow Gemma evals. R1 alone is not enough: it holds only short sentences, and a router can tie on R1 and fail on long messages. The MobileBERT router (#17) did that: 287 of 304 on R1 against MiniLM's 284, then 20 of 41 long-message requests left with no tool on R5, against 0.

## Cutting a release

1. `main` holds everything that goes in, and the working tree is clean.
2. Set the version in the three files above to the new version, with no `-dev`.
3. Run the gates in `AGENTS.md`: `quality`, `ios`, and `device` on the emulator.
4. Run `scripts/release-evals.sh <tag>`.
5. Copy `docs/releases/TEMPLATE.md` to `docs/releases/<tag>.md`. Fill in the architecture, the eval table with the change from the last release, and the known gaps.
6. Commit, then `git tag -a <tag> -m "<one line>"`.
7. Run `scripts/release-artifacts.sh <tag>`, then install the Pixel and the iPad from `release-artifacts/<tag>/`.
8. Add `-dev` to the version in the three files and commit, so every later build is marked as past the release.
9. Run the acceptance checks in `docs/testing/release-acceptance.md` and log each result in the release notes. A failed check becomes a fix in the next PATCH release. The tag does not move.
