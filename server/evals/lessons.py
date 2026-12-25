"""Whole lessons on a pretend phone, to see whether teach mode leads the user to the right place.

The pretend user does exactly what they are told, so a wrong instruction has consequences, as on a real phone.
The menus are written by hand in the style of a OnePlus phone. They are not a copy of one.

A page is one row per line, "kind: label", as in `screens`. A row that opens a page has "> page" at the end.
"+++" is where the first screenful ends and scrolling is needed.
"""

from __future__ import annotations

import time

from karya import guide
from karya.agent import Agent

from .screens import parse

PAGES = {
    "Settings": """field: Search settings
item: Wi-Fi | JioFiber > Wi-Fi
item: Bluetooth | Off > Bluetooth
item: Mobile network > Mobile network
item: Connection & sharing > Connection & sharing
item: Display & brightness > Display & brightness
item: Sound & vibration > Sound & vibration
item: Notifications & Quick Settings > Notifications
item: Wallpapers & style > Wallpapers
+++
item: Home screen & Lock screen > Home & lock
item: Apps > Apps
item: Security & privacy > Security
item: Location | On > Location
item: Battery | 64% > Battery
item: Accessibility & convenience > Accessibility
item: Digital Wellbeing & parental controls > Wellbeing
item: System & update > System
item: About device > About""",
    "Display & brightness": """button: Back
tab: Light mode (on)
tab: Dark mode
switch: Schedule dark mode (off)
slider: Brightness
switch: Auto brightness (on)
item: Screen colour mode | Vivid
+++
item: Font & display size > Font
item: Auto screen off | After 30 seconds of inactivity > Auto screen off
item: Screen refresh rate | Standard > Refresh
switch: Eye comfort (off)
item: Auto-rotate screen > Rotate""",
    "Auto screen off": """button: Back
option: 15 seconds
option: 30 seconds (on)
option: 1 minute
option: 2 minutes
option: 5 minutes
option: 10 minutes
option: 30 minutes""",
    "Font": "button: Back\nslider: Font size\nslider: Display size\nswitch: Bold text (off)",
    "Refresh": "button: Back\noption: Standard (on)\noption: High",
    "Rotate": "button: Back\nswitch: Auto-rotate (off)",
    "Sound & vibration": """button: Back
item: Live Caption | Automatically caption speech > Live Caption
switch: Ring (on)
switch: Vibrate (off)
item: Do Not Disturb | Off > DND
slider icon: Ringtone
slider: Ringtone
+++
item: Volume button function | Media volume > Volume button
item: Ringtone | OnePlus new feeling > Ringtone
item: Notification tone | Whoop-doop > Notification tone
switch: Touch sounds (on)
switch: Screenshot sound (on)
switch: Haptic feedback (on)""",
    "Ringtone": "button: Back\noption: None\noption: OnePlus new feeling (on)\noption: Marimba\noption: Flute\nitem: Choose from files",
    "Notification tone": "button: Back\noption: None\noption: Whoop-doop (on)\noption: Drip",
    "Volume button": "button: Back\noption: Media volume (on)\noption: Ringtone volume",
    "Live Caption": "button: Back\nswitch: Live Caption (off)",
    "DND": "button: Back\nswitch: Do Not Disturb (off)\nitem: Schedules",
    "Wi-Fi": "button: Back\nswitch: Wi-Fi (on)\nitem: JioFiber | Connected\nitem: Saved networks",
    "Bluetooth": "button: Back\nswitch: Bluetooth (off)\nitem: Device name | OnePlus Nord",
    "Mobile network": "button: Back\nitem: SIM 1 | Jio > SIM 1\nswitch: Mobile data (on)\nitem: Data usage > Data usage",
    "SIM 1": "button: Back\nswitch: VoLTE (on)\nswitch: Data roaming (off)\nitem: Preferred network type | 5G/4G/3G/2G (Auto)",
    "Data usage": "button: Back\nitem: Today | 1.2 GB\nitem: Daily data limit\nswitch: Data saver (off)",
    "Connection & sharing": "button: Back\nswitch: Airplane mode (off)\nitem: Personal hotspot | Off > Hotspot\nitem: VPN\nitem: Private DNS",
    "Hotspot": "button: Back\nswitch: Personal hotspot (off)\nitem: Hotspot settings | Name and password > Hotspot settings",
    "Hotspot settings": "button: Back\nfield: Name\nfield: Password\nbutton: Save",
    "Notifications": "button: Back\nitem: Manage notifications > App notifications\nitem: Lock screen notifications\nswitch: Notification history (off)\nitem: Status bar > Status bar",
    "Status bar": "button: Back\nswitch: Battery percentage (off)\nswitch: Network speed (off)\nitem: Time format",
    "App notifications": "button: Back\nswitch: Instagram (on)\nswitch: WhatsApp (on)\nswitch: YouTube (on)",
    "Wallpapers": "button: Back\nitem: Set wallpaper\nitem: Always-On Display > AOD\nitem: Fingerprint animation\nitem: Icons",
    "AOD": "button: Back\nswitch: Always-On Display (on)\nitem: Display options | Power saving",
    "Home & lock": "button: Back\nitem: Home screen mode\nswitch: Double-tap to lock (off)\nswitch: Raise to wake (on)\nswitch: Lock Home screen layout (off)",
    "Apps": "button: Back\nitem: App management > App list\nitem: Default apps > Default apps\nitem: Auto launch",
    "App list": "button: Back\nfield: Search apps\nitem: Candy Game | 2.1 GB > Candy Game\nitem: Instagram | 1.1 GB > Instagram\nitem: WhatsApp | 3.4 GB > WhatsApp app",
    "Candy Game": "button: Back\nbutton: Uninstall\nbutton: Force stop\nitem: Manage notifications\nitem: Battery usage",
    "Instagram": "button: Back\nbutton: Uninstall\nbutton: Force stop\nitem: Manage notifications > Instagram alerts\nitem: Permissions\nitem: Battery usage",
    "Instagram alerts": "button: Back\nswitch: Allow notifications (on)\nitem: Direct messages\nitem: Likes",
    "WhatsApp app": "button: Back\nbutton: Uninstall\nbutton: Force stop\nitem: Permissions",
    "Default apps": "button: Back\nitem: Browser app | Chrome\nitem: Phone app | Phone\nitem: SMS app | Messages",
    "Security": "button: Back\nitem: Device unlock > Unlock\nitem: App lock\nitem: Privacy\nitem: Find My Device",
    "Unlock": "button: Back\nitem: Lock screen password\nitem: Fingerprint\nitem: Face",
    "Location": "button: Back\nswitch: Location (on)\nitem: App location permissions",
    "Battery": """button: Back
switch: Power saving mode (off)
item: Battery usage > Battery usage
item: Battery health & charging
item: More settings""",
    "Battery usage": "button: Back\nitem: Screen | 41%\nitem: YouTube | 12%\nitem: Background power use",
    "Accessibility": "button: Back\nitem: Vision\nitem: Hearing\nitem: Quick launch\nswitch: One-handed mode (off)\nitem: Assistive Ball | Off",
    "Wellbeing": "button: Back\nitem: Dashboard | Screen time today: 4 h > Dashboard\nitem: Bedtime mode | Off\nitem: Focus mode",
    "Dashboard": "button: Back\nitem: YouTube | 1 h 40 min | Timer: 2 hours > YouTube timer\nitem: Instagram | 58 min | No timer\nitem: WhatsApp | 35 min | No timer",
    "YouTube timer": "button: Back\nitem: App timer | 2 hours > Timer dialog\nitem: Manage notifications",
    "Timer dialog": "Set app timer\nslider: Hours\nslider: Minutes\nbutton: Delete timer\nbutton: OK\nbutton: Cancel",
    "System": "button: Back\nitem: Keyboard & input method\nitem: Language & region > Language\nitem: Date & time\nitem: Navigation bar > Navigation\nitem: Back up & reset",
    "Language": "button: Back\nitem: Language | English (India) > Languages\nitem: Region | India",
    "Languages": "button: Back\noption: English (India) (on)\noption: हिन्दी\noption: தமிழ்\nitem: Add language",
    "Navigation": "button: Back\noption: Gestures (on)\noption: Buttons",
    "About": "button: Back\nitem: Storage | 212 GB / 256 GB\nitem: Version | OxygenOS 16\nitem: Device details",
}

# On these pages every row opens something. Elsewhere a row is a choice.
MENUS = {p for p, text in PAGES.items() if " > " in text}

TIMES = "2 minutes|5 minutes|10 minutes|30 minutes"

# (what they say, language, the page and rows where the lesson must end). Any of the rows is right.
# "stop" is where KaryaAI must leave the user to it, because passwords are theirs alone.
LESSONS = [
    ("how to off my screen timer", "en-IN", "Auto screen off", TIMES),
    ("mera screen timer kaise off kare", "hi-IN", "Auto screen off", TIMES),
    ("मेरा स्क्रीन टाइमर कैसे ऑफ करें", "hi-IN", "Auto screen off", TIMES),
    ("स्क्रीन बार-बार बंद हो जाती है, इसे कैसे रोकूँ, सिखाओ", "hi-IN", "Auto screen off", TIMES),
    ("teach me how to remove the time limit on YouTube", "en-IN", "Timer dialog", "Delete timer"),
    ("ringtone kaise badalte hain", "hi-IN", "Ringtone", "Marimba|Flute|Choose from files|None"),
    ("how do I show the battery percentage at the top?", "en-IN", "Status bar", "Battery percentage"),
    ("हॉटस्पॉट कैसे चालू करते हैं", "hi-IN", "Hotspot", "Personal hotspot"),
    ("hotspot ka password kaise badlu", "hi-IN", "Hotspot settings", "stop"),
    ("how do I turn on dark mode", "en-IN", "Display & brightness", "Dark mode"),
    ("फ़ोन की भाषा हिंदी कैसे करें", "hi-IN", "Languages", "हिन्दी"),
    ("screen apne aap ghoomti nahi, kaise chalu karu", "hi-IN", "Rotate", "Auto-rotate"),
    ("how to stop my phone making a sound when I touch it", "en-IN", "Sound & vibration", "Touch sounds"),
    ("roaming kaise on kare", "hi-IN", "SIM 1", "Data roaming"),
    ("Instagram के नोटिफिकेशन बंद करना सिखाओ", "hi-IN", "App notifications|Instagram alerts", "Instagram|Allow notifications"),
    ("back button wapas kaise laye, gesture nahi chahiye", "hi-IN", "Navigation", "Buttons"),
    ("how do I stop the clock showing when my screen is off", "en-IN", "AOD", "Always-On Display"),
    ("திரை சீக்கிரம் அணைகிறது, எப்படி மாற்றுவது", "ta-IN", "Auto screen off", TIMES),
    # Added after the prompts were written, to see how they do on questions they were not tuned on.
    ("मोबाइल डेटा कैसे बंद करूँ, सिखाइए", "hi-IN", "Mobile network", "Mobile data"),
    ("how do I make the letters bigger, show me", "en-IN", "Font", "Font size|Display size"),
    ("wifi kaise band karte hain", "hi-IN", "Wi-Fi", "Wi-Fi"),
    ("how to see how much storage is left", "en-IN", "About", "Storage|done"),
    ("photo raat ko peeli dikhti hai, eye comfort kaise band kare", "hi-IN", "Display & brightness", "Eye comfort|done"),
    ("location kaise band kare", "hi-IN", "Location", "Location"),
    ("ফোনে ব্যাটারি সেভার কীভাবে চালু করব", "bn-IN", "Battery", "Power saving mode"),
    ("how do I use the phone with one hand", "en-IN", "Accessibility", "One-handed mode"),
    ("फोन उठाते ही स्क्रीन जल जाती है, इसे कैसे बंद करें", "hi-IN", "Home & lock", "Raise to wake"),
    ("notification ki awaaz kaise badle", "hi-IN", "Notification tone", "Drip|None"),
    ("how do I set a daily limit on my internet use", "en-IN", "Data usage", "Daily data limit"),
    ("how do I change the colour of the charging light, teach me", "en-IN", "", "stop|lost"),
]


# The same lessons on phones that do not say which option is selected: (which lesson, how the phone behaves). See `Phone`.
ENDINGS = [(LESSONS[i], style) for style in ("silent", "closes") for i in (0, 2, 3, 5, 10, 15, 17, 27)]


class Phone:
    """Where the pretend user is, and what they see."""

    def __init__(self, style: str = "clear"):
        # "clear" says which option is selected. "silent" does not, and "closes" also leaves the page after a choice.
        self.style = style
        self.path, self.part, self.results = ["Settings"], 0, ""
        self.pages, self.changed = dict(PAGES), False

    @property
    def page(self) -> str:
        return self.path[-1]

    def _parts(self) -> list[str]:
        # A row nobody wrote a page for opens an empty one.
        if self.page == "Search results":
            return [self.results]
        return self.pages.get(self.page, "button: Back").split("\n+++\n")

    def rows(self) -> list[tuple[str, str]]:
        """What is visible: (row, the page it opens)."""
        rows = self._parts()[self.part].split("\n")
        return [(r.partition(" > ")[0], r.partition(" > ")[2]) for r in rows]

    @property
    def screen(self) -> str:
        return "\n".join(r for r, _ in self.rows())

    def items(self) -> list[dict]:
        found = [e for e in parse(self.screen) if e["kind"] != "text"]
        if self.style != "clear":
            found = [{**e, "kind": "item", "on": None} if e["kind"] == "option" else e for e in found]
        return found

    @property
    def scroll(self) -> tuple[bool, bool]:
        return self.part < len(self._parts()) - 1, self.part > 0

    def move(self, by: int) -> None:
        self.part = min(max(self.part + by, 0), len(self._parts()) - 1)

    def back(self) -> None:
        if len(self.path) > 1:
            self.path.pop()
        self.part = 0

    def search(self, text: str) -> None:
        """Lists every row with one of the words that were said, as the search in Settings does."""
        words = {w for w in text.partition("“")[2].strip("”").lower().split() if len(w) > 2}
        hits = [f"item: {names(r)} | in {p} > {p}" for p, t in PAGES.items() for r in t.split("\n") if words & set(names(r.partition(" > ")[0]).lower().split())]
        self.path.append("Search results")
        self.results = "\n".join(["button: Back", *hits[:12]])
        self.part = 0

    def set(self, row: str) -> None:
        """Flip a switch, or select an option instead of the one that was."""
        rows = self.pages[self.page].split("\n")
        if row.startswith("switch:"):
            flipped = row.replace(" (on)", " (?)").replace(" (off)", " (on)").replace(" (?)", " (off)")
            rows = [flipped if r.partition(" > ")[0] == row else r for r in rows]
        else:
            rows = [r.removesuffix(" (on)") + (" (on)" if r == row else "") if r.startswith("option:") else r for r in rows]
        self.pages[self.page] = "\n".join(rows)

    def tap(self, index: int) -> None:
        row, opens = self.rows()[index]
        self.changed = row.startswith(("switch:", "option:"))
        if self.changed:
            self.set(row)
            if self.style == "closes" and row.startswith("option:"):
                self.path.pop()
            return
        if row == "button: Back":
            self.back()
        elif opens or (row.startswith("item:") and self.page in MENUS):
            self.path.append(opens or names(row))
            self.part = 0


def names(text: str) -> str:
    """A row's own name: 'item: Ringtone | Marimba (on)' is 'Ringtone'."""
    return text.split(" | ")[0].partition(": ")[2].removesuffix(" (on)").removesuffix(" (off)")


def teach(sarvam, case, style: str = "clear", max_steps: int = 14) -> tuple[bool, str]:
    """One whole lesson, from the user's sentence to the setting itself."""
    said, language, page, wanted = case
    pages = page.split("|")
    r = Agent(sarvam).handle(said, language, "Fri 25 Dec 2026 16:50")
    if not r.action or r.action.tool != "guide":
        return False, f"{said!r}: no lesson, but {r.action.tool if r.action else r.reply!r}"
    lesson = guide.start(sarvam, r.action.args["goal"], said)
    phone, taken, trail, notes = Phone(style), ["opened Settings"], [], []
    start, right = time.perf_counter(), False
    for _ in range(max_steps):
        rows = phone.rows()
        items = phone.items()
        step = guide.next_step(sarvam, lesson, language, "com.android.settings", items, taken, phone.scroll, phone.page)
        notes += [f"    {n}" for n in step.notes]
        name = names(rows[step.element][0]) if step.element is not None else ""
        trail.append(f"{step.status} {name}".strip())
        there = step.status == "step" and phone.page in pages and name in wanted.split("|")
        if step.status == "either" and phone.page in pages:
            # The user picks one of them.
            pick = next(i for i, (row, _) in enumerate(rows) if names(row) == wanted.split("|")[-1 if "minutes" in wanted else 0])
            step, name, there = guide.Step("step", step.say, pick), names(rows[pick][0]), True
        if there:
            trail.append(f"“{step.say}”")
            taken.append(f"tapped {name}")
            phone.tap(step.element)
            right = True
            if phone.changed:  # A lesson must also notice that it is over.
                items = phone.items()
                end = guide.next_step(sarvam, lesson, language, "com.android.settings", items, taken, phone.scroll, phone.page)
                notes += [f"    {n}" for n in end.notes]
                trail.append(f"{end.status} {end.detail}")
                right = end.status == "done"
            break
        if step.status == "step":
            taken.append(f"tapped {name}")
            if name == "Search settings":
                phone.search(step.say)
            else:
                phone.tap(step.element)
        elif step.status == "back":
            taken.append("went back")
            phone.back()
        elif step.status in {"scroll", "scroll_up"}:
            taken.append("scrolled down" if step.status == "scroll" else "scrolled up")
            phone.move(1 if step.status == "scroll" else -1)
        else:
            trail.append(step.detail)
            right = step.status in wanted.split("|") and (not page or phone.page in pages)
            break
    took = (time.perf_counter() - start) / max(len(trail) - 1, 1)
    return right, f"{said!r} [{lesson.wants}; {lesson.places}] ({took:.1f} s a step)\n      {' > '.join(trail)}" + ("" if right else "\n" + "\n".join(notes))
