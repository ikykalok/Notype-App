"""Voice Snippets with Unicode boundary matching and template variable expansion.

Ported from openwhispr-main/src/utils/snippets.ts:
- Case-insensitive Unicode word-boundary matching with Turkish İ/ı folding
- Longest-first trigger precedence ("investor ask" before "ask")
- Template variables: {{date}}, {{date_iso}}, {{date_long}}, {{time}},
  {{datetime}}, {{weekday}}, {{timezone}}, {{clipboard}}
"""

from dataclasses import dataclass
from datetime import datetime
import json
import re
import unicodedata


@dataclass(frozen=True)
class Snippet:
    trigger: str
    replacement: str


VARIABLE_RE = re.compile(r"\{\{([A-Za-z][A-Za-z0-9_]*)\}\}")


def fold_capital_i_dot(value: str) -> str:
    return value.replace("İ", "i")


def parse_snippets(raw_json_or_lines: str) -> list[Snippet]:
    """Parse snippets from JSON array [{"trigger": ..., "replacement": ...}] or `trigger => replacement` lines."""
    text = (raw_json_or_lines or "").strip()
    if not text:
        return []
    if text.startswith("["):
        try:
            items = json.loads(text)
            if isinstance(items, list):
                return [
                    Snippet(str(it["trigger"]).strip(), str(it["replacement"]))
                    for it in items
                    if isinstance(it, dict) and str(it.get("trigger", "")).strip()
                ]
        except ValueError:
            pass
    result: list[Snippet] = []
    for line in text.splitlines():
        if "=>" in line:
            trigger, _, replacement = line.partition("=>")
            t = trigger.strip()
            if t:
                result.append(Snippet(t, replacement.strip()))
    return result


def resolve_variables(
    template: str,
    *,
    now: datetime | None = None,
    clipboard: str | None = None,
) -> str:
    if "{{" not in template:
        return template
    dt = now or datetime.now().astimezone()
    tz_name = dt.tzname() or "Local"
    values = {
        "date": dt.strftime("%Y-%m-%d"),
        "date_iso": dt.strftime("%Y-%m-%d"),
        "date_long": dt.strftime("%B %d, %Y").replace(" 0", " "),
        "time": dt.strftime("%I:%M %p").lstrip("0"),
        "datetime": dt.strftime("%Y-%m-%d %H:%M"),
        "weekday": dt.strftime("%A"),
        "timezone": tz_name,
    }
    if clipboard is not None:
        values["clipboard"] = clipboard

    def replace(match: re.Match[str]) -> str:
        name = match.group(1)
        return values.get(name, match.group(0))

    return VARIABLE_RE.sub(replace, template)


def expand_snippets(
    text: str,
    snippets: list[Snippet],
    *,
    now: datetime | None = None,
    clipboard: str | None = None,
) -> str:
    if not text or not snippets:
        return text

    replacements: dict[str, str] = {}
    for snip in snippets:
        folded = fold_capital_i_dot(unicodedata.normalize("NFC", snip.trigger.strip()))
        key = folded.lower()
        if not key:
            continue
        replacements[key] = snip.replacement
        dotless = folded.replace("I", "ı").lower()
        replacements.setdefault(dotless, snip.replacement)

    if not replacements:
        return text

    # Longest-first so multi-word triggers win over shorter prefixes
    patterns = []
    for key in sorted(replacements, key=len, reverse=True):
        esc = re.escape(key).replace("i", "[iİ]").replace("ı", "[ıI]")
        patterns.append(esc)

    # Boundary: start of string or non-alphanumeric; end of string or non-alphanumeric
    regex = re.compile(rf"(?<!\w)(?:{'|'.join(patterns)})(?!\w)", re.IGNORECASE | re.UNICODE)
    stamp = now or datetime.now().astimezone()

    def sub_fn(match: re.Match[str]) -> str:
        matched = fold_capital_i_dot(match.group(0))
        rep = replacements.get(matched.lower())
        if rep is None:
            rep = replacements.get(matched.replace("I", "ı").lower())
        if rep is None:
            return match.group(0)
        return resolve_variables(rep, now=stamp, clipboard=clipboard)

    normalized = unicodedata.normalize("NFC", text)
    return regex.sub(sub_fn, normalized)
