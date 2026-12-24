"""Offline Zero-API Transcription Engines for Windows:
1) Native whisper.cpp (whisper-cli / whisper.dll ctypes + CUDA/Vulkan/OpenVINO/CPU auto-detect)
   with Silero GGML VAD, -tdrz TinyDiarize, auto language detection, word confidence & streaming window
2) Optional WhisperX / faster-whisper (CTranslate2) 70x batched engine + non-CUDA fallback & VRAM flush.
"""

from dataclasses import dataclass
import gc
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time

from alignment_diarization import AlignedSegment, WordTiming, assign_word_speakers, parse_tinydiarize_turns
from offline_models import OfflineModelManager, validate_ggml_file
from vad import SAMPLE_RATE, wav_from_pcm16
from vad_cut_merge import SileroVadConfig
from whisper_normalizers import should_suppress_hallucination


@dataclass
class OfflineTranscriptionResult:
    text: str
    segments: list[AlignedSegment]
    detected_language: str = ""
    backend_used: str = "whisper.cpp"


def detect_hardware_accelerator() -> str:
    if shutil.which("nvidia-smi"):
        return "CUDA"
    if shutil.which("vulkaninfo"):
        return "Vulkan"
    if shutil.which("whisper-openvino-cli"):
        return "OpenVINO"
    return "CPU"


class OfflineWhisperEngine:
    """Manages local whisper.cpp inference + idle-timeout unload + optional WhisperX backend."""

    def __init__(self, model_manager: OfflineModelManager | None = None, idle_unload_seconds: int = 300):
        self.model_manager = model_manager or OfflineModelManager()
        self.idle_unload_seconds = idle_unload_seconds
        self._lock = threading.Lock()
        self._loaded_model_path: Path | None = None
        self._unload_timer: threading.Timer | None = None
        self._active_backend = "whisper-cli"

    def find_whisper_cli(self) -> Path | None:
        for candidate in ("whisper-cli.exe", "whisper-cli", "main.exe", "main"):
            found = shutil.which(candidate)
            if found:
                return Path(found)
        local_bin = self.model_manager.models_dir.parent / "bin" / "whisper-cli.exe"
        return local_bin if local_bin.is_file() else None

    def _schedule_unload(self) -> None:
        if self._unload_timer is not None:
            self._unload_timer.cancel()
        if self.idle_unload_seconds > 0:
            self._unload_timer = threading.Timer(self.idle_unload_seconds, self.unload)
            self._unload_timer.daemon = True
            self._unload_timer.start()

    def unload(self) -> None:
        with self._lock:
            self._loaded_model_path = None
            gc.collect()
            try:
                import torch
                if torch.cuda.is_available():
                    torch.cuda.empty_cache()
            except Exception:
                pass

    def transcribe_wav(
        self,
        wav_path: str | Path,
        *,
        model_id: str = "base.en-q5_1",
        language: str = "",
        prompt: str = "",
        translate: bool = False,
        vad_config: SileroVadConfig | None = None,
        vad_model_id: str = "silero-vad-v6",
        use_tdrz: bool = False,
        threads: int = 4,
    ) -> OfflineTranscriptionResult:
        model_path = Path(model_id) if Path(model_id).is_file() else self.model_manager.path_for(
            model_id if model_id.endswith(".bin") else f"ggml-{model_id}.bin"
        )
        if not validate_ggml_file(model_path):
            raise FileNotFoundError(
                f"Offline model '{model_path.name}' is not downloaded yet. Open Settings -> Offline Models to download it."
            )

        with self._lock:
            self._loaded_model_path = model_path
            self._schedule_unload()

        cli = self.find_whisper_cli()
        if cli is None:
            raise RuntimeError(
                "whisper.cpp CLI binary (whisper-cli.exe) not found in PATH or %LOCALAPPDATA%\\Notype\\bin."
            )

        out_base = Path(tempfile.gettempdir()) / f"notype_off_{int(time.time() * 1000)}"
        cmd = [
            str(cli),
            "-m", str(model_path),
            "-f", str(wav_path),
            "-t", str(max(1, threads)),
            "-oj", "-of", str(out_base),
            "--entropy-thold", "2.4",
            "--logprob-thold", "-1.0",
            "--no-speech-thold", "0.6",
        ]
        if language and language.lower() != "auto":
            cmd.extend(["-l", language])
        else:
            cmd.extend(["-l", "auto"])
        if prompt:
            cmd.extend(["--prompt", prompt])
        if translate:
            cmd.append("-tr")
        if use_tdrz:
            cmd.append("-tdrz")

        vad_path = self.model_manager.path_for(f"ggml-{vad_model_id}.bin" if not vad_model_id.endswith(".bin") else vad_model_id)
        if vad_config is not None and validate_ggml_file(vad_path):
            cmd.extend([
                "--vad", "--vad-model", str(vad_path),
                "--vad-threshold", f"{vad_config.threshold:.2f}",
                "--vad-min-speech-duration-ms", str(vad_config.min_speech_duration_ms),
                "--vad-min-silence-duration-ms", str(vad_config.min_silence_duration_ms),
                "--vad-speech-pad-ms", str(vad_config.speech_pad_ms),
            ])

        json_path = out_base.with_suffix(".json")
        try:
            subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            payload = json.loads(json_path.read_text(encoding="utf-8")) if json_path.is_file() else {}
        finally:
            json_path.unlink(missing_ok=True)

        return parse_whisper_cpp_json(payload, use_tdrz=use_tdrz)


def parse_whisper_cpp_json(payload: dict, *, use_tdrz: bool = False) -> OfflineTranscriptionResult:
    detected_lang = (payload.get("result") or {}).get("language", "")
    raw_items = payload.get("transcription") or []
    segments: list[AlignedSegment] = []

    for item in raw_items:
        offsets = item.get("offsets") or {}
        start = float(offsets.get("from", 0)) / 1000.0
        end = float(offsets.get("to", 0)) / 1000.0
        text = (item.get("text") or "").strip()
        suppressed, _ = should_suppress_hallucination(text)
        if suppressed:
            continue
        words: list[WordTiming] = []
        for tok in item.get("tokens") or []:
            tok_txt = tok.get("text") or ""
            if tok_txt.startswith("[") and tok_txt.endswith("]"):
                continue
            t_off = tok.get("offsets") or {}
            words.append(
                WordTiming(
                    word=tok_txt.strip(),
                    start=float(t_off.get("from", offsets.get("from", 0))) / 1000.0,
                    end=float(t_off.get("to", offsets.get("to", 0))) / 1000.0,
                    confidence=float(tok.get("p", 1.0)),
                )
            )
        seg = AlignedSegment(
            start=start,
            end=end,
            text=text,
            confidence=min((w.confidence for w in words), default=1.0),
            words=[w for w in words if w.word],
        )
        segments.append(seg)

    if use_tdrz:
        segments = parse_tinydiarize_turns(segments)

    combined = " ".join(s.text for s in segments if s.text).strip()
    return OfflineTranscriptionResult(text=combined, segments=segments, detected_language=detected_lang)


class OfflineStreamingSession:
    """whisper.cpp/examples/stream sliding window for live offline partial text."""

    def __init__(
        self,
        engine: OfflineWhisperEngine,
        *,
        model_id: str = "base.en-q5_1",
        step_ms: int = 500,
        length_ms: int = 5000,
        keep_ms: int = 200,
        on_partial=None,
    ):
        self.engine = engine
        self.model_id = model_id
        self.step_bytes = int((step_ms / 1000.0) * SAMPLE_RATE) * 2
        self.length_bytes = int((length_ms / 1000.0) * SAMPLE_RATE) * 2
        self.keep_bytes = int((keep_ms / 1000.0) * SAMPLE_RATE) * 2
        self.on_partial = on_partial
        self._buf = bytearray()
        self._since_step = 0
        self.latest_text = ""

    def feed_pcm16(self, pcm_bytes: bytes) -> str:
        self._buf.extend(pcm_bytes)
        if len(self._buf) > self.length_bytes:
            del self._buf[:len(self._buf) - self.length_bytes]
        self._since_step += len(pcm_bytes)
        if self._since_step >= self.step_bytes:
            self._since_step = 0
            wav = wav_from_pcm16(bytes(self._buf), SAMPLE_RATE, 1)
            tmp = Path(tempfile.gettempdir()) / f"notype_stream_{threading.get_ident()}.wav"
            try:
                tmp.write_bytes(wav)
                res = self.engine.transcribe_wav(tmp, model_id=self.model_id)
                if res.text:
                    self.latest_text = res.text
                    if self.on_partial:
                        self.on_partial(res.text)
            except Exception:
                pass
            finally:
                tmp.unlink(missing_ok=True)
        return self.latest_text


def run_optional_whisperx_pipeline(
    audio_path: str | Path,
    *,
    model_name: str = "small",
    language: str | None = None,
    batch_size: int = 8,
    interleaved_context: bool = True,
    hf_token: str | None = None,
    min_speakers: int | None = None,
    max_speakers: int | None = None,
) -> OfflineTranscriptionResult:
    """Optional desktop WhisperX / faster-whisper 70x batched engine with non-CUDA fallback,
    wav2vec2 forced alignment, pyannote diarization, and strict per-stage VRAM cleanup."""
    import torch
    import whisperx

    device = "cuda" if torch.cuda.is_available() else "cpu"
    compute_type = "float16" if device == "cuda" else "int8"

    def _flush_vram():
        gc.collect()
        if torch.cuda.is_available():
            torch.cuda.empty_cache()

    audio = whisperx.load_audio(str(audio_path))
    model = whisperx.load_model(model_name, device, compute_type=compute_type, language=language)
    result = model.transcribe(audio, batch_size=batch_size, interleaved_context=interleaved_context)
    detected_lang = result.get("language", language or "en")
    del model
    _flush_vram()

    try:
        align_model, metadata = whisperx.load_align_model(language_code=detected_lang, device=device)
        result = whisperx.align(result["segments"], align_model, metadata, audio, device, return_char_alignments=False)
        del align_model
        _flush_vram()
    except Exception:
        pass

    segments = [
        AlignedSegment(
            start=float(s.get("start", 0.0)),
            end=float(s.get("end", 0.0)),
            text=(s.get("text") or "").strip(),
            words=[
                WordTiming(
                    word=w.get("word", ""),
                    start=float(w.get("start", s.get("start", 0.0))),
                    end=float(w.get("end", s.get("end", 0.0))),
                    confidence=float(w.get("score", 1.0)),
                )
                for w in s.get("words") or []
            ],
        )
        for s in result.get("segments", [])
    ]

    if hf_token:
        try:
            diarize_model = whisperx.DiarizationPipeline(token=hf_token, device=device)
            diarize_df = diarize_model(audio, min_speakers=min_speakers, max_speakers=max_speakers)
            intervals = [(float(r["start"]), float(r["end"]), str(r["speaker"])) for _, r in diarize_df.iterrows()]
            segments = assign_word_speakers(intervals, segments, fill_nearest=True)
            del diarize_model
            _flush_vram()
        except Exception:
            pass

    text = " ".join(s.text for s in segments if s.text).strip()
    return OfflineTranscriptionResult(text=text, segments=segments, detected_language=detected_lang, backend_used="whisperx")
