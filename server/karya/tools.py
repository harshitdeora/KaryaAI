"""The tools Sarvam 105B may choose from.

The model can only act through these tools, and the phone carries them out.
Each tool also carries safety facts that the agent enforces in code, whatever
the model says.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Callable

from .official import SITES, TOPICS

# The task starts on the screen the user is already looking at, so no app is opened first.
HERE = "@here"


@dataclass(frozen=True)
class Tool:
    name: str
    description: str
    properties: dict[str, dict[str, Any]]
    # What to teach when the user wants to learn this instead: (goal, app to open first).
    lesson: Callable[[dict[str, Any]], tuple[str, str]] | None = None
    # Details we ask the model for, but can do without. If one is missing, the task goes on.
    optional: frozenset[str] = frozenset()
    # Sends, shares or deletes something: needs a clear yes before doing it.
    needs_yes: bool = False
    # Only opens one of our own screens, or changes KaryaAI's own reminders, so there is nothing for Prism to judge.
    own_screen: bool = False
    # The server answers it by itself, and the phone has nothing to do.
    on_server: bool = False

    def schema(self) -> dict[str, Any]:
        return {
            "type": "function",
            "function": {
                "name": self.name,
                "description": self.description,
                "parameters": {
                    "type": "object",
                    "properties": self.properties,
                    "required": list(self.properties),
                    "additionalProperties": False,
                },
            },
        }

    def validate(self, args: Any) -> dict[str, Any]:
        """Return clean arguments, or raise ValueError. The phone never sees unchecked values."""
        if not isinstance(args, dict):
            raise ValueError("arguments are not an object")
        clean: dict[str, Any] = {}
        for key, spec in self.properties.items():
            value = args.get(key)
            if spec["type"] == "integer":
                if isinstance(value, bool) or not isinstance(value, (int, float, str)):
                    raise ValueError(f"{key} is missing")
                value = int(value)
                if not spec["minimum"] <= value <= spec["maximum"]:
                    raise ValueError(f"{key} is out of range")
            else:
                value = str(value).strip() if value is not None else ""
                if key in self.optional and (not value or len(value) > 300 or value not in spec.get("enum", [value])):
                    continue
                if not value or len(value) > 300:
                    raise ValueError(f"{key} is missing or too long")
                if "enum" in spec and value not in spec["enum"]:
                    raise ValueError(f"{key} must be one of {spec['enum']}")
            clean[key] = value
        return clean


def _text(description: str, **extra: Any) -> dict[str, Any]:
    return {"type": "string", "description": description, **extra}


# The phone searches the photos itself, so it needs the dates apart from the words.
_TAKEN = {
    "taken_from": _text(
        "First day the photo may have been taken, as YYYY-MM-DD, worked out from the date in the user's message. Photos are from the past: "
        "'kal' is yesterday and 'parso' the day before yesterday. On 25 Dec 2026, last month is 2026-11-01 to 2026-11-30. "
        "If they named a weekday, give only its English name, e.g. sunday, and do not work out the date. 'any' if they did not say when."
    ),
    "taken_to": _text("Last day it may have been taken, as YYYY-MM-DD. The same as taken_from for a single day or a weekday. 'any' if they did not say when."),
    "order": _text("'oldest' if they want the first or earliest one taken, e.g. pehli photo. Else 'newest'.", enum=["newest", "oldest"]),
}


TOOLS: dict[str, Tool] = {
    t.name: t
    for t in [
        Tool(
            name="set_text_size",
            description="Make the text on the whole phone bigger or smaller, or put it back to how it was (default).",
            properties={"level": _text("Target text size.", enum=["smaller", "default", "larger", "largest"])},
            lesson=lambda a: ("Change the phone's font size in display settings", "Settings"),
        ),
        Tool(
            name="set_alarm",
            description=(
                "Set an alarm on the phone. Work out the time from the current time in the user's message, "
                "e.g. 'in half an hour'. It rings the next time the clock shows that time, so a time that has passed today "
                "means tomorrow. If they gave an hour, never ask which day, or morning or evening: "
                "take the next time it comes. If they gave no time at all, ask instead of calling this."
            ),
            properties={
                "hour": {"type": "integer", "minimum": 0, "maximum": 23, "description": "Hour, 24-hour clock."},
                "minute": {"type": "integer", "minimum": 0, "maximum": 59, "description": "Minute."},
                "label": _text("What it is for, in the user's language. Use 'KaryaAI' if they did not say."),
            },
            lesson=lambda a: (f"Set an alarm for {a['hour']:02d}:{a['minute']:02d}", "Clock"),
        ),
        Tool(
            name="set_timer",
            description="Start a countdown timer, for cooking or exercise. 'Remind me' or 'wake me' at or after some time is set_alarm. If they gave no length of time, ask instead of calling this.",
            properties={"seconds": {"type": "integer", "minimum": 1, "maximum": 86400, "description": "How long, in seconds: 5 minutes is 300, an hour and a half is 5400."}},
            lesson=lambda a: ("Start a timer", "Clock"),
        ),
        Tool(
            name="open_system_setting",
            description="Turn Wi-Fi or Bluetooth on or off. For every other switch, such as hotspot, mobile data, torch or dark mode, call use_phone.",
            properties={
                "setting": _text("Which one.", enum=["wifi", "bluetooth"]),
                "direction": _text("What they want it to be.", enum=["on", "off"]),
            },
            lesson=lambda a: (f"Turn {'Wi-Fi' if a['setting'] == 'wifi' else 'Bluetooth'} {a['direction']}", "Settings"),
        ),
        Tool(
            name="open_app",
            description="Open an app on the phone. Only when opening it is all they want. To do something inside the app, call use_phone instead.",
            properties={"app_name": _text("The app's usual English name, e.g. WhatsApp, Camera, YouTube.")},
            lesson=lambda a: (f"Open {a['app_name']} from the home screen", ""),
        ),
        Tool(
            name="send_whatsapp_photo",
            description="Send one photo from this phone to a WhatsApp contact. It finds the photo itself, from a description or a date. Use it whenever they name someone to send a photo to.",
            properties={
                "contact_name": _text("Who to send it to, exactly as the user said it."),
                "other_spelling": _text(
                    "contact_name again, the same person, written in the other script, because the contact may be saved that way. Never the same as contact_name. "
                    "If contact_name is in an Indian script, write how it sounds in English letters. "
                    # A common name here gets copied into the answer: it gave Ravi for राहुल.
                    "If it is in English letters, write how it sounds in the script of the message's language code: Zubin is ਜ਼ੁਬਿਨ for pa-IN, ஜுபின் for ta-IN, "
                    "and ज़ुबिन for hi-IN and en-IN."
                ),
                "photo_in_english": _text(
                    "'latest' for the newest photo, else what can be seen in it, in a few ENGLISH words. The search knows only English, so translate Hindi words even when they are typed in English letters: mandir is temple, shaadi is wedding. "
                    "No date and no names here. 'any' if they only said when it was taken."
                ),
                **_TAKEN,
            },
            lesson=lambda a: (f"Send a photo to {a['contact_name']} on WhatsApp", "WhatsApp"),
            optional=frozenset({"other_spelling", *_TAKEN}),
            needs_yes=True,
        ),
        Tool(
            name="find_photo",
            description="Find photos or saved pictures on this phone, from what is in them or when they were taken, only to show them to the user. The gallery does not need to be opened. If they named someone to send it to, this is the wrong tool: use send_whatsapp_photo.",
            properties={
                "photo_in_english": _text("What can be seen in the photo, in a few ENGLISH words. The search knows only English, so translate Hindi words even when they are typed in English letters: mandir is temple, khana is food, आधार कार्ड is Aadhaar card. No date here. 'any' if they only said when it was taken."),
                **_TAKEN,
            },
            lesson=lambda a: ("Find a photo using search" if a["photo_in_english"] == "any" else f"Find a photo of {a['photo_in_english']} using search", "Photos"),
            optional=frozenset(_TAKEN),
        ),
        Tool(
            name="use_phone",
            description=(
                "Do any other task on the phone by reading the screen and tapping through apps, step by step: change a "
                "setting, look something up on the phone, send a text message, make a call, block a number, or change, pin, turn off "
                "or delete something that is already there, such as an alarm, a contact, a note or an app. It can also swipe to another page and move icons. It asks the user before anything is sent, called or deleted. Never to find or show photos: find_photo does that. Never for payments, banking, PINs, passwords or OTPs."
            ),
            properties={
                "goal": _text(
                    "The whole task as an instruction in English, not the user's sentence, with every detail they gave: names, "
                    "numbers, times. Put the words of a message in quotes, unchanged, in the user's own language, e.g. "
                    "Send Ravi an SMS saying: 'kal chhutti hai'."
                ),
                "app": _text(
                    "The app where the task starts, by its English name, e.g. Settings, WhatsApp, Phone. Write 'this screen' when they mean something on "
                    "the screen, form or page that is open now, with words such as here, this, yahan, isme or is screen par, and name no app."
                ),
            },
            lesson=lambda a: (a["goal"], a["app"]),
        ),
        Tool(
            name="read_screen",
            description="Read aloud, explain or summarise what is on the phone's screen right now, in whatever app is open: an article, a notice, a message, a web page. Use when they say 'read this', 'what does this say' or 'explain this' without saying it is on paper.",
            properties={"how": _text("'aloud' to read the words as they are; 'explain' to say in simple words what it means or says.", enum=["aloud", "explain"])},
        ),
        Tool(
            name="read_page",
            description="Open the screen where the user takes a picture of something on paper, such as a book page, letter, bill or medicine label, or pastes text, to have it read aloud, explained, or to be tested on it. Also when they want to study or be asked questions about a lesson.",
            properties={},
            own_screen=True,
        ),
        Tool(
            name="fill_form",
            description="Fill in the form that is open on the screen now, asking the user for each detail. Call it at once: it sees the form by itself, so never ask which form or app it is. Never for payments, passwords or OTPs.",
            properties={"details": _text("Every detail for the form that the user has already said, word for word, e.g. name: Asha Devi, village: Rampur. 'none' if they gave none.")},
            lesson=lambda a: ("Fill in the form that is open on the screen", HERE),
        ),
        Tool(
            name="official_site",
            description="Open the government's own website for some official work, such as Aadhaar, PAN, passport, driving licence, ration card or a certificate. Also when they ask how such work is done online. Not for paying.",
            properties={
                "topic": _text(f"What it is about. {TOPICS}", enum=list(SITES)),
                "goal": _text("What they want to get done there, in one plain English sentence, e.g. Download the Aadhaar card."),
            },
            lesson=lambda a: (a["goal"], SITES[a["topic"]][0]),
        ),
        Tool(
            name="check_fact",
            description=(
                "Look up whether a general claim is true: about health, science, history, places or people, e.g. a WhatsApp forward or 'is it true that...'. "
                "Never answer such a question from memory. A message that asks for money, a code or a click is check_message instead."
            ),
            properties={
                "claim": _text("The whole claim as one plain English statement, as the user heard it, even if you think it is wrong."),
                "search_words": _text("Two to five English words to look it up in an encyclopedia: the subject of the claim, e.g. Great Wall of China visibility from space."),
            },
            on_server=True,
        ),
        Tool(
            name="care_reminder",
            description=(
                "Turn KaryaAI's own repeating reminders on or off: to drink water, to take a break from the screen, or to put the phone away at bedtime. "
                "Use when they ask to be reminded of one of these again and again, want to be told when they have been on the phone too long, or say the reminders are too many or should stop. "
                "Anything else to be reminded of, such as medicine or a call, is set_alarm."
            ),
            properties={
                "kind": _text("Which one.", enum=["water", "break", "sleep"]),
                "turn": _text("What they want it to be.", enum=["on", "off"]),
                "every_minutes": {
                    "type": "integer", "minimum": 0, "maximum": 480,
                    "description": "water: how often. break: after how long on the phone. An hour is 60. 0 if they did not say, and for sleep.",
                },
                "bedtime": _text("For sleep only: when, as HH:MM on the 24-hour clock, e.g. 22:30. 'any' if they did not say."),
            },
            optional=frozenset({"bedtime"}),
            own_screen=True,
        ),
        Tool(
            name="limit_app",
            description=(
                "Set how long the user wants to spend in one app each day, when they name that app, e.g. 'Instagram only 30 minutes a day' or 'stop me from watching so much YouTube'. "
                "KaryaAI then tells them when the time is up. If they gave no length of time, ask how many minutes instead of calling this."
            ),
            properties={
                "app_name": _text("The app's usual English name, e.g. Instagram, YouTube."),
                "minutes_a_day": {"type": "integer", "minimum": 0, "maximum": 720, "description": "Minutes a day. 0 to take the limit away."},
            },
            own_screen=True,
        ),
        Tool(
            name="start_focus",
            description=(
                "Start a focus session, for studying or working without distraction: KaryaAI counts down and calls the user back if they open a distracting app. "
                "Use when they want to study, work or concentrate for some time, or not be distracted. A plain countdown, e.g. for cooking, is set_timer. To be asked questions about a lesson is read_page."
            ),
            properties={
                "minutes": {"type": "integer", "minimum": 0, "maximum": 240, "description": "How long. 25 if they did not say. 0 to end the session that is running."},
            },
            own_screen=True,
        ),
        Tool(
            name="my_day",
            description=(
                "The user's own day with the phone. Use when they ask how long they have used the phone or an app today or how much water they have had, "
                "or when they say that they just drank water."
            ),
            properties={
                "what": _text("'phone_time' for time on the phone, 'water' for how many glasses so far, 'drank_water' to count one more glass.", enum=["phone_time", "water", "drank_water"]),
            },
            own_screen=True,
        ),
        Tool(
            name="show_me_how",
            description=(
                "Teach the user a phone task on their own screen: they do the tapping. Only when they ask to learn or "
                "to be shown, and no other tool matches. Never for payments, banking, PINs, passwords or OTPs."
            ),
            properties={
                "goal": _text("What they want to change or do, in one plain English sentence, whatever language they spoke. Do not name menus."),
                "app": _text("The app where the task starts, by its English name, e.g. Settings."),
            },
            lesson=lambda a: (a["goal"], a["app"]),
        ),
        Tool(
            name="practice_upi",
            description=(
                "Open our own practice screen, where the user can learn to pay by UPI with pretend money. "
                "Use when they want to learn or practise UPI payments."
            ),
            properties={},
            own_screen=True,
        ),
        Tool(
            name="check_message",
            description="Open the screen that checks a message or link for fraud. Use when the user doubts one.",
            properties={},
            own_screen=True,
        ),
    ]
}


def tool_schemas() -> list[dict[str, Any]]:
    return [t.schema() for t in TOOLS.values()]
