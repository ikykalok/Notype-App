"""Notype's Windows desktop application and dictation pipeline."""

from collections import Counter
from dataclasses import replace
import hashlib
import base64
import io
import os
import queue
import sqlite3
import sys
import threading
import time
from datetime import datetime
import tkinter as tk
from tkinter import ttk, messagebox, filedialog
import webbrowser
from urllib.parse import quote_plus, urlsplit

import sounddevice as sd
from PIL import Image, ImageDraw, ImageTk
import pystray

from assistant import Preview
from context import ContextTask, Snapshot, capture, field_text, insertion_target, reactivate_original, strayed
from ahead import AheadTranscriber
from audio import AudioMute, AudioPlayer, Microphone, alert
from branding import app_icon, register_fonts
from clipboard import Clipboard
import dictionary
from flow import Flow
from history import Run, RunLog
from onboarding import Onboarding
from overlay import RecordingOverlay, monitors
from pipeline import Result, process_audio, process_request, process_text, speech_to_text
from prompt_lab import PromptLab
from prompts import CLEANUP_PROMPT, CONTEXT_PROMPT
from provider import CONNECTIONS, ProviderError, models
from realtime import RealtimeSession
from whisperflow import WhisperFlowSession
from routing import TERMINALS, place
from settings import Settings, load_keys, save_keys
from startup import set_startup
import theme
from theme import GREEN, SANS, px
from shortcut_capture import ShortcutCapture
from typewriter import TypewriterDesk
from voice_profile import ProfilePage, VoiceProfile
from updater import check_release, current_version, install_download, trusted_download
from windows_input import (Hotkey, SingleInstance, get_shortcuts, modifiers_released,
                           activate_app, activate_window, focused_target, native_field, press_enter, replace_native, restore_window,
                           running_apps, type_text, window_metadata)

def tray_image(state):
    original = app_icon()
    if original is not None:
        if state in ("recording", "processing"):
            color = "#c95a50" if state == "recording" else "#bf912f"
            marker = ImageDraw.Draw(original)
            marker.ellipse((43, 43, 62, 62), fill=color, outline="white", width=2)
        return original
    image = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    color = {"recording": "#c95a50", "processing": "#bf912f"}.get(state, GREEN)
    draw.rounded_rectangle((1, 1, 62, 62), radius=15, fill=color)
    for index, height in enumerate((15, 27, 37, 26, 15)):
        x = 12 + index * 8
        draw.rounded_rectangle((x, 32 - height // 2, x + 4, 32 + height // 2), radius=2, fill="white")
    return image


class Notype:
    def __init__(self, root, instance=None):
        self.root = root
        self.instance = instance
        self.messages = queue.Queue()
        self.settings = Settings.load()
        self.runlog = RunLog()
        self.profile = VoiceProfile()
        self.player = None
        self.playing_run = None
        try:
            self.runlog.configure(self.settings)
        except (OSError, sqlite3.Error):
            pass
        self.microphone = Microphone()
        self.audio_mute = AudioMute()
        try:
            keys = load_keys(self.settings)
        except Exception:
            keys = [os.environ.get("GROQ_API_KEY", ""), ""]
        self.keys = [tk.StringVar(value=key) for key in keys]
        self.saved_keys = keys
        self.finished_at = self.watcher = None
        self.corrected = Counter()
        self.taught = set()
        self.options = {}
        self.options["completed_setup"] = tk.BooleanVar(value=self.settings.completed_setup)
        self.model_widgets = {}
        self.scroll_canvases = {}
        self.setup_testing = None
        self.local_test_active = False
        self.onboarding = None
        self.latest_release = None
        self.recorder = None
        self.processing = False
        self.mode = None
        self.timer = None
        self.release_timer = None
        self.pending_start = None
        self.pending_mode = None
        self.last_text = ""
        self.preview = None
        self.history = []
        self.writer_target = None
        self.original_control = None
        self.state = "ready"
        self.status = tk.StringVar(value="Ready to dictate")
        self.detail = tk.StringVar(value="Use your shortcut from any application.")
        root.title("Notype")
        icon = app_icon()
        if icon:
            self.window_icon = ImageTk.PhotoImage(icon)
            root.iconphoto(True, self.window_icon)
        self.style = theme.apply(root)
        theme.size_window(root, (1040, 740), (900, 620))
        root.protocol("WM_DELETE_WINDOW", self.hide)
        self.build_ui()
        self.overlay = RecordingOverlay(root)
        self.clipboard = Clipboard(root, self.detail.set)

        try:
            self.shortcuts = get_shortcuts(self.settings)
        except ValueError:
            try:  # The newest shortcut may clash with one the user chose before it existed.
                self.shortcuts = get_shortcuts(replace(self.settings, ask="Disabled"))
                self.settings.ask = "Disabled"
                self.options["ask"].set("Disabled")
            except ValueError:
                self.shortcuts = get_shortcuts(Settings())
        self.hotkey = Hotkey(self.messages, self.shortcuts)
        self.tray = pystray.Icon("Notype", tray_image("ready"), "Notype — Ready", pystray.Menu(
            pystray.MenuItem("Open Notype", lambda: self.messages.put(("show", None)), default=True),
            pystray.MenuItem("Settings", lambda: self.messages.put(("show_settings", None))),
            pystray.MenuItem("Start / stop dictation", lambda: self.messages.put(("toggle", None))),
            pystray.MenuItem("Copy latest transcript", lambda: self.messages.put(("copy_latest", None))),
            pystray.MenuItem("Quit", lambda: self.messages.put(("quit", None))),
        ))
        threading.Thread(target=self.tray.run, daemon=True).start()
        if self.settings.warm_microphone:
            try:
                self.microphone.configure(self.settings.microphone, True)
            except (sd.PortAudioError, ValueError):
                self.set_status("Microphone warmup unavailable", "Dictation will use normal microphone startup.")
        self.root.after(40, self.poll)
        self.root.bind_all("<MouseWheel>", self.scroll_settings, add="+")

    def build_ui(self):
        sidebar = ttk.Frame(self.root, style="Panel.TFrame", padding=px(14, 20, 14, 16))
        sidebar.pack(side="left", fill="y")
        brand = ttk.Frame(sidebar, style="Panel.TFrame")
        brand.pack(fill="x", padx=px(6), pady=px(0, 18))
        ttk.Label(brand, text="Notype", style="Panel.Title.TLabel").pack(anchor="w")
        ttk.Label(brand, text="Stop typing. Start talking.", style="Panel.Hint.TLabel").pack(anchor="w")
        main = ttk.Frame(self.root)
        main.pack(side="left", fill="both", expand=True)
        # Pack before the pages so tall pages cannot push Save settings off the window.
        self.footer = ttk.Frame(main, padding=px(28, 12, 24, 16))
        self.save_button = theme.button(self.footer, "Save settings", self.save, "Primary.")
        self.save_button.pack(side="right")
        ttk.Label(self.footer, textvariable=self.detail, style="Hint.TLabel").pack(side="left")
        self.tabs = tabs = theme.Pages(main)
        tabs.flow = Flow(self.root)
        home = self.tab(tabs, "Dictation", "\ue720")
        writing = self.tab(tabs, "Letters", "\ue70f")
        runs = self.tab(tabs, "Run log", "\ue81c")
        voice = self.tab(tabs, "Voice Profile", "\ue77b", "What Notype has noticed about how you speak. These counts never leave your PC.")
        self.voice_page = tabs.tabs()[-1]
        general = self.tab(tabs, "General", "\ue713", "Shortcuts, your microphone and how text is inserted.")
        self.general_page = tabs.tabs()[-1]
        providers = self.tab(tabs, "Providers", "\ue774", "Audio and enabled text inputs go directly to the services you choose here.")
        self.providers_page = tabs.tabs()[-1]
        words = self.tab(tabs, "Prompts", "\ue8d2", "Teach Notype your vocabulary and how to clean up your words.")
        advanced = self.tab(tabs, "Advanced", "\ue9e9", "Recording overlay, sounds, history and voice commands.")
        theme.Navigation(sidebar, tabs, gap_before=(4,)).pack(fill="x")
        self.runs_page = tabs.tabs()[2]
        self.root.bind("<Control-Tab>", lambda _event: tabs.navigation.step(1))
        self.root.bind("<Control-Shift-Tab>", lambda _event: tabs.navigation.step(-1))
        theme.button(sidebar, "Quit Notype", self.close).pack(side="bottom", fill="x")
        ttk.Label(sidebar, text="Free. Settings stay on this PC.\nNo Notype server.", style="Panel.Hint.TLabel").pack(
            side="bottom", anchor="w", padx=px(6), pady=px(0, 12))
        tabs.on_select = self.page_changed

        self.build_home(home)
        self.build_voice(voice)
        self.build_general(general)
        self.build_providers(providers)
        self.build_words(words)
        self.build_advanced(advanced)
        self.typewriter = TypewriterDesk(writing, lambda message: messagebox.showerror("Notype", message))
        self.typewriter.flow = tabs.flow
        self.writer = self.typewriter.editor
        self.build_runs(runs)
        tabs.pack(fill="both", expand=True)
        tabs.select(0)

    def page_changed(self, page):
        if page == self.voice_page:
            self.refresh_profile()
        if page in self.scroll_canvases and page != self.voice_page:  # Its switches save themselves.
            self.footer.pack(side="bottom", fill="x", before=self.tabs)
        else:
            self.footer.pack_forget()

    def build_home(self, home):
        hero = theme.panel(home)
        top = ttk.Frame(hero, style="Inner.TFrame", padding=px(16, 12, 16, 12))
        top.pack(fill="x")
        self.wave = theme.Wave(top)
        self.wave.pack(side="left", padx=px(0, 16))
        self.record_button = theme.button(top, "Try it here", self.record_test, "Primary.")
        self.record_button.pack(side="right", padx=px(16, 0))
        words = ttk.Frame(top, style="Inner.TFrame")
        words.pack(side="left", fill="x", expand=True)
        theme.label(words, "", "Status.", textvariable=self.status).pack(anchor="w")
        theme.wrapped(words, "", "", textvariable=self.detail).pack(fill="x", pady=px(2, 0))
        ttk.Frame(hero, style="Line.TFrame", height=1).pack(fill="x", padx=px(16))
        shortcuts = ttk.Frame(hero, style="Inner.TFrame", padding=px(16, 11, 16, 7))
        shortcuts.pack(fill="x")
        self.keycaps = {}
        for column, (title, name) in enumerate((("Hold to talk", "hold"), ("Tap to toggle", "toggle"), ("Paste again", "paste"))):
            shortcuts.columnconfigure(column, weight=1, uniform="shortcut")
            theme.label(shortcuts, title, "Hint.").grid(row=0, column=column, sticky="w", pady=px(0, 4))
            self.keycaps[name] = theme.Keycaps(shortcuts, getattr(self.settings, name))
            self.keycaps[name].grid(row=1, column=column, sticky="w")

        # A grid shares a shortage of height, so neither list disappears in a small window.
        body = ttk.Frame(home)
        body.pack(fill="both", expand=True)
        body.columnconfigure(0, weight=1)
        body.rowconfigure(1, weight=3, minsize=px(48))
        body.rowconfigure(4, weight=1, minsize=px(36))
        theme.label(body, "Latest transcript", "Heading.").grid(row=0, sticky="w", pady=px(0, 8))
        self.transcript = theme.text(body, 4, (SANS, 12))
        self.transcript.master.grid(row=1, sticky="nsew")
        actions = ttk.Frame(body)
        actions.grid(row=2, sticky="ew", pady=px(10, 0))
        theme.button(actions, "Copy", self.copy).pack(side="left")
        theme.button(actions, "Clear", self.clear).pack(side="left", padx=px(8))
        theme.button(actions, "Minimize to tray", self.hide).pack(side="right")
        theme.label(body, "Session history", "Heading.").grid(row=3, sticky="w", pady=px(16, 8))
        self.history_list = theme.listbox(body, 4)
        self.history_list.master.grid(row=4, sticky="nsew")
        self.history_list.bind("<<ListboxSelect>>", self.select_history)

    def build_voice(self, page):
        self.voice_view = ProfilePage(page, self.profile)
        self.about = self.editor(page, "About you", "How you like to write, and the people, places and projects you mention. "
                                 "Sent with your dictation to your cleanup provider.", 4, self.settings.about)
        self.about.bind("<FocusOut>", self.save_about)
        card = theme.section(page, "What Notype may learn", "Changes here are saved at once.")
        self.check(card, "Build my voice profile", "voice_profile", "Counts your words and dictations, encrypted on this PC. Never whole sentences.")
        self.check(card, "Learn from my corrections", "learn_corrections",
                   "After inserting text, watch that field briefly for spellings you fix, and add them to your vocabulary.")
        for name in ("voice_profile", "learn_corrections"):
            self.options[name].trace_add("write", lambda *_, name=name: self.save_switch(name))
        row = card.row("Start again", "Deletes the profile. Your vocabulary stays.")
        row.add(theme.button(row.card, "Clear profile", self.clear_profile, "Danger."))

    def refresh_profile(self):
        self.voice_view.refresh(self.settings.vocabulary)

    def save_about(self, _event=None):
        about = self.about.get("1.0", "end-1c").strip()
        if about == self.settings.about:
            return
        settings = replace(self.settings, about=about)
        try:
            settings.save()
        except OSError:
            self.detail.set("Could not save About you.")
            return
        self.settings = settings
        self.detail.set("About you saved.")

    def save_switch(self, name):
        value = self.options[name].get()
        if value == getattr(self.settings, name):
            return
        settings = replace(self.settings, **{name: value})
        try:
            settings.save()
        except OSError:
            self.options[name].set(not value)
            messagebox.showerror("Notype", "Could not save this setting.")
            return
        self.settings = settings
        if name == "voice_profile" and not value and self.profile.path.exists():
            self.clear_profile("Also delete the voice profile saved on this PC?\n\nIf you choose No, it stays encrypted "
                               "here and continues if you turn this on again.")

    def clear_profile(self, question="Delete your voice profile? This cannot be undone."):
        if messagebox.askyesno("Notype", question):
            try:
                self.profile.clear()
            except OSError:
                messagebox.showerror("Notype", "Could not delete the voice profile.")
            self.refresh_profile()

    def build_general(self, page):
        card = theme.section(page, "Shortcuts", "Work from any application. Choose Record, then press the keys.")
        self.entry(card, "Hold to talk", "hold", "Record while the keys are down.")
        self.entry(card, "Tap to toggle", "toggle", "Press once to start and again to stop.")
        self.entry(card, "Paste again", "paste", "Insert the latest dictation once more.")
        self.entry(card, "Ask Notype", "ask", "Say “reply that I'll be late” or “find what I said about the budget”. You see a draft first.")
        self.check(card, "Double-tap to lock", "double_tap", "Double-tap the hold shortcut to keep recording hands-free.")
        card = theme.section(page, "Microphone")
        devices = ["Default"]
        try:
            devices += [f"{index}: {device['name']}" for index, device in enumerate(sd.query_devices())
                        if device["max_input_channels"] > 0]
        except sd.PortAudioError:
            pass
        self.combo(card, "Input device", "microphone", devices)
        row = card.row("Windows microphone access", "Desktop apps must be allowed to use the microphone.")
        row.add(theme.button(row.card, "Open privacy settings", lambda: os.startfile("ms-settings:privacy-microphone")))
        card = theme.section(page, "Writing")
        self.check(card, "Preserve exact wording", "exact", "Skip cleanup and insert what you said.")
        self.combo(card, "Hold cleanup", "hold_cleanup", ("Global", "Exact wording", "Cleanup"))
        self.combo(card, "Toggle cleanup", "toggle_cleanup", ("Global", "Exact wording", "Cleanup"))
        card = theme.section(page, "Text insertion")
        self.combo(card, "Method", "insertion_method", ("Automatic", "Unicode typing", "Clipboard paste"))
        self.check(card, "Return to the original field", "original_field", "Insert where you started, when it is still available.")
        self.check(card, "Preserve the clipboard after paste", "preserve_clipboard")
        self.check(card, "Keep dictated text in Windows clipboard history", "clipboard_history")
        card = theme.section(page, "Edit Mode", "Highlight text, then say how to change it.")
        self.check(card, "Enable Edit Mode for selected text", "edit_mode")
        self.combo(card, "Edit invocation", "edit_style", ("Automatic", "Manual"))
        self.combo(card, "Manual Edit extra modifier", "edit_modifier", ("Win", "Shift", "Ctrl", "Alt"))
        card = theme.section(page, "Context", "Improves names and technical terms. Everything here is sent to your configured models.")
        self.check(card, "Allow nearby text to be sent for cleanup", "context")
        self.check(card, "Allow active-window screenshots", "vision_context", "Sent to the vision model.")
        self.check(card, "Allow desktop screenshot fallback", "desktop_fallback", "Used only when a window capture fails.")

    def build_providers(self, page):
        card = theme.section(page, "Speech to text")
        self.key_entry(card, "API key", self.keys[0])
        self.entry(card, "API base URL", "transcription_url")
        self.entry(card, "Model", "transcription_model")
        self.entry(card, "Spoken language code", "transcription_language", "Optional, for example en.")
        self.check(card, "Stream transcription in real time", "realtime_streaming", "When your provider supports it.")
        self.entry(card, "Realtime transcription model", "realtime_model")
        self.number(card, "Audio upload limit (MB)", "max_audio_mb", 1, 100)
        row = card.row("Provider connection", "Validates the key and loads the available speech models.")
        row.add(theme.button(row.card, "Validate", lambda: self.load_models("speech")))
        row.add(theme.button(card, "Get a free Groq key", lambda: webbrowser.open("https://console.groq.com/keys")))
        card = theme.section(page, "Text cleanup and editing")
        self.key_entry(card, "API key", self.keys[1], "Optional. The speech key is used for the same URL.")
        self.entry(card, "API base URL", "cleanup_url")
        self.entry(card, "Model", "cleanup_model")
        self.entry(card, "Fallback cleanup model", "fallback_model", "Optional.")
        self.entry(card, "Vision context model", "context_model")
        row = card.row("Provider connection", "Validates the key and loads the available cleanup models.")
        row.add(theme.button(row.card, "Validate", lambda: self.load_models("cleanup")))
        card = theme.section(page, "Credentials")
        self.check(card, "Remember API keys", "remember_keys", "Stored in Windows Credential Manager.")

    def build_words(self, page):
        card = theme.section(page, "Language")
        self.entry(card, "Output language", "language", "Leave blank to keep the language you speak.")
        self.vocabulary = self.editor(page, "Custom vocabulary",
                                      "Names and terms, one per line. To always replace a spelling, write: heard => Correct.",
                                      5, self.settings.vocabulary)
        card = theme.section(page, "Writing help")
        self.check(card, "Format by meaning", "smart_format", "Lists, paragraphs, times and amounts, laid out as you mean them.")
        self.check(card, "Match each app's tone", "match_tone", "Relaxed in chats, complete in email, precise in code editors.")
        self.check(card, "Write Hindi in English letters", "roman_script", "Keeps mixed Hindi and English as you speak it: “kal milte hain”.")
        self.prompt = self.editor(page, "Custom cleanup prompt", "Leave empty to use Notype's default.", 5, self.settings.prompt)
        self.prompt_date = tk.StringVar(value=self.settings.prompt_modified or "Default · 2026-10-10")
        self.prompt_actions(page, self.prompt, self.prompt_date, CLEANUP_PROMPT, "Default cleanup prompt")
        self.context_prompt = self.editor(page, "Custom context prompt", "Leave empty to use Notype's default.", 4, self.settings.context_prompt)
        self.context_date = tk.StringVar(value=self.settings.context_prompt_modified or "Default · 2026-02-24")
        self.prompt_actions(page, self.context_prompt, self.context_date, CONTEXT_PROMPT, "Default context prompt")
        card = theme.section(page, "Safety and testing")
        self.check(card, "Guard against embedded instructions", "instruction_guard", "Treat dictated text as text, not as commands to the model.")
        row = card.row("Prompt test", "Try your prompts on a sample before you use them.")
        row.add(theme.button(row.card, "Test prompts…", lambda: PromptLab(self)))

    def build_advanced(self, page):
        card = theme.section(page, "Recording overlay")
        self.check(card, "Show recording overlay", "show_overlay")
        self.combo(card, "Style", "overlay_style", ("Notch", "Pill", "Compact"), "Notch hangs from the top edge, as on the Mac.")
        self.combo(card, "Display", "overlay_display", ("Active display", "Primary display", *monitors().keys()))
        self.check(card, "Show recording timer", "show_timer")
        card = theme.section(page, "Recording")
        self.number(card, "Shortcut start delay (ms)", "start_delay", 0, 500, 25)
        self.check(card, "Keep the microphone ready between dictations", "warm_microphone")
        self.check(card, "Mute playback during dictation", "mute_audio")
        self.check(card, "Play alert sounds", "alert_sounds")
        row = self.number(card, "Alert volume (%)", "alert_volume", 0, 100, 10)
        row.add(theme.button(row.card, "Preview", lambda: alert(self.options["alert_volume"].get())))
        card = theme.section(page, "Voice commands")
        self.check(card, "Voice routing", "voice_routing", "Say “type in Notepad” or “search on Google”.")
        self.check(card, "Say “press enter” to submit", "press_enter", "Presses Enter after the text is inserted.")
        self.macros = self.editor(page, "Voice macros", "One command => replacement per line. Use \\n for a new line.", 5, self.settings.macros)
        card = theme.section(page, "History and privacy")
        self.check(card, "Save run history locally", "save_history", "Encrypted for this Windows user. Turning it off offers to delete saved runs.")
        self.check(card, "Retain captured audio", "retain_audio", "For playback and retries. Turning it off offers to remove saved audio.")
        self.check(card, "Retain selected text and context", "retain_context", "For retries. Turning it off offers to remove saved context.")
        self.number(card, "Maximum retained runs", "history_limit", 5, 100, 5)
        self.number(card, "Context screenshot size (px)", "context_dimension", 480, 2048, 128)
        card = theme.section(page, "Startup and updates")
        self.check(card, "Launch in the tray when I sign in", "launch_at_login")
        self.check(card, "Automatically check for official updates", "auto_update_checks")
        row = card.row("Notype for Windows", f"Source version {current_version()}")
        row.add(theme.button(row.card, "Check for updates", lambda: self.check_update(True)))
        row.add(theme.button(row.card, "Copy build information", self.copy_build_info))

    def build_runs(self, runs):
        self.run_query = tk.StringVar()
        theme.search(runs, self.run_query).pack(fill="x", pady=px(0, 8))
        self.run_query.trace_add("write", lambda *_: self.refresh_runs())
        self.run_list = theme.listbox(runs, 5)
        self.run_list.master.pack(fill="x")
        self.run_list.bind("<<ListboxSelect>>", lambda _event: self.show_run())
        self.run_status = tk.StringVar()
        status = ttk.Frame(runs)
        status.pack(fill="x", pady=px(8, 0))
        theme.button(status, "Clear all", self.clear_runs, "Danger.").pack(side="right")
        theme.button(status, "Delete", self.delete_run, "Danger.").pack(side="right", padx=px(8, 6))
        theme.wrapped(status, "", "Hint.", textvariable=self.run_status).pack(side="left", fill="x", expand=True)
        playback = ttk.Frame(runs)
        playback.pack(side="bottom", fill="x", pady=px(10, 0))
        theme.button(playback, "Play / pause", self.play_run).pack(side="left")
        theme.button(playback, "Stop", self.stop_playback).pack(side="left", padx=px(8, 14))
        self.playback_position = tk.DoubleVar(value=0)
        self.playback_label = tk.StringVar(value="0:00 / 0:00")
        self.updating_playback = False
        self.shown_playback = (0, 0)
        ttk.Label(playback, textvariable=self.playback_label, style="Hint.TLabel").pack(side="right", padx=px(12, 0))
        ttk.Scale(playback, from_=0, to=1, variable=self.playback_position,
                  command=self.seek_playback).pack(side="left", fill="x", expand=True)
        actions = ttk.Frame(runs)
        actions.pack(side="bottom", fill="x", pady=px(12, 0))
        for title, command in (("Copy raw", lambda: self.copy_run(False)), ("Copy result", lambda: self.copy_run(True)),
                               ("Retry cleanup", lambda: self.retry_run(False)), ("Retry audio", lambda: self.retry_run(True)),
                               ("Export…", self.export_run), ("Context", self.view_run_context)):
            theme.button(actions, title, command).pack(side="left", padx=px(0, 6))
        # Side by side, so the raw and processed text can be compared.
        details = ttk.Frame(runs)
        details.pack(fill="both", expand=True, pady=px(8, 0))
        details.rowconfigure(1, weight=1)
        editors = []
        for column, title in enumerate(("Raw transcript", "Processed transcript")):
            details.columnconfigure(column, weight=1, uniform="transcript")
            theme.label(details, title, "Heading.").grid(row=0, column=column, sticky="w", pady=px(0, 6), padx=px(12 * column, 0))
            editors.append(theme.text(details, 3, (SANS, 10), width=1))
            editors[-1].master.grid(row=1, column=column, sticky="nsew", padx=px(12 * column, 0))
        self.run_raw, self.run_clean = editors
        self.refresh_runs()

    def tab(self, tabs, title, icon, hint=None):
        """A page in the sidebar. Pages with a hint are scrolling settings pages."""
        container = ttk.Frame(tabs)
        tabs.add(container, title, icon)
        if title == "Letters":
            page = ttk.Frame(container, padding=px(20, 20, 24, 18))
            page.pack(fill="both", expand=True)
            return page
        header = ttk.Frame(container, padding=px(28, 18, 24, 12))
        header.pack(fill="x")
        ttk.Label(header, text=title, style="Title.TLabel").pack(anchor="w")
        if hint is None:
            page = ttk.Frame(container, padding=px(28, 0, 24, 22))
            page.pack(fill="both", expand=True)
            return page
        theme.wrapped(header, hint, "Hint.").pack(fill="x")
        canvas = theme.ScrollPage(container)
        self.scroll_canvases[container] = canvas
        return canvas.page

    def scroll_settings(self, event):
        widget = event.widget
        if not hasattr(widget, "winfo_class") or widget.winfo_class() in ("Text", "Listbox") and widget.yview() != (0.0, 1.0):
            return
        while widget is not None:
            if widget in self.scroll_canvases:
                self.scroll_canvases[widget].wheel(event.delta)
                return "break"
            widget = getattr(widget, "master", None)

    def entry(self, parent, label, name, hint=None):
        row = parent.row(label, hint)
        variable = tk.StringVar(value=getattr(self.settings, name))
        self.options[name] = variable
        if name in ("hold", "toggle", "paste", "ask"):
            row.add(theme.button(row.card, "Record", lambda: self.record_shortcut(name)))
        if name.endswith("_model"):
            defaults = ("whisper-large-v3", "whisper-large-v3-turbo") if name == "transcription_model" else (
                "openai/gpt-oss-20b", "openai/gpt-oss-120b", "qwen/qwen3.8-27b")
            widget = theme.combobox(parent, variable, defaults, width=32)
            self.model_widgets[name] = widget
        else:
            widget = theme.entry(parent, variable, width=24 if name in ("hold", "toggle", "paste", "ask") else 34)
        row.add(widget)

    def combo(self, parent, label, name, values, hint=None):
        variable = tk.StringVar(value=getattr(self.settings, name))
        self.options[name] = variable
        parent.row(label, hint).add(theme.combobox(parent, variable, values, state="readonly", width=24))

    def check(self, parent, label, name, hint=None):
        variable = tk.BooleanVar(value=getattr(self.settings, name))
        self.options[name] = variable
        parent.switch(label, variable, hint)

    def number(self, parent, label, name, low, high, increment=1):
        variable = tk.IntVar(value=getattr(self.settings, name))
        self.options[name] = variable
        row = parent.row(label)
        row.add(ttk.Spinbox(parent, from_=low, to=high, increment=increment, textvariable=variable, width=7, font=(SANS, 10),
                            style="Card.TSpinbox"))
        return row

    def key_entry(self, parent, label, variable, hint=None):
        widget = parent.row(label, hint).add(theme.entry(parent, variable, show="•", width=34))
        widget.bind("<FocusOut>", self.save_key)

    def editor(self, parent, title, hint, height, value):
        theme.label(parent, title, "Heading.").pack(anchor="w", pady=px(4, 2))
        theme.wrapped(parent, hint, "Hint.").pack(fill="x", pady=px(0, 8))
        widget = theme.text(parent, height, (SANS, 10))
        widget.insert("1.0", value)
        widget.master.pack(fill="x", pady=px(0, 18))
        return widget

    def prompt_actions(self, parent, editor, date, default, title):
        row = ttk.Frame(parent)
        row.pack(fill="x", pady=px(0, 18))
        editor.master.pack_configure(pady=px(0, 8))
        theme.button(row, "View default", lambda: self.view_default_prompt(default, title)).pack(side="left")
        theme.button(row, "Restore default", lambda: editor.delete("1.0", "end")).pack(side="left", padx=px(8))
        ttk.Label(row, textvariable=date, style="Hint.TLabel").pack(side="right")

    def record_shortcut(self, name, parent=None):
        if self.recorder or self.processing or self.pending_start is not None:
            messagebox.showinfo("Notype", "Finish the current dictation before recording a shortcut.")
            return
        self.hotkey.close()
        def resume():
            if not self.onboarding or self.onboarding.closed or self.setup_testing is not None:
                self.save_shortcut(name)
                self.hotkey = Hotkey(self.messages, self.shortcuts)
        ShortcutCapture(parent or self.root, self.options[name], resume)

    def save_shortcut(self, name):
        value = self.options[name].get()
        if value == getattr(self.settings, name):
            return
        try:
            settings = replace(self.settings, **{name: value})
            shortcuts = get_shortcuts(settings)
            settings.save()
        except (OSError, ValueError) as error:
            self.options[name].set(getattr(self.settings, name))
            messagebox.showerror("Notype", str(error) if isinstance(error, ValueError) else "Could not save the shortcut.")
            return
        self.settings, self.shortcuts = settings, shortcuts
        self.refresh_shortcut_label()
        self.detail.set("Shortcut saved.")

    def save_key(self, _event=None):
        keys = [key.get().strip() for key in self.keys]
        if not self.options["remember_keys"].get() or keys == self.saved_keys:
            return
        try:
            save_keys(True, keys)
            if not self.settings.remember_keys:
                settings = replace(self.settings, remember_keys=True)
                settings.save()
                self.settings = settings
        except Exception:
            self.detail.set("Could not save the API key in Windows Credential Manager.")
            return
        self.saved_keys = keys
        self.detail.set("API key saved.")

    def load_models(self, group):
        speech = group == "speech"
        base = self.options["transcription_url" if speech else "cleanup_url"].get()
        key = self.keys[0 if speech else 1].get().strip()
        if not speech and not key and base == self.options["transcription_url"].get():
            key = self.keys[0].get().strip()
        def fetch():
            try:
                self.messages.put(("models", (group, models(key, base))))
            except (ProviderError, ValueError):
                self.messages.put(("models_error", group))
        threading.Thread(target=fetch, daemon=True).start()

    def view_default_prompt(self, text, title):
        window = tk.Toplevel(self.root)
        window.title(title)
        window.geometry("{}x{}".format(*px(680, 520)))
        window.configure(background=theme.CREAM)
        editor = theme.text(window, 12)
        editor.insert("1.0", text)
        editor.configure(state="disabled")
        editor.master.pack(fill="both", expand=True, padx=px(16), pady=px(16))

    def copy_build_info(self):
        import platform
        text = f"Notype for Windows\nSource version: {current_version()}\nWindows: {platform.release()}\nArchitecture: {platform.machine()}"
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self.detail.set("Build information copied.")

    def check_update(self, interactive=False):
        def check():
            try:
                release = check_release()
                self.messages.put(("update", (release, interactive)))
            except (OSError, ValueError):
                if interactive:
                    self.messages.put(("update_error", None))
        threading.Thread(target=check, daemon=True).start()

    def update_dialog(self, release, interactive):
        self.latest_release = release
        if not release.available:
            if interactive:
                messagebox.showinfo("Notype", "No newer official release was found.")
            return
        if not interactive:
            self.detail.set(f"Official release {release.tag} is available. See Advanced settings.")
            return
        if release.download and getattr(sys, "frozen", False):
            if messagebox.askyesno("Notype", f"Release {release.tag} is available. Download the verified update?"):
                def download():
                    try:
                        self.messages.put(("downloaded_update", (release, trusted_download(release))))
                    except (OSError, ValueError):
                        self.messages.put(("update_error", None))
                threading.Thread(target=download, daemon=True).start()
        elif messagebox.askyesno("Notype", f"Release {release.tag} is available. Open its official release page?"):
            webbrowser.open(release.page)

    def offer_cleanup(self, previous):
        """Turning history or retention off says nothing about what is already stored, so ask."""
        off = {name for name in ("save_history", "retain_audio", "retain_context")
               if getattr(previous, name) and not getattr(self.settings, name)}
        if not off:
            return
        try:
            saved = self.runlog.saved()
            if "save_history" in off and saved and messagebox.askyesno(
                    "Notype", f"Also delete the runs already saved on this PC ({saved})?\n\nIf you choose No, they stay "
                    "encrypted on this PC and return if you turn history on again."):
                self.runlog.forget_saved()
                saved = 0
            kinds = {"retain_audio": "captured audio", "retain_context": "selected text and context"}
            names = " and ".join(text for name, text in kinds.items() if name in off)
            if names and (saved or self.runlog.items) and messagebox.askyesno(
                    "Notype", f"Also remove the {names} from earlier runs?\n\nTheir transcripts stay."):
                self.stop_playback()
                self.runlog.strip("retain_audio" in off, "retain_context" in off)
        except (OSError, sqlite3.Error):
            messagebox.showerror("Notype", "Your settings are saved, but earlier runs could not be deleted. "
                                 "Use Clear all in Run log to try again.")

    def refresh_shortcut_label(self):
        for name, caps in self.keycaps.items():
            caps.show(getattr(self.settings, name))

    def save(self):
        if self.recorder or self.processing or self.pending_start is not None:
            messagebox.showinfo("Notype", "Finish the current dictation before saving settings.")
            return
        try:
            settings = replace(self.settings, **{name: variable.get() for name, variable in self.options.items()},
                               vocabulary=self.vocabulary.get("1.0", "end-1c"),
                               prompt=self.prompt.get("1.0", "end-1c"), macros=self.macros.get("1.0", "end-1c"),
                               context_prompt=self.context_prompt.get("1.0", "end-1c"))
            if settings.prompt != self.settings.prompt:
                settings.prompt_modified = datetime.now().date().isoformat() if settings.prompt else ""
            if settings.context_prompt != self.settings.context_prompt:
                settings.context_prompt_modified = datetime.now().date().isoformat() if settings.context_prompt else ""
            settings.validate()
            shortcuts = get_shortcuts(settings)
            keys = [key.get().strip() for key in self.keys]
            save_keys(settings.remember_keys, keys)
            if settings.launch_at_login != self.settings.launch_at_login:
                set_startup(settings.launch_at_login)
            settings.save()
            self.runlog.configure(settings)
        except ValueError as error:
            messagebox.showerror("Notype", str(error))
            return
        except Exception:
            messagebox.showerror("Notype", "Could not save preferences or credentials.")
            return
        previous, self.settings = self.settings, settings
        self.saved_keys = keys if settings.remember_keys else ["", ""]
        self.prompt_date.set(settings.prompt_modified or "Default · 2026-10-10")
        self.context_date.set(settings.context_prompt_modified or "Default · 2026-02-24")
        self.offer_cleanup(previous)
        self.refresh_runs()
        try:
            self.microphone.configure(settings.microphone, settings.warm_microphone)
        except (sd.PortAudioError, ValueError):
            self.set_status("Microphone warmup unavailable", "Check the selected microphone.")
        self.refresh_shortcut_label()
        if shortcuts != self.shortcuts:
            self.hotkey.close()
            self.shortcuts = shortcuts
            self.hotkey = Hotkey(self.messages, shortcuts)
        self.set_status("Ready to dictate", "Settings saved.")
        self.save_button.configure(text="Saved")
        self.root.after(1400, lambda: self.save_button.configure(text="Save settings"))
        return True

    def set_status(self, title, detail, state="ready"):
        self.state = state
        self.status.set(title)
        self.detail.set(detail)
        self.tray.icon = tray_image(state)
        self.tray.title = "Notype — " + title
        self.record_button.configure(text="Stop recording" if state == "recording" else "Try it here",
                                     state="disabled" if state == "processing" else "normal")

    def hide(self):
        self.root.withdraw()

    def show(self):
        self.root.deiconify()
        self.root.lift()
        if self.onboarding and not self.onboarding.closed:
            self.onboarding.window.lift()

    def record_test(self):
        if self.recorder is not None:
            self.finish()
        elif not self.processing:
            self.start("toggle", None, local_test=True)

    def clear(self):
        self.transcript.delete("1.0", "end")
        self.last_text = ""
        self.history.clear()
        self.history_list.delete(0, "end")

    def copy(self):
        text = self.transcript.get("1.0", "end-1c")
        if text:
            self.root.clipboard_clear()
            self.root.clipboard_append(text)

    def select_history(self, _event):
        selected = self.history_list.curselection()
        if selected:
            self.last_text = self.history[selected[0]]
            self.transcript.delete("1.0", "end")
            self.transcript.insert("1.0", self.last_text)

    def writer_focused(self):
        editor = self.typewriter.focused_editor()
        if editor is None and self.typewriter.parent.winfo_viewable() and self.root.focus_displayof() is not None and self.setup_testing is None:
            editor = self.typewriter.editor
        if editor is not None:
            self.writer = editor
            return True
        return False

    def writer_state(self):
        if self.writer is self.typewriter.editor:
            self.typewriter.flush()
        text = self.writer.get("1.0", "end-1c")
        indexes = self.writer.tag_ranges("sel")
        start, end = (str(indexes[0]), str(indexes[1])) if indexes else (self.writer.index("insert"),) * 2
        digest = hashlib.sha256(text.encode()).hexdigest()
        note = self.typewriter.mini_note if self.writer is self.typewriter.mini_editor else self.typewriter.current
        return digest, start, end, (str(self.writer), note.id if note else None)

    def writer_snapshot(self, settings):
        self.writer_target = self.writer_state()
        _, start, end, _ = self.writer_target
        read = lambda first, last: self.typewriter.written(first, last, self.writer)
        selection = read(start, end) if settings.edit_mode else ""
        nearby = read(f"{start} -800c", f"{end} +800c")[:1600] if settings.context else ""
        return Snapshot(selected=selection[:8000], nearby=nearby)

    def write_to_desk(self, text, pieces=None):
        if not self.writer_target or not self.writer.winfo_exists() or self.writer_state() != self.writer_target:
            return False
        _, start, end, _ = self.writer_target
        return self.typewriter.insert_composition(pieces or [{"kind": "text", "text": text}], start, end, self.writer)

    def refresh_runs(self):
        query = self.run_query.get().casefold().split()
        self.filtered_runs = [run for run in self.runlog.items
                              if all(word in f"{run.raw} {run.text} {run.status}".casefold() for word in query)]
        self.run_list.delete(0, "end")
        for run in self.filtered_runs:
            stamp = datetime.fromtimestamp(run.created).strftime("%b %d  %H:%M")
            summary = (run.text or run.raw or run.status).replace("\n", " ")[:78]
            self.run_list.insert("end", f"{stamp}   {summary}")
        self.show_run()

    def selected_run(self):
        selected = self.run_list.curselection()
        return self.filtered_runs[selected[0]] if selected else None

    def show_run(self):
        run = self.selected_run()
        self.run_status.set(f"{run.status} · {run.speech_model} / {run.cleanup_model}" if run else "Select a run to view its details.")
        for widget, text in ((self.run_raw, run.raw if run else ""),
                             (self.run_clean, run.text if run else "")):
            widget.configure(state="normal")
            widget.delete("1.0", "end")
            widget.insert("1.0", text)
            widget.configure(state="disabled")

    def copy_run(self, processed):
        run = self.selected_run()
        if run:
            text = run.text if processed else run.raw
            if text:
                self.root.clipboard_clear()
                self.root.clipboard_append(text)

    def play_run(self):
        run = self.selected_run()
        if not run or not run.audio:
            messagebox.showinfo("Notype", "This run has no retained audio.")
            return
        if self.player and self.playing_run == run.id:
            self.player.toggle()
            return
        self.stop_playback()
        try:
            self.player = AudioPlayer(run.recording(), lambda: self.messages.put(("playback_error", None)))
            self.playing_run = run.id
        except (OSError, ValueError):
            messagebox.showerror("Notype", "Could not play the retained recording.")

    def stop_playback(self):
        if self.player:
            self.player.close()
        self.player = self.playing_run = None

    def seek_playback(self, value):
        if self.player and not self.updating_playback:
            self.player.seek(float(value))

    def update_playback(self):
        elapsed, duration = self.player.progress() if self.player else (0, 0)
        if (elapsed, duration) == self.shown_playback:
            return
        self.shown_playback = elapsed, duration
        self.updating_playback = True
        self.playback_position.set(elapsed / duration if duration else 0)
        self.playback_label.set(f"{int(elapsed)//60}:{int(elapsed)%60:02d} / {int(duration)//60}:{int(duration)%60:02d}")
        self.updating_playback = False

    def export_run(self):
        run = self.selected_run()
        if not run:
            return
        if not messagebox.askyesno("Notype", "Export this run as a local JSON report? It may contain your raw and processed text, retained context, and retained audio."):
            return
        path = filedialog.asksaveasfilename(defaultextension=".json", initialfile="Notype-run.json")
        if path:
            try:
                from dataclasses import asdict
                from pathlib import Path
                import json
                Path(path).write_text(json.dumps(asdict(run), ensure_ascii=False, indent=2), encoding="utf-8")
            except OSError:
                messagebox.showerror("Notype", "Could not export this run.")

    def view_run_context(self):
        run = self.selected_run()
        if not run:
            return
        window = tk.Toplevel(self.root)
        window.title("Saved run context")
        window.geometry("{}x{}".format(*px(680, 500)))
        window.configure(background=theme.CREAM)
        details = theme.text(window, 12, (SANS, 10))
        details.insert("1.0", "Selected text\n" + run.selected + "\n\nNearby context\n" + run.nearby +
                       "\n\nVocabulary\n" + run.vocabulary + "\n\nCleanup prompt\n" + run.prompt +
                       "\n\nContext prompt\n" + run.context_prompt)
        if run.image:
            try:
                encoded = run.image.partition(",")[2]
                with Image.open(io.BytesIO(base64.b64decode(encoded))) as image:
                    image.thumbnail((520, 260))
                    photo = ImageTk.PhotoImage(image.copy())
                details.insert("end", "\n\nRetained screenshot\n")
                details.image_create("end", image=photo)
                details.photo = photo
            except (OSError, ValueError):
                details.insert("end", "\nScreenshot could not be displayed.")
        details.configure(state="disabled")
        details.master.pack(fill="both", expand=True, padx=px(16), pady=px(16))

    def delete_run(self):
        run = self.selected_run()
        if run and messagebox.askyesno("Notype", "Delete this captured run?"):
            if self.playing_run == run.id:
                self.stop_playback()
            try:
                self.runlog.delete(run.id)
                self.refresh_runs()
            except (OSError, sqlite3.Error):
                messagebox.showerror("Notype", "Unable to delete this run.")

    def clear_runs(self):
        if messagebox.askyesno("Notype", "Delete all saved and session run history?"):
            self.stop_playback()
            try:
                self.runlog.clear()
                self.refresh_runs()
            except (OSError, sqlite3.Error):
                messagebox.showerror("Notype", "Unable to clear run history.")

    def retry_run(self, audio):
        run = self.selected_run()
        if not run or self.processing or self.recorder:
            return
        if (audio and not run.audio) or (not audio and not run.raw):
            messagebox.showinfo("Notype", "This run does not contain the data required for that retry.")
            return
        if run.edit and not run.selected:
            messagebox.showinfo("Notype", "The original selection was not retained for this Edit Mode run.")
            return
        settings = replace(self.settings, voice_routing=False, press_enter=False, edit_mode=run.edit,
                           vocabulary=run.vocabulary or self.settings.vocabulary,
                           prompt=run.prompt or self.settings.prompt,
                           context_prompt=run.context_prompt or self.settings.context_prompt)
        speech_key, cleanup_key = [key.get().strip() for key in self.keys]
        if settings.cleanup_url == settings.transcription_url and not cleanup_key:
            cleanup_key = speech_key
        self.processing = True
        self.set_status("Retrying run", "Processing saved data without inserting text.", "processing")
        def retry():
            try:
                snapshot = Snapshot(selected=run.selected, nearby=run.nearby, image=run.image)
                if audio:
                    result = process_audio(run.recording(), settings, speech_key, cleanup_key, snapshot, run.preference)
                else:
                    result = process_text(run.raw, settings, cleanup_key, snapshot, run.preference)
                self.messages.put(("retry_result", replace(run, raw=result.raw, text=result.text,
                                                           status=result.warning or "Retry completed")))
            except (ProviderError, ValueError):
                self.messages.put(("error", "Retry failed. The saved run is still available."))
        threading.Thread(target=retry, daemon=True).start()

    def request_start(self, mode, target, manual=False, ask=False):
        if self.pending_start is not None:
            return
        self.hold_binding = self.shortcuts.get("edit_hold" if manual else "hold")
        self.toggle_binding = self.shortcuts.get("edit_toggle" if manual else "toggle")
        minimum_delay = 150 if mode == "hold" and self.hold_binding and not self.hold_binding.key else 0
        delay = max(self.settings.start_delay, minimum_delay)
        if delay:
            self.pending_mode = mode
            self.pending_start = self.root.after(delay, self.start, mode, target, manual, False, ask)
        else:
            self.start(mode, target, manual, ask=ask)

    def cancel_start(self):
        if self.pending_start is not None:
            self.root.after_cancel(self.pending_start)
        self.pending_start = self.pending_mode = None

    def cancel_modifier_hold(self):
        if self.pending_mode == "hold" and self.hold_binding and not self.hold_binding.key:
            self.cancel_start()
            return
        if self.recorder is None or self.mode != "hold" or not self.hold_binding or self.hold_binding.key:
            return
        for timer in (self.timer, self.release_timer):
            if timer is not None:
                self.root.after_cancel(timer)
        self.timer = self.release_timer = None
        recorder, self.recorder = self.recorder, None
        self.mode = None
        self.session = None
        self.writer_target = self.original_control = None
        self.microphone.detach(recorder)
        if recorder.realtime:
            recorder.realtime.cancel()
        try:
            recorder.stop()
        except sd.PortAudioError:
            pass
        self.audio_mute.end()
        self.overlay.hide()
        self.set_status("Ready to dictate", "Modifier-only dictation was cancelled by another key.")

    def start(self, mode, target, manual=False, local_test=False, ask=False):
        self.pending_start = self.pending_mode = None
        if self.watcher:
            self.watcher.stop()
        if mode == "hold" and (not self.hold_binding or not self.hold_binding.pressed()):
            return
        settings = replace(self.settings)
        settings.edit_mode = settings.edit_mode and (settings.edit_style == "Automatic" or manual)
        if self.setup_testing is not None or local_test:
            settings = replace(settings, context=False, vision_context=False, edit_mode=False,
                               voice_routing=False, press_enter=False, original_field=False)
        elif ask:  # The selection is what the request is about; the draft is shown before anything is inserted.
            settings = replace(settings, edit_mode=True, edit_style="Automatic", voice_routing=False, press_enter=False,
                               original_field=False)
        try:
            settings.validate()
        except ValueError as error:
            self.set_status("Settings need attention", str(error))
            return
        speech_key, cleanup_key = [key.get().strip() for key in self.keys]
        if settings.transcription_url == "https://api.groq.com/openai/v1" and not speech_key:
            self.set_status("API key required", "Enter your Groq API key on the Providers page.")
            self.show()
            self.tabs.select(self.providers_page)
            return
        if settings.cleanup_url == settings.transcription_url and not cleanup_key:
            cleanup_key = speech_key
        self.writer_target = None
        if not local_test and target is None and self.writer_focused():
            self.snapshot = self.writer_snapshot(settings)
        else:
            self.snapshot = capture(target, retain_control=settings.original_field)
        self.original_control = self.snapshot.control
        app, title = window_metadata(target)
        self.snapshot = replace(self.snapshot, control=None, title=title, place=place(app, title))
        if self.snapshot.password:
            self.set_status("Protected field", "Dictation is disabled in password fields.")
            return
        try:
            self.recorder = self.microphone.start(
                settings.microphone,
                settings.max_audio_mb * 1_000_000,
                auto_endpoint=getattr(settings, "auto_endpoint", False) and mode in ("toggle", "locked"),
            )
        except (sd.PortAudioError, ValueError):
            self.writer_target = None
            self.original_control = None
            self.set_status("Microphone unavailable", "Check the selected microphone and Windows microphone access.")
            return
        self.mode = mode
        self.local_test_active = local_test
        context_task = None
        if not self.writer_target and (settings.context or settings.vision_context or settings.edit_mode or settings.original_field):
            context_task = ContextTask(self.snapshot, settings, cleanup_key)
        # Groq has no realtime transcription socket, so connecting would only fail.
        use_whisperflow = getattr(settings, "stt_protocol", "openai") == "whisperflow"
        realtime = settings.realtime_streaming and urlsplit(settings.transcription_url).hostname != "api.groq.com"
        self.ahead = None
        if use_whisperflow and (self.snapshot.identity or self.writer_target or not target):
            session = WhisperFlowSession(
                settings.transcription_url, speech_key, settings.transcription_model,
                settings.transcription_language, dictionary.spelling_hint(settings.vocabulary),
                self.recorder.rate, lambda text: self.messages.put(("partial", text)),
            )
            self.microphone.attach_realtime(self.recorder, session)
        elif realtime and (self.snapshot.identity or self.writer_target or not target):
            session = RealtimeSession(settings.transcription_url, speech_key, settings.realtime_model,
                                      settings.transcription_language, self.recorder.rate,
                                      lambda text: self.messages.put(("partial", text)))
            self.microphone.attach_realtime(self.recorder, session)
        else:
            def transcribe_ahead(audio, previous):
                if context_task is not None and context_task.resolve().password:
                    raise ProviderError("The original field is protected.")
                return speech_to_text(audio, settings, speech_key, previous)
            self.ahead = AheadTranscriber(self.recorder, transcribe_ahead)
        for url in {settings.transcription_url, settings.cleanup_url}:
            threading.Thread(target=CONNECTIONS.warm, args=(url,), daemon=True).start()
        if settings.mute_audio:
            self.audio_mute.begin()
        elif settings.alert_sounds:
            alert(settings.alert_volume)
        self.session = (settings, speech_key, cleanup_key, self.snapshot,
                        settings.hold_cleanup if mode == "hold" else settings.toggle_cleanup, bool(self.writer_target),
                        context_task, self.ahead, ask)
        self.snapshot = Snapshot()
        self.set_status("Recording", "Speak naturally. Click Stop recording when finished." if local_test else
                        "Say what you need, then press the Ask Notype shortcut again." if ask else
                        "Release the hold shortcut or press toggle to finish.", "recording")
        self.overlay.show(target, settings)

    def hold(self, target, manual=False):
        if self.processing:
            return
        if self.release_timer is not None:
            self.root.after_cancel(self.release_timer)
            self.release_timer = None
            self.mode = "locked"
            self.set_status("Recording locked", "Press the hold or toggle shortcut again to finish.", "recording")
        elif self.recorder is None:
            self.request_start("hold", target, manual)
        elif self.mode == "locked":
            self.finish()

    def toggle(self, target, manual=False):
        if self.processing:
            return
        if self.pending_start is not None:
            self.cancel_start()
            return
        if self.recorder is None:
            self.request_start("toggle", target, manual)
        elif self.mode == "hold":
            self.mode = "locked"
            if self.release_timer is not None:
                self.root.after_cancel(self.release_timer)
                self.release_timer = None
            self.set_status("Recording locked", "Press toggle or hold again to finish.", "recording")
        else:
            self.finish()

    def ask(self, target):
        if self.processing:
            return
        if self.pending_start is not None:
            self.cancel_start()
        elif self.recorder is None:
            self.request_start("toggle", target, ask=True)
        else:
            self.finish()

    def check_hold(self):
        if self.pending_mode == "hold" and (not self.hold_binding or not self.hold_binding.pressed()):
            self.cancel_start()
        if self.recorder is None or self.mode != "hold" or self.release_timer is not None:
            return
        if self.toggle_binding and self.toggle_binding.key and self.toggle_binding.pressed():
            self.toggle(None)
        elif not self.hold_binding or not self.hold_binding.pressed():
            if self.session[0].double_tap:
                self.release_timer = self.root.after(300, self.finish)
            else:
                self.finish()

    def finish(self):
        if self.recorder is None:
            return
        for timer in (self.timer, self.release_timer):
            if timer is not None:
                self.root.after_cancel(timer)
        self.timer = self.release_timer = None
        recorder, self.recorder = self.recorder, None
        self.microphone.detach(recorder)
        self.mode = None
        self.audio_mute.end()
        if self.session[0].alert_sounds:
            alert(self.session[0].alert_volume, ending=True)
        self.processing = True
        self.finished_at = time.perf_counter()
        self.set_status("Transcribing", "Processing your recording…", "processing")
        self.overlay.process()
        threading.Thread(target=self.process, args=(recorder, *self.session), daemon=True).start()
        self.session = None

    def process(self, recorder, settings, speech_key, cleanup_key, snapshot, preference, typewriter, context_task, ahead,
                ask=False):
        audio, began = None, snapshot
        try:
            audio = recorder.stop(trim_vad=getattr(settings, "vad_trim_silence", True))
            if context_task is not None:
                snapshot = replace(context_task.resolve(), title=began.title, place=began.place)
            if snapshot.password:
                raise ProviderError("Dictation was cancelled because the original field is protected.")
            if settings.edit_mode and settings.edit_style == "Manual" and not snapshot.selected:
                raise ProviderError("No editable selection could be confirmed for manual Edit Mode.")
            if recorder.overflow:
                raise ProviderError("Microphone input overflowed. Please record again.")
            if len(audio) <= 44:
                raise ProviderError("No audio was captured.")
            if not typewriter:
                snapshot = replace(snapshot, terminal=any(
                    window_metadata(target)[0].lower() in TERMINALS for target in (snapshot.target, focused_target())))
            realtime_text = recorder.realtime.final() if recorder.realtime else ahead.finish()
            if ask:
                raw, action = process_request(audio, settings, speech_key, cleanup_key, snapshot, realtime_text)
                self.messages.put(("run", Run.create(settings, snapshot, preference, raw=raw, text=action.text if action else "",
                                                      status="Asked Notype", audio=audio)))
                self.messages.put(("action", (action, snapshot)))
                self.remember(settings, raw, "", audio, recorder)
                return
            result = process_audio(audio, settings, speech_key, cleanup_key, snapshot, preference,
                                   running_apps() if settings.voice_routing else (), realtime_text, typewriter)
            if recorder.realtime and not realtime_text:
                result = replace(result, warning="Realtime unavailable; used file transcription. " + result.warning)
        except (ProviderError, sd.PortAudioError, ValueError) as error:
            if recorder.realtime:
                recorder.realtime.cancel()
            message = str(error) if isinstance(error, ProviderError) else "Could not finish recording."
            self.messages.put(("run", Run.create(settings, snapshot, preference, raw=getattr(error, "raw", ""),
                                                  status=message, audio=audio)))
            self.messages.put(("error", message))
            return
        self.messages.put(("run", Run.create(settings, snapshot, preference, raw=result.raw, text=result.text,
                                              status=result.warning or "Completed", audio=audio)))
        self.messages.put(("result", result))
        self.remember(settings, result.raw, "" if result.edit else result.text, audio, recorder)

    def remember(self, settings, raw, text, audio, recorder):
        """Update the voice profile. Called once the text has been handed over, so it cannot delay it."""
        if settings.voice_profile:
            try:
                self.profile.heard(raw, (len(audio) - 44) / 2 / recorder.rate, text)
            except OSError:
                pass
            self.messages.put(("profile", None))

    def act(self, action, snapshot):
        """Show what a spoken request led to. Nothing reaches another app without the user's approval."""
        self.processing = False
        self.finished_at = None
        writer_target, self.writer_target = self.writer_target, None
        if action is None or action.kind == "none":
            self.overlay.hide()
            self.set_status("Ready to dictate", action.text if action else "No speech detected.")
            self.overlay.notice("Notype can't do that yet" if action else "No speech", "Try “write…” or “find…”",
                                snapshot.target, self.settings)
            return
        self.overlay.finish()
        if action.kind == "find":
            self.show()
            self.tabs.select(self.runs_page)
            self.run_query.set(action.text)
            found = len(self.filtered_runs)
            self.set_status("Search finished", f"{found} {'dictation mentions' if found == 1 else 'dictations mention'} “{action.text}”.")
            if not found and not self.settings.save_history:
                self.run_status.set("Nothing found. Only this session is searched while saved history is off (Advanced).")
            return
        self.close_preview()
        self.last_text = action.text
        shortcut = "" if self.settings.paste.casefold() == "disabled" else self.settings.paste

        def insert(text):
            self.processing, self.last_text = True, text
            self.writer_target = writer_target
            if snapshot.target:
                activate_window(snapshot.target[0])
            self.root.after(120, self.insert, Result(text, text, Snapshot(snapshot.target)))
        self.preview = Preview(self.root, action.text, shortcut, self.beside_overlay, insert)
        self.set_status("Draft ready", "Check it, then insert it. Nothing has been sent.")

    def beside_overlay(self, width, height):
        overlay = self.overlay
        if overlay.width <= 1:
            return (self.root.winfo_screenwidth() - width) // 2, px(60)
        x = overlay.x + (overlay.width - width) // 2
        return x, overlay.y + px(52) if overlay.notch else overlay.y + overlay.height - height - px(16)

    def close_preview(self):
        """Close an open draft and return its text as edited."""
        text = ""
        if self.preview and self.preview.window:
            text = self.preview.content()
            self.preview.close()
        self.preview = None
        return text

    def insert(self, result, attempts=25):
        if not modifiers_released() and attempts:
            self.root.after(40, self.insert, result, attempts - 1)
            return
        text, warning = result.text, result.warning
        moved = False
        snapshot, edit, original_field = result.snapshot, result.edit, result.original_field
        previous = None
        if result.route:
            self.writer_target = None
            self.original_control = None
            if result.route.google:
                sent = webbrowser.open("https://www.google.com/search?q=" + quote_plus(text))
                self.set_status("Search ready", "Opened Google search." if sent else "Copy the query to your browser.")
                self.overlay.finish(sent, "Not opened")
                self.processing = False
                return
            target = activate_app(result.route.app)
            target = insertion_target(Snapshot(), False, False) if target else None
            original_field = False
        else:
            # Text belongs where it was spoken. Edits and the original-field mode have stricter checks of their own.
            moved = not self.writer_target and not edit and not original_field and strayed(snapshot)
            target = None if self.writer_target or moved else insertion_target(snapshot, edit, original_field)
            if not target and original_field and (not snapshot.native or result.submit):
                target, previous = reactivate_original(snapshot, self.original_control, edit)
        self.original_control = None
        if not text and result.submit and not self.writer_target:
            sent = press_enter(target)
            self.set_status("Ready to dictate", "Enter sent." if sent else "Could not confirm the target for Enter.")
            self.overlay.finish(sent, "Enter not sent")
            self.processing = False
            if previous:
                self.root.after(150, restore_window, previous, target)
            return
        if self.writer_target:
            sent = self.write_to_desk(text + ("\n" if result.submit else ""), result.pieces)
            self.writer_target = None
        elif snapshot.native and (original_field or (edit and target == snapshot.target)):
            sent = replace_native(snapshot.target, snapshot.native, text)
            if sent and self.settings.clipboard_history:
                self.clipboard.record(text, self.settings.preserve_clipboard)
        elif target and (self.settings.insertion_method == "Clipboard paste" or self.settings.clipboard_history
                         or not self.settings.preserve_clipboard):
            sent = self.clipboard.paste(text, target, self.settings.preserve_clipboard, self.settings.clipboard_history)
        elif target and ("\n" in text or "\r" in text):
            native = native_field(target)
            if native:
                sent = replace_native(target, native[0], text)
            elif self.settings.insertion_method == "Automatic":
                sent = self.clipboard.paste(text, target, self.settings.preserve_clipboard, self.settings.clipboard_history)
            else:
                sent = False
        else:
            sent = type_text(text, target)
        if sent and result.submit and target:
            if not press_enter(target):
                warning += "Enter was not sent because the active field could not be confirmed. "
        elif sent and result.submit and original_field and not target:
            warning += "Enter was not sent because the original window could not be activated. "
        if previous:
            self.root.after(200, restore_window, previous, target)
        elapsed = f" in {time.perf_counter() - self.finished_at:.1f} s" if self.finished_at else ""
        self.finished_at = None
        if sent and self.settings.learn_corrections and target and not edit and not result.route:
            self.watch_corrections(target, text)
        self.set_status("Dictation ready", warning + (f"Text sent to the active field{elapsed}." if sent else
                        "You moved to another window, so nothing was typed there. Use Paste Again to insert it." if moved else
                        "Insertion could not be confirmed. Use Paste Again or copy the transcript."))
        if sent:
            self.overlay.finish()
        else:
            self.overlay.hide()
            self.overlay.notice("You switched windows" if moved else "Not inserted", "Copy it from Notype" if
                                self.settings.paste.casefold() == "disabled" else f"{self.settings.paste} inserts it here",
                                focused_target(), self.settings)
        self.processing = False

    def paste_again(self):
        if not self.last_text or self.processing or self.recorder is not None:
            return
        self.last_text = self.close_preview() or self.last_text
        self.processing = True
        self.writer_target = None
        if self.writer_focused():
            self.writer_target = self.writer_state()
        self.insert(Result(self.last_text, self.last_text, Snapshot()))

    def watch_corrections(self, target, text):
        """Learn spellings the user fixes in the text Notype just inserted."""
        def report(found):
            self.messages.put(("corrections", (found, target)))
        self.watcher = dictionary.CorrectionWatcher(lambda: field_text(target), text, report)

    def learn(self, found, target=None):
        """Names are learned at once; an ordinary word only when the same fix is made twice."""
        learned = []
        # A pause halfway through a fix can teach half a word; finishing the fix takes it back.
        mistaken = {heard for heard, _, _ in found if heard in self.taught}
        for heard, meant, name in found:
            self.corrected[heard, meant] += 1
            if name or heard in mistaken or self.corrected[heard, meant] >= 2:
                learned.append(meant)
        known = dictionary.terms(self.settings.vocabulary)
        vocabulary = dictionary.learn(self.settings.vocabulary, learned, mistaken)
        if vocabulary == self.settings.vocabulary:
            return
        # Keep words typed on the page but not saved yet.
        shown = dictionary.learn(self.vocabulary.get("1.0", "end-1c"), learned, mistaken)
        settings = replace(self.settings, vocabulary=vocabulary)
        try:
            settings.save()
        except OSError:
            self.detail.set("Could not save the learned spelling.")
            return
        self.settings = settings
        self.vocabulary.delete("1.0", "end")
        self.vocabulary.insert("1.0", shown)
        new = {meant: heard for heard, meant, _ in found if meant in learned and meant not in known}
        if not new:
            return
        self.taught.update(new)
        self.detail.set("Added to your dictionary: " + ", ".join(new) + ".")
        self.overlay.notice("New word added to vocabulary" if len(new) == 1 else "New words added to vocabulary",
                            ", ".join(new), target, settings)
        if settings.voice_profile:
            try:
                self.profile.learned([(heard, meant) for meant, heard in new.items()])
            except OSError:
                pass
            self.messages.put(("profile", None))

    def result(self, result):
        text = result.text
        local_test = self.local_test_active
        self.local_test_active = False
        if self.setup_testing is not None:
            self.setup_testing.set(text or "No speech detected. You can try again.")
            self.overlay.finish(bool(text), "No speech")
            self.processing = False
            self.set_status("Ready to dictate", "Setup test completed.")
            return
        if not text:
            if result.submit:
                self.insert(result)
                return
            self.writer_target = None
            self.original_control = None
            self.overlay.finish(False, "No speech")
            self.set_status("Ready to dictate", "No speech detected.")
            self.processing = False
            return
        self.last_text = text
        self.history.insert(0, text)
        self.history = self.history[:20]
        self.history_list.delete(0, "end")
        for transcript in self.history:
            self.history_list.insert("end", transcript.replace("\n", " ")[:90])
        self.transcript.delete("1.0", "end")
        self.transcript.insert("1.0", text)
        if local_test:
            self.overlay.finish()
            self.processing = False
            self.set_status("Test completed", result.warning or "Your transcript is ready to copy. Try the global shortcut in another app.")
            return
        self.insert(result)

    def poll(self):
        if self.instance and self.instance.show_requested():
            self.show()
        while True:
            try:
                event, data = self.messages.get_nowait()
            except queue.Empty:
                break
            if event == "toggle":
                self.toggle(data)
            elif event == "hold":
                self.hold(data)
            elif event == "edit_hold":
                self.hold(data, True)
            elif event == "edit_toggle":
                self.toggle(data, True)
            elif event == "paste":
                self.paste_again()
            elif event == "ask":
                self.ask(data)
            elif event == "action":
                self.act(*data)
            elif event == "shortcut_interference":
                self.cancel_modifier_hold()
            elif event == "hotkey_error":
                self.set_status("Shortcut unavailable", f"The {data} shortcut is in use. Change it in General settings.")
            elif event == "error":
                self.overlay.finish(False, "Didn't work")
                self.local_test_active = False
                if self.setup_testing is not None:
                    self.setup_testing.set(data)
                self.set_status("Dictation failed", data)
                self.processing = False
                self.writer_target = None
                self.original_control = None
            elif event == "corrections":
                self.learn(*data)
            elif event == "profile":
                if self.tabs.current == self.voice_page:
                    self.refresh_profile()
            elif event == "result":
                self.result(data)
            elif event == "run":
                try:
                    self.runlog.put(data)
                    self.refresh_runs()
                except (OSError, sqlite3.Error):
                    self.detail.set("Run history could not be saved locally.")
            elif event == "retry_result":
                try:
                    if any(run.id == data.id for run in self.runlog.items):
                        self.runlog.put(data)
                        self.refresh_runs()
                        self.last_text = data.text
                        self.transcript.delete("1.0", "end")
                        self.transcript.insert("1.0", data.text)
                        self.set_status("Retry complete", "Result is available through Paste Again.")
                except (OSError, sqlite3.Error):
                    self.set_status("Retry complete", "Unable to update the saved run.")
                self.processing = False
            elif event == "partial" and self.recorder is not None:
                self.detail.set(data[-240:])
            elif event == "models":
                group, available = data
                names = ("transcription_model", "realtime_model") if group == "speech" else (
                    "cleanup_model", "fallback_model", "context_model")
                for name in names:
                    self.model_widgets[name].configure(values=available)
                messagebox.showinfo("Notype", f"Provider connected. {len(available)} models available.")
            elif event == "models_error":
                messagebox.showerror("Notype", "Could not validate the provider. Check the API key and URL.")
            elif event == "playback_error":
                self.stop_playback()
                messagebox.showerror("Notype", "Could not play the retained recording.")
            elif event == "update":
                self.update_dialog(*data)
            elif event == "update_error":
                messagebox.showinfo("Notype", "A verified Windows update could not be downloaded. Visit the official releases page.")
            elif event == "downloaded_update":
                release, path = data
                if messagebox.askyesno("Notype", "The signed update is verified. Install it and restart Notype?"):
                    try:
                        install_download(path, release)
                        self.close()
                        return
                    except (OSError, ValueError):
                        messagebox.showerror("Notype", "The update could not be installed safely.")
            elif event == "show":
                self.show()
            elif event == "show_settings":
                self.show()
                self.tabs.select(self.general_page)
            elif event == "copy_latest":
                if self.last_text:
                    self.root.clipboard_clear()
                    self.root.clipboard_append(self.last_text)
            elif event == "quit":
                self.close()
                return
        self.check_hold()
        if self.recorder is not None and (self.recorder.limited or getattr(self.recorder, "endpoint_triggered", False)):
            self.finish()
        self.update_playback()
        self.overlay.tick(self.recorder)
        if self.wave.winfo_viewable():
            self.wave.draw(self.state, self.recorder.level if self.recorder is not None else 0)
        self.root.after(15 if self.overlay.visible or self.overlay.notices or self.state != "ready" else 40, self.poll)

    def close(self):
        self.stop_playback()
        self.save_about()
        self.close_preview()
        if self.watcher:
            self.watcher.stop()
        self.typewriter.close()
        self.clipboard.close()
        self.overlay.close()
        self.hotkey.close()
        self.tray.stop()
        self.tabs.flow.finish()
        self.audio_mute.end()
        if self.instance:
            self.instance.close()
        try:
            self.microphone.close()
        except sd.PortAudioError:
            pass
        self.root.destroy()


if __name__ == "__main__":
    if "--self-test" in sys.argv:
        import traceback
        from pathlib import Path
        from smoke import desktop_smoke
        log = os.environ.get("NOTYPE_SELF_TEST_LOG")
        try:
            desktop_smoke(Notype)
        except Exception:
            if log:
                Path(log).write_text(traceback.format_exc(), encoding="utf-8")
                sys.exit(1)
            raise
        if log:
            Path(log).write_text("Synthetic desktop smoke test passed.\n", encoding="utf-8")
        sys.exit(0)
    instance = SingleInstance()
    if instance.already_running:
        instance.close()
    else:
        theme.enable_dpi()
        register_fonts()
        window = tk.Tk()
        window.withdraw()  # Stay hidden until the first page is laid out, so it never appears half drawn.
        notype = Notype(window, instance)
        window.update_idletasks()
        if "--background" not in sys.argv:
            notype.show()
            if not notype.settings.completed_setup:
                window.after(80, lambda: setattr(notype, "onboarding", Onboarding(notype)))
        if notype.settings.auto_update_checks:
            window.after(1800, notype.check_update)
        if os.environ.pop("NOTYPE_UPDATE_FAILED", None):
            notype.detail.set("The previous update could not be installed. Your existing build is still available.")
        window.mainloop()
