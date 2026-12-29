"""Conservative offline routing for unambiguous, low-risk phone requests."""

from __future__ import annotations

import re
from typing import Any

_APPS = {name.lower(): name for name in ("WhatsApp", "YouTube", "Camera", "Settings", "Clock", "Photos")}
_OPEN = re.compile(r"open (?:the )?(whatsapp|youtube|camera|settings|clock|photos)(?: app)?[.!]?", re.IGNORECASE)
_TIMER = re.compile(r"set (?:a )?timer for (\d{1,4}) (seconds?|minutes?|hours?)[.!]?", re.IGNORECASE)
_SETTING = re.compile(r"turn (on|off) (?:the )?(wi-?fi|bluetooth)[.!]?", re.IGNORECASE)
_SETTING_REVERSE = re.compile(r"turn (?:the )?(wi-?fi|bluetooth) (on|off)[.!]?", re.IGNORECASE)
_BRIGHTNESS = re.compile(r"set (?:the )?brightness to (\d{1,3})\s*(?:%|percent)[.!]?", re.IGNORECASE)
_ALARM = re.compile(r"set (?:an? )?alarm (?:for|at) (\d{1,2})(?::(\d{2}))?\s*(am|pm)[.!]?", re.IGNORECASE)
_HINDI_APPS = {"व्हाट्सएप": "WhatsApp", "व्हाट्सऐप": "WhatsApp", "यूट्यूब": "YouTube", "कैमरा": "Camera",
               "सेटिंग्स": "Settings", "घड़ी": "Clock", "फोटो": "Photos"}
_FILL_FORM = re.compile(
    r"(?:please )?(?:(?:can|could) you )?(?:help me )?(?:to )?fill (?:in |out |up )?(?:this|the) form(?: please)?\??"
    r"|(?:(?:यह|ये|इस) )?(?:फ\u093c?|\u095e)ॉर्म (?:को )?भरने में (?:मेरी )?मदद (?:करो|करें|कीजिए|करिए|कर दो)"
)
_HINDI_TIMER = re.compile(r"(\d{1,4}) (मिनट|सेकंड|घंटे|घंटा|minutes?|seconds?|hours?) (?:का |ka )?(?:टाइमर|timer) (?:लगाओ|लगा दो|lagao|laga do)")


def shortcut(text: str) -> tuple[str, dict[str, Any]] | None:
    """Skip tool selection only. These commands still go through mode and safety checks."""
    words = " ".join(text.casefold().strip(" .!।").split())
    if words in {
        "fill this form", "fill in this form", "fill the form", "fill form", "ये फॉर्म भरो", "फ़ॉर्म भरें", "फॉर्म भरें", "form bharo",
        "ফর্ম পূরণ করুন", "ફોર્મ ભરો", "ಫಾರ್ಮ್ ಭರ್ತಿ ಮಾಡಿ", "ഫോം പൂരിപ്പിക്കൂ", "फॉर्म भरा", "ଫର୍ମ ପୂରଣ କରନ୍ତୁ", "ਫਾਰਮ ਭਰੋ", "படிவத்தை நிரப்பு", "ఫారం నింపండి",
    } or _FILL_FORM.fullmatch(words):
        return "fill_form", {"details": "none"}
    if words in {
        "explain screen", "explain this screen", "स्क्रीन समझाएँ",
        "স্ক্রিন বোঝান", "સ્ક્રીન સમજાવો", "ಪರದೆ ವಿವರಿಸಿ", "സ്ക്രീൻ വിശദീകരിക്കൂ", "स्क्रीन समजावून सांगा", "ସ୍କ୍ରିନ୍ ବୁଝାନ୍ତୁ", "ਸਕ੍ਰੀਨ ਸਮਝਾਓ", "திரையை விளக்கு", "స్క్రీన్ వివరించండి",
    }:
        return "read_screen", {"how": "explain"}
    if match := re.fullmatch(r"(\S+) (?:खोलो|खोल दो|kholo|khol do)", words):
        app = _APPS.get(match[1]) or _HINDI_APPS.get(match[1])
        if app:
            return "open_app", {"app_name": app}
    if match := _HINDI_TIMER.fullmatch(words):
        unit = match[2]
        seconds = int(match[1]) * (60 if unit.startswith(("मिनट", "minute")) else 3600 if unit.startswith(("घंट", "hour")) else 1)
        if 0 < seconds <= 86400:
            return "set_timer", {"seconds": seconds}
    return None


def route(text: str) -> tuple[str, dict[str, Any]] | None:
    """Return a tool and its details only for a complete, explicitly supported request."""
    text = text.strip()
    if match := _OPEN.fullmatch(text):
        name = _APPS[match.group(1).lower()]
        return "open_app", {"app_name": name}
    setting = _SETTING.fullmatch(text)
    reverse = _SETTING_REVERSE.fullmatch(text)
    if setting or reverse:
        direction, name = (setting.group(1), setting.group(2)) if setting else (reverse.group(2), reverse.group(1))
        name = name.lower().replace("wi-fi", "wifi")
        direction = direction.lower()
        return "open_system_setting", {"setting": name, "direction": direction}
    if match := _BRIGHTNESS.fullmatch(text):
        percent = int(match.group(1))
        if not 0 <= percent <= 100:
            return None
        return "set_brightness", {"percent": percent}
    if match := _TIMER.fullmatch(text):
        amount = int(match.group(1))
        unit = match.group(2).lower()
        seconds = amount * (3600 if unit.startswith("hour") else 60 if unit.startswith("minute") else 1)
        if not 0 < seconds <= 86400:
            return None
        return "set_timer", {"seconds": seconds}
    if match := _ALARM.fullmatch(text):
        hour, minute = int(match.group(1)), int(match.group(2) or 0)
        if not 1 <= hour <= 12 or minute > 59:
            return None
        ampm = match.group(3).upper()
        hour24 = hour % 12 + (12 if ampm == "PM" else 0)
        return "set_alarm", {"hour": hour24, "minute": minute, "label": "KaryaAI"}
    return None
