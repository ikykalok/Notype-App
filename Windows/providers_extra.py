"""Additional cloud, regional, and custom ASR/LLM provider adapters & 100+ language registry.

Extends Notype's OpenAI-compatible core (Groq, FreeLLMAPI, OpenAI, OpenRouter, Ollama, LM Studio)
with native protocol adapters ported from openwhispr-main and whisper-flow-main:
- Sarvam AI (saaras:v4 / saaras:v3, 30s silence-snapped chunks, codemix/transcribe/verbatim/translate/translit)
- Anthropic Claude (/v1/messages)
- Google Gemini (/v1beta/models/{model}:generateContent)
- Deepgram (/v1/listen)
- ElevenLabs Scribe (/v1/speech-to-text)
- Custom non-OpenAI ASR adapter (configurable endpoint, auth header, audio field, JSON path extraction)
"""

from dataclasses import dataclass
import json
import re
import urllib.error
import urllib.request
import uuid

from vad import silence_chunk_pcm16, wav_from_pcm16


class AdapterError(Exception):
    def __init__(self, message: str, status: int | None = None, retry_after: float = 60.0):
        super().__init__(message)
        self.status = status
        self.retry_after = retry_after


# ---------------------------------------------------------------------------
# Expanded Language Catalog (100+ languages matching openwhispr languageRegistry)
# ---------------------------------------------------------------------------

LANGUAGE_CATALOG: tuple[tuple[str, str], ...] = (
    ("", "Auto-detect"),
    ("af", "Afrikaans"), ("sq", "Albanian"), ("am", "Amharic"), ("ar", "Arabic"),
    ("hy", "Armenian"), ("as", "Assamese"), ("az", "Azerbaijani"), ("eu", "Basque"),
    ("be", "Belarusian"), ("bn", "Bengali"), ("brx", "Bodo"), ("bs", "Bosnian"),
    ("bg", "Bulgarian"), ("my", "Burmese"), ("ca", "Catalan"), ("zh-CN", "Chinese (Simplified)"),
    ("zh-TW", "Chinese (Traditional)"), ("hr", "Croatian"), ("cs", "Czech"), ("da", "Danish"),
    ("doi", "Dogri"), ("nl", "Dutch"), ("en", "English"), ("en-GB", "English (UK)"),
    ("en-US", "English (US)"), ("et", "Estonian"), ("fi", "Finnish"), ("fr", "French"),
    ("gl", "Galician"), ("ka", "Georgian"), ("de", "German"), ("el", "Greek"),
    ("gu", "Gujarati"), ("ht", "Haitian Creole"), ("ha", "Hausa"), ("he", "Hebrew"),
    ("hi", "Hindi"), ("hu", "Hungarian"), ("is", "Icelandic"), ("id", "Indonesian"),
    ("ga", "Irish"), ("it", "Italian"), ("ja", "Japanese"), ("jv", "Javanese"),
    ("kn", "Kannada"), ("ks", "Kashmiri"), ("kk", "Kazakh"), ("km", "Khmer"),
    ("kok", "Konkani"), ("ko", "Korean"), ("ku", "Kurdish"), ("ky", "Kyrgyz"),
    ("lo", "Lao"), ("la", "Latin"), ("lv", "Latvian"), ("lt", "Lithuanian"),
    ("lb", "Luxembourgish"), ("mk", "Macedonian"), ("mai", "Maithili"), ("mg", "Malagasy"),
    ("ms", "Malay"), ("ml", "Malayalam"), ("mt", "Maltese"), ("mni", "Manipuri"),
    ("mi", "Maori"), ("mr", "Marathi"), ("mn", "Mongolian"), ("ne", "Nepali"),
    ("no", "Norwegian"), ("oc", "Occitan"), ("od", "Odia"), ("ps", "Pashto"),
    ("fa", "Persian"), ("pl", "Polish"), ("pt", "Portuguese"), ("pa", "Punjabi"),
    ("ro", "Romanian"), ("ru", "Russian"), ("sa", "Sanskrit"), ("sat", "Santali"),
    ("sr", "Serbian"), ("sd", "Sindhi"), ("si", "Sinhala"), ("sk", "Slovak"),
    ("sl", "Slovenian"), ("so", "Somali"), ("es", "Spanish"), ("su", "Sundanese"),
    ("sw", "Swahili"), ("sv", "Swedish"), ("tl", "Tagalog"), ("tg", "Tajik"),
    ("ta", "Tamil"), ("tt", "Tatar"), ("te", "Telugu"), ("th", "Thai"),
    ("bo", "Tibetan"), ("tr", "Turkish"), ("tk", "Turkmen"), ("uk", "Ukrainian"),
    ("ur", "Urdu"), ("uz", "Uzbek"), ("vi", "Vietnamese"), ("cy", "Welsh"),
    ("yi", "Yiddish"), ("yo", "Yoruba"),
)


SARVAM_REST_LANGUAGES = frozenset(
    "as bn brx doi en gu hi kn kok ks mai ml mni mr ne od pa sa sat sd ta te ur".split()
)
SARVAM_MODES = ("codemix", "transcribe", "verbatim", "translate", "translit")


def sarvam_language_code(language: str) -> str | None:
    base = (language or "").strip().lower().split("-")[0]
    if base == "or":
        base = "od"
    return f"{base}-IN" if base in SARVAM_REST_LANGUAGES else None


def resolve_sarvam_mode(mode: str) -> str:
    return mode if mode in SARVAM_MODES else "codemix"


def sarvam_keyterms(vocabulary: str) -> list[str]:
    terms: list[str] = []
    seen: set[str] = set()
    for line in (vocabulary or "").splitlines():
        _, _, term = line.partition("=>")
        clean = (term if "=>" in line else line).strip()
        if clean and len(clean) <= 64 and clean.lower() not in seen:
            seen.add(clean.lower())
            terms.append(clean)
            if len(terms) == 50:
                break
    return terms


# ---------------------------------------------------------------------------
# Modular Local Model Registry Catalog (lightweight metadata, no bundled weights)
# ---------------------------------------------------------------------------

LOCAL_MODEL_CATALOG = (
    {"id": "tiny.en.pt", "engine": "whisperflow", "label": "WhisperFlow Tiny English (72 MB)"},
    {"id": "base.en.pt", "engine": "whisperflow", "label": "WhisperFlow Base English (138 MB)"},
    {"id": "ggml-base.en-q5_1.bin", "engine": "whisper.cpp", "label": "whisper.cpp Base English Q5 (56 MB)"},
    {"id": "ggml-small.en-q5_1.bin", "engine": "whisper.cpp", "label": "whisper.cpp Small English Q5 (181 MB)"},
    {"id": "parakeet-tdt-0.6b-v3", "engine": "sherpa-onnx", "label": "NVIDIA Parakeet TDT 0.6B v3"},
    {"id": "llama3.2", "engine": "ollama", "label": "Ollama Llama 3.2 (Local LLM)"},
)


# ---------------------------------------------------------------------------
# Provider Transports (Stdlib urllib, zero external dependencies)
# ---------------------------------------------------------------------------

def _post_raw(url: str, body: bytes, headers: dict[str, str], timeout: float = 30.0) -> tuple[int, dict, bytes]:
    req = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, dict(resp.headers), resp.read(4 * 1024 * 1024)
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers or {}), err.read(16384)
    except (OSError, urllib.error.URLError) as exc:
        raise AdapterError(f"Network error contacting provider: {exc}") from None


def transcribe_sarvam(
    pcm16_16k: bytes,
    api_key: str,
    model: str = "saaras:v4",
    language: str = "",
    sarvam_mode: str = "codemix",
    vocabulary: str = "",
    base_url: str = "https://api.sarvam.ai",
    timeout: float = 30.0,
) -> str:
    """Transcribe 16 kHz mono PCM16 using Sarvam AI /speech-to-text with 30s silence-snapped chunks."""
    if not api_key.strip():
        raise AdapterError("Sarvam AI requires an API subscription key.", 401)
    if model not in ("saaras:v4", "saaras:v3"):
        raise AdapterError(f"Unsupported Sarvam model: {model}", 400)

    chunks = silence_chunk_pcm16(pcm16_16k, max_seconds=30.0)
    if not chunks:
        return ""

    endpoint = base_url.rstrip("/") + "/speech-to-text"
    lang_code = sarvam_language_code(language)
    mode = resolve_sarvam_mode(sarvam_mode)
    terms = sarvam_keyterms(vocabulary) if model == "saaras:v4" else []

    transcripts: list[str] = []
    for _start, _end, chunk_pcm in chunks:
        wav_bytes = wav_from_pcm16(chunk_pcm, 16000, 1)
        boundary = uuid.uuid4().hex
        fields: list[tuple[str, str]] = [("model", model), ("mode", mode)]
        if lang_code:
            fields.append(("language_code", lang_code))
        if terms:
            fields.append(("keyterms", json.dumps(terms, ensure_ascii=False)))

        parts = [
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n".encode("utf-8")
            for k, v in fields
        ]
        parts.append(
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n"
            f"Content-Type: audio/wav\r\n\r\n".encode("utf-8")
            + wav_bytes
            + f"\r\n--{boundary}--\r\n".encode("utf-8")
        )
        status, _hdrs, raw = _post_raw(
            endpoint,
            b"".join(parts),
            {
                "Content-Type": f"multipart/form-data; boundary={boundary}",
                "api-subscription-key": api_key.strip(),
                "Accept": "application/json",
            },
            timeout=timeout,
        )
        if not (200 <= status < 300):
            raise AdapterError(f"Sarvam AI returned HTTP {status}.", status)
        try:
            payload = json.loads(raw.decode("utf-8"))
        except ValueError:
            raise AdapterError("Sarvam AI returned invalid JSON.") from None
        text = str(payload.get("transcript", "")).strip()
        if text:
            transcripts.append(text)
    return " ".join(transcripts).strip()


def transcribe_elevenlabs(
    audio_wav: bytes,
    api_key: str,
    model: str = "scribe_v3",
    language: str = "",
    base_url: str = "https://api.elevenlabs.io/v1",
    timeout: float = 30.0,
) -> str:
    if not api_key.strip():
        raise AdapterError("ElevenLabs requires an API key.", 401)
    boundary = uuid.uuid4().hex
    fields = [("model_id", model or "scribe_v3"), ("tag_audio_events", "false")]
    if language.strip():
        fields.append(("language_code", language.strip().split("-")[0].lower()))
    parts = [
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n".encode("utf-8")
        for k, v in fields
    ]
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n"
        f"Content-Type: audio/wav\r\n\r\n".encode("utf-8")
        + audio_wav
        + f"\r\n--{boundary}--\r\n".encode("utf-8")
    )
    status, _hdrs, raw = _post_raw(
        base_url.rstrip("/") + "/speech-to-text",
        b"".join(parts),
        {
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "xi-api-key": api_key.strip(),
            "Accept": "application/json",
        },
        timeout=timeout,
    )
    if status == 400 and b"audio_too_short" in raw:
        return ""
    if not (200 <= status < 300):
        raise AdapterError(f"ElevenLabs returned HTTP {status}.", status)
    data = json.loads(raw.decode("utf-8"))
    text = str(data.get("text", "")).strip()
    return "" if text == "[pause]" else text


def transcribe_deepgram(
    audio_wav: bytes,
    api_key: str,
    model: str = "nova-3",
    language: str = "",
    base_url: str = "https://api.deepgram.com/v1",
    timeout: float = 30.0,
) -> str:
    if not api_key.strip():
        raise AdapterError("Deepgram requires an API key.", 401)
    query = f"?model={model or 'nova-3'}&smart_format=true"
    if language.strip():
        query += f"&language={language.strip().split('-')[0].lower()}"
    else:
        query += "&detect_language=true"
    status, _hdrs, raw = _post_raw(
        base_url.rstrip("/") + "/listen" + query,
        audio_wav,
        {
            "Authorization": f"Token {api_key.strip()}",
            "Content-Type": "audio/wav",
            "Accept": "application/json",
        },
        timeout=timeout,
    )
    if not (200 <= status < 300):
        raise AdapterError(f"Deepgram returned HTTP {status}.", status)
    data = json.loads(raw.decode("utf-8"))
    try:
        return str(data["results"]["channels"][0]["alternatives"][0]["transcript"]).strip()
    except (KeyError, IndexError, TypeError):
        raise AdapterError("Deepgram returned an unexpected response shape.") from None


@dataclass(frozen=True)
class CustomAsrConfig:
    url: str
    auth_header: str = "Authorization"
    auth_prefix: str = "Bearer "
    audio_field: str = "file"
    response_path: str = "text"
    extra_fields: dict[str, str] | None = None


def extract_json_dot_path(payload, dot_path: str) -> str:
    cur = payload
    for segment in (dot_path or "text").split("."):
        if isinstance(cur, dict) and segment in cur:
            cur = cur[segment]
        elif isinstance(cur, list) and segment.isdigit() and int(segment) < len(cur):
            cur = cur[int(segment)]
        else:
            return ""
    return str(cur).strip() if cur is not None else ""


def transcribe_custom_asr(
    audio_wav: bytes,
    config: CustomAsrConfig,
    api_key: str = "",
    timeout: float = 30.0,
) -> str:
    boundary = uuid.uuid4().hex
    parts = [
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"{k}\"\r\n\r\n{v}\r\n".encode("utf-8")
        for k, v in (config.extra_fields or {}).items()
    ]
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"{config.audio_field}\"; filename=\"audio.wav\"\r\n"
        f"Content-Type: audio/wav\r\n\r\n".encode("utf-8")
        + audio_wav
        + f"\r\n--{boundary}--\r\n".encode("utf-8")
    )
    headers = {
        "Content-Type": f"multipart/form-data; boundary={boundary}",
        "Accept": "application/json",
    }
    if api_key.strip() and config.auth_header.strip():
        headers[config.auth_header.strip()] = f"{config.auth_prefix}{api_key.strip()}"
    status, _hdrs, raw = _post_raw(config.url, b"".join(parts), headers, timeout=timeout)
    if not (200 <= status < 300):
        raise AdapterError(f"Custom ASR returned HTTP {status}.", status)
    data = json.loads(raw.decode("utf-8"))
    return extract_json_dot_path(data, config.response_path)


def chat_anthropic(
    system_prompt: str,
    user_message: str,
    api_key: str,
    model: str = "claude-sonnet-4-6",
    base_url: str = "https://api.anthropic.com/v1",
    timeout: float = 30.0,
) -> str:
    if not api_key.strip():
        raise AdapterError("Anthropic requires an API key.", 401)
    body = json.dumps({
        "model": model,
        "max_tokens": 4096,
        "temperature": 0.0,
        "system": system_prompt,
        "messages": [{"role": "user", "content": user_message}],
    }).encode("utf-8")
    status, _hdrs, raw = _post_raw(
        base_url.rstrip("/") + "/messages",
        body,
        {
            "Content-Type": "application/json",
            "x-api-key": api_key.strip(),
            "anthropic-version": "2023-06-01",
        },
        timeout=timeout,
    )
    if not (200 <= status < 300):
        raise AdapterError(f"Anthropic returned HTTP {status}.", status)
    data = json.loads(raw.decode("utf-8"))
    blocks = data.get("content") or []
    texts = [str(b.get("text", "")) for b in blocks if isinstance(b, dict) and b.get("type") == "text"]
    result = "".join(texts).strip()
    if not result:
        raise AdapterError("Anthropic returned empty content.")
    return result


def chat_gemini(
    system_prompt: str,
    user_message: str,
    api_key: str,
    model: str = "gemini-2.5-flash",
    base_url: str = "https://generativelanguage.googleapis.com/v1beta",
    timeout: float = 30.0,
) -> str:
    if not api_key.strip():
        raise AdapterError("Google Gemini requires an API key.", 401)
    clean_model = model.removeprefix("models/").strip()
    body = json.dumps({
        "systemInstruction": {"parts": [{"text": system_prompt}]},
        "contents": [{"role": "user", "parts": [{"text": user_message}]}],
        "generationConfig": {"temperature": 0.0},
    }).encode("utf-8")
    status, _hdrs, raw = _post_raw(
        f"{base_url.rstrip('/')}/models/{clean_model}:generateContent",
        body,
        {
            "Content-Type": "application/json",
            "x-goog-api-key": api_key.strip(),
        },
        timeout=timeout,
    )
    if not (200 <= status < 300):
        raise AdapterError(f"Gemini returned HTTP {status}.", status)
    data = json.loads(raw.decode("utf-8"))
    try:
        parts = data["candidates"][0]["content"]["parts"]
        text = "".join(str(p.get("text", "")) for p in parts if isinstance(p, dict))
    except (KeyError, IndexError, TypeError):
        raise AdapterError("Gemini returned an unexpected response shape.") from None
    text = re.sub(r"^(?:\s*<think>.*?</think>)+", "", text, flags=re.I | re.S).strip()
    if not text:
        raise AdapterError("Gemini returned empty content.")
    return text
