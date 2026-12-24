"""Local-first Meeting / Long-Session persistence, speaker labels, and AI Meeting Actions."""

from contextlib import contextmanager
from dataclasses import asdict, dataclass, field
import json
from pathlib import Path
import sqlite3
import time
import uuid

from settings import DIRECTORY


@dataclass
class MeetingSegment:
    id: str = field(default_factory=lambda: uuid.uuid4().hex)
    start_ms: int = 0
    end_ms: int = 0
    speaker: str = "Speaker 1"
    text: str = ""


@dataclass
class MeetingSession:
    id: str = field(default_factory=lambda: uuid.uuid4().hex)
    title: str = "Untitled Meeting"
    folder: str = ""
    pinned: bool = False
    created_at: float = field(default_factory=time.time)
    updated_at: float = field(default_factory=time.time)
    segments: list[MeetingSegment] = field(default_factory=list)
    ai_summary: str = ""

    def transcript_text(self) -> str:
        return "\n".join(
            f"[{seg.speaker}] {seg.text}" if seg.speaker else seg.text
            for seg in self.segments
            if seg.text.strip()
        )


MEETING_AI_ACTIONS = {
    "summary": "Write a concise executive summary of this meeting transcript with key themes.",
    "action_items": "Extract all action items with owners and due dates (only from what was spoken) as a bullet list.",
    "decisions": "List the concrete decisions made in this meeting.",
    "follow_up": "Draft a brief, ready-to-send follow-up email summarizing the meeting and next steps.",
}


class MeetingStore:
    """Crash-safe SQLite store for local-first meeting recordings and transcripts."""

    def __init__(self, path: Path | None = None):
        self.path = Path(path) if path is not None else DIRECTORY / "meetings.sqlite3"
        self._init_db()

    @contextmanager
    def _connect(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        conn = sqlite3.connect(self.path)
        try:
            with conn:
                conn.execute("PRAGMA journal_mode=WAL")
                yield conn
        finally:
            conn.close()

    def _init_db(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """CREATE TABLE IF NOT EXISTS meetings (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    folder TEXT NOT NULL DEFAULT '',
                    pinned INTEGER NOT NULL DEFAULT 0,
                    created_at REAL NOT NULL,
                    updated_at REAL NOT NULL,
                    payload TEXT NOT NULL
                )"""
            )

    def save(self, session: MeetingSession) -> None:
        session.updated_at = time.time()
        payload = json.dumps({
            "segments": [asdict(s) for s in session.segments],
            "ai_summary": session.ai_summary,
        }, ensure_ascii=False)
        with self._connect() as conn:
            conn.execute(
                "INSERT OR REPLACE INTO meetings (id, title, folder, pinned, created_at, updated_at, payload) "
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                (session.id, session.title, session.folder, int(session.pinned),
                 session.created_at, session.updated_at, payload),
            )

    def list_all(self) -> list[MeetingSession]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT id, title, folder, pinned, created_at, updated_at, payload "
                "FROM meetings ORDER BY pinned DESC, updated_at DESC"
            ).fetchall()
        sessions: list[MeetingSession] = []
        for mid, title, folder, pinned, created_at, updated_at, payload in rows:
            data = json.loads(payload)
            segs = [MeetingSegment(**s) for s in data.get("segments", [])]
            sessions.append(MeetingSession(
                id=mid, title=title, folder=folder, pinned=bool(pinned),
                created_at=created_at, updated_at=updated_at,
                segments=segs, ai_summary=data.get("ai_summary", ""),
            ))
        return sessions

    def search(self, query: str) -> list[MeetingSession]:
        q = (query or "").strip().lower()
        if not q:
            return self.list_all()
        return [
            s for s in self.list_all()
            if q in s.title.lower() or q in s.folder.lower()
            or q in s.ai_summary.lower() or q in s.transcript_text().lower()
        ]

    def rename_speaker(self, session: MeetingSession, old_name: str, new_name: str) -> MeetingSession:
        clean_new = new_name.strip()
        if not clean_new:
            return session
        for seg in session.segments:
            if seg.speaker == old_name:
                seg.speaker = clean_new
        self.save(session)
        return session

    def delete(self, session_id: str) -> None:
        with self._connect() as conn:
            conn.execute("DELETE FROM meetings WHERE id = ?", (session_id,))
