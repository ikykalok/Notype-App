"""In-app Official GGML Whisper & Silero VAD Model Catalog, Downloader (HTTP Range resume),
magic-header integrity verifier, local import, and storage manager."""

from dataclasses import dataclass
from pathlib import Path
import shutil
import threading
import time
import urllib.request

from settings import DIRECTORY

MODELS_DIR = DIRECTORY / "models"


@dataclass(frozen=True)
class OfflineModelSpec:
    id: str
    filename: str
    title: str
    tier: str          # "Mobile", "Balanced", "Pro", "VAD"
    size_mb: int
    ram_mb: int
    multilingual: bool
    supports_translation: bool
    supports_tinydiarize: bool
    download_url: str
    notes: str = ""


OFFLINE_MODEL_CATALOG: tuple[OfflineModelSpec, ...] = (
    # Mobile / Ultra-Fast Tier
    OfflineModelSpec(
        "tiny.en-q5_1", "ggml-tiny.en-q5_1.bin", "Tiny English (Q5_1)", "Mobile", 31, 125,
        False, False, False, "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin?download=true",
        "Fastest offline dictation for English."
    ),
    OfflineModelSpec(
        "tiny-q5_1", "ggml-tiny-q5_1.bin", "Tiny Multilingual (Q5_1)", "Mobile", 32, 125,
        True, True, False, "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin?download=true",
        "Ultra-light 99-language offline model."
    ),
    OfflineModelSpec("tiny.en", "ggml-tiny.en.bin", "Tiny English", "Mobile", 75, 273, False, False, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin?download=true"),
    OfflineModelSpec("tiny", "ggml-tiny.bin", "Tiny Multilingual", "Mobile", 75, 273, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin?download=true"),
    OfflineModelSpec(
        "base.en-q5_1", "ggml-base.en-q5_1.bin", "Base English (Q5_1)", "Mobile", 57, 190,
        False, False, False, "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin?download=true",
        "Recommended daily-driver quantized English model."
    ),
    OfflineModelSpec("base-q5_1", "ggml-base-q5_1.bin", "Base Multilingual (Q5_1)", "Mobile", 57, 190, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin?download=true"),
    OfflineModelSpec("base.en", "ggml-base.en.bin", "Base English", "Mobile", 142, 388, False, False, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en.bin?download=true"),
    OfflineModelSpec("base", "ggml-base.bin", "Base Multilingual", "Mobile", 142, 388, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin?download=true"),
    # Balanced Tier
    OfflineModelSpec("small.en-q5_1", "ggml-small.en-q5_1.bin", "Small English (Q5_1)", "Balanced", 190, 480, False, False, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q5_1.bin?download=true"),
    OfflineModelSpec("small-q5_1", "ggml-small-q5_1.bin", "Small Multilingual (Q5_1)", "Balanced", 190, 480, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin?download=true"),
    OfflineModelSpec(
        "small.en-tdrz", "ggml-small.en-tdrz.bin", "Small English TinyDiarize", "Balanced", 235, 650,
        False, False, True, "https://huggingface.co/akashmjn/tinydiarize-whisper.cpp/resolve/main/ggml-small.en-tdrz.bin?download=true",
        "Enables 100% offline speaker turn segmentation."
    ),
    OfflineModelSpec("small", "ggml-small.bin", "Small Multilingual", "Balanced", 466, 852, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin?download=true"),
    # Pro Desktop Tier
    OfflineModelSpec("medium-q5_0", "ggml-medium-q5_0.bin", "Medium Multilingual (Q5_0)", "Pro", 539, 1200, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin?download=true"),
    OfflineModelSpec("medium", "ggml-medium.bin", "Medium Multilingual", "Pro", 1500, 2100, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium.bin?download=true"),
    OfflineModelSpec(
        "large-v3-turbo-q5_0", "ggml-large-v3-turbo-q5_0.bin", "Large v3 Turbo (Q5_0)", "Pro", 574, 1300,
        True, False, False, "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin?download=true",
        "Ultra-fast large accuracy; routes translation through LLM."
    ),
    OfflineModelSpec(
        "large-v3-turbo", "ggml-large-v3-turbo.bin", "Large v3 Turbo", "Pro", 1600, 2200,
        True, False, False, "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo.bin?download=true"
    ),
    OfflineModelSpec("large-v3-q5_0", "ggml-large-v3-q5_0.bin", "Large v3 (Q5_0)", "Pro", 1080, 1900, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-q5_0.bin?download=true"),
    OfflineModelSpec("large-v3", "ggml-large-v3.bin", "Large v3 Full", "Pro", 2900, 3900, True, True, False,
                     "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3.bin?download=true"),
    # Silero VAD
    OfflineModelSpec(
        "silero-vad-v6", "ggml-silero-v6.2.0.bin", "Silero VAD GGML (v6.2.0)", "VAD", 1, 25,
        True, False, False, "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin?download=true",
        "Sub-megabyte neural speech detector to eliminate silence hallucinations."
    ),
)

VALID_GGML_MAGICS = (b"lmgg", b"ggml", b"GGUF")


def validate_ggml_file(path: str | Path) -> bool:
    p = Path(path)
    if not p.is_file() or p.stat().st_size < 4096:
        return False
    with p.open("rb") as fh:
        header = fh.read(4)
    return header in VALID_GGML_MAGICS


def find_model_spec(model_id: str) -> OfflineModelSpec | None:
    clean = (model_id or "").strip().removesuffix(".bin").removeprefix("ggml-")
    for spec in OFFLINE_MODEL_CATALOG:
        if spec.id == clean or spec.filename == model_id:
            return spec
    return None


class OfflineModelManager:
    def __init__(self, models_dir: Path | None = None):
        self.models_dir = Path(models_dir) if models_dir is not None else MODELS_DIR
        self.models_dir.mkdir(parents=True, exist_ok=True)

    def path_for(self, spec_or_filename: OfflineModelSpec | str) -> Path:
        filename = spec_or_filename.filename if isinstance(spec_or_filename, OfflineModelSpec) else spec_or_filename
        return self.models_dir / filename

    def is_downloaded(self, spec_or_filename: OfflineModelSpec | str) -> bool:
        return validate_ggml_file(self.path_for(spec_or_filename))

    def list_downloaded(self) -> list[Path]:
        if not self.models_dir.exists():
            return []
        return sorted(p for p in self.models_dir.glob("*.bin") if validate_ggml_file(p))

    def delete_model(self, spec_or_filename: OfflineModelSpec | str) -> None:
        target = self.path_for(spec_or_filename)
        partial = target.with_suffix(target.suffix + ".part")
        target.unlink(missing_ok=True)
        partial.unlink(missing_ok=True)

    def import_local_model(self, source_path: str | Path) -> Path:
        src = Path(source_path)
        if not validate_ggml_file(src):
            raise ValueError("Selected file is not a valid GGML/GGUF Whisper model.")
        dest = self.models_dir / src.name
        shutil.copy2(src, dest)
        return dest

    def download_model(
        self,
        spec: OfflineModelSpec,
        *,
        on_progress=None,
        cancel_event: threading.Event | None = None,
    ) -> Path:
        dest = self.path_for(spec)
        if validate_ggml_file(dest):
            return dest
        part = dest.with_suffix(dest.suffix + ".part")
        existing = part.stat().st_size if part.exists() else 0

        req = urllib.request.Request(spec.download_url, headers={"User-Agent": "Notype-Desktop/1.0"})
        if existing > 0:
            req.add_header("Range", f"bytes={existing}-")

        with urllib.request.urlopen(req, timeout=30) as resp:
            status = getattr(resp, "status", 200)
            append = status == 206 and existing > 0
            total_remaining = resp.headers.get("Content-Length")
            total_bytes = (existing if append else 0) + int(total_remaining) if total_remaining else 0
            mode = "ab" if append else "wb"
            downloaded = existing if append else 0
            started = time.monotonic()

            with part.open(mode) as out:
                while True:
                    if cancel_event is not None and cancel_event.is_set():
                        raise RuntimeError("Download cancelled.")
                    chunk = resp.read(256 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
                    downloaded += len(chunk)
                    if on_progress is not None:
                        elapsed = max(0.001, time.monotonic() - started)
                        mb_per_s = ((downloaded - (existing if append else 0)) / (1024 * 1024)) / elapsed
                        on_progress(downloaded, total_bytes, mb_per_s)

        if not validate_ggml_file(part):
            part.unlink(missing_ok=True)
            raise ValueError(f"Downloaded file failed GGML header integrity verification: {spec.filename}")
        part.replace(dest)
        return dest
