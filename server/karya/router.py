"""Conservative offline routing for unambiguous, low-risk phone requests."""

from __future__ import annotations

import re
from typing import Any

_APPS = {name.lower(): name for name in ("WhatsApp", "YouTube", "Camera", "Settings", "Clock", "Photos")}
_OPEN = re.compile(r"open (?:the )?(whatsapp|youtube|camera|settings|clock|photos)(?: app)?[.!]?", re.IGNORECASE)
_TIMER = re.compile(r"set (?:a )?timer for (\d{1,4}) (seconds?|minutes?|hours?)[.!]?", re.IGNORECASE)
_SETTING = re.compile(r"turn (on|off) (?:the )?(dark mode|wi-?fi|bluetooth)[.!]?", re.IGNORECASE)
_SETTING_REVERSE = re.compile(r"turn (?:the )?(dark mode|wi-?fi|bluetooth) (on|off)[.!]?", re.IGNORECASE)
_BRIGHTNESS = re.compile(r"set (?:the )?brightness to (\d{1,3})\s*(?:%|percent)[.!]?", re.IGNORECASE)
_ALARM = re.compile(r"set (?:an? )?alarm (?:for|at) (\d{1,2})(?::(\d{2}))?\s*(am|pm)[.!]?", re.IGNORECASE)


def route(text: str) -> tuple[str, dict[str, Any], str] | None:
    """Return a tool and a confirmation only for a complete, explicitly supported request."""
    text = text.strip()
    if match := _OPEN.fullmatch(text):
        name = _APPS[match.group(1).lower()]
        return "open_app", {"app_name": name}, f"Open {name}?"
    setting = _SETTING.fullmatch(text)
    reverse = _SETTING_REVERSE.fullmatch(text)
    if setting or reverse:
        direction, name = (setting.group(1), setting.group(2)) if setting else (reverse.group(2), reverse.group(1))
        name = name.lower().replace("wi-fi", "wifi")
        direction = direction.lower()
        return "open_system_setting", {"setting": name, "direction": direction}, f"Open {name} settings so you can turn it {direction}?"
    if match := _BRIGHTNESS.fullmatch(text):
        percent = int(match.group(1))
        if not 0 <= percent <= 100:
            return None
        return "set_brightness", {"percent": percent}, f"Set screen brightness to {percent}%?"
    if match := _TIMER.fullmatch(text):
        amount = int(match.group(1))
        unit = match.group(2).lower()
        seconds = amount * (3600 if unit.startswith("hour") else 60 if unit.startswith("minute") else 1)
        if not 0 < seconds <= 86400:
            return None
        return "set_timer", {"seconds": seconds}, f"Set a timer for {amount} {unit}?"
    if match := _ALARM.fullmatch(text):
        hour, minute = int(match.group(1)), int(match.group(2) or 0)
        if not 1 <= hour <= 12 or minute > 59:
            return None
        ampm = match.group(3).upper()
        hour24 = hour % 12 + (12 if ampm == "PM" else 0)
        return "set_alarm", {"hour": hour24, "minute": minute, "label": "KaryaAI"}, f"Set an alarm for {hour}:{minute:02d} {ampm}?"
    return None
