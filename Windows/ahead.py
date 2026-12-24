"""Transcribe long dictations in the background, at pauses, so only the last part is left when recording stops."""

from array import array
import math
import threading

from provider import ProviderError, wav_bytes

SEGMENT_SECONDS = 15  # Shorter dictations are sent whole, which keeps the full context for the speech model.
PAUSE_SECONDS = .6


def loudness(pcm):
    samples = array("h", pcm)[::4]
    return math.sqrt(sum(sample * sample for sample in samples) / len(samples)) if samples else 0.0


class AheadTranscriber:
    def __init__(self, recorder, transcribe):
        """transcribe(wav, previous_text) returns text or raises ProviderError."""
        self.recorder, self.transcribe = recorder, transcribe
        self.parts, self.failed = [], False
        self.index = self.cut = 0  # Chunks inspected, and the first chunk not yet transcribed.
        self.quiet_from = None
        self.loudest = 0.0
        self.spoken = False
        self.stopped = threading.Event()
        self.thread = threading.Thread(target=self.run, daemon=True)
        self.thread.start()

    def run(self):
        while not self.failed and not self.stopped.wait(.15):
            if self.recorder.microphone.capture is not self.recorder:
                return  # Finished or cancelled: never start another request.
            self.step()

    def seconds(self, first, last):
        return sum(map(len, self.recorder.chunks[first:last])) / 2 / self.recorder.rate

    def inspect(self):
        """Look at the next chunk and track the current pause."""
        level = loudness(self.recorder.chunks[self.index])
        self.loudest = max(level, self.loudest * .9995)
        if level < max(60, self.loudest * .12):
            if self.quiet_from is None:
                self.quiet_from = self.index
        else:
            self.quiet_from, self.spoken = None, True
        self.index += 1

    def step(self):
        while self.index < len(self.recorder.chunks):
            self.inspect()
            if (self.spoken and self.quiet_from is not None
                    and self.seconds(self.quiet_from, self.index) >= PAUSE_SECONDS
                    and self.seconds(self.cut, self.index) >= SEGMENT_SECONDS):
                middle = (self.quiet_from + self.index) // 2
                self.send(middle)
                return

    def send(self, end):
        audio = wav_bytes(b"".join(self.recorder.chunks[self.cut:end]), self.recorder.rate)
        try:
            self.parts.append(self.transcribe(audio, " ".join(self.parts)[-200:]))
        except ProviderError:
            self.failed = True
        self.cut, self.spoken = end, False

    def finish(self):
        """Return the complete transcript, or None when the whole recording should be sent instead."""
        self.stopped.set()
        self.thread.join()
        if self.failed or not self.parts:
            return None
        while self.index < len(self.recorder.chunks):
            self.inspect()
        if self.spoken or self.seconds(self.cut, self.index) > 1:  # Quiet last words must not be lost.
            self.send(len(self.recorder.chunks))
        return None if self.failed else " ".join(part for part in self.parts if part)
