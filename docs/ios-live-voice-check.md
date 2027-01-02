# iOS live voice check

Date: 2026-11-04. Device: iPad (9th generation, iPad12,1), iOS 26.6.2. App: `:app-classic` Debug build, installed with `xcodebuild` and `devicectl`. Checked by Nick, speaking at the iPad.

| Check | Result |
|---|---|
| Hands-free turn, ask again without touching the screen | Pass |
| Wake word on: unaddressed speech is a dim quoted line with no reply, the name gets an answer, renaming changes the wake word | Pass |
| Barge-in, including several in a row, and the next question is answered | Pass after fix F2 |
| Landscape side-by-side live layout, both orientations | Pass |
| Mute, Stop, rotation, leaving and returning to the app | Pass |
| Knock, cough and TV noise trigger no replies | Pass |
| No empty reply bubbles, no hang on "Thinking" | Pass |
| CPU and memory meters | Pass after fix F1 |

## Fixes made during the check

- F1: the iOS `ResourceMonitor` returned no values, so both meters stayed empty. It now reads process CPU time (`getrusage`) and the app memory footprint (`task_info`).
- F2: with the wake word on, barge-in was ignored when the assistant's name was in the same utterance as the question ("Computer, tell me a story"). It only worked after a separate "Computer" then a question. The fix is in `ChatStore` and affects Android too, so the LCARS console gets it. `LiveVoiceStoreTest` now expects the interruption.

## Notes

- `:app-console` has no iOS target, so the LCARS skin was not tested on the iPad.
- One `devicectl process launch --console` launch showed a black screen with the process running. Four later console launches (real terminal, background with `nohup`, and the original install, launch, wait, console sequence) all rendered normally, so `--console` is safe to use and the cause was not found. The iPad's state at that moment is the likely cause.

## Audio interruptions (card-435)

`IosAudioStream` captures through `AVAudioEngine`, and `MicInterruptions` keeps it in step with the audio session. `AVAudioEngineConfigurationChangeNotification` does not cover an interruption: iOS stops the engine for a call, Siri or an alarm, and that notification is for hardware format changes. Before this change the mic went deaf and the screen kept saying "I'm listening".

- Interruption began: capture and reply playback stop, the reply player is detached so the synthesizer stops waiting on dropped speech, and `AudioStream.interrupted` turns true. `ChatStore` shows the mic off ("Microphone is off") until capture resumes.
- Interruption ended with `AVAudioSessionInterruptionOptionShouldResume`: the session is reactivated, the engine restarts and the mic comes back on, so the next question is heard.
- Interruption ended without it, a failed restart, or `AVAudioSessionMediaServicesWereResetNotification`: the frames flow ends and `ChatStore` leaves live voice, so the screen shows it stopped. Live voice starts again with a tap.
- A mic flow that ends on its own now always leaves live voice, on Android too (`AudioRecord.read` returning an error).

Automated coverage posts the notifications, because a simulator cannot place a call: `MicInterruptionsTest` (iOS) and `MicInterruptionStoreTest` (common).

### Still needs a real iPhone

The simulator cannot produce these, so none has been checked on a device:

1. A real incoming phone call during live voice, declined and answered. Expect "Microphone is off" during the call, then listening again or live voice stopped afterwards, never "I'm listening" on a dead mic.
2. Siri invoked during live voice, both while listening and while a reply is speaking.
3. A Clock alarm or timer going off during live voice.
4. Route changes during and right after an interruption: AirPods or Bluetooth connect and disconnect, wired headset unplug.
5. Media services reset (Settings > Developer > Reset Media Services), which should end live voice cleanly so a tap starts it again.
6. Whether iOS actually sends `ShouldResume` after each of the above, which decides between resuming and stopping.
