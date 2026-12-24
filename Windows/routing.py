"""Voice macros, explicit submit commands and routing to running Windows apps."""

from dataclasses import dataclass
import re

FILLER = r"(?:(?:ok(?:ay)?|hey|so|alright|now)[,.]?\s+)?(?:please\s+)?(?:can you\s+)?"
VERB = r"(?:type|write|paste|put|send|enter|search(?:\s+for)?|google)"
PRONOUN = r"(?:\s+(?:this|that|it|the following))?(?:\s+(?:thing|text|message|one))?"
PREPOSITION = r"(?:in|into|on|to|inside)"
TARGET = r"([\w][\w .+&'-]{0,40}?)"
LEADING = re.compile(r"^" + FILLER + VERB + PRONOUN + r"\s+" + PREPOSITION +
                     r"\s+(?:the\s+)?" + TARGET + r"\s*[,:;.\-–—]+\s*(.+)$", re.I)
LEADING_UNSEPARATED = re.compile(r"^" + FILLER + VERB + PRONOUN + r"\s+" + PREPOSITION +
                                 r"\s+(?:the\s+)?(.+)$", re.I)
WRAPPED = re.compile(r"^" + FILLER + VERB + r"\s+(.+?)\s+" + PREPOSITION +
                     r"\s+(?:the\s+)?" + TARGET + r"[\s.!?]*$", re.I)
# The trailing command must start its own clause, after punctuation or "then".
# Otherwise "I'll send it to Slack" or "Please don't paste this in Slack" would
# send "I'll" or "Please don't" to Slack.
TRAILING = re.compile(r"^(.+?)(?:\s*[,.;:]+\s*|(?<=[!?])\s+|\s+(?=(?:and\s+)?then\s))(?:and\s+)?(?:then\s+)?" +
                      VERB + PRONOUN +
                      r"\s+" + PREPOSITION + r"\s+(?:the\s+)?" + TARGET + r"[\s.!?]*$", re.I)

TERMINALS = ("windowsterminal", "cmd", "powershell", "pwsh", "conhost", "wt", "wezterm-gui", "alacritty", "warp")
BROWSERS = ("chrome", "msedge", "firefox", "brave", "opera")
CHATS = ("discord", "slack", "whatsapp", "whatsapp.root", "telegram", "signal", "messenger", "ms-teams", "teams")
MAILS = ("outlook", "olk", "thunderbird", "hxoutlook")
EDITORS = ("code", "cursor", "windsurf", "devenv", "sublime_text", "pycharm64", "idea64", "webstorm64", "rider64", "zed")
CHAT_TITLES = re.compile(r"\b(whatsapp|discord|slack|telegram|messenger|microsoft teams)\b", re.I)
MAIL_TITLES = re.compile(r"\b(gmail|outlook|proton mail|yahoo mail)\b", re.I)
ALIASES = {
    "terminal": TERMINALS, "command line": TERMINALS, "shell": TERMINALS,
    "command prompt": ("cmd", "conhost"), "powershell": ("powershell", "pwsh"),
    "browser": BROWSERS, "edge": ("msedge",), "vs code": ("code",),
    "visual studio code": ("code",), "vscode": ("code",),
    "word": ("winword",), "notepad": ("notepad",), "outlook": ("outlook", "olk"),
    "whatsapp": ("whatsapp",), "slack": ("slack",), "cursor": ("cursor",),
    "teams": ("ms-teams", "teams"), "microsoft teams": ("ms-teams", "teams"),
    "powerpoint": ("powerpnt",), "visual studio": ("devenv",),
}


def place(process, title):
    """The kind of writing an app is for: chat, email, code, or nothing in particular."""
    process = process.lower()
    if process in BROWSERS:
        return "chat" if CHAT_TITLES.search(title) else "email" if MAIL_TITLES.search(title) else ""
    return "chat" if process in CHATS else "email" if process in MAILS else "code" if process in EDITORS else ""


@dataclass(frozen=True)
class RunningApp:
    name: str
    handle: int


@dataclass(frozen=True)
class Route:
    text: str
    app: RunningApp | None = None
    google: bool = False

    @property
    def terminal(self):
        return self.app is not None and self.app.name.lower() in TERMINALS


def normalize(text):
    return re.sub(r"[^\w]+", " ", text.casefold()).strip()


def parse_macros(text):
    macros = {}
    for line in text.splitlines():
        if not line.strip():
            continue
        command, separator, payload = line.partition("=>")
        normalized = normalize(command)
        if not separator or not normalized or not payload.strip():
            raise ValueError("Each voice macro needs a command and replacement separated by =>.")
        if normalized in macros:
            raise ValueError("Voice macro commands must be unique.")
        macros[normalized] = payload.strip().replace("\\n", "\n")
    return macros


def macro_text(transcript, macros):
    return parse_macros(macros).get(normalize(transcript))


def split_submit(text, enabled):
    if not enabled:
        return text, False
    match = re.search(r"(?:^|[\s,.;:])(?:and\s+)?press\s+enter[.!?\s]*$", text, re.I)
    return (text[:match.start()].rstrip(" ,.;:"), True) if match else (text, False)


def candidates(text):
    text = text.strip()
    match = LEADING.match(text)
    if match:
        yield match.group(1), match.group(2)
    match = LEADING_UNSEPARATED.match(text)
    if match:
        words = match.group(1).split()
        for length in range(min(3, len(words) - 1), 0, -1):
            yield " ".join(words[:length]), " ".join(words[length:])
    match = WRAPPED.match(text)
    if match:
        yield match.group(2), match.group(1)
    match = TRAILING.match(text)
    if match:
        yield match.group(2), match.group(1)


def route_transcript(text, apps):
    for spoken, payload in candidates(text):
        payload = payload.strip(" \t\r\n\"“”'‘’ ,;:")
        if not payload:
            continue
        key = normalize(spoken)
        for suffix in (" app", " application", " window", " tab"):
            if key.endswith(suffix):
                key = key[:-len(suffix)]
        if key in ("google", "google search", "google com"):
            return Route(payload, google=True)
        names = [normalize(name).replace(" ", "") for name in ALIASES.get(key, (key,))]
        processes = [(app, re.sub(r"(?<=[a-z])(?:64|32)$", r" \g<0>", normalize(app.name).replace("_", " ")))
                     for app in apps]
        for name in names:
            for app, process in processes:
                if process.replace(" ", "") == name:
                    return Route(payload, app)
        # Whole leading words only: "sublime" matches sublime_text, "pycharm" matches pycharm64,
        # but "zoo" does not match Zoom.
        if len(key) >= 3:
            for app, process in processes:
                if process.startswith(key + " "):
                    return Route(payload, app)
    return None
