#!/usr/bin/env python3
"""Writes WAV previews of the console app's earcons to docs/earcons/.

Mirrors EarconTones in core/src/commonMain/.../voice/Earcons.kt: same notes, gap, envelope, harmonic and peak.
Change both together. Run: python3 scripts/earcon-previews.py
"""
import math
import pathlib
import struct
import wave

SAMPLE_RATE_HZ = 48_000
PEAK = 0.3
HARMONIC = 0.12
ATTACK_MS = 3
RELEASE_MS = 14
GAP_MS = 15
NOTES = {
    "wake": [(1318.51, 40), (1975.53, 55)],
    "end-of-speech": [(1567.98, 40), (1046.50, 60)],
}


def samples(ms):
    return ms * SAMPLE_RATE_HZ // 1000


def envelope(k, count, attack, release):
    if k < attack:
        return 0.5 - 0.5 * math.cos(math.pi * k / attack)
    if k > count - 1 - release:
        return 0.5 - 0.5 * math.cos(math.pi * (count - 1 - k) / release)
    return 1.0


def pcm16(notes):
    out = []
    for index, (hz, ms) in enumerate(notes):
        if index > 0:
            out.extend([0] * samples(GAP_MS))
        count, attack, release = samples(ms), samples(ATTACK_MS), samples(RELEASE_MS)
        for k in range(count):
            phase = 2 * math.pi * hz * k / SAMPLE_RATE_HZ
            wave_value = (math.sin(phase) + HARMONIC * math.sin(2 * phase)) / (1 + HARMONIC)
            # Kotlin's roundToInt rounds half up; floor(x + 0.5) matches it.
            out.append(int(math.floor(PEAK * envelope(k, count, attack, release) * wave_value * 32767 + 0.5)))
    return out


def main():
    out_dir = pathlib.Path(__file__).resolve().parent.parent / "docs" / "earcons"
    out_dir.mkdir(parents=True, exist_ok=True)
    for name, notes in NOTES.items():
        data = pcm16(notes)
        with wave.open(str(out_dir / f"{name}.wav"), "wb") as wav:
            wav.setnchannels(1)
            wav.setsampwidth(2)
            wav.setframerate(SAMPLE_RATE_HZ)
            wav.writeframes(struct.pack(f"<{len(data)}h", *data))
        print(f"{name}.wav: {len(data)} samples, {len(data) * 1000 // SAMPLE_RATE_HZ} ms, peak {max(map(abs, data))}")


if __name__ == "__main__":
    main()
