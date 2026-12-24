"""Unit tests for upgraded Notype Windows engines:
- WhisperFlow Wire Protocol v1 (state machine, /ready, /ws framing)
- VAD silence trimming, pause endpointing, and SilenceChunker
- Voice Snippets (Unicode İ/ı folding, longest-first, template variables)
- Provider adapters (Sarvam AI, Anthropic, Gemini, Deepgram, ElevenLabs, Custom ASR)
- Translation Mode, Voice Assistant Direct Mode, Media Import (.srt/.md), and MeetingStore
"""

from array import array
from datetime import datetime
from http.server import BaseHTTPRequestHandler, HTTPServer
import io
import json
import math
from pathlib import Path
import struct
import tempfile
import threading
import unittest
from unittest.mock import patch
import wave

import media_import
import meetings
import pipeline
from context import Snapshot
import provider
import providers_extra
from settings import Settings
import snippets
import vad
import whisperflow


def _sine_pcm16(freq: float, duration_s: float, amp: int = 8000, rate: int = 16000) -> bytes:
    count = int(duration_s * rate)
    samples = array("h", (int(amp * math.sin(2 * math.pi * freq * i / rate)) for i in range(count)))
    return samples.tobytes()


def _silence_pcm16(duration_s: float, rate: int = 16000) -> bytes:
    return b"\x00\x00" * int(duration_s * rate)


class VadAndChunkerTests(unittest.TestCase):
    def test_trim_silence_strips_long_leading_and_trailing_silence(self):
        raw = _silence_pcm16(1.5) + _sine_pcm16(440.0, 0.5) + _silence_pcm16(1.5)
        trimmed = vad.trim_silence(raw, sample_rate=16000)
        self.assertGreater(len(trimmed), int(0.4 * 16000 * 2))
        self.assertLess(len(trimmed), int(1.2 * 16000 * 2))

    def test_trim_silence_returns_empty_for_pure_silence(self):
        self.assertEqual(vad.trim_silence(_silence_pcm16(1.0)), b"")

    def test_pause_endpoint_detector_fires_after_speech_and_pause(self):
        det = vad.PauseEndpointDetector(sample_rate=16000, pause_ms=500, threshold=500)
        self.assertFalse(det.feed(_silence_pcm16(0.8)))  # Silence before speech never triggers
        self.assertFalse(det.feed(_sine_pcm16(440.0, 0.3)))
        self.assertFalse(det.feed(_silence_pcm16(0.25)))
        self.assertTrue(det.feed(_silence_pcm16(0.3)))

    def test_silence_chunker_cuts_at_quietest_pause(self):
        # 24s speech + 0.5s quiet pause at 24.0s + 8s speech = 32.5s -> cut lands near pause (<30s)
        audio = _sine_pcm16(440.0, 24.0) + _silence_pcm16(0.5) + _sine_pcm16(440.0, 8.0)
        chunks = vad.silence_chunk_pcm16(audio, max_seconds=30.0, sample_rate=16000)
        self.assertEqual(len(chunks), 2)
        self.assertGreaterEqual(chunks[0][1], 23.8)
        self.assertLessEqual(chunks[0][1], 25.0)
        self.assertEqual(sum(len(c[2]) for c in chunks), len(audio))


class WhisperFlowProtocolTests(unittest.TestCase):
    def test_non_monotonic_stream_state(self):
        state = whisperflow.WhisperFlowStreamState()
        self.assertEqual(
            state.apply_server_message({"is_partial": True, "data": {"text": "Reality is"}}),
            "Reality is",
        )
        # Non-monotonic partial replacement
        self.assertEqual(
            state.apply_server_message({"is_partial": True, "data": {"text": "Really it is"}}),
            "Really it is",
        )
        # Finalize first segment
        self.assertEqual(
            state.apply_server_message({"is_partial": False, "data": {"text": "Really it is created."}}),
            "Really it is created.",
        )
        # Next partial belongs to second segment
        self.assertEqual(
            state.apply_server_message({"is_partial": True, "data": {"text": "Second line"}}),
            "Really it is created. Second line",
        )
        self.assertEqual(state.finalized_text(), "Really it is created.")

    def test_ready_probe_parses_protocol_and_models(self):
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                if self.path == "/ready":
                    body = json.dumps({
                        "status": "ok",
                        "version": "1.4.0",
                        "protocol_version": 1,
                        "models": ["tiny.en.pt", "base.en.pt"],
                        "model_loaded": True,
                    }).encode()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.end_headers()
                    self.wfile.write(body)
                else:
                    self.send_response(404)
                    self.end_headers()

            def log_message(self, *args):
                pass

        srv = HTTPServer(("127.0.0.1", 0), Handler)
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            info = whisperflow.probe_ready(f"ws://127.0.0.1:{srv.server_port}/ws")
            self.assertEqual(info.protocol_version, 1)
            self.assertEqual(info.models, ["tiny.en.pt", "base.en.pt"])
            self.assertTrue(info.model_loaded)
        finally:
            srv.shutdown()
            srv.server_close()


class SnippetsAndAdaptersTests(unittest.TestCase):
    def test_snippets_unicode_boundaries_and_variables(self):
        snips = snippets.parse_snippets("my sig => Best, Alex ({{date_iso}})\nİmza => Saygılar\nask => SHORT")
        snips_long = snippets.parse_snippets("investor ask => LONG\nask => SHORT")
        stamp = datetime(2026, 12, 24, 9, 5)
        self.assertEqual(
            snippets.expand_snippets("Here is my sig.", snips, now=stamp),
            "Here is Best, Alex (2026-12-24).",
        )
        self.assertEqual(
            snippets.expand_snippets("İmza lütfen", snips, now=stamp),
            "Saygılar lütfen",
        )
        self.assertEqual(
            snippets.expand_snippets("Send the investor ask now", snips_long, now=stamp),
            "Send the LONG now",
        )

    def test_sarvam_language_and_keyterms(self):
        self.assertEqual(providers_extra.sarvam_language_code("hi"), "hi-IN")
        self.assertEqual(providers_extra.sarvam_language_code("or"), "od-IN")
        self.assertIsNone(providers_extra.sarvam_language_code("fr"))
        self.assertEqual(providers_extra.sarvam_keyterms("foo => Bar\nBaz"), ["Bar", "Baz"])

    def test_anthropic_and_gemini_adapters_and_custom_asr_json_path(self):
        self.assertEqual(
            providers_extra.extract_json_dot_path({"data": {"transcript": "Hello world"}}, "data.transcript"),
            "Hello world",
        )
        with patch("providers_extra._post_raw", return_value=(
            200, {}, json.dumps({"content": [{"type": "text", "text": "Clean Claude reply."}]}).encode()
        )):
            self.assertEqual(
                providers_extra.chat_anthropic("sys", "usr", "anth-key", "claude-sonnet-4-6"),
                "Clean Claude reply.",
            )
        with patch("providers_extra._post_raw", return_value=(
            200, {}, json.dumps({"candidates": [{"content": {"parts": [{"text": "<think>x</think>Gemini reply."}]}}]}).encode()
        )):
            self.assertEqual(
                providers_extra.chat_gemini("sys", "usr", "gem-key", "gemini-2.5-flash"),
                "Gemini reply.",
            )

    def test_translation_mode_and_direct_assistant_pipeline(self):
        settings = Settings(language="Spanish", translation_mode=True)
        with patch("provider.request_json", return_value={"choices": [{"message": {"content": "Hola mundo."}}]}) as mock_req:
            res = pipeline.process_text("hello world", settings, "k", Snapshot(), "Global")
            self.assertEqual(res.text, "Hola mundo.")
            payload = json.loads(mock_req.call_args.args[2])
            self.assertIn("live speech translator", payload["messages"][0]["content"])

        with patch("provider.request_json", return_value={"choices": [{"message": {"content": "42"}}]}):
            ans = pipeline.process_direct_assistant("what is 6 times 7", settings, "k", Snapshot(nearby="Calc"))
            self.assertEqual(ans, "42")


class MediaImportAndMeetingTests(unittest.TestCase):
    def test_wav_import_chunking_and_srt_export(self):
        pcm = _sine_pcm16(440.0, 0.4)
        wav_data = vad.wav_from_pcm16(pcm, 16000, 1)
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "sample.wav"
            p.write_bytes(wav_data)
            segs = media_import.transcribe_media_file(p, lambda _wav: "Hello meeting.")
            self.assertEqual(len(segs), 1)
            srt = media_import.export_srt(segs)
            self.assertIn("00:00:00,000 -->", srt)
            self.assertIn("Hello meeting.", srt)

    def test_meeting_store_crud_search_and_speaker_rename(self):
        with tempfile.TemporaryDirectory() as tmp:
            store = meetings.MeetingStore(Path(tmp) / "meetings.sqlite3")
            session = meetings.MeetingSession(
                title="Q1 Planning",
                folder="Work",
                pinned=True,
                segments=[meetings.MeetingSegment(start_ms=0, end_ms=2000, speaker="Speaker 1", text="Ship Android v1.")],
            )
            store.save(session)
            store.rename_speaker(session, "Speaker 1", "Nishant")
            found = store.search("Nishant")
            self.assertEqual(len(found), 1)
            self.assertIn("[Nishant] Ship Android v1.", found[0].transcript_text())


class OfflineAndCoreWhisperEngineTests(unittest.TestCase):
    def test_ggml_catalog_validation_and_local_import(self):
        import offline_models
        self.assertGreaterEqual(len(offline_models.OFFLINE_MODEL_CATALOG), 18)
        tdrz = offline_models.find_model_spec("small.en-tdrz")
        self.assertIsNotNone(tdrz)
        self.assertTrue(tdrz.supports_tinydiarize)
        silero = offline_models.find_model_spec("silero-vad-v6")
        self.assertIsNotNone(silero)
        self.assertIn("whisper-vad", silero.download_url)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fake_src = root / "ggml-tiny.en-q5_1.bin"
            fake_src.write_bytes(b"lmgg" + b"\x00" * 5000)
            bad_src = root / "bad.bin"
            bad_src.write_bytes(b"NOPE" + b"\x00" * 5000)

            mgr = offline_models.OfflineModelManager(root / "store")
            self.assertFalse(mgr.is_downloaded(fake_src.name))
            imported = mgr.import_local_model(fake_src)
            self.assertTrue(mgr.is_downloaded(imported.name))
            with self.assertRaises(ValueError):
                mgr.import_local_model(bad_src)

    def test_vad_cut_merge_and_interleaved_batching(self):
        import vad_cut_merge
        sr = vad.SAMPLE_RATE
        speech_sample = struct.pack("<" + "h" * (sr * 2), *[int(8000 * math.sin(i * 0.2)) for i in range(sr * 2)])
        gap_2s = b"\x00" * (sr * 2 * 2)
        full_pcm = (speech_sample + gap_2s) * 5
        cfg = vad_cut_merge.SileroVadConfig(max_speech_duration_s=5.0)
        chunks = vad_cut_merge.vad_cut_and_merge(full_pcm, config=cfg)
        self.assertGreaterEqual(len(chunks), 3)
        self.assertTrue(all((c.end_seconds - c.start_seconds) <= 5.05 for c in chunks))

        seen_calls = []

        def fake_transcribe(chunk, prev_ctx):
            seen_calls.append((round(chunk.start_seconds, 1), prev_ctx))
            return f"Seg@{int(round(chunk.start_seconds))}"

        paired = vad_cut_merge.interleaved_batch_transcribe(chunks, fake_transcribe, batch_size=2)
        self.assertEqual(len(paired), len(chunks))
        starts = [c.start_seconds for c, _ in paired]
        self.assertEqual(starts, sorted(starts))
        self.assertTrue(any(ctx != "" for _, ctx in seen_calls))

    def test_normalizers_turbo_guardrail_and_hallucination(self):
        import whisper_normalizers as wn
        self.assertGreaterEqual(len(wn.WHISPER_LANGUAGES), 99)

        eng = wn.EnglishTextNormalizer()
        self.assertEqual(
            eng("I saw 1 cat and paid $1 or 1.5% for 3.1 items"),
            "i saw one cat and paid $1 or 1.5% for 3.1 items",
        )

        self.assertEqual(
            wn.resolve_translation_strategy("large-v3-turbo", "English", llm_available=True),
            "transcribe_then_llm_translate",
        )
        self.assertEqual(
            wn.resolve_translation_strategy("large-v3-turbo-q5_0", "English", llm_available=False),
            "warn_turbo_requires_llm_or_multilingual",
        )
        self.assertEqual(
            wn.resolve_translation_strategy("small", "English", llm_available=False),
            "stt_translate",
        )

        loop_text = "thank you " * 20
        suppressed, reason = wn.should_suppress_hallucination(loop_text)
        self.assertTrue(suppressed)
        self.assertIn("compression_ratio", reason)

    def test_diarization_alignment_and_pro_subtitles(self):
        import alignment_diarization as ad
        raw_segs = [
            {"start": 0.0, "end": 2.0, "text": "Good morning team. [SPEAKER_TURN]"},
            {"start": 2.2, "end": 4.2, "text": "Let us review offline mode."},
        ]
        turns = ad.parse_tinydiarize_turns(raw_segs)
        self.assertEqual([s.speaker for s in turns], ["Speaker 1", "Speaker 2"])

        words_segs = [
            ad.AlignedSegment(
                start=0.0,
                end=3.0,
                text="Hello world from Notype",
                words=[ad.WordTiming("Hello", 0.1, 0.5), ad.WordTiming("Notype", 1.8, 2.4)],
            ),
        ]
        diar = [(0.0, 1.4, "SPEAKER_00"), (1.5, 3.0, "SPEAKER_01")]
        assigned = ad.assign_word_speakers(diar, words_segs)
        self.assertEqual(assigned[0].words[0].speaker, "SPEAKER_00")
        self.assertEqual(assigned[0].words[1].speaker, "SPEAKER_01")

        vtt = ad.export_subtitles(turns, "vtt", include_speakers=True)
        tsv = ad.export_subtitles(turns, "tsv")
        ass = ad.export_subtitles(turns, "ass", highlight_words=True)
        self.assertTrue(vtt.startswith("WEBVTT"))
        self.assertIn("[Speaker 1]", vtt)
        self.assertIn("start\tend\ttext", tsv)
        self.assertIn("Dialogue: 0,", ass)


if __name__ == "__main__":
    unittest.main()
