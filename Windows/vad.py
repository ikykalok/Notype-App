"""Voice Activity Detection (VAD), silence trimming, pause endpointing, and quiet-cut chunking.

Ported from whisper-flow-main (streaming.py / vad.py) and openwhispr-main
(trimSilence.js / SilenceChunker.swift / audioUtils.js). Pure Python stdlib so it
runs identically with zero native-extension requirements.
"""

from array import array
import math
import struct

SAMPLE_RATE = 16000
WINDOW_MS = 10
SILENCE_RATIO = 0.02
KEEP_LEAD_MS = 200
KEEP_TRAIL_MS = 370
DEFAULT_SILENCE_THRESHOLD = 500  # int16 amplitude floor matching WhisperFlow WF_SILENCE_THRESHOLD
DEFAULT_PAUSE_MS = 600           # trailing silence ms matching WhisperFlow WF_SILENCE_MS


def pcm16_samples(pcm_bytes: bytes) -> array:
    usable = len(pcm_bytes) - (len(pcm_bytes) % 2)
    samples = array("h")
    if usable > 0:
        samples.frombytes(pcm_bytes[:usable])
    return samples


def pcm16_rms(pcm_bytes: bytes) -> float:
    samples = pcm16_samples(pcm_bytes)
    if not samples:
        return 0.0
    total = sum((s / 32768.0) ** 2 for s in samples)
    return math.sqrt(total / len(samples))


def zero_crossing_rate(samples: array) -> float:
    if len(samples) < 2:
        return 0.0
    crossings = 0
    prev = samples[0] >= 0
    for sample in samples[1:]:
        curr = sample >= 0
        if curr != prev:
            crossings += 1
            prev = curr
    return crossings / (len(samples) - 1)


def is_silent(pcm_bytes: bytes, threshold: int = DEFAULT_SILENCE_THRESHOLD) -> bool:
    """True when peak amplitude is below threshold (or Silero VAD hears no speech if available)."""
    samples = pcm16_samples(pcm_bytes)
    if not samples:
        return True
    if threshold <= 0:
        return False
    peak = max(abs(s) for s in samples)
    if peak < threshold:
        return True
    # Energy + ZCR speech band guard: very low RMS + extreme high-frequency hiss is non-speech
    rms = math.sqrt(sum(s * s for s in samples) / len(samples))
    zcr = zero_crossing_rate(samples)
    if rms < threshold * 0.25 and zcr > 0.45:
        return True
    return False


def trim_silence(
    pcm_bytes: bytes,
    sample_rate: int = SAMPLE_RATE,
    lead_ms: int = KEEP_LEAD_MS,
    trail_ms: int = KEEP_TRAIL_MS,
    min_peak: int = 220,
) -> bytes:
    """Trim dead leading/trailing silence while keeping 50ms lead-in and 370ms tail.

    Returns empty bytes when the entire buffer is silent.
    """
    samples = pcm16_samples(pcm_bytes)
    if not samples or sample_rate <= 0:
        return b""
    peak = max(abs(s) for s in samples)
    if peak < min_peak:
        return b""

    window_size = max(1, round(WINDOW_MS * sample_rate / 1000))
    levels = []
    for start in range(0, len(samples), window_size):
        end = min(start + window_size, len(samples))
        energy = 0.0
        for idx in range(start, end):
            v = samples[idx]
            energy += v * v
        levels.append(math.sqrt(energy / (end - start)))

    threshold = max(levels) * SILENCE_RATIO
    first = next((i for i, lvl in enumerate(levels) if lvl > threshold), -1)
    if first < 0:
        return b""
    last = len(levels) - 1 - next(i for i, lvl in enumerate(reversed(levels)) if lvl > threshold)

    lead_samples = round(lead_ms * sample_rate / 1000)
    trail_samples = round(trail_ms * sample_rate / 1000)
    start_idx = max(0, first * window_size - lead_samples)
    end_idx = min(len(samples), (last + 1) * window_size + trail_samples)
    return samples[start_idx:end_idx].tobytes()


def normalize_pcm16_soft_limiter(
    pcm_bytes: bytes,
    target_peak: int = 24576,
    min_peak_to_boost: int = 350,
    max_gain: float = 8.0,
) -> bytes:
    """Gently boost quiet PCM16 audio toward target_peak with a soft-knee limiter."""
    samples = pcm16_samples(pcm_bytes)
    if not samples:
        return b""
    peak = max(abs(s) for s in samples)
    if peak < min_peak_to_boost or peak >= target_peak:
        return samples.tobytes()
    gain = min(max_gain, max(1.0, target_peak / float(peak)))
    if gain <= 1.05:
        return samples.tobytes()
    soft_threshold = 29491.0
    headroom = 32767.0 - soft_threshold
    out = array("h")
    for s in samples:
        scaled = s * gain
        if abs(scaled) <= soft_threshold:
            limited = scaled
        else:
            sign = 1.0 if scaled >= 0.0 else -1.0
            excess = abs(scaled) - soft_threshold
            limited = sign * (soft_threshold + headroom * (excess / (excess + headroom)))
        out.append(max(-32768, min(32767, round(limited))))
    return out.tobytes()


def resample_pcm16(pcm_bytes: bytes, src_rate: int, dst_rate: int = SAMPLE_RATE) -> bytes:
    """Linear PCM16 resampler to target rate (mono int16 little-endian)."""
    if src_rate <= 0 or dst_rate <= 0:
        raise ValueError("Sample rates must be positive.")
    samples = pcm16_samples(pcm_bytes)
    if not samples or src_rate == dst_rate:
        return samples.tobytes()

    ratio = src_rate / dst_rate
    out_len = max(1, int(len(samples) / ratio))
    out = array("h")
    n = len(samples)
    for i in range(out_len):
        pos = i * ratio
        idx = int(pos)
        if idx >= n - 1:
            out.append(samples[-1])
        else:
            frac = pos - idx
            val = round(samples[idx] * (1.0 - frac) + samples[idx + 1] * frac)
            out.append(max(-32768, min(32767, val)))
    return out.tobytes()


class PauseEndpointDetector:
    """Tracks speech onset and trailing pause duration for hands-free auto-endpointing."""

    def __init__(self, sample_rate: int = SAMPLE_RATE, pause_ms: int = DEFAULT_PAUSE_MS,
                 threshold: int = DEFAULT_SILENCE_THRESHOLD):
        self.sample_rate = sample_rate
        self.pause_ms = pause_ms
        self.threshold = threshold
        self.has_speech = False
        self.silent_ms = 0.0

    def feed(self, pcm_bytes: bytes) -> bool:
        """Feed a PCM16 mono chunk; returns True when speech followed by >= pause_ms silence occurred."""
        if not pcm_bytes:
            return False
        chunk_ms = (len(pcm_bytes) // 2) / self.sample_rate * 1000.0
        if is_silent(pcm_bytes, self.threshold):
            if self.has_speech:
                self.silent_ms += chunk_ms
        else:
            self.has_speech = True
            self.silent_ms = 0.0
        return self.has_speech and self.silent_ms >= self.pause_ms

    def reset(self) -> None:
        self.has_speech = False
        self.silent_ms = 0.0


def silence_chunk_pcm16(
    pcm_bytes: bytes,
    max_seconds: float = 30.0,
    max_bytes: int = 22 * 1024 * 1024,
    sample_rate: int = SAMPLE_RATE,
    snap_seconds: float = 10.0,
    quiet_frame_ms: int = 200,
) -> list[tuple[float, float, bytes]]:
    """Split PCM16 mono audio into bounded chunks cut at the quietest 200ms pause.

    Ported from openwhispr-mobile SilenceChunker.swift. Returns [(start_s, end_s, chunk_bytes)].
    """
    samples = pcm16_samples(pcm_bytes)
    if not samples:
        return []

    max_frames_by_time = max(1, int(max_seconds * sample_rate))
    max_frames_by_bytes = max(1, (max_bytes - 44) // 2)
    max_frames = min(max_frames_by_time, max_frames_by_bytes)
    hold_frames = min(int(snap_seconds * sample_rate), max_frames // 2)
    quiet_frames = max(1, int(sample_rate * quiet_frame_ms / 1000))

    chunks: list[tuple[float, float, bytes]] = []
    pos = 0
    total = len(samples)

    while pos < total:
        remaining = total - pos
        if remaining <= max_frames:
            chunk = samples[pos:total]
            chunks.append((pos / sample_rate, total / sample_rate, chunk.tobytes()))
            break

        # Search the quietest 200ms window inside [pos + max_frames - hold_frames, pos + max_frames]
        search_start = pos + max(1, max_frames - hold_frames)
        search_end = pos + max_frames
        frame_count = max(0, (search_end - search_start) // quiet_frames)
        if frame_count <= 0:
            cut = search_end
        else:
            best_frame = 0
            best_energy = float("inf")
            for f in range(frame_count):
                f_start = search_start + f * quiet_frames
                f_end = f_start + quiet_frames
                energy = sum(samples[i] * samples[i] for i in range(f_start, f_end))
                if energy < best_energy:
                    best_energy = energy
                    best_frame = f
            cut = search_start + best_frame * quiet_frames + quiet_frames // 2

        cut = max(pos + 1, min(cut, pos + max_frames))
        chunk = samples[pos:cut]
        chunks.append((pos / sample_rate, cut / sample_rate, chunk.tobytes()))
        pos = cut

    return chunks


def wav_from_pcm16(pcm_bytes: bytes, sample_rate: int = SAMPLE_RATE, channels: int = 1) -> bytes:
    """Wrap raw PCM16 little-endian bytes in a standard 44-byte RIFF WAV header."""
    data_size = len(pcm_bytes)
    byte_rate = sample_rate * channels * 2
    block_align = channels * 2
    header = struct.pack(
        "<4sI4s4sIHHIIHH4sI",
        b"RIFF",
        36 + data_size,
        b"WAVE",
        b"fmt ",
        16,
        1,
        channels,
        sample_rate,
        byte_rate,
        block_align,
        16,
        b"data",
        data_size,
    )
    return header + pcm_bytes
