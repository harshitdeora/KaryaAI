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
                if not value or len(value) > 200:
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
            description="Make the text on the whole phone bigger or smaller.",
            properties={"level": _text("Target text size.", enum=["smaller", "default", "larger", "largest"])},
            lesson=lambda a: ("Change the phone's font size in display settings", "Settings"),
        ),
        Tool(
            name="set_alarm",
            description=(
                "Set an alarm on the phone. Work out the time from the current time in the user's message, "
                "e.g. 'in half an hour'. If the user did not say when, ask instead of calling this."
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
            description="Open an app on the phone.",
            properties={"app_name": _text("The app's usual English name, e.g. WhatsApp, Camera, YouTube.")},
            lesson=lambda a: (f"Open {a['app_name']} from the home screen", ""),
        ),
        Tool(
            name="send_whatsapp_photo",
            description="Send one photo from this phone to a WhatsApp contact.",
            properties={
                "contact_name": _text("Who to send it to, exactly as the user said it."),
                "photo": _text("'latest' for the newest photo, else a short English description of the photo."),
            },
            lesson=lambda a: (f"Send a photo to {a['contact_name']} on WhatsApp", "WhatsApp"),
            needs_yes=True,
        ),
        Tool(
            name="find_photo",
            description="Find photos on this phone from a description and show them. Does not send them.",
            properties={"description": _text("What is in the photo, in English, with any date the user gave.")},
            lesson=lambda a: (f"Find a photo of {a['description']} using search", "Photos"),
        ),
        Tool(
            name="show_me_how",
            description=(
                "Guide the user step by step on their own screen, for any phone task the other tools do not "
                "cover, such as Wi-Fi, brightness, storage or blocking a number. Never for payments, banking, "
                "PINs, passwords or OTPs."
            ),
            properties={
                "goal": _text("The task, in English, in a few words."),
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
