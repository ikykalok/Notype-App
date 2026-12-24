"""WhisperFlow Wire Protocol v1 client (HTTP readiness + WebSocket /ws binary PCM streaming).

Implements docs/protocol.md from whisper-flow-main:
- GET /health, GET /ready (checks protocol_version == 1 and models list)
- POST /transcribe_pcm_chunk (batch fallback)
- WebSocket /ws: sends JSON `start` / `flush` / `stop` text frames and 16 kHz mono int16 PCM
  binary frames, receives non-monotonic `{"is_partial": bool, "data": {"text": ...}, "time": ms}`
  messages and promotes finalized segments cleanly.
"""

import base64
from dataclasses import dataclass
import hashlib
import json
import os
import queue
import socket
import ssl
import struct
import threading
import time
from urllib.parse import urlsplit, urlunsplit
import urllib.error
import urllib.request
import uuid

from vad import SAMPLE_RATE, resample_pcm16

PROTOCOL_VERSION = 1


class WhisperFlowError(Exception):
    pass


@dataclass(frozen=True)
class ReadyInfo:
    status: str
    version: str
    protocol_version: int
    models: list[str]
    model_loaded: bool


def http_base_url(raw_url: str) -> str:
    parsed = urlsplit(raw_url.strip().rstrip("/"))
    scheme = {"ws": "http", "wss": "https", "http": "http", "https": "https"}.get(parsed.scheme.lower())
    if not scheme or not parsed.hostname:
        raise ValueError("Enter a valid WhisperFlow URL (e.g. ws://127.0.0.1:8181/ws or http://127.0.0.1:8181).")
    path = parsed.path.rstrip("/")
    if path.endswith("/ws"):
        path = path[:-3]
    return urlunsplit((scheme, parsed.netloc, path, "", ""))


def ws_endpoint_url(raw_url: str) -> str:
    parsed = urlsplit(raw_url.strip().rstrip("/"))
    scheme = {"ws": "ws", "wss": "wss", "http": "ws", "https": "wss"}.get(parsed.scheme.lower())
    if not scheme or not parsed.hostname:
        raise ValueError("Enter a valid WhisperFlow URL.")
    path = parsed.path.rstrip("/")
    if not path.endswith("/ws"):
        path = f"{path}/ws"
    return urlunsplit((scheme, parsed.netloc, path, "", ""))


def probe_health(base_url: str, api_key: str = "", timeout: float = 5.0) -> str:
    url = http_base_url(base_url) + "/health"
    req = urllib.request.Request(url, headers={"x-api-key": api_key} if api_key else {})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read(4096).decode("utf-8", "replace").strip('"')


def probe_ready(base_url: str, api_key: str = "", timeout: float = 5.0) -> ReadyInfo:
    url = http_base_url(base_url) + "/ready"
    req = urllib.request.Request(url, headers={"x-api-key": api_key} if api_key else {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            payload = json.loads(resp.read(65536).decode("utf-8"))
    except (OSError, ValueError, urllib.error.URLError) as exc:
        raise WhisperFlowError(f"Could not reach WhisperFlow /ready: {exc}") from None

    version = payload.get("protocol_version")
    if version != PROTOCOL_VERSION:
        raise WhisperFlowError(f"Unsupported WhisperFlow protocol version: {version}")
    return ReadyInfo(
        status=str(payload.get("status", "ok")),
        version=str(payload.get("version", "")),
        protocol_version=int(version),
        models=[str(m) for m in payload.get("models", [])],
        model_loaded=bool(payload.get("model_loaded", False)),
    )


def transcribe_pcm_chunk(
    base_url: str,
    pcm16_16k: bytes,
    model_name: str,
    prompt: str = "",
    api_key: str = "",
    timeout: float = 30.0,
) -> str:
    """Batch fallback: POST /transcribe_pcm_chunk multipart form."""
    boundary = uuid.uuid4().hex
    parts = [
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"model_name\"\r\n\r\n{model_name}\r\n".encode(),
    ]
    if prompt.strip():
        parts.append(
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"prompt\"\r\n\r\n{prompt.strip()}\r\n".encode()
        )
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"files\"; filename=\"chunk.pcm\"\r\n"
        f"Content-Type: application/octet-stream\r\n\r\n".encode()
        + pcm16_16k
        + f"\r\n--{boundary}--\r\n".encode()
    )
    body = b"".join(parts)
    headers = {"Content-Type": f"multipart/form-data; boundary={boundary}"}
    if api_key:
        headers["x-api-key"] = api_key
    req = urllib.request.Request(
        http_base_url(base_url) + "/transcribe_pcm_chunk",
        data=body,
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        data = json.loads(resp.read(1024 * 1024).decode("utf-8"))
        return str(data.get("text", "")).strip()


# ---------------------------------------------------------------------------
# Minimal dependency-free RFC 6455 WebSocket transport for ws:// and wss://
# ---------------------------------------------------------------------------

class _StdlibWebSocket:
    """Lightweight RFC 6455 client supporting text, binary, ping/pong, and close frames."""

    def __init__(self, url: str, headers: dict[str, str] | None = None, timeout: float = 8.0):
        parsed = urlsplit(url)
        host = parsed.hostname or "127.0.0.1"
        port = parsed.port or (443 if parsed.scheme == "wss" else 80)
        path = parsed.path or "/"
        if parsed.query:
            path += "?" + parsed.query

        raw = socket.create_connection((host, port), timeout=timeout)
        if parsed.scheme == "wss":
            ctx = ssl.create_default_context()
            raw = ctx.wrap_socket(raw, server_hostname=host)
        self.sock = raw
        self.sock.settimeout(timeout)
        self._send_lock = threading.Lock()
        self._buf = bytearray()

        key = base64.b64encode(os.urandom(16)).decode("ascii")
        req_lines = [
            f"GET {path} HTTP/1.1",
            f"Host: {parsed.netloc}",
            "Upgrade: websocket",
            "Connection: Upgrade",
            f"Sec-WebSocket-Key: {key}",
            "Sec-WebSocket-Version: 13",
        ]
        for k, v in (headers or {}).items():
            req_lines.append(f"{k}: {v}")
        req_lines.extend(["", ""])
        self.sock.sendall("\r\n".join(req_lines).encode("utf-8"))

        response_bytes = b""
        while b"\r\n\r\n" not in response_bytes:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise WhisperFlowError("WhisperFlow WebSocket closed during handshake.")
            response_bytes += chunk
            if len(response_bytes) > 32768:
                raise WhisperFlowError("Oversized WebSocket handshake response.")
        head, rest = response_bytes.split(b"\r\n\r\n", 1)
        if rest:
            self._buf.extend(rest)
        status_line = head.decode("utf-8", "replace").split("\r\n", 1)[0]
        if " 101 " not in status_line:
            raise WhisperFlowError(f"WhisperFlow handshake rejected: {status_line}")
        expected_accept = base64.b64encode(
            hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode("ascii")).digest()
        ).decode("ascii")
        if expected_accept not in head.decode("utf-8", "replace"):
            raise WhisperFlowError("Invalid Sec-WebSocket-Accept header.")

    def settimeout(self, timeout: float | None) -> None:
        self.sock.settimeout(timeout)

    def _write_frame(self, opcode: int, payload: bytes) -> None:
        mask = os.urandom(4)
        length = len(payload)
        header = bytearray([0x80 | opcode])
        if length < 126:
            header.append(0x80 | length)
        elif length < 65536:
            header.append(0x80 | 126)
            header.extend(struct.pack("!H", length))
        else:
            header.append(0x80 | 127)
            header.extend(struct.pack("!Q", length))
        header.extend(mask)
        masked = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
        with self._send_lock:
            self.sock.sendall(bytes(header) + masked)

    def send_text(self, text: str) -> None:
        self._write_frame(0x1, text.encode("utf-8"))

    def send_binary(self, data: bytes) -> None:
        self._write_frame(0x2, data)

    def close(self) -> None:
        try:
            self._write_frame(0x8, struct.pack("!H", 1000))
        except OSError:
            pass
        try:
            self.sock.close()
        except OSError:
            pass

    def _read_exact(self, count: int) -> bytes:
        while len(self._buf) < count:
            chunk = self.sock.recv(max(4096, count - len(self._buf)))
            if not chunk:
                raise EOFError("WebSocket connection closed")
            self._buf.extend(chunk)
        out = bytes(self._buf[:count])
        del self._buf[:count]
        return out

    def recv(self) -> tuple[int, bytes]:
        while True:
            b1, b2 = self._read_exact(2)
            opcode = b1 & 0x0F
            masked = bool(b2 & 0x80)
            length = b2 & 0x7F
            if length == 126:
                length = struct.unpack("!H", self._read_exact(2))[0]
            elif length == 127:
                length = struct.unpack("!Q", self._read_exact(8))[0]
            mask = self._read_exact(4) if masked else b""
            payload = self._read_exact(length)
            if masked:
                payload = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
            if opcode == 0x9:  # Ping -> Pong
                self._write_frame(0xA, payload)
                continue
            if opcode == 0xA:  # Pong
                continue
            return opcode, payload


class WhisperFlowStreamState:
    """Non-monotonic segment state machine matching docs/protocol.md.

    Each partial replaces the active pending range; only `is_partial == False`
    commits the segment and starts a fresh pending segment.
    """

    def __init__(self):
        self.committed_segments: list[str] = []
        self.pending_partial: str = ""

    def apply_server_message(self, payload: dict) -> str:
        data = payload.get("data") or {}
        text = str(data.get("text", "")).strip()
        is_partial = bool(payload.get("is_partial", True))
        if is_partial:
            self.pending_partial = text
        else:
            if text:
                self.committed_segments.append(text)
            self.pending_partial = ""
        return self.current_text()

    def current_text(self) -> str:
        parts = [seg for seg in self.committed_segments if seg]
        if self.pending_partial:
            parts.append(self.pending_partial)
        return " ".join(parts).strip()

    def finalized_text(self) -> str:
        return " ".join(seg for seg in self.committed_segments if seg).strip()


class WhisperFlowSession:
    """Threaded WhisperFlow /ws streaming session compatible with Windows Microphone."""

    def __init__(
        self,
        base_url: str,
        api_key: str = "",
        model: str = "",
        language: str = "en",
        prompt: str = "",
        input_rate: int = SAMPLE_RATE,
        partial_callback=None,
    ):
        self.ws_url = ws_endpoint_url(base_url)
        self.api_key = api_key
        self.model = model.strip()
        self.language = (language or "en").strip() or "en"
        self.prompt = prompt.strip()[:800]
        self.input_rate = input_rate
        self.partial_callback = partial_callback

        self.state = WhisperFlowStreamState()
        self.queue: queue.Queue[bytes | str | None] = queue.Queue(maxsize=1000)
        self.cancelled = threading.Event()
        self.finished = threading.Event()
        self.result: str | None = None
        self.error: str | None = None
        self.thread = threading.Thread(target=self._run, daemon=True)
        self.thread.start()

    def append(self, pcm_bytes: bytes) -> None:
        if self.cancelled.is_set() or self.finished.is_set() or not pcm_bytes:
            return
        try:
            self.queue.put_nowait(pcm_bytes)
        except queue.Full:
            self.cancelled.set()

    def flush(self) -> None:
        if not self.cancelled.is_set() and not self.finished.is_set():
            try:
                self.queue.put_nowait("FLUSH")
            except queue.Full:
                pass

    def cancel(self) -> None:
        self.cancelled.set()

    def final(self, timeout: float = 12.0) -> str | None:
        if not self.finished.is_set() and not self.cancelled.is_set():
            try:
                self.queue.put(None, timeout=0.5)
            except queue.Full:
                self.cancel()
        if not self.finished.wait(timeout):
            self.cancel()
        return self.result

    def _run(self) -> None:
        sock = None
        stop_sent = False
        deadline = None
        try:
            headers = {"x-api-key": self.api_key} if self.api_key else {}
            sock = _StdlibWebSocket(self.ws_url, headers=headers, timeout=5.0)
            sock.settimeout(0.05)

            start_frame: dict[str, str] = {"type": "start", "result": "text"}
            if self.model:
                start_frame["model"] = self.model
            if self.language:
                start_frame["language"] = self.language
            if self.prompt:
                start_frame["prompt"] = self.prompt
            sock.send_text(json.dumps(start_frame))

            while not self.cancelled.is_set():
                for _ in range(40):
                    try:
                        item = self.queue.get_nowait()
                    except queue.Empty:
                        break
                    if item is None:
                        stop_sent = True
                        deadline = time.monotonic() + 8.0
                        sock.send_text(json.dumps({"type": "stop"}))
                        break
                    if item == "FLUSH":
                        sock.send_text(json.dumps({"type": "flush"}))
                        continue
                    pcm16k = resample_pcm16(item, self.input_rate, SAMPLE_RATE)
                    if pcm16k:
                        sock.send_binary(pcm16k)

                if deadline is not None and time.monotonic() > deadline:
                    self.result = self.state.finalized_text() or self.state.current_text()
                    break

                try:
                    opcode, payload = sock.recv()
                except (TimeoutError, socket.timeout):
                    continue
                except EOFError:
                    if stop_sent:
                        self.result = self.state.finalized_text() or self.state.current_text()
                    break

                if opcode == 0x8:
                    if stop_sent:
                        self.result = self.state.finalized_text() or self.state.current_text()
                    break
                if opcode == 0x1:
                    msg = json.loads(payload.decode("utf-8"))
                    if msg.get("type") == "error":
                        self.error = str(msg.get("message", "WhisperFlow protocol error"))
                        continue
                    if "data" in msg:
                        text = self.state.apply_server_message(msg)
                        if self.partial_callback and text:
                            self.partial_callback(text)
        except Exception as exc:
            self.error = str(exc)
        finally:
            if sock is not None:
                sock.close()
            self.finished.set()
