"""Word-level forced alignment fallback, O(log n) IntervalTree speaker assignment
(m-bain/whisperX), tinydiarize [SPEAKER_TURN] parser, and pro subtitle writers (.srt, .vtt, .tsv, .ass)."""

from bisect import bisect_left
from dataclasses import asdict, dataclass, field
import json
import re


@dataclass
class WordTiming:
    word: str
    start: float
    end: float
    confidence: float = 1.0
    speaker: str | None = None

    @property
    def low_confidence(self) -> bool:
        return self.confidence < 0.65


@dataclass
class AlignedSegment:
    start: float
    end: float
    text: str
    speaker: str | None = None
    confidence: float = 1.0
    no_speech_prob: float = 0.0
    words: list[WordTiming] = field(default_factory=list)


class IntervalTree:
    """Sorted-array binary-search overlap index ported from whisperX/diarize.py."""

    def __init__(self, intervals: list[tuple[float, float, str]]):
        ordered = sorted(intervals, key=lambda x: x[0])
        self.starts = [i[0] for i in ordered]
        self.ends = [i[1] for i in ordered]
        self.speakers = [i[2] for i in ordered]

    def query(self, start: float, end: float) -> list[tuple[str, float]]:
        if not self.starts:
            return []
        right = bisect_left(self.starts, end)
        out: list[tuple[str, float]] = []
        for idx in range(right):
            if self.ends[idx] > start:
                inter = min(self.ends[idx], end) - max(self.starts[idx], start)
                if inter > 0:
                    out.append((self.speakers[idx], inter))
        return out

    def find_nearest(self, time_pt: float) -> str | None:
        if not self.starts:
            return None
        best_idx = min(
            range(len(self.starts)),
            key=lambda i: abs(((self.starts[i] + self.ends[i]) * 0.5) - time_pt),
        )
        return self.speakers[best_idx]


def assign_word_speakers(
    diarize_segments: list[tuple[float, float, str]],
    segments: list[AlignedSegment],
    *,
    fill_nearest: bool = True,
) -> list[AlignedSegment]:
    """Ported from whisperX assign_word_speakers: O(log n) overlap + fill_nearest."""
    if not segments or not diarize_segments:
        return segments
    tree = IntervalTree(diarize_segments)

    def pick_speaker(start: float, end: float) -> str | None:
        overlaps = tree.query(start, end)
        if overlaps:
            totals: dict[str, float] = {}
            for spk, dur in overlaps:
                totals[spk] = totals.get(spk, 0.0) + dur
            return max(totals.items(), key=lambda kv: kv[1])[0]
        if fill_nearest:
            return tree.find_nearest((start + end) * 0.5)
        return None

    for seg in segments:
        seg.speaker = pick_speaker(seg.start, seg.end) or seg.speaker
        for w in seg.words:
            w.speaker = pick_speaker(w.start, w.end) or seg.speaker
    return segments


def parse_tinydiarize_turns(segments: list[dict | AlignedSegment]) -> list[AlignedSegment]:
    """Parse whisper.cpp `[SPEAKER_TURN]` markers (-tdrz) into alternating speakers."""
    out: list[AlignedSegment] = []
    speaker_idx = 0
    for seg in segments:
        if isinstance(seg, dict):
            s = AlignedSegment(
                start=float(seg.get("start", 0.0)),
                end=float(seg.get("end", 0.0)),
                text=str(seg.get("text", "")),
                words=list(seg.get("words", [])),
            )
            turn_next = bool(seg.get("speaker_turn_next", False))
        else:
            s = seg
            turn_next = False
        has_marker = "[SPEAKER_TURN]" in s.text
        clean_text = s.text.replace("[SPEAKER_TURN]", "").strip()
        if clean_text:
            s.text = clean_text
            s.speaker = f"Speaker {(speaker_idx % 2) + 1}"
            out.append(s)
        if has_marker or turn_next:
            speaker_idx += 1
    return out


def align_segment_words_monotonic(segment: AlignedSegment) -> list[WordTiming]:
    """Character-weighted monotonic word timing fallback (handles unalignable numerals/currency gracefully)."""
    if segment.words:
        return segment.words
    tokens = segment.text.split()
    if not tokens:
        return []
    total_chars = sum(max(1, len(re.sub(r"\W", "", t))) for t in tokens)
    dur = max(0.05, segment.end - segment.start)
    t = segment.start
    words: list[WordTiming] = []
    for tok in tokens:
        w = max(1, len(re.sub(r"\W", "", tok)))
        dt = dur * (w / total_chars)
        words.append(WordTiming(word=tok, start=t, end=min(segment.end, t + dt),
                                confidence=segment.confidence, speaker=segment.speaker))
        t += dt
    return words


def _fmt_ts(seconds: float, decimal_marker: str = ",", always_hours: bool = True) -> str:
    ms_total = max(0, int(round(seconds * 1000)))
    hours, rem = divmod(ms_total, 3_600_000)
    minutes, rem = divmod(rem, 60_000)
    secs, ms = divmod(rem, 1000)
    if always_hours or hours > 0:
        return f"{hours:02d}:{minutes:02d}:{secs:02d}{decimal_marker}{ms:03d}"
    return f"{minutes:02d}:{secs:02d}{decimal_marker}{ms:03d}"


def _wrap_words(
    words: list[WordTiming],
    max_line_width: int = 42,
    max_line_count: int = 2,
) -> list[list[WordTiming]]:
    """Line/block subtitle splitter respecting max_line_width and max_line_count (openai/whisper utils.py)."""
    blocks: list[list[WordTiming]] = []
    cur: list[WordTiming] = []
    line_len = 0
    lines = 1
    max_chars_per_block = max_line_width * max_line_count
    for w in words:
        wlen = len(w.word) + (1 if line_len > 0 else 0)
        if cur and (line_len + wlen > max_line_width):
            if lines >= max_line_count or sum(len(x.word) + 1 for x in cur) + len(w.word) > max_chars_per_block:
                blocks.append(cur)
                cur = [w]
                line_len = len(w.word)
                lines = 1
            else:
                cur.append(w)
                line_len = len(w.word)
                lines += 1
        else:
            cur.append(w)
            line_len += wlen
    if cur:
        blocks.append(cur)
    return blocks


def export_subtitles(
    segments: list[AlignedSegment],
    fmt: str,
    *,
    max_line_width: int = 42,
    max_line_count: int = 2,
    highlight_words: bool = False,
    include_speakers: bool = False,
) -> str:
    """Unified pro exporter supporting .srt, .vtt, .tsv, .ass, .txt, and .json."""
    kind = fmt.lower().lstrip(".")
    if kind == "tsv":
        lines = ["start\tend\ttext"]
        for s in segments:
            prefix = f"[{s.speaker}] " if include_speakers and s.speaker else ""
            lines.append(f"{round(s.start * 1000)}\t{round(s.end * 1000)}\t{prefix}{s.text.strip()}")
        return "\n".join(lines) + "\n"

    if kind == "json":
        return json.dumps([asdict(s) for s in segments], indent=2, ensure_ascii=False)

    if kind == "txt":
        return "\n\n".join(
            (f"[{s.speaker}] {s.text.strip()}" if include_speakers and s.speaker else s.text.strip())
            for s in segments if s.text.strip()
        )

    cues: list[tuple[float, float, str]] = []
    for seg in segments:
        words = align_segment_words_monotonic(seg)
        prefix = f"[{seg.speaker}] " if include_speakers and seg.speaker else ""
        if not words:
            cues.append((seg.start, seg.end, f"{prefix}{seg.text.strip()}"))
            continue
        blocks = _wrap_words(words, max_line_width=max_line_width, max_line_count=max_line_count)
        for block in blocks:
            if highlight_words:
                for hi, hw in enumerate(block):
                    line_txt = " ".join(f"<u>{w.word}</u>" if idx == hi else w.word for idx, w in enumerate(block))
                    cues.append((hw.start, max(hw.end, hw.start + 0.05), f"{prefix}{line_txt}"))
            else:
                # Split wrapped block cleanly at max_line_width
                lines_out: list[str] = []
                cur_line = ""
                for w in block:
                    cand = f"{cur_line} {w.word}".strip()
                    if cur_line and len(cand) > max_line_width:
                        lines_out.append(cur_line)
                        cur_line = w.word
                    else:
                        cur_line = cand
                if cur_line:
                    lines_out.append(cur_line)
                cues.append((block[0].start, block[-1].end, f"{prefix}" + "\n".join(lines_out)))

    if kind == "vtt":
        body = "\n\n".join(
            f"{_fmt_ts(s, '.', always_hours=False)} --> {_fmt_ts(e, '.', always_hours=False)}\n{t}"
            for s, e, t in cues
        )
        return f"WEBVTT\n\n{body}\n"

    if kind == "ass":
        header = (
            "[Script Info]\nScriptType: v4.00+\n\n"
            "[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n"
            "Style: Default,Arial,20,&H00FFFFFF,&H0000FFFF,&H00000000,&H64000000,1,2,1,2,10,10,10,1\n\n"
            "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
        )
        def ass_t(sec: float) -> str:
            cs = max(0, int(round(sec * 100)))
            h, rem = divmod(cs, 360_000)
            m, rem = divmod(rem, 6_000)
            s, c = divmod(rem, 100)
            return f"{h}:{m:02d}:{s:02d}.{c:02d}"
        events = []
        for s, e, t in cues:
            ass_text = t.replace("<u>", "{\\u1}").replace("</u>", "{\\u0}").replace("\n", "\\N")
            events.append(f"Dialogue: 0,{ass_t(s)},{ass_t(e)},Default,,0,0,0,,{ass_text}")
        return header + "\n".join(events) + "\n"

    # Default: SRT
    return "\n\n".join(
        f"{idx}\n{_fmt_ts(s, ',', always_hours=True)} --> {_fmt_ts(e, ',', always_hours=True)}\n{t}"
        for idx, (s, e, t) in enumerate(cues, start=1)
    ) + "\n"
