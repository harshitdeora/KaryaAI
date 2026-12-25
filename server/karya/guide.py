"""Teach mode: work out what the user should tap next on their own screen.

105B writes a short plan once, at the start. After that, each step is a Prism
choice between the things that are really on the screen, so the answer is
always a real element and comes with a probability. Below the threshold we say
we are not sure instead of guessing.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import Any

from .phrases import phrase
from .sarvam import Sarvam, SarvamError

log = logging.getLogger(__name__)

MIN_CONFIDENCE = 0.5
DONE_THRESHOLD = 0.8
MAX_ELEMENTS = 120

PLAN_PROMPT = """\
Write the usual steps to do a task on an Android phone, as a numbered list of at most 7 short steps.
Name the exact menu labels, with common alternatives after a slash because brands differ,
e.g. "Tap Display / Display & brightness". English only. No introduction."""


@dataclass
class Step:
    status: str  # "step", "scroll", "done" or "lost"
    say: str
    element: int | None = None
    confidence: float = 0.0


def make_plan(sarvam: Sarvam, goal: str, app: str) -> str:
    """The usual steps for a goal. An empty plan is fine: Prism then judges from the goal alone."""
    task = f"Task: {goal}." + (f" Start in: {app}." if app else "")
    try:
        # Without think=False, 105B spends the whole token limit on reasoning and returns no plan.
        msg = sarvam.chat([{"role": "system", "content": PLAN_PROMPT}, {"role": "user", "content": task}], think=False)
        return (msg.content or "").strip()[:1500]
    except SarvamError as e:
        log.warning("no plan for the guide: %s", e)
        return ""


def next_step(
    sarvam: Sarvam,
    goal: str,
    plan: str,
    language: str,
    app: str,
    elements: list[dict[str, Any]],
    taken: list[str],
    can_scroll: bool,
    title: str = "",
) -> Step:
    elements = elements[:MAX_ELEMENTS]
    options = {f"e{e['id']}": _describe(e) for e in elements}
    if can_scroll:
        options["scroll"] = (
            "Scroll down on this same screen. Right when this is the correct screen but the needed item "
            "is not listed yet, because it is further down."
        )
    options["none"] = "Nothing on this screen helps with the task."

    state = {
        "task": goal,
        "usual_steps": plan,
        "steps_already_taken": taken[-8:],
        "current_app": app,
        "current_screen_title": title,
        "on_screen": list(options.values())[: len(elements)],
    }
    answers = sarvam.decide(
        state,
        {
            "next": {
                "type": "choice",
                "instructions": "What should the user do next on this screen to finish the task?",
                "criteria": options,
            },
            "done": {
                "type": "noul",
                "instructions": (
                    "Judging by the steps already taken and what is on screen, is the task already finished? "
                    "Being on the right screen without having made the change is not finished."
                ),
            },
        },
    )

    if taken and answers["done"].noul >= DONE_THRESHOLD:
        return Step("done", phrase("done", language), confidence=answers["done"].noul)

    choice = answers["next"].choice
    p = answers["next"].probabilities.get(choice, 0.0)
    if choice == "none" or p < MIN_CONFIDENCE:
        return Step("lost", phrase("lost", language), confidence=p)
    if choice == "scroll":
        return Step("scroll", phrase("scroll", language), confidence=p)

    element = next((e for e in elements if f"e{e['id']}" == choice), None)
    if element is None:
        return Step("lost", phrase("lost", language), confidence=p)
    key = {"slider": "slide", "field": "type"}.get(element.get("kind", ""), "tap")
    return Step("step", phrase(key, language, x=_short(element["label"])), element["id"], p)


def _describe(e: dict[str, Any]) -> str:
    kind = e.get("kind", "item")
    if kind == "slider icon":
        # A volume slider's icon has the same name as the menu item that opens the ringtone list.
        return f"mute button of the {e['label']} volume slider"
    text = f"{kind}: {e['label']}"
    if e.get("on") is not None:
        text += " (on)" if e["on"] else " (off)"
    return text


def _short(label: str) -> str:
    """The spoken name of an element: its first line, trimmed."""
    first = label.split("\n")[0].split(",")[0].strip()
    # Braces would break the phrase template's formatting if they were ever formatted twice.
    return first[:40].replace("{", "").replace("}", "") or label[:40]
