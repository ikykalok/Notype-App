"""Canonical 99+ Whisper languages, English/Basic text normalizers, turbo translation
safeguard, and decoding anti-hallucination quality checks ported from openai/whisper."""

import gzip
import re
import unicodedata

# Canonical 99-language registry from openai/whisper/tokenizer.py
WHISPER_LANGUAGES: dict[str, str] = {
    "en": "english", "zh": "chinese", "de": "german", "es": "spanish", "ru": "russian",
    "ko": "korean", "fr": "french", "ja": "japanese", "pt": "portuguese", "tr": "turkish",
    "pl": "polish", "ca": "catalan", "nl": "dutch", "ar": "arabic", "sv": "swedish",
    "it": "italian", "id": "indonesian", "hi": "hindi", "fi": "finnish", "vi": "vietnamese",
    "he": "hebrew", "uk": "ukrainian", "el": "greek", "ms": "malay", "cs": "czech",
    "ro": "romanian", "da": "danish", "hu": "hungarian", "ta": "tamil", "no": "norwegian",
    "th": "thai", "ur": "urdu", "hr": "croatian", "bg": "bulgarian", "lt": "lithuanian",
    "la": "latin", "mi": "maori", "ml": "malayalam", "cy": "welsh", "sk": "slovak",
    "te": "telugu", "fa": "persian", "lv": "latvian", "bn": "bengali", "sr": "serbian",
    "az": "azerbaijani", "sl": "slovenian", "kn": "kannada", "et": "estonian", "mk": "macedonian",
    "br": "breton", "eu": "basque", "is": "icelandic", "hy": "armenian", "ne": "nepali",
    "mn": "mongolian", "bs": "bosnian", "kk": "kazakh", "sq": "albanian", "sw": "swahili",
    "gl": "galician", "mr": "marathi", "pa": "punjabi", "si": "sinhala", "km": "khmer",
    "sn": "shona", "yo": "yoruba", "so": "somali", "af": "afrikaans", "oc": "occitan",
    "ka": "georgian", "be": "belarusian", "tg": "tajik", "sd": "sindhi", "gu": "gujarati",
    "am": "amharic", "yi": "yiddish", "lo": "lao", "uz": "uzbek", "fo": "faroese",
    "ht": "haitian creole", "ps": "pashto", "tk": "turkmen", "nn": "nynorsk", "mt": "maltese",
    "sa": "sanskrit", "lb": "luxembourgish", "my": "myanmar", "bo": "tibetan", "tl": "tagalog",
    "mg": "malagasy", "as": "assamese", "tt": "tatar", "haw": "hawaiian", "ln": "lingala",
    "ha": "hausa", "ba": "bashkir", "jw": "javanese", "su": "sundanese", "yue": "cantonese",
}

ADDITIONAL_DIACRITICS = {
    "œ": "oe", "Œ": "OE", "ø": "o", "Ø": "O", "æ": "ae", "Æ": "AE",
    "ß": "ss", "ẞ": "SS", "đ": "d", "Đ": "D", "ð": "d", "Ð": "D",
    "þ": "th", "Þ": "th", "ł": "l", "Ł": "L",
}


def remove_symbols_and_diacritics(s: str, keep: str = "") -> str:
    out = []
    for c in unicodedata.normalize("NFKD", s):
        if c in keep:
            out.append(c)
        elif c in ADDITIONAL_DIACRITICS:
            out.append(ADDITIONAL_DIACRITICS[c])
        elif unicodedata.category(c) == "Mn":
            continue
        elif unicodedata.category(c)[0] in "MSP":
            out.append(" ")
        else:
            out.append(c)
    return "".join(out)


def remove_symbols(s: str) -> str:
    return "".join(
        " " if unicodedata.category(c)[0] in "MSP" else c
        for c in unicodedata.normalize("NFKC", s)
    )


class BasicTextNormalizer:
    def __init__(self, remove_diacritics: bool = False):
        self._clean = remove_symbols_and_diacritics if remove_diacritics else remove_symbols

    def __call__(self, s: str) -> str:
        s = s.lower()
        s = re.sub(r"[<\[][^>\]]*[>\]]", "", s)
        s = re.sub(r"\(([^)]+?)\)", "", s)
        s = self._clean(s).lower()
        return re.sub(r"\s+", " ", s).strip()


class EnglishNumberNormalizer:
    """Ported from openai/whisper/normalizers/english.py including the standalone '1' fix."""

    ZEROS = {"o", "oh", "zero"}
    ONES = {
        name: i
        for i, name in enumerate(
            [
                "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
                "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
                "sixteen", "seventeen", "eighteen", "nineteen",
            ],
            start=1,
        )
    }
    TENS = {
        "twenty": 20, "thirty": 30, "forty": 40, "fifty": 50,
        "sixty": 60, "seventy": 70, "eighty": 80, "ninety": 90,
    }
    MULTIPLIERS = {
        "hundred": 100,
        "thousand": 1_000,
        "million": 1_000_000,
        "billion": 1_000_000_000,
        "trillion": 1_000_000_000_000,
    }

    def __init__(self):
        self._word_values = {**self.ONES, **self.TENS}

    def _words_to_numbers(self, tokens: list[str]) -> list[str]:
        out: list[str] = []
        current: int | None = None
        for tok in tokens:
            if tok in self.ZEROS and current is None:
                out.append("0")
            elif tok in self._word_values:
                current = (current or 0) + self._word_values[tok]
            elif tok in self.MULTIPLIERS and current is not None:
                current *= self.MULTIPLIERS[tok]
            else:
                if current is not None:
                    out.append(str(current))
                    current = None
                out.append(tok)
        if current is not None:
            out.append(str(current))
        return out

    def __call__(self, s: str) -> str:
        s = " ".join(self._words_to_numbers(s.split()))
        # Standalone "1" -> "one" (not "$1", "1%", "1.5", "3.1") matching upstream commit fix
        s = re.sub(r"(?<!\S)1(s?)(?!\S)", r"one\1", s)
        return s


class EnglishTextNormalizer:
    IGNORE_PATTERNS = re.compile(r"\b(hmm|mm|mhm|mmm|uh|um)\b")
    REPLACERS = (
        (re.compile(r"\bwon't\b"), "will not"),
        (re.compile(r"\bcan't\b"), "can not"),
        (re.compile(r"\blet's\b"), "let us"),
        (re.compile(r"\bain't\b"), "aint"),
        (re.compile(r"\by'all\b"), "you all"),
        (re.compile(r"\bwanna\b"), "want to"),
        (re.compile(r"\bgotta\b"), "got to"),
        (re.compile(r"\bgonna\b"), "going to"),
        (re.compile(r"\bmr\b"), "mister "),
        (re.compile(r"\bmrs\b"), "missus "),
        (re.compile(r"\bdr\b"), "doctor "),
        (re.compile(r"n't\b"), " not"),
        (re.compile(r"'re\b"), " are"),
        (re.compile(r"'s\b"), " is"),
        (re.compile(r"'d\b"), " would"),
        (re.compile(r"'ll\b"), " will"),
        (re.compile(r"'ve\b"), " have"),
        (re.compile(r"'m\b"), " am"),
    )

    def __init__(self):
        self._numbers = EnglishNumberNormalizer()

    def __call__(self, s: str) -> str:
        s = s.lower()
        s = re.sub(r"[<\[][^>\]]*[>\]]", "", s)
        s = re.sub(r"\(([^)]+?)\)", "", s)
        s = self.IGNORE_PATTERNS.sub("", s)
        s = re.sub(r"\s+'", "'", s)
        for pattern, rep in self.REPLACERS:
            s = pattern.sub(rep, s)
        s = re.sub(r"(\d),(\d)", r"\1\2", s)
        s = re.sub(r"\.([^0-9]|$)", r" \1", s)
        s = remove_symbols_and_diacritics(s, keep=".%$¢€£")
        s = self._numbers(s)
        s = re.sub(r"[.$¢€£]([^0-9])", r" \1", s)
        s = re.sub(r"([^0-9])%", r"\1 ", s)
        return re.sub(r"\s+", " ", s).strip()


DEFAULT_TEMPERATURE_FALLBACK = (0.0, 0.2, 0.4, 0.6, 0.8, 1.0)
COMPRESSION_RATIO_THRESHOLD = 2.4
LOGPROB_THRESHOLD = -1.0
NO_SPEECH_THRESHOLD = 0.6


def is_turbo_model(model_name: str) -> bool:
    low = (model_name or "").strip().lower()
    return "turbo" in low


def resolve_translation_strategy(stt_model: str, target_language: str, llm_available: bool) -> str:
    """Ported from openai/whisper: turbo models are NOT trained for --task translate.
    Returns one of: 'none', 'stt_translate', 'transcribe_then_llm_translate', 'warn_turbo_requires_llm_or_multilingual'.
    """
    if not (target_language or "").strip():
        return "none"
    target = target_language.strip().lower()
    if is_turbo_model(stt_model):
        return "transcribe_then_llm_translate" if llm_available else "warn_turbo_requires_llm_or_multilingual"
    if llm_available:
        return "transcribe_then_llm_translate"
    if target in ("en", "english"):
        return "stt_translate"
    return "transcribe_then_llm_translate"


def gzip_compression_ratio(text: str) -> float:
    raw = text.encode("utf-8")
    if not raw:
        return 0.0
    return len(raw) / len(gzip.compress(raw))


def should_suppress_hallucination(
    text: str,
    *,
    compression_ratio: float | None = None,
    avg_logprob: float | None = None,
    no_speech_prob: float | None = None,
    compression_ratio_threshold: float = COMPRESSION_RATIO_THRESHOLD,
    logprob_threshold: float = LOGPROB_THRESHOLD,
    no_speech_threshold: float = NO_SPEECH_THRESHOLD,
) -> tuple[bool, str]:
    clean = (text or "").strip()
    if not clean:
        return True, "empty"
    ratio = compression_ratio if compression_ratio is not None else gzip_compression_ratio(clean)
    if ratio > compression_ratio_threshold and len(clean) >= 24:
        return True, f"compression_ratio={ratio:.2f}"
    if no_speech_prob is not None and no_speech_prob > no_speech_threshold:
        if avg_logprob is None or avg_logprob < logprob_threshold:
            return True, f"no_speech={no_speech_prob:.2f}"
    return False, ""
