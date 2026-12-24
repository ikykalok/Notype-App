"""Audio & Video file import pipeline with silence-aware chunking and .txt / .md / .srt export."""

from dataclasses import dataclass
import io
from pathlib import Path
import shutil
import subprocess
import tempfile
import wave

from alignment_diarization import AlignedSegment, export_subtitles
from vad import SAMPLE_RATE, resample_pcm16, silence_chunk_pcm16, wav_from_pcm16
from vad_cut_merge import SileroVadConfig, interleaved_batch_transcribe, vad_cut_and_merge

SUPPORTED_MEDIA_EXTENSIONS = frozenset({
    ".wav", ".mp3", ".m4a", ".ogg", ".opus", ".flac", ".webm", ".mp4", ".mov", ".aac"
})


@dataclass(frozen=True)
class ImportedSegment:
    start_seconds: float
    end_seconds: float
    text: str


def decode_media_to_pcm16(path: str | Path) -> bytes:
    """Decode WAV natively or any audio/video container via ffmpeg into 16 kHz mono int16 PCM."""
    src = Path(path)
    if not src.exists():
        raise FileNotFoundError(f"File not found: {src}")

    if src.suffix.lower() == ".wav":
        with wave.open(str(src), "rb") as wf:
            channels = wf.getnchannels()
            width = wf.getsampwidth()
            rate = wf.getframerate()
            frames = wf.readframes(wf.getnframes())
        if width != 2:
            raise ValueError("Only 16-bit PCM WAV files are supported natively.")
        if channels > 1:
            # Downmix multi-channel PCM16 to mono
            from array import array
            arr = array("h")
            arr.frombytes(frames)
            mono = array("h", (
                sum(arr[i:i + channels]) // channels
                for i in range(0, len(arr) - (len(arr) % channels), channels)
            ))
            frames = mono.tobytes()
        return resample_pcm16(frames, rate, SAMPLE_RATE)

    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is required on PATH to import compressed audio/video formats.")
    with tempfile.NamedTemporaryFile(suffix=".pcm", delete=False) as tmp:
        out_path = Path(tmp.name)
    try:
        subprocess.run(
            [ffmpeg, "-y", "-i", str(src), "-vn", "-ac", "1", "-ar", str(SAMPLE_RATE), "-f", "s16le", str(out_path)],
            check=True,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return out_path.read_bytes()
    finally:
        out_path.unlink(missing_ok=True)


def transcribe_media_file(
    path: str | Path,
    transcribe_wav_fn,
    *,
    max_chunk_seconds: float = 120.0,
    max_chunk_bytes: int = 20 * 1024 * 1024,
) -> list[ImportedSegment]:
    """Decode media, split at quiet 200ms pauses, transcribe each chunk, and preserve timestamps."""
    pcm = decode_media_to_pcm16(path)
    if not pcm:
        return []
    chunks = silence_chunk_pcm16(pcm, max_seconds=max_chunk_seconds, max_bytes=max_chunk_bytes)
    segments: list[ImportedSegment] = []
    for start_s, end_s, chunk_pcm in chunks:
        wav_bytes = wav_from_pcm16(chunk_pcm, SAMPLE_RATE, 1)
        text = (transcribe_wav_fn(wav_bytes) or "").strip()
        if text:
            segments.append(ImportedSegment(start_s, end_s, text))
    return segments


def _srt_timestamp(seconds: float) -> str:
    ms_total = max(0, int(round(seconds * 1000)))
    hours, rem = divmod(ms_total, 3_600_000)
    minutes, rem = divmod(rem, 60_000)
    secs, ms = divmod(rem, 1000)
    return f"{hours:02d}:{minutes:02d}:{secs:02d},{ms:03d}"


def export_srt(segments: list[ImportedSegment]) -> str:
    blocks = []
    for idx, seg in enumerate(segments, start=1):
        blocks.append(f"{idx}\n{_srt_timestamp(seg.start_seconds)} --> {_srt_timestamp(seg.end_seconds)}\n{seg.text}")
    return "\n\n".join(blocks) + ("\n" if blocks else "")


def export_markdown(title: str, segments: list[ImportedSegment]) -> str:
    lines = [f"# {title}", ""]
    for seg in segments:
        mins, secs = divmod(int(seg.start_seconds), 60)
        lines.append(f"- **[{mins:02d}:{secs:02d}]** {seg.text}")
    return "\n".join(lines) + "\n"


def transcribe_media_file_vad_batched(
    path: str | Path,
    transcribe_wav_fn,
    *,
    batch_size: int = 4,
    vad_config: SileroVadConfig | None = None,
) -> list[AlignedSegment]:
    """Decode media -> VAD cut & merge -> WhisperX interleaved context batching."""
    pcm = decode_media_to_pcm16(path)
    if not pcm:
        return []
    vad_chunks = vad_cut_and_merge(pcm, sample_rate=SAMPLE_RATE, config=vad_config)
    if not vad_chunks:
        return []

    def _run_chunk(chunk, prev_ctx):
        wav_bytes = wav_from_pcm16(chunk.pcm_bytes, SAMPLE_RATE, 1)
        try:
            return transcribe_wav_fn(wav_bytes, prev_ctx)
        except TypeError:
            return transcribe_wav_fn(wav_bytes)

    pairs = interleaved_batch_transcribe(vad_chunks, _run_chunk, batch_size=batch_size)
    return [
        AlignedSegment(start=c.start_seconds, end=c.end_seconds, text=txt)
        for c, txt in pairs
        if txt.strip()
    ]


def export_subtitles_for_segments(segments: list[AlignedSegment], fmt: str, **kwargs) -> str:
    return export_subtitles(segments, fmt, **kwargs)


def export_plain_text(segments: list[ImportedSegment]) -> str:
    return "\n\n".join(seg.text for seg in segments if seg.text.strip())
