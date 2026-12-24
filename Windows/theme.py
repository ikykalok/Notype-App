"""Notype's paper-and-ink look for Tk: palette, ttk styles, shared widgets and motion."""

import ctypes as ct
from ctypes import wintypes as wt
import math
import time
import tkinter as tk
from tkinter import ttk
from tkinter.font import Font

from PIL import Image, ImageDraw, ImageTk

CREAM = "#ece7dc"
PANEL = "#e2dccf"
CARD = "#f6f2ea"
FIELD = "#fdfbf6"
LINE = "#d6cfc1"
INK = "#2a2825"
SOFT = "#655e52"
GREEN = "#034f46"
RED = "#c95a50"
AMBER = "#bf912f"

SURFACES = {"": CREAM, "Card.": CARD, "Panel.": PANEL}
SANS, SERIF, TYPE, ICONS = "Figtree", "EB Garamond", "Special Elite", "Segoe MDL2 Assets"
scale = 1.0
user32 = ct.WinDLL("user32")
user32.GetAncestor.argtypes = [wt.HWND, wt.UINT]
user32.GetAncestor.restype = wt.HWND


def enable_dpi():
    """Draw at native resolution instead of letting Windows stretch the window. Call before Tk starts."""
    try:
        ct.WinDLL("shcore").SetProcessDpiAwareness(1)
    except (OSError, AttributeError):
        pass


def motion_enabled():
    """Follow Windows' "Animation effects" accessibility setting."""
    enabled = ct.c_int(1)
    user32.SystemParametersInfoW(0x1042, 0, ct.byref(enabled), 0)  # SPI_GETCLIENTAREAANIMATION
    return bool(enabled.value)


def dress(window):
    """Give a window's title bar Notype's paper color (Windows 11; ignored elsewhere)."""
    frame = user32.GetAncestor(window.winfo_id(), 2)
    for attribute, color in ((35, PANEL), (36, INK), (34, LINE)):  # Caption, text and border
        value = ct.c_int(int.from_bytes(bytes.fromhex(color[1:]), "little"))
        ct.WinDLL("dwmapi").DwmSetWindowAttribute(wt.HWND(frame), attribute, ct.byref(value), 4)


def px(*values):
    scaled = tuple(round(value * scale) for value in values)
    return scaled[0] if len(scaled) == 1 else scaled


def size_window(window, size, minimum):
    """Apply a scaled size that still fits the screen at high display scaling."""
    room = window.winfo_screenwidth() - px(20), window.winfo_screenheight() - px(80)
    window.geometry("{}x{}".format(*map(min, px(*size), room)))
    window.minsize(*map(min, px(*minimum), room))


def ease(progress):
    return 1 - (1 - progress) ** 3


def mix(first, second, amount):
    pairs = zip(bytes.fromhex(first[1:]), bytes.fromhex(second[1:]))
    return "#" + "".join(f"{round(a + (b - a) * amount):02x}" for a, b in pairs)


def animate(widget, milliseconds, step, done=None):
    """Run step(0..1) on Tk's timer. Never touches focus. Returns a function that cancels it."""
    root, start, alive = widget._root(), time.perf_counter(), [True]

    def tick():
        if not alive[0] or not widget.winfo_exists():
            return
        progress = min(1.0, (time.perf_counter() - start) * 1000 / milliseconds) if motion_enabled() else 1.0
        step(ease(progress))
        if progress < 1:
            root.after(12, tick)
        elif done:
            done()

    tick()
    return lambda: alive.__setitem__(0, False)


def rounded(width, height, radius, fill, outline=None, line=1):
    """An antialiased rounded rectangle, sized in physical pixels."""
    image = Image.new("RGBA", (width * 4, height * 4))
    ImageDraw.Draw(image).rounded_rectangle((0, 0, width * 4 - 1, height * 4 - 1), radius * 4, fill, outline,
                                            line * 4 if outline else 0)
    return image.resize((width, height), Image.Resampling.LANCZOS)


def flatten(image, ground):
    """Tk redraws opaque images many times faster than translucent ones, so bake in the surface behind them."""
    flat = Image.new("RGB", image.size, ground)
    flat.paste(image, mask=image.getchannel("A"))
    return flat


def on_card(parent):
    """The style prefix that matches the surface a widget sits on."""
    if isinstance(parent, Card):
        return "Card."
    try:
        style = str(parent.cget("style"))
    except tk.TclError:
        return ""
    return "Card." if "Card" in style or "Inner" in style else "Panel." if "Panel" in style else ""


def apply(root):
    global scale
    scale = root.winfo_fpixels("1i") / 96
    root.theme = {}
    root.configure(background=CREAM)
    root.update_idletasks()
    dress(root)
    root.bind_class("Toplevel", "<Map>", lambda event: dress(event.widget), add="+")
    style = ttk.Style(root)
    style.theme_use("clam")
    photos = root.theme.setdefault("photos", [])

    def photo(image, ground):
        photos.append(ImageTk.PhotoImage(flatten(image, ground), master=root))
        return photos[-1]

    def box(name, ground, radius, fill, outline=None, states=(), line=None):
        """A stretchable rounded surface. Fewer image tiles draw faster: a fixed line height needs only three."""
        width, height = px(radius) * 2 + px(280), px(line) if line else px(radius) * 2 + px(200)

        def draw(face, edge, thickness=1):
            return photo(rounded(width, height, px(radius), face, edge, px(thickness)), ground)
        style.element_create(name, "image", draw(fill, outline), *((*state, draw(*colors)) for state, colors in states),
                             border=(px(radius), 0) if line else px(radius), padding=px(2), sticky="ew" if line else "nsew",
                             width=px(radius) * 2, height=height if line else px(radius) * 2)

    style.configure(".", background=CREAM, foreground=INK, font=(SANS, 10), borderwidth=0, focuscolor=GREEN,
                    troughcolor=PANEL, fieldbackground=FIELD, insertcolor=GREEN, selectbackground=GREEN,
                    selectforeground=FIELD)

    # Surfaces
    box("Card.surface", CREAM, 12, CARD, LINE)
    for prefix, ground in SURFACES.items():
        box(prefix + "Field.line", ground, 8, FIELD, LINE, [(("focus",), (FIELD, GREEN, 1.5))], 30)
    box("Field.surface", CREAM, 8, FIELD, LINE, [(("focus",), (FIELD, GREEN, 1.5))])
    style.layout("Card.TFrame", [("Card.surface", {"sticky": "nsew"})])
    style.layout("Field.TFrame", [("Field.surface", {"sticky": "nsew"})])
    style.configure("Inner.TFrame", background=CARD)
    style.configure("Panel.TFrame", background=PANEL)
    style.configure("Line.TFrame", background=LINE)
    corner = rounded(px(24), px(24), px(12), CARD, LINE, px(1))
    half = px(12)
    root.theme["corners"] = [photo(corner.crop((x, y, x + half, y + half)), CREAM) for x in (0, half) for y in (0, half)]
    root.theme["key"] = {}

    # Text
    for name, font, color in (("TLabel", (SANS, 10), INK), ("Hint.TLabel", (SANS, 9), SOFT),
                              ("Title.TLabel", (SERIF, 25, "bold"), GREEN), ("Heading.TLabel", (SERIF, 15, "bold"), INK),
                              ("Status.TLabel", (SERIF, 22, "bold"), GREEN)):
        style.configure(name, font=font, foreground=color, background=CREAM)
        style.configure("Card." + name, font=font, foreground=color, background=CARD)
        style.configure("Panel." + name, font=font, foreground=color, background=PANEL)

    # Buttons
    for name, fill, outline, hover, pressed, color in (
            ("", FIELD, LINE, "#ffffff", PANEL, INK),
            ("Primary.", GREEN, GREEN, "#0b6258", "#023c35", FIELD),
            ("Danger.", FIELD, LINE, "#fbe9e4", "#f3d5ce", "#a33c33")):
        for prefix, background in SURFACES.items():
            box(prefix + name + "Pill", background, 15, fill, outline, [
                (("disabled",), (PANEL, PANEL)), (("pressed",), (pressed, outline)),
                (("focus",), (hover, AMBER if name == "Primary." else GREEN, 2)),
                (("active",), (hover, mix(outline, INK, .25)))], 30)
            style.layout(prefix + name + "TButton", [(prefix + name + "Pill", {"sticky": "nsew", "children": [
                ("Button.padding", {"sticky": "nsew", "children": [("Button.label", {"sticky": "nsew"})]})]})])
            style.configure(prefix + name + "TButton", background=background, foreground=color, width=0, anchor="center",
                            padding=px(12, 4), font=(SANS, 10, "bold") if name == "Primary." else (SANS, 10))
            style.map(prefix + name + "TButton", foreground=[("disabled", "#8d8577")], background=[])

    # Fields
    chevron = Image.new("RGBA", (88, 64))  # The spare width is the right margin; Tk would tile a narrower image.
    ImageDraw.Draw(chevron).line((16, 25, 32, 41, 48, 25), fill=SOFT, width=6, joint="curve")
    style.element_create("Chevron.downarrow", "image", photo(chevron.resize(px(22, 16), Image.Resampling.LANCZOS), FIELD))
    for widget, prefix, extra in (
            ("TEntry", "Entry", []),
            ("TCombobox", "Combobox", [("Chevron.downarrow", {"side": "right", "sticky": ""})]),
            ("TSpinbox", "Spinbox", [("null", {"side": "right", "sticky": "", "children": [
                ("Spinbox.uparrow", {"side": "top", "sticky": "e"}),
                ("Spinbox.downarrow", {"side": "bottom", "sticky": "e"})]})])):
        inner = (f"{prefix}.padding", {"sticky": "nsew", "children": [(f"{prefix}.textarea", {"sticky": "nsew"})]})
        for surface, background in SURFACES.items():
            name = surface + widget
            style.layout(name, [(surface + "Field.line", {"sticky": "nsew", "children": [*extra, inner]})])
            style.configure(name, background=background, foreground=INK, padding=px(7, 4))
            style.map(name, background=[], fieldbackground=[], foreground=[("disabled", SOFT)],
                      selectbackground=[("readonly", FIELD)], selectforeground=[("readonly", INK)])
    for name in ("TSpinbox", "Card.TSpinbox"):
        style.configure(name, arrowsize=px(9), arrowcolor=SOFT, bordercolor=FIELD, lightcolor=FIELD, darkcolor=FIELD)
        style.map(name, arrowcolor=[])
    style.layout("Bare.TEntry", [("Entry.padding", {"sticky": "nsew", "children": [("Entry.textarea", {"sticky": "nsew"})]})])
    style.configure("Bare.TEntry", background=FIELD, padding=0)
    for option, value in (("background", FIELD), ("foreground", INK), ("selectBackground", GREEN),
                          ("selectForeground", FIELD), ("borderWidth", px(5)), ("relief", "flat"), ("font", (SANS, 10))):
        root.option_add(f"*TCombobox*Listbox.{option}", value)
    for option, value in (("background", FIELD), ("foreground", INK), ("activeBackground", GREEN),
                          ("activeForeground", FIELD), ("font", (SANS, 10))):
        root.option_add(f"*Menu.{option}", value)
    for name in ("TCombobox", "TSpinbox"):
        root.unbind_class(name, "<MouseWheel>")  # Scrolling a page must not change the setting under the pointer.

    # Switches: one image per animation step, with and without the keyboard focus ring.
    width, height = px(38, 22)
    root.theme["switch"] = {}
    for prefix, ground in SURFACES.items():
        for ring in (False, True):
            frames = root.theme["switch"][prefix, ring] = []
            for step in range(9):
                image = rounded(width + px(6), height + px(6), height // 2 + px(3), ground, GREEN if ring else None, px(1.5))
                image.alpha_composite(rounded(width, height, height // 2, mix("#bdb5a5", GREEN, step / 8)), px(3, 3))
                size = height - px(6)
                image.alpha_composite(rounded(size, size, size // 2, "#ffffff"),
                                      (px(6) + round((width - height) * step / 8), px(6)))
                frames.append(photo(image, ground))
        name = prefix + "Switch.TCheckbutton"
        style.layout(name, [("Checkbutton.label", {"sticky": "nsew"})])
        style.configure(name, background=ground)
        style.map(name, background=[])

    # Scrollbars and sliders
    thumb = px(6)
    for prefix, ground in (("", CREAM), ("Field.", FIELD)):
        def bar(color):
            image = Image.new("RGBA", (thumb + px(6), px(96)))
            image.alpha_composite(rounded(thumb, px(96), thumb // 2, color), (px(3), 0))
            return photo(image, ground)
        style.element_create(prefix + "Slim.thumb", "image", bar("#c3bba9"), ("pressed", bar(GREEN)),
                             ("active", bar("#a39a87")), border=(0, px(4)), sticky="ns", height=px(24))
        name = prefix + "Vertical.TScrollbar"
        style.layout(name, [("Vertical.Scrollbar.trough", {"sticky": "ns", "children": [
            (prefix + "Slim.thumb", {"sticky": "nsew"})]})])
        style.configure(name, background=ground, troughcolor=ground, bordercolor=ground, lightcolor=ground, darkcolor=ground)
        style.map(name, background=[])
    trough = Image.new("RGBA", px(96, 18))
    trough.alpha_composite(rounded(px(96), px(4), px(2), "#c9c1b1"), (0, px(7)))
    for prefix, ground in SURFACES.items():
        style.element_create(prefix + "Slim.trough", "image", photo(trough, ground), border=(px(3), 0), sticky="ew", width=px(8))
        knobs = [photo(rounded(px(16), px(16), px(8), color), ground) for color in (GREEN, "#0b6258")]
        style.element_create(prefix + "Slim.slider", "image", knobs[0], ("active", knobs[1]), sticky="")
        name = prefix + "Horizontal.TScale"
        style.layout(name, [(prefix + "Slim.trough", {"sticky": "ew", "children": [
            (prefix + "Slim.slider", {"side": "left", "sticky": ""})]})])
        style.configure(name, background=ground)
        style.map(name, background=[])
    return style


def label(parent, text="", kind="", **options):
    return ttk.Label(parent, text=text, style=on_card(parent) + kind + "TLabel", **options)


def wrapped(parent, text="", kind="", **options):
    """A label that rewraps to whatever width it is given; pack it with fill="x"."""
    widget = label(parent, text, kind, justify="left", **options)
    width = [0]

    def rewrap(event):
        if event.width != width[0] and event.width > px(80):
            width[0] = event.width
            widget.configure(wraplength=event.width)
    widget.bind("<Configure>", rewrap)
    return widget


def button(parent, text, command, kind="", **options):
    return ttk.Button(parent, text=text, command=command, style=on_card(parent) + kind + "TButton", **options)


def combobox(parent, variable, values, **options):
    return ttk.Combobox(parent, textvariable=variable, values=values, style=on_card(parent) + "TCombobox",
                        font=(SANS, 10), **options)


def entry(parent, variable, **options):
    return ttk.Entry(parent, textvariable=variable, style=on_card(parent) + "TEntry", font=(SANS, 10), **options)


def field(parent, padding=(10, 8)):
    """A rounded paper field that shows a focus ring for the Text, Listbox or Entry inside it."""
    frame = ttk.Frame(parent, style="Field.TFrame", padding=px(*padding))
    frame.bind_class(str(frame), "<FocusIn>", lambda _event: frame.state(["focus"]))
    frame.bind_class(str(frame), "<FocusOut>", lambda _event: frame.state(["!focus"]))
    return frame


def inside(frame, widget):
    widget.bindtags((*widget.bindtags(), str(frame)))
    widget.pack(side="left", fill="both", expand=True)
    return widget


def scrolled(frame, widget):
    bar = ttk.Scrollbar(frame, command=widget.yview, style="Field.Vertical.TScrollbar")

    def update(first, last):
        # Placed over the edge, so appearing never changes the layout.
        if float(first) > 0 or float(last) < 1:
            bar.place(relx=1, rely=0, relheight=1, anchor="ne")
        else:
            bar.place_forget()
        bar.set(first, last)
    widget.configure(yscrollcommand=update)
    return inside(frame, widget)


def text(parent, height, font=(SANS, 11), **options):
    """Return a Text whose rounded frame is widget.master; pack the frame."""
    frame = field(parent)
    return scrolled(frame, tk.Text(frame, height=height, wrap="word", font=font, background=FIELD, foreground=INK,
                                   insertbackground=GREEN, selectbackground=GREEN, selectforeground=FIELD, relief="flat",
                                   borderwidth=0, highlightthickness=0, spacing3=px(2), **options))


def listbox(parent, height, **options):
    frame = field(parent)
    settings = dict(background=FIELD, foreground=INK, selectbackground=GREEN, selectforeground=FIELD, font=(SANS, 10),
                    relief="flat", borderwidth=0, highlightthickness=0, activestyle="none", exportselection=False)
    return scrolled(frame, tk.Listbox(frame, height=height, **{**settings, **options}))


def search(parent, variable, **options):
    frame = field(parent, (10, 6))
    ttk.Label(frame, text="\ue721", font=(ICONS, 9), foreground=SOFT, background=FIELD).pack(side="left", padx=(0, px(8)))
    inside(frame, ttk.Entry(frame, textvariable=variable, style="Bare.TEntry", font=(SANS, 10), **options))
    return frame


def section(parent, title, hint=None):
    """A heading followed by a card of rows."""
    label(parent, title, "Heading.").pack(anchor="w", pady=px(4, 2 if hint else 8))
    if hint:
        wrapped(parent, hint, "Hint.").pack(fill="x", pady=px(0, 8))
    return Card(parent)


def panel(parent):
    """A free-form card."""
    frame = ttk.Frame(parent, style="Card.TFrame", padding=px(2, 6))
    frame.pack(fill="x", pady=px(0, 18))
    return frame


class Card(tk.Canvas):
    """A card of labelled rows drawn on one canvas.

    Windows charges for every child window when a page is shown or scrolled, so only the controls are widgets.
    """

    def __init__(self, parent):
        super().__init__(parent, background=CREAM, highlightthickness=0, borderwidth=0, height=1, width=1)
        self.rows, self.pending = [], None
        self.pack(fill="x", pady=px(0, 18))
        self.bind("<Configure>", lambda _event: self.arrange())
        self.bind("<Button-1>", self.click)

    def row(self, title, hint=None):
        row = Row(self, title, hint)
        self.rows.append(row)
        return row

    def switch(self, title, variable, hint=None):
        row = self.row(title, hint)
        row.control = row.add(Switch(self, variable))

    def click(self, event):
        for row in self.rows:
            if row.top <= event.y < row.bottom and row.control:
                row.control.invoke()

    def arrange(self):
        width = self.winfo_width()
        if width < px(60):
            return
        self.delete("surface")
        y, side = px(6), px(18)
        for index, row in enumerate(self.rows):
            if index:
                self.create_line(side, y, width - side, y, fill=LINE, tags="surface")
            y = row.arrange(y, width, side)
        self.surface(width, y + px(6))

    def surface(self, width, height):
        """The card behind its contents."""
        self.create_rectangle(0, 0, width - 1, height - 1, fill=CARD, outline=LINE, tags=("surface", "back"))
        spots = ((0, 0, "nw"), (0, height, "sw"), (width, 0, "ne"), (width, height, "se"))
        for (x, corner_y, anchor), image in zip(spots, self._root().theme["corners"]):
            self.create_image(x, corner_y, image=image, anchor=anchor, tags=("surface", "corner"))
        self.tag_lower("corner")
        self.tag_lower("back")
        if int(self.cget("height")) != height:
            self.configure(height=height)


class Row:
    def __init__(self, card, title, hint):
        self.card, self.controls, self.control = card, [], None
        self.top = self.bottom = 0
        self.title = card.create_text(0, 0, text=title, font=(SANS, 10), fill=INK, anchor="nw")
        self.hint = card.create_text(0, 0, text=hint, font=(SANS, 9), fill=SOFT, anchor="nw") if hint else None

    def add(self, widget):
        """Place a control at the right edge; later ones go to its left."""
        self.controls.append((widget, self.card.create_window(0, 0, window=widget, anchor="e")))
        return widget

    def arrange(self, y, width, side):
        card, right, tall = self.card, width - side, 0
        for widget, _item in self.controls:
            right -= widget.winfo_reqwidth() + px(8)
            tall = max(tall, widget.winfo_reqheight())
        words = 0
        for item in filter(None, (self.title, self.hint)):
            card.itemconfigure(item, width=max(px(90), right - side - px(8)))
            box = card.bbox(item)
            words += box[3] - box[1] + (px(1) if words else 0)
        self.top, self.bottom = y, y + max(words + px(16), tall + px(12), px(42))
        middle, place = (self.top + self.bottom) // 2, y + (self.bottom - y - words) // 2
        for item in filter(None, (self.title, self.hint)):
            card.coords(item, side, place)
            box = card.bbox(item)
            place += box[3] - box[1] + px(1)
        x = width - side
        for widget, item in self.controls:
            card.coords(item, x, middle)
            x -= widget.winfo_reqwidth() + px(8)
        return self.bottom


class Switch(ttk.Checkbutton):
    """A keyboard-accessible checkbutton drawn as a sliding switch."""

    def __init__(self, parent, variable):
        self.frames, self.surface, self.ring = parent._root().theme["switch"], on_card(parent), False
        self.position = 8 if variable.get() else 0
        super().__init__(parent, variable=variable, style=self.surface + "Switch.TCheckbutton")
        self.paint()
        self.variable, self.cancel = variable, None
        self.trace = variable.trace_add("write", self.slide)
        self.bind("<FocusIn>", lambda _event: self.paint(True))
        self.bind("<FocusOut>", lambda _event: self.paint(False))

    def paint(self, ring=None):
        self.ring = self.ring if ring is None else ring
        self.configure(image=self.frames[self.surface, self.ring][self.position])

    def slide(self, *_):
        if self.cancel:
            self.cancel()
        start, end = self.position, 8 if self.variable.get() else 0

        def step(progress):
            self.position = round(start + (end - start) * progress)
            self.paint()
        self.cancel = animate(self, 150, step)

    def destroy(self):
        self.variable.trace_remove("write", self.trace)
        super().destroy()


class Keycaps(tk.Canvas):
    def __init__(self, parent, shortcut):
        super().__init__(parent, background=CARD, highlightthickness=0, borderwidth=0, height=px(26))
        self.font = Font(self, family="Courier New", size=9, weight="bold")
        self.show(shortcut)

    def show(self, shortcut):
        self.delete("all")
        x, cache = 0, self._root().theme["key"]
        for part in shortcut.split("+"):
            width = self.font.measure(part) + px(16)
            if width not in cache:
                cap = rounded(width, px(26), px(6), "#c4bcab")
                cap.alpha_composite(rounded(width - px(2), px(23), px(5), FIELD), px(1, 1))
                cache[width] = ImageTk.PhotoImage(flatten(cap, CARD), master=self._root())
            self.create_image(x, 0, image=cache[width], anchor="nw")
            self.create_text(x + width // 2, px(13), text=part, font=self.font, fill=INK)
            x += width + px(4)
        self.configure(width=x - px(4))


class ScrollPage(tk.Canvas):
    """A vertically scrolling page with eased wheel movement."""

    def __init__(self, parent, width=780):
        super().__init__(parent, background=CREAM, highlightthickness=0, borderwidth=0, yscrollincrement=1)
        bar = ttk.Scrollbar(parent, command=self.jump)
        self.configure(yscrollcommand=bar.set)
        bar.pack(side="right", fill="y")
        self.pack(side="left", fill="both", expand=True)
        self.page = ttk.Frame(self, padding=px(28, 4, 20, 8))
        self.target, self.cancel = 0.0, None
        item = self.create_window(0, 0, window=self.page, anchor="nw")
        self.page.bind("<Configure>", lambda _event: self.configure(scrollregion=self.bbox("all")))
        self.bind("<Configure>", lambda event: self.itemconfigure(item, width=min(event.width, px(width))))

    def jump(self, *arguments):
        self.stop()
        self.yview(*arguments)

    def stop(self):
        if self.cancel:
            self.cancel()
        self.cancel = None

    def wheel(self, delta):
        height = max(1, self.page.winfo_height())
        limit = max(0, height - self.winfo_height())
        start = self.canvasy(0)
        origin = self.target if self.cancel else start
        self.target = min(limit, max(0, origin - delta / 120 * px(72)))
        self.stop()
        target = self.target

        def done():
            self.cancel = None
        cancel = animate(self, 180, lambda progress: self.yview_moveto((start + (target - start) * progress) / height), done)
        self.cancel = cancel if start != target and motion_enabled() else None


class Pages(ttk.Frame):
    """Stacked pages, driven by a Navigation list. Hidden pages are unmapped."""

    def __init__(self, parent):
        super().__init__(parent)
        self.items, self.current = [], None
        self.flow = None  # Runs a page change as a transition.
        self.navigation = None
        self.on_select = lambda page: None

    def add(self, page, title, icon):
        self.items.append((page, title, icon))

    def tabs(self):
        return [page for page, _title, _icon in self.items]

    def select(self, page):
        page = self.tabs()[page] if isinstance(page, int) else page
        if page is self.current:
            return
        previous, self.current = self.current, page
        focused = self.focus_get_safe()
        if previous is not None:
            if focused is not None and str(focused).startswith(str(previous) + "."):
                self.navigation.take_focus()  # A hidden editor must not keep receiving keys or dictation.
        self.navigation.move(self.tabs().index(page))

        def change():
            if previous is not None:
                previous.place_forget()
            self.on_select(page)
            page.place(x=0, y=0, relwidth=1, relheight=1)
        if self.flow and previous is not None:
            self.flow.run(self.master, change, 1 if self.tabs().index(page) > self.tabs().index(previous) else -1)
        else:
            change()

    def focus_get_safe(self):
        try:
            return self.focus_get()
        except KeyError:  # Tk's own combobox popups have no Python widget.
            return None


class Navigation(tk.Canvas):
    """The sidebar list. The selection pill glides between pages; arrow keys move it."""

    def __init__(self, parent, pages, width=184, gap_before=()):
        self.pages, self.row = pages, px(38)
        self.tops, top = [], px(4)
        for index in range(len(pages.items)):
            top += px(34) if index in gap_before else 0
            self.tops.append(top)
            top += self.row + px(2)
        super().__init__(parent, width=px(width), height=top + px(4), background=PANEL, highlightthickness=0, borderwidth=0,
                         takefocus=1, cursor="hand2")
        pages.navigation = self
        size = (px(width), self.row, px(11))
        self.images = [ImageTk.PhotoImage(flatten(rounded(*size, *colors), PANEL), master=parent) for colors in (
            (mix(PANEL, INK, .07),), (GREEN,), (GREEN, AMBER, px(2)))]
        self.hover = self.create_image(0, 0, image=self.images[0], anchor="nw", state="hidden")
        self.pill = self.create_image(0, self.tops[0], image=self.images[1], anchor="nw")
        self.labels, self.pointed = [], None
        for (_page, title, icon), y in zip(pages.items, self.tops):
            middle = y + self.row // 2
            self.labels.append((self.create_text(px(22), middle, text=icon, font=(ICONS, 11), fill=SOFT),
                                self.create_text(px(42), middle, text=title, font=(SANS, 10), fill=INK, anchor="w")))
        for index in gap_before:
            self.create_text(px(12), self.tops[index] - px(13), text="Settings", font=(SANS, 9), fill=SOFT, anchor="w")
        self.cancel = self.glide = None
        self.bind("<Motion>", lambda event: self.point(self.at(event.y)))
        self.bind("<Leave>", lambda _event: self.point(None))
        self.bind("<Button-1>", lambda event: self.choose(self.at(event.y)))
        self.bind("<Up>", lambda _event: self.step(-1))
        self.bind("<Down>", lambda _event: self.step(1))
        self.quiet = False
        self.bind("<FocusIn>", self.focused)
        self.bind("<FocusOut>", lambda _event: self.itemconfigure(self.pill, image=self.images[1]))

    def at(self, y):
        return next((index for index, top in enumerate(self.tops) if top <= y < top + self.row), None)

    def point(self, index):
        """Glide the hover highlight between rows."""
        if index == self.pointed:
            return
        previous, self.pointed = self.pointed, index
        if self.glide:
            self.glide()
        self.itemconfigure(self.hover, state="hidden" if index is None else "normal")
        if index is not None:
            end = self.tops[index]
            start = end if previous is None else self.coords(self.hover)[1]
            self.glide = animate(self, 140, lambda progress: self.coords(self.hover, 0, round(start + (end - start) * progress)))

    def choose(self, index):
        if index is not None:
            self.pages.select(index)

    def take_focus(self):
        """Receive focus from a page that is closing, without drawing a keyboard ring for a mouse click."""
        self.quiet = True
        self.focus_set()

    def focused(self, _event):
        self.itemconfigure(self.pill, image=self.images[1 if self.quiet else 2])
        self.quiet = False

    def step(self, amount):
        self.itemconfigure(self.pill, image=self.images[2])
        self.pages.select((self.pages.tabs().index(self.pages.current) + amount) % len(self.tops))
        return "break"

    def move(self, index):
        if self.cancel:
            self.cancel()
        start, end = self.coords(self.pill)[1], self.tops[index]

        def step(progress):
            y = start + (end - start) * progress
            self.coords(self.pill, 0, round(y))
            for top, items in zip(self.tops, self.labels):
                covered = max(0.0, 1 - abs(y - top) / self.row)
                self.itemconfigure(items[0], fill=mix(SOFT, FIELD, covered))
                self.itemconfigure(items[1], fill=mix(INK, FIELD, covered))
        self.cancel = animate(self, 220, step)


def bar_amplitude(level, weight, index, moment):
    """The macOS waveform curve: silence is flat, quiet speech still moves."""
    level = max(level, 0.0) if math.isfinite(level) else 0.0
    base = min(level * weight, 1.0)
    wave = (.5 + .5 * math.sin(moment * 6.2 - index * .78)) * .22 + (.5 + .5 * math.sin(moment * 3.1 + index * .5)) * .06
    return min(base * (.74 + wave) + (1 - base) * (.04 + wave * .28) * min(level / .1, 1.0), 1.0)


class Wave(tk.Canvas):
    """The Notype bars beside the status line; they follow the microphone while recording."""

    weights = (1.2, 2.1, 2.9, 2.1, 1.2)
    rest = (.3, .62, 1, .62, .3)

    def __init__(self, parent):
        super().__init__(parent, width=px(54), height=px(48), background=CARD, highlightthickness=0, borderwidth=0)
        self.bars = [self.create_line(0, 0, 0, 0, width=px(5), capstyle="round") for _ in self.weights]
        self.heights, self.state = [0.0] * 5, None
        self.draw("ready")

    def draw(self, state, level=0.0):
        if state == self.state == "ready" and all(abs(a - b) < .01 for a, b in zip(self.heights, self.rest)):
            return
        self.state = state
        moment = time.monotonic()
        color = {"recording": RED, "processing": AMBER}.get(state, GREEN)
        for index, bar in enumerate(self.bars):
            if state == "recording":
                goal = bar_amplitude(level, self.weights[index], index, moment)
            elif state == "processing" and motion_enabled():
                goal = .25 + .6 * (.5 + .5 * math.sin(moment * 7 - index * .9))
            else:
                goal = self.rest[index]
            self.heights[index] += (goal - self.heights[index]) * .4
            x, half = px(9) + index * px(9), px(1) + self.heights[index] * px(18)
            self.coords(bar, x, px(24) - half, x, px(24) + half)
            self.itemconfigure(bar, fill=color)
