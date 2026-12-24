"""Silero VAD parameters, VAD-First Cut & Merge segmentation, and Context-Aware Interleaved
Batching ported from whisper.cpp and m-bain/whisperX."""

from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass

from vad import SAMPLE_RATE, pcm16_samples


@dataclass
class SileroVadConfig:
    threshold: float = 0.50
    min_speech_duration_ms: int = 250
    min_silence_duration_ms: int = 100
    max_speech_duration_s: float = 28.0
    speech_pad_ms: int = 30
    samples_overlap_s: float = 0.10


@dataclass(frozen=True)
class VadSpeechChunk:
    start_seconds: float
    end_seconds: float
    pcm_bytes: bytes


def detect_speech_intervals(
    pcm16_bytes: bytes,
    *,
    sample_rate: int = SAMPLE_RATE,
    config: SileroVadConfig | None = None,
    silero_prob_fn=None,
) -> list[tuple[float, float]]:
    """Detect raw speech intervals (start_s, end_s) using Silero prob fn or calibrated RMS/ZCR."""
    cfg = config or SileroVadConfig()
    samples = pcm16_samples(pcm16_bytes)
    if not samples or sample_rate <= 0:
        return []

    win_samples = max(1, int(0.03 * sample_rate))  # 30ms windows
    probs: list[float] = []
    for i in range(0, len(samples), win_samples):
        frame = samples[i:i + win_samples]
        if silero_prob_fn is not None:
            probs.append(float(silero_prob_fn(frame)))
        else:
            rms = (sum(s * s for s in frame) / len(frame)) ** 0.5 / 32768.0
            probs.append(min(1.0, rms / 0.02))

    intervals: list[tuple[float, float]] = []
    in_speech = False
    start_idx = 0
    min_silence_wins = max(1, int((cfg.min_silence_duration_ms / 1000.0) / 0.03))
    min_speech_s = cfg.min_speech_duration_ms / 1000.0
    pad_s = cfg.speech_pad_ms / 1000.0
    total_dur = len(samples) / sample_rate
    silent_run = 0

    for idx, p in enumerate(probs):
        if p >= cfg.threshold:
            if not in_speech:
                in_speech = True
                start_idx = idx
            silent_run = 0
        else:
            if in_speech:
                silent_run += 1
                if silent_run >= min_silence_wins:
                    end_idx = max(start_idx + 1, idx - silent_run + 1)
                    s = max(0.0, start_idx * 0.03 - pad_s)
                    e = min(total_dur, end_idx * 0.03 + pad_s)
                    if e - s >= min_speech_s:
                        intervals.append((s, e))
                    in_speech = False
                    silent_run = 0

    if in_speech:
        s = max(0.0, start_idx * 0.03 - pad_s)
        e = total_dur
        if e - s >= min_speech_s:
            intervals.append((s, e))
    return intervals


def vad_cut_and_merge(
    pcm16_bytes: bytes,
    *,
    sample_rate: int = SAMPLE_RATE,
    config: SileroVadConfig | None = None,
    silero_prob_fn=None,
) -> list[VadSpeechChunk]:
    """WhisperX VAD-first cut & merge: strips silence cleanly, merges nearby speech intervals
    up to max_speech_duration_s (28s), and extracts original-timeline PCM bytes."""
    cfg = config or SileroVadConfig()
    intervals = detect_speech_intervals(pcm16_bytes, sample_rate=sample_rate, config=cfg, silero_prob_fn=silero_prob_fn)
    if not intervals:
        return []

    merged: list[tuple[float, float]] = []
    cur_start, cur_end = intervals[0]
    for s, e in intervals[1:]:
        if s - cur_start <= cfg.max_speech_duration_s and (e - cur_start) <= cfg.max_speech_duration_s:
            cur_end = max(cur_end, e)
        else:
            merged.append((cur_start, cur_end))
            cur_start, cur_end = s, e
    merged.append((cur_start, cur_end))

    # Split any single ultra-long uninterrupted speech interval safely at max_speech_duration_s
    final_spans: list[tuple[float, float]] = []
    overlap = max(0.0, cfg.samples_overlap_s)
    for s, e in merged:
        pos = s
        while e - pos > cfg.max_speech_duration_s:
            end_pos = pos + cfg.max_speech_duration_s
            final_spans.append((pos, end_pos))
            pos = max(pos + 0.1, end_pos - overlap)
        final_spans.append((pos, e))

    chunks: list[VadSpeechChunk] = []
    bytes_per_sample = 2
    total_samples = len(pcm16_bytes) // bytes_per_sample
    for s, e in final_spans:
        i0 = max(0, min(total_samples, int(round(s * sample_rate))))
        i1 = max(i0, min(total_samples, int(round(e * sample_rate))))
        if i1 > i0:
            chunks.append(VadSpeechChunk(s, e, pcm16_bytes[i0 * 2:i1 * 2]))
    return chunks


def partition_interleaved_streams(chunks: list[VadSpeechChunk], batch_size: int) -> list[list[tuple[int, VadSpeechChunk]]]:
    """Partition VAD chunks into `batch_size` contiguous streams, returning indexed items."""
    n = len(chunks)
    if n == 0 or batch_size <= 1:
        return [[(i, c) for i, c in enumerate(chunks)]] if chunks else []
    b = min(batch_size, n)
    k, m = divmod(n, b)
    streams: list[list[tuple[int, VadSpeechChunk]]] = []
    idx = 0
    for s in range(b):
        part_len = k + (1 if s < m else 0)
        streams.append([(idx + off, chunks[idx + off]) for off in range(part_len)])
        idx += part_len
    return streams


def interleaved_batch_transcribe(
    chunks: list[VadSpeechChunk],
    transcribe_chunk_fn,
    *,
    batch_size: int = 4,
    max_context_chars: int = 240,
) -> list[tuple[VadSpeechChunk, str]]:
    """WhisperX Context-Aware Interleaved Batching:
    1) Partitions segments into `B` contiguous streams
    2) Processes step `m` across streams in parallel while passing per-stream previous transcript context
    3) Re-runs stream `1..B-1` first segments using stream `i-1`'s trailing context for seam consistency.
    """
    if not chunks:
        return []
    streams = partition_interleaved_streams(chunks, batch_size)
    b = len(streams)
    results: list[str] = [""] * len(chunks)
    stream_tail_context: list[str] = [""] * b

    max_steps = max(len(s) for s in streams)
    with ThreadPoolExecutor(max_workers=b) as pool:
        for step in range(max_steps):
            futures = []
            for s_idx, stream in enumerate(streams):
                if step < len(stream):
                    orig_idx, chunk = stream[step]
                    prev_ctx = stream_tail_context[s_idx][-max_context_chars:]
                    futures.append((s_idx, orig_idx, pool.submit(transcribe_chunk_fn, chunk, prev_ctx)))
            for s_idx, orig_idx, fut in futures:
                txt = (fut.result() or "").strip()
                results[orig_idx] = txt
                if txt:
                    stream_tail_context[s_idx] = (stream_tail_context[s_idx] + " " + txt).strip()[-max_context_chars:]

        # Boundary wrap-around redo pass for streams 1..B-1 first segment
        if b > 1:
            redo_futures = []
            for s_idx in range(1, b):
                if streams[s_idx]:
                    orig_idx, chunk = streams[s_idx][0]
                    wrap_ctx = stream_tail_context[s_idx - 1][-max_context_chars:]
                    if wrap_ctx:
                        redo_futures.append((orig_idx, pool.submit(transcribe_chunk_fn, chunk, wrap_ctx)))
            for orig_idx, fut in redo_futures:
                redone = (fut.result() or "").strip()
                if redone:
                    results[orig_idx] = redone

    return list(zip(chunks, results))
