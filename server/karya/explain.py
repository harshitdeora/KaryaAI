"""Explains in words how something is done on a phone.

There used to be lessons that marked each button on the screen. They worked in Settings and too often not elsewhere, because every phone and
app names its menus differently. Saying where a thing usually is, and offering to do it, works on all of them.
"""

from __future__ import annotations

import json
import logging

from .operate import tool
from .sarvam import Sarvam, SarvamError

log = logging.getLogger(__name__)

MEANING_PROMPT = """\
Someone in India asks how to do something on their Android phone. Work out what they mean, then report it.
People use their own words for a setting, and often the wrong name. A "screen timer" is usually how soon the screen turns itself off. \
But a time limit on an app, such as YouTube, is an app timer in Digital Wellbeing."""
MEANING_TOOL = tool(
    "report", "Report what they mean.", ["wants", "places"],
    wants={"type": "string", "description": "What they want changed, in one plain English sentence, with the usual Android name of the setting."},
    places={
        "type": "array", "items": {"type": "string"},
        "description": "In English, up to 4 places where phones of different brands keep this setting, most likely first, each as a path, "
        "e.g. 'Display > Screen timeout / Auto screen off / Sleep'.",
    },
)


def places(sarvam: Sarvam, goal: str, said: str = "") -> tuple[str, list[str]]:
    """What they want, in one sentence, and where phones usually keep it. Only their own words if the model cannot be asked."""
    messages = [{"role": "system", "content": MEANING_PROMPT}, {"role": "user", "content": f"They said: {said[:500] or goal}\nIn short: {goal}"}]
    try:
        msg = sarvam.operate(messages, [MEANING_TOOL], think=False)
        found = json.loads(msg.tool_calls[0].function.arguments) if msg.tool_calls else {}
        return str(found.get("wants") or goal).strip()[:300], [str(p)[:120] for p in found.get("places") or []][:4]
    except (SarvamError, ValueError, AttributeError, TypeError) as e:
        log.warning("explaining without a hint: %s", e)
        return goal, []
