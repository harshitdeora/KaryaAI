"""A single operation returned to the phone."""

from dataclasses import dataclass, field


@dataclass
class Move:
    """What the phone should do next."""

    # tap, hold, type, slide, drag, swipe_left, swipe_right, scroll_down, scroll_up, back, open, ask, skip, review, done, shown, unsure or stop
    status: str
    say: str = ""
    item: int | None = None
    # Where to drop it, for a drag.
    onto: int | None = None
    text: str = ""
    percent: int = 0
    enter: bool = False
    options: list[str] = field(default_factory=list)
    # How well it fits the task, as far as this was judged.
    fits: float = 0.0
    # Do this step only after the user says yes to `say`.
    confirm: bool = False
    # For the final reply, in English.
    detail: str = ""
    # A question or a verified edit in a guided form. Never an accessibility id from an earlier screen.
    form_field: str = ""
    notes: list[str] = field(default_factory=list)
