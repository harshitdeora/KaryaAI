"""The tools Sarvam 105B may choose from.

The model can only act through these tools, and the phone carries them out.
Each tool also carries safety facts that the agent enforces in code, whatever
the model says.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Callable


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
    # Only opens one of our own screens, so there is nothing for Prism to judge.
    own_screen: bool = False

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
                if key in self.optional and (not value or len(value) > 300):
                    continue
                if not value or len(value) > 300:
                    raise ValueError(f"{key} is missing or too long")
                if "enum" in spec and value not in spec["enum"]:
                    raise ValueError(f"{key} must be one of {spec['enum']}")
            clean[key] = value
        return clean


def _text(description: str, **extra: Any) -> dict[str, Any]:
    return {"type": "string", "description": description, **extra}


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
                    "The same name in the other script, because the contact may be saved that way. Never the same as contact_name. "
                    "If contact_name is in an Indian script, write it in English letters: Rahul for राहुल, Ravi for ரவி. "
                    "If it is in English letters, write it in the script of the message's language code: Ravi is ਰਵੀ for pa-IN, ரவி for ta-IN, "
                    "and रवि for hi-IN and en-IN."
                ),
                "photo": _text("'latest' for the newest photo, else a short English description of the photo, with any date the user gave, e.g. photo from yesterday."),
            },
            lesson=lambda a: (f"Send a photo to {a['contact_name']} on WhatsApp", "WhatsApp"),
            optional=frozenset({"other_spelling"}),
            needs_yes=True,
        ),
        Tool(
            name="find_photo",
            description="Find photos on this phone from a description, only to show them to the user. If they named someone to send it to, this is the wrong tool: use send_whatsapp_photo.",
            properties={"description": _text("What is in the photo, in English, with any date the user gave.")},
            lesson=lambda a: (f"Find a photo of {a['description']} using search", "Photos"),
        ),
        Tool(
            name="use_phone",
            description=(
                "Do any other task on the phone by reading the screen and tapping through apps, step by step: change a "
                "setting, look something up on the phone, send a text message, make a call, block a number. It asks the "
                "user before anything is sent, called or deleted. Never for payments, banking, PINs, passwords or OTPs."
            ),
            properties={
                "goal": _text(
                    "The whole task as an instruction in English, not the user's sentence, with every detail they gave: names, "
                    "numbers, times. Put the words of a message in quotes, unchanged, in the user's own language, e.g. "
                    "Send Ravi an SMS saying: 'kal chhutti hai'."
                ),
                "app": _text("The app where the task starts, by its English name, e.g. Settings, WhatsApp, Phone."),
            },
            lesson=lambda a: (a["goal"], a["app"]),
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
