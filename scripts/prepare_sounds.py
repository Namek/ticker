#!/usr/bin/env python3
"""Trim, clean, EQ-balance, and loudness-match the bundled acoustic recordings.

Requires FFmpeg on PATH. Ordinary Android builds use the checked-in WAVs.
"""
from dataclasses import dataclass
import math
from pathlib import Path
import re
import struct
import subprocess
import wave

ROOT = Path(__file__).resolve().parents[1]
RATE = 44_100
TRUE_PEAK_CEILING_DB = -1.0
MAX_OVERLAP_PEAK = 0.95


@dataclass(frozen=True)
class SoundSpec:
    name: str
    source: str
    start: float
    duration_ms: int
    fade_ms: int
    target_db: float
    norm_mode: str = "momentary"  # "momentary" (BS.1770 400 ms max) or "k_rms" (100 ms K-weighted)
    filters: tuple[str, ...] = ()
    fade_power: float = 1.3
    attack_ms: float = 1.5
    ceiling: float = 0.85
    decay_tau: float | None = None


# Ordered to match TickSound: short rhythmic cues first, then tonal/resonant cues.
SOUNDS = [
    SoundSpec(
        "tick", "clock-original.wav", 1.036, 220, 90, -16.0, "k_rms",
        ("highpass=f=130:poles=2", "equalizer=f=900:t=q:w=1.2:g=2.5"),
        fade_power=1.4, ceiling=0.87,
    ),
    SoundSpec(
        "electric_clock", "electric-clock-original.mp3", 0.030, 140, 50, -16.5, "k_rms",
        ("highpass=f=200:poles=2",),
        fade_power=1.3, ceiling=0.87,
    ),
    SoundSpec(
        "temple_block", "temple-block-original.mp3", 0.001, 280, 110, -16.0, "k_rms",
        ("highpass=f=150:poles=2",),
        fade_power=1.3, ceiling=0.87,
    ),
    SoundSpec(
        "wood_block", "wood-block-original.wav", 0.901, 220, 80, -16.5, "k_rms",
        ("highpass=f=200:poles=2",),
        fade_power=1.3, ceiling=0.87,
    ),
    SoundSpec(
        "water_drop", "water-drop-original.mp3", 0.222, 260, 80, -15.5, "k_rms",
        ("highpass=f=180:poles=2",),
        fade_power=1.2, ceiling=0.87,
    ),
    SoundSpec(
        "soft_drum", "soft-drum-original.mp3", 0.000, 1_200, 400, -15.0, "momentary",
        # Trim sub-95 Hz rumble and add warm upper-harmonic body so it speaks clearly on phone speakers.
        (
            "highpass=f=95:poles=2",
            "volume=3.8",
            "asoftclip=type=tanh:threshold=0.32",
            "equalizer=f=240:t=q:w=0.85:g=7.5",
            "equalizer=f=520:t=q:w=0.8:g=9.5",
            "equalizer=f=950:t=q:w=0.9:g=4.5",
            "lowpass=f=4200:poles=2",
        ),
        fade_power=1.2, ceiling=0.87,
    ),
    SoundSpec(
        "kalimba", "kalimba-original.wav", 0.038, 1_500, 280, -16.5, "momentary",
        ("highpass=f=100:poles=2",),
        fade_power=1.0, ceiling=0.85,
    ),
    SoundSpec(
        "triangle", "triangle-original.wav", 0.042, 1_400, 280, -16.5, "k_rms",
        ("highpass=f=400:poles=2", "highshelf=f=7000:g=-2.0"),
        fade_power=1.0, ceiling=0.85,
    ),
    SoundSpec(
        "tongue_drum", "tongue-drum-original.mp3", 0.000, 2_500, 400, -12.5, "momentary",
        # Lift steel harmonics so the low F3 fundamental stays clearly audible on phone speakers.
        (
            "highpass=f=80:poles=2",
            "equalizer=f=700:t=q:w=0.9:g=6.0",
            "equalizer=f=1350:t=q:w=0.8:g=7.5",
            "equalizer=f=2400:t=q:w=0.8:g=4.5",
        ),
        fade_power=1.0, ceiling=0.85,
    ),
    SoundSpec(
        "chime", "chime-original.mp3", 0.048, 3_800, 1_100, -16.5, "momentary",
        ("pan=mono|c0=c0", "highpass=f=120:poles=2"),
        fade_power=1.3, ceiling=0.85,
    ),
    SoundSpec(
        "bell", "bell-original.mp3", 0.000, 3_500, 1_000, -16.5, "momentary",
        ("highpass=f=200:poles=2", "highshelf=f=5000:g=-1.5"),
        fade_power=1.3, ceiling=0.85,
    ),
    SoundSpec(
        "low_bell", "low-bell-original.mp3", 0.470, 4_000, 1_200, -16.5, "momentary",
        ("highpass=f=55:poles=2", "equalizer=f=650:t=q:w=1.0:g=2.5"),
        fade_power=1.3, ceiling=0.80,
    ),
    SoundSpec(
        "tingsha", "tingsha-original.mp3", 0.024, 2_900, 400, -17.5, "momentary",
        # Left channel avoids severe stereo-to-mono phase cancellation (corr=+0.16).
        ("pan=mono|c0=c0", "highpass=f=400:poles=2", "equalizer=f=3800:t=q:w=1.2:g=-3.0"),
        fade_power=1.0, ceiling=0.85,
    ),
    SoundSpec(
        "bowl", "bowl-original.wav", 0.095, 4_000, 1_200, -16.5, "momentary",
        ("highpass=f=80:poles=2",),
        fade_power=1.3, ceiling=0.85,
    ),
    SoundSpec(
        "gong", "gong-original.mp3", 0.002, 4_000, 1_000, -13.8, "momentary",
        # Lift bronze midrange harmonics and apply a smooth natural exponential taper for phone speakers.
        (
            "highpass=f=75:poles=2",
            "equalizer=f=380:t=q:w=0.85:g=5.5",
            "equalizer=f=820:t=q:w=0.8:g=8.5",
            "equalizer=f=1650:t=q:w=0.8:g=10.0",
            "equalizer=f=2900:t=q:w=0.9:g=5.5",
        ),
        fade_power=1.1, ceiling=0.85, decay_tau=1.35,
    ),
]


def measure_ebur128(samples: list[float]) -> tuple[float, float, float]:
    """Return (max_momentary_lufs, integrated_lufs, true_peak_dbtp) using BS.1770."""
    padded = samples + [0.0] * RATE
    pcm = struct.pack(f"<{len(padded)}f", *padded)
    proc = subprocess.run(
        ["ffmpeg", "-v", "info", "-f", "f32le", "-ar", str(RATE), "-ac", "1", "-i", "-",
         "-af", "ebur128=peak=true:framelog=info", "-f", "null", "-"],
        input=pcm, capture_output=True, check=True,
    )
    txt = proc.stderr.decode("utf-8", errors="replace")
    m_vals = [float(x) for x in re.findall(r"\bM:\s*([-\d.]+)", txt)]
    max_m = max(m_vals) if m_vals else -70.0
    i_match = re.search(r"Integrated loudness:\s+I:\s+([-\d.]+)\s+LUFS", txt)
    i_val = float(i_match.group(1)) if i_match else -70.0
    tp_match = re.search(r"True peak:\s+Peak:\s+([-\d.]+)\s+dBFS", txt)
    tp_val = float(tp_match.group(1)) if tp_match else -70.0
    return max_m, i_val, tp_val


def measure_active_k_rms(samples: list[float], window_ms: int = 100) -> float:
    """Measure peak K-weighted window RMS (matches short impulses more reliably than 400 ms)."""
    pcm = struct.pack(f"<{len(samples)}f", *samples)
    out = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-f", "f32le", "-ar", str(RATE), "-ac", "1", "-i", "-",
         "-af", "highpass=f=38:poles=2,highshelf=f=1680:g=4:width_type=q:width=0.707",
         "-f", "f32le", "-"],
        input=pcm,
    )
    weighted = [v[0] for v in struct.iter_unpack("<f", out)]
    window = min(len(weighted), RATE * window_ms // 1_000)
    step = max(1, window // 8)
    best = 0.0
    for start in range(0, max(1, len(weighted) - window + 1), step):
        seg = weighted[start:start + window]
        best = max(best, math.sqrt(sum(x * x for x in seg) / len(seg)))
    return 20.0 * math.log10(max(best, 1e-9))


def soft_limit(samples: list[float], ceiling: float) -> list[float]:
    """Transparent tanh soft-knee limiter above 72% of ceiling for extreme transient spikes."""
    knee = ceiling * 0.72
    span = ceiling - knee
    out = []
    for sample in samples:
        mag = abs(sample)
        if mag <= knee:
            out.append(sample)
        else:
            out.append(math.copysign(knee + span * math.tanh((mag - knee) / span), sample))
    return out


def worst_overlap_peak(samples: list[float], interval_seconds: float) -> float:
    if len(samples) <= RATE * interval_seconds:
        return max(abs(x) for x in samples)
    worst = 0.0
    interval = int(RATE * interval_seconds)
    for jitter_ms in (-40, 0, 40):
        starts = [0, interval, 2 * interval + jitter_ms * RATE // 1_000]
        mix = [0.0] * (len(samples) + starts[-1])
        for start in starts:
            for index, sample in enumerate(samples):
                mix[start + index] += sample
        worst = max(worst, max(abs(x) for x in mix))
    return worst


def build_sound(spec: SoundSpec) -> tuple[list[float], dict]:
    command = ["ffmpeg", "-v", "error", "-i", str(ROOT / "audio-sources" / spec.source)]
    if spec.filters:
        command += ["-af", ",".join(spec.filters)]
    decoded = subprocess.check_output(command + ["-ac", "1", "-ar", str(RATE), "-f", "f32le", "-"])
    samples = [v[0] for v in struct.iter_unpack("<f", decoded)]
    offset, length = round(spec.start * RATE), RATE * spec.duration_ms // 1_000
    samples = samples[offset:offset + length]
    assert len(samples) == length, f"Recording too short: {spec.source}"

    attack_frames = max(1, int(RATE * spec.attack_ms / 1_000))
    fade_frames = max(1, RATE * spec.fade_ms // 1_000)
    for index in range(length):
        attack = min(1.0, index / attack_frames)
        tail = min(1.0, (length - 1 - index) / fade_frames)
        envelope = (0.5 - 0.5 * math.cos(math.pi * tail)) ** spec.fade_power
        if spec.decay_tau is not None:
            elapsed = index / RATE
            if elapsed > 0.35:
                envelope *= math.exp(-(elapsed - 0.35) / spec.decay_tau)
        samples[index] *= attack * envelope

    dc = sum(samples) / length
    samples = [sample - dc for sample in samples]

    if spec.norm_mode == "momentary":
        current_db, _, _ = measure_ebur128(samples)
    else:
        current_db = measure_active_k_rms(samples)
    gain_db = spec.target_db - current_db
    gain = 10 ** (gain_db / 20.0)
    samples = soft_limit([sample * gain for sample in samples], spec.ceiling)

    m_lufs, i_lufs, tp_db = measure_ebur128(samples)
    if tp_db > TRUE_PEAK_CEILING_DB:
        trim = 10 ** ((TRUE_PEAK_CEILING_DB - tp_db) / 20.0)
        samples = [sample * trim for sample in samples]
        m_lufs, i_lufs, tp_db = measure_ebur128(samples)

    k100 = measure_active_k_rms(samples)
    peak = max(abs(x) for x in samples)
    rms = math.sqrt(sum(x * x for x in samples) / length)
    attack_ms = next((i * 1_000.0 / RATE for i, x in enumerate(samples) if abs(x) >= peak * 0.2), -1.0)
    ov1 = worst_overlap_peak(samples, 1.0)
    ov2 = worst_overlap_peak(samples, 2.0)
    assert attack_ms <= 20.0, f"{spec.name}: attack too late ({attack_ms:.1f} ms)"
    assert tp_db <= TRUE_PEAK_CEILING_DB + 0.05, f"{spec.name}: true peak too hot ({tp_db:+.2f} dBTP)"
    assert ov1 < MAX_OVERLAP_PEAK and ov2 < MAX_OVERLAP_PEAK, f"{spec.name}: overlap clip (1s={ov1:.2f}, 2s={ov2:.2f})"
    assert length * 2 < 1_048_576, f"{spec.name}: exceeds SoundPool 1 MB limit"

    frames = b"".join(struct.pack("<h", max(-32768, min(32767, round(x * 32767)))) for x in samples)
    output = ROOT / "app/src/main/res/raw" / f"{spec.name}.wav"
    with wave.open(str(output), "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(RATE)
        audio.writeframes(frames)

    return samples, {
        "duration_ms": spec.duration_ms,
        "gain_db": gain_db,
        "peak_db": 20.0 * math.log10(max(peak, 1e-9)),
        "true_peak_db": tp_db,
        "rms_db": 20.0 * math.log10(max(rms, 1e-9)),
        "m_lufs": m_lufs,
        "i_lufs": i_lufs,
        "k100_db": k100,
        "attack_ms": attack_ms,
        "ov1": ov1,
        "ov2": ov2,
    }


def main() -> None:
    print(f"{'sound':15s} {'dur':>6s} {'gain':>6s} {'peak':>6s} {'TP':>6s} {'RMS':>6s} {'M_LUFS':>7s} {'K100':>6s} {'att':>5s} {'ov1':>5s} {'ov2':>5s}")
    for spec in SOUNDS:
        _, st = build_sound(spec)
        print(
            f"{spec.name:15s} {st['duration_ms']:4d}ms {st['gain_db']:+5.1f}d "
            f"{st['peak_db']:+5.1f}d {st['true_peak_db']:+5.1f}d {st['rms_db']:+5.1f}d "
            f"{st['m_lufs']:+6.1f}  {st['k100_db']:+5.1f}d {st['attack_ms']:4.1f}m "
            f"{st['ov1']:5.2f} {st['ov2']:5.2f}"
        )


if __name__ == "__main__":
    main()
