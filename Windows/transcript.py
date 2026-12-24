"""Windows port of the Mac client's deterministic transcript safeguards."""

import re
import unicodedata

from subtitle_credits import CREDITS

HALLUCINATIONS = {"thank you", "thank you for watching", "thank you very much", "thank you so much",
                  "thanks for watching", "please subscribe", "like and subscribe", "subtitles by",
                  "subtitles by the amara.org community", "you"}
MARKERS = set("ask answer compose create draft email generate make message prompt reply respond response summarize tell translate write claude chatgpt ai llm".split())
STOP_WORDS = set("a an and are as at be but by can could for from had has have he her him his i if in into is it its just me my of on or our please she so that the their them then there this to um uh was we were what when where who with would you your".split())
PREAMBLE = re.compile(r"^\s*(sure|certainly|absolutely|here(?:'s| is)|i(?:'d| would) be happy to|i can)\b", re.I)


def normalize(text):
    folded = unicodedata.normalize("NFKD", text.casefold())
    stripped = "".join(character for character in folded if not unicodedata.combining(character))
    return " ".join("".join(character if character.isalnum() else " " for character in stripped).split())


NORMALIZED_CREDITS = {normalize(credit) for credit in CREDITS}
NORMALIZED_HALLUCINATIONS = {normalize(phrase) for phrase in HALLUCINATIONS}


def is_subtitle_credit(text):
    value = normalize(text)
    if value in NORMALIZED_CREDITS:
        return True
    prefix, separator, year = value.rpartition(" ")
    return bool(separator and re.fullmatch(r"(?:19|20)\d{2}", year) and prefix in NORMALIZED_CREDITS)


def hallucination(text, payload):
    return (normalize(text) in NORMALIZED_HALLUCINATIONS or is_subtitle_credit(text)) and silent(payload)


def silent(payload):
    """True when the speech model itself doubts that every segment contains speech."""
    segments = payload.get("segments")
    if not isinstance(segments, list) or not segments:
        return False
    for segment in segments:
        probability = segment.get("no_speech_prob") if isinstance(segment, dict) else None
        if isinstance(probability, bool) or not isinstance(probability, (int, float)) or not 0.1 <= probability <= 1.0:
            return False
    return True


def safe_text(text):
    text = text.encode("utf-16-le", errors="replace").decode("utf-16-le")
    return re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]", "", text).strip()


def sanitize_cleanup(text, exact_translation=False, edit=False):
    result = safe_text(text)
    if not edit and len(result) > 1 and result.startswith('"') and result.endswith('"'):
        result = result[1:-1].strip()
    return "" if not exact_translation and result == "EMPTY" else result


# Taking something back legitimately removes most of what was said.
CORRECTED = re.compile(r"\b(?:scratch|delete|strike|forget|never ?mind) (?:all )?(?:that|this|it)\b|\bstart (?:over|again)\b"
                       r"|\bno,? (?:wait|actually|sorry)\b|\bwait,? no\b|\bactually,? no\b|\bmake that\b|\bor rather\b", re.I)
TAKEN_BACK = re.compile(r"\b(?:scratch|delete|strike|forget|never ?mind)(?: all)? (?:that|this|it)\W*$", re.I)


def distrust_empty(raw):
    return not TAKEN_BACK.search(raw) and sum(character.isalnum() for character in raw) >= 60


def passages(text):
    words = text.casefold().split()
    return {" ".join(words[index:index + 12]) for index in range(len(words) - 11)}


def echoes_prompt(output, raw, prompt_parts):
    unspoken = passages(output) - passages(raw)
    return bool(unspoken and any(unspoken & passages(part) for part in prompt_parts if part))


def leads_with_preamble(text):
    # Cleanup drops leading filler and false starts ("Um, sure, I can", "I, I can"),
    # so a preamble the speaker said may sit a few words into the raw transcript.
    words = text.split()
    return any(PREAMBLE.match(" ".join(words[index:])) for index in range(min(4, len(words))))


def significant_tokens(text):
    return {word for word in normalize(text).split() if len(word) > 1 and word not in STOP_WORDS}


def executed_instruction(raw, cleaned, language=""):
    if language.strip():
        return False
    raw_tokens, cleaned_tokens = significant_tokens(raw), significant_tokens(cleaned)
    raw_markers = raw_tokens & MARKERS
    if not raw_tokens or not cleaned_tokens or not raw_markers:
        return False
    overlap = len(raw_tokens & cleaned_tokens) / len(raw_tokens)
    return bool(PREAMBLE.match(cleaned) and not leads_with_preamble(raw) or
                not CORRECTED.search(raw) and not (raw_markers & cleaned_tokens) and overlap < 0.35)
