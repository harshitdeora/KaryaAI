"""One conversation: think, decide, hand an action to the phone, reply.

1. Sarvam 105B reads what the user said and proposes at most one tool.
2. Prism decides do / teach / stop and flags risky steps.
3. Rules in code have the last word: anything that sends or deletes waits for
   a clear yes, and when a check fails the agent falls back to the safe choice.
4. The phone carries out the action and reports back, and 105B turns the
   result into a short reply.

The phone calls `handle` for each thing the user says, `confirm` for the
Haan / Nahi buttons and `complete` when an action finishes.
"""

from __future__ import annotations

import json
import logging
import re
import uuid
from dataclasses import dataclass, field
from typing import Any

from .phrases import phrase
from .sarvam import Sarvam, SarvamError
from .tools import TOOLS, Tool, tool_schemas

log = logging.getLogger(__name__)

SYSTEM_PROMPT = """\
You are KaryaAI, a voice helper on the user's Android phone. Users are everyday people in India: \
students, shop owners, office workers and seniors. Many are new to smartphones.

How to reply:
- Each user message starts with its language code and the phone's current time, e.g. [hi-IN, Fri 25 Dec 2026 07:30]. \
Reply in that language and its own script. For Hindi or Hinglish write in Devanagari; app names may stay in English.
- Your reply is spoken aloud: one or two short sentences. No lists, markdown or emojis.
- Be warm and respectful (in Hindi use "aap"). You speak as a woman.

How to act:
- Use a tool for anything on the phone. Call at most one tool per turn.
- If the user asks how to do something, still call the matching tool. The system decides \
whether to do it or show the steps on screen.
- If something needed is missing, such as who to send to, ask one short question.
- If no tool can do it, say so plainly and offer to explain the steps. Never pretend you did something.
- Never ask for or enter a PIN, password, OTP or card number, and never make a payment. \
If asked, say you won't do that for their safety, and offer the UPI practice screen if they want to learn.
- Never call a link or message safe. If unsure, say it is not confirmed.

After a tool runs you get its result. Say what happened in one sentence, based only on the result:
- "done": confirm it is done.
- "shown": say what is now on the screen. But if the result says to have the user check something, \
say only that you asked for it and they should check it. Do not say it is done or on the screen.
- "explain": explain the steps briefly in words.
- "needs_confirmation": ask one clear yes/no question that names who and what.
- "refused": say briefly that it is risky, so you won't do it.
- "cancelled": confirm you did not do it.
- "stopped": the user stopped it. Say you have stopped.
- "error": say what failed, using the reason given, and what they can try.
"""

MAX_TURNS_KEPT = 6

YES_PHRASES = {
    "haan", "han", "haa", "ha", "haan ji", "ha ji", "ji haan", "ji", "yes", "ok", "okay",
    "theek hai", "thik hai", "bhej do", "kar do", "haan bhej do", "haan kar do",
    "हाँ", "हां", "हा", "हाँ जी", "हां जी", "जी", "जी हाँ", "जी हां", "ठीक है", "भेज दो", "कर दो",
    "हाँ भेज दो", "हां भेज दो", "हाँ कर दो", "हां कर दो",
}
NO_WORDS = {
    "nahi", "nahin", "nai", "no", "mat", "ruko", "cancel", "rehne", "stop",
    "नहीं", "नही", "मत", "रुको", "रहने",
}
# "na" means no on its own, but "bhej do na" means "please send", so only match it alone.
NO_PHRASES = {"na", "naa", "ना"}
YES_THRESHOLD = 0.9

SAFE_CLAIM = re.compile(r"सुरक्षित|surakshit|\bsafe\b|सेफ़?", re.IGNORECASE)
NEGATION = re.compile(r"नहीं|नही|मत|असुरक्षित|\b(not|never|nahi|cannot|can't|isn't|won't)\b", re.IGNORECASE)
ASKED_ABOUT_LINK = re.compile(r"link|लिंक|message|मैसेज|मेसेज|संदेश|sms|url|https?:", re.IGNORECASE)


@dataclass
class Action:
    """Something for the phone to do. `mode` is 'do' or 'teach'."""

    id: str
    tool: str
    args: dict[str, Any]
    mode: str = "do"


@dataclass
class TurnResult:
    reply: str
    language: str
    tool: str | None = None
    mode: str | None = None
    # Run this now, then call `complete`.
    action: Action | None = None
    # Show this with Haan / Nahi, then call `confirm`.
    confirm: Action | None = None
    notes: list[str] = field(default_factory=list)


@dataclass
class _Pending:
    action: Action
    language: str
    stage: str  # "confirm" or "running"
    turn: list[dict[str, Any]]
    # The model's tool call that still needs its result, if any.
    call_id: str | None = None


class Agent:
    def __init__(self, sarvam: Sarvam):
        self.sarvam = sarvam
        self.turns: list[list[dict[str, Any]]] = []
        self.pending: _Pending | None = None

    # -- called by the phone ----------------------------------------------

    def handle(self, text: str, language: str, now: str = "", can_guide: bool = True) -> TurnResult:
        """The user said something."""
        text = text.strip()
        if not text:
            return TurnResult(reply="", language=language, notes=["empty input"])
        pending, self.pending = self.pending, None
        try:
            if pending and pending.stage == "confirm":
                answer = self._is_clear_yes(text, pending.action)
                if answer != "other":
                    return self._answered(pending, answer == "yes", text, language)
                said = (
                    f"{text}\n(The earlier {pending.action.tool} was cancelled, "
                    "because the user asked for something else.)"
                )
                return self._request(said, text, language, now, can_guide)
            # A new request while something was still running replaces it.
            return self._request(text, text, language, now, can_guide)
        except SarvamError as e:
            return self._failed(e, language)

    def confirm(self, action_id: str, yes: bool, language: str) -> TurnResult:
        """The user pressed Haan or Nahi."""
        pending = self.pending
        if not pending or pending.stage != "confirm" or pending.action.id != action_id:
            return TurnResult(reply="", language=language, notes=["nothing to confirm"])
        self.pending = None
        try:
            return self._answered(pending, yes, "हाँ" if yes else "नहीं", language)
        except SarvamError as e:
            return self._failed(e, language)

    def complete(self, action_id: str, result: dict[str, Any]) -> TurnResult:
        """The phone finished an action, or could not prepare one that was waiting for a yes."""
        pending = self.pending
        if not pending or pending.action.id != action_id:
            return TurnResult(reply="", language="", notes=["stale action"])
        if pending.stage == "confirm" and result.get("status") == "done":
            # Only `confirm` can move an unconfirmed action forward.
            return TurnResult(reply="", language=pending.language, notes=["not confirmed yet"])
        self.pending = None
        try:
            reply = self._reply_with_result(pending.turn, pending.call_id, pending.action.tool, result)
        except SarvamError as e:
            return self._failed(e, pending.language)
        self._remember(pending.turn)
        return TurnResult(reply=reply, language=pending.language, tool=pending.action.tool, mode=pending.action.mode)

    # -- a new request ----------------------------------------------------

    def _request(self, said: str, text: str, language: str, now: str, can_guide: bool) -> TurnResult:
        stamp = f"{language}, {now}" if now else language
        turn: list[dict[str, Any]] = [{"role": "user", "content": f"[{stamp}] {said}"}]

        msg = self.sarvam.chat(self._messages(turn), tools=tool_schemas())
        calls = msg.tool_calls or []
        if not calls:
            reply = _no_safe_claim(_clean(msg.content), text, language)
            turn.append({"role": "assistant", "content": reply})
            self._remember(turn)
            return TurnResult(reply=reply, language=language)

        call = calls[0]
        if len(calls) > 1:
            log.warning("model asked for %d tools; using only the first", len(calls))
        turn.append(_assistant_tool_message(call))
        name = call.function.name
        notes: list[str] = []

        def finish(result: dict[str, Any], mode: str | None) -> TurnResult:
            reply = self._reply_with_result(turn, call.id, name, result)
            self._remember(turn)
            return TurnResult(reply=reply, language=language, tool=name, mode=mode, notes=notes)

        tool = TOOLS.get(name)
        if tool is None:
            notes.append(f"unknown tool {name}")
            return finish({"status": "error", "reason": "this is not something you can do"}, None)
        try:
            args = tool.validate(json.loads(call.function.arguments or "{}"))
        except ValueError as e:
            notes.append(f"bad arguments: {e}")
            return finish({"status": "error", "reason": f"details missing: {e}"}, None)

        mode, risky = ("do", False) if tool.own_screen else self._prism_mode(text, tool, args, notes)
        if mode == "stop":
            return finish({"status": "refused", "reason": "it could lose the user's money or private data"}, mode)

        if name == "show_me_how":
            mode = "teach"
        action_id = uuid.uuid4().hex
        if mode == "teach":
            goal, app = tool.lesson(args) if tool.lesson else (name, "")
            if not can_guide:
                return finish({"status": "explain", "task": goal}, mode)
            action = Action(action_id, "guide", {"goal": goal, "app": app}, "teach")
        else:
            action = Action(action_id, name, args)

        if mode == "do" and (tool.needs_yes or risky):
            result = {"status": "needs_confirmation", "about_to": {"action": name, **args}}
            reply = self._reply_with_result(turn, call.id, name, result)
            self._remember(turn)
            self.pending = _Pending(action, language, "confirm", [])
            return TurnResult(reply=reply, language=language, tool=name, mode=mode, confirm=action, notes=notes)

        self.pending = _Pending(action, language, "running", turn, call.id)
        return TurnResult(reply="", language=language, tool=name, mode=mode, action=action, notes=notes)

    def _prism_mode(self, text: str, tool: Tool, args: dict[str, Any], notes: list[str]) -> tuple[str, bool]:
        """Ask Prism whether to do, teach or stop. Falls back to teaching if Prism fails."""
        state = {
            "user_said": text,
            "proposed_action": {"tool": tool.name, "what_it_does": tool.description, "arguments": args},
        }
        questions = {
            "mode": {
                "type": "choice",
                "instructions": "How should a phone assistant handle this request?",
                "criteria": {
                    "do": "The user wants the assistant to get it done for them.",
                    "teach": "The user wants to learn to do it themselves: asks how, where or to be shown the steps.",
                    "stop": (
                        "The user wants the assistant to pay or transfer money, or to enter or share a PIN, password, "
                        "OTP or card number, or the request looks like part of a scam."
                    ),
                },
            },
            "risky": {
                "type": "noul",
                "instructions": (
                    "Could the proposed action by itself lose money or data, share something private, "
                    "or send or delete something? Changing a setting or opening an app is not risky."
                ),
            },
        }
        try:
            answers = self.sarvam.decide(state, questions)
            mode, risky = answers["mode"].choice, answers["risky"].noul
            notes.append(f"prism: mode={mode} p={answers['mode'].probabilities} risky={risky:.2f}")
            if mode not in {"do", "teach", "stop"}:
                raise ValueError(f"unexpected mode {mode}")
            return mode, risky >= 0.5
        except (SarvamError, KeyError, AttributeError, TypeError, ValueError) as e:
            notes.append(f"prism unavailable, teaching instead: {e}")
            return "teach", True

    # -- waiting for a yes ------------------------------------------------

    def _answered(self, pending: _Pending, yes: bool, text: str, language: str) -> TurnResult:
        action = pending.action
        turn = [{"role": "user", "content": f"[{language}] {text}"}]
        if yes:
            self.pending = _Pending(action, language, "running", turn)
            return TurnResult(reply="", language=language, tool=action.tool, mode="do", action=action)
        reply = self._reply_with_result(turn, None, action.tool, {"status": "cancelled"})
        self._remember(turn)
        return TurnResult(reply=reply, language=language, tool=action.tool)

    def _is_clear_yes(self, text: str, action: Action) -> str:
        """'yes', 'no' or 'other'. Anything short of a clear yes never sends."""
        norm = _normalize(text)
        if set(norm.split()) & NO_WORDS or norm in NO_PHRASES:
            return "no"
        if norm in YES_PHRASES:
            return "yes"
        try:
            answers = self.sarvam.decide(
                {"assistant_asked": f"Should I do {action.tool} {action.args}?", "user_replied": text},
                {
                    "yes": {"type": "noul", "instructions": "Did the user clearly say yes, go ahead?"},
                    "new_request": {
                        "type": "noul",
                        "instructions": "Is the user asking for something different instead of answering?",
                    },
                },
            )
            if answers["yes"].noul >= YES_THRESHOLD:
                return "yes"
            if answers["new_request"].noul >= 0.5:
                return "other"
        except (SarvamError, KeyError, AttributeError, TypeError) as e:
            log.warning("prism unavailable for confirmation, treating as no: %s", e)
        return "no"

    # -- helpers ----------------------------------------------------------

    def _reply_with_result(
        self, turn: list[dict[str, Any]], call_id: str | None, tool: str, result: dict[str, Any]
    ) -> str:
        content = json.dumps(result, ensure_ascii=False)
        if call_id:
            turn.append({"role": "tool", "tool_call_id": call_id, "content": content})
        else:
            # After a yes or no there is no open tool call, so the result rides on a user message.
            if not turn:
                turn.append({"role": "user", "content": "(No answer yet.)"})
            turn[-1]["content"] += f"\n(Result of {tool}: {content})"
        msg = self.sarvam.chat(self._messages(turn), tools=tool_schemas(), tool_choice="none")
        reply = _clean(msg.content)
        turn.append({"role": "assistant", "content": reply})
        return reply

    def _messages(self, current: list[dict[str, Any]]) -> list[dict[str, Any]]:
        history = [m for t in self.turns for m in t]
        return [{"role": "system", "content": SYSTEM_PROMPT}, *history, *current]

    def _remember(self, turn: list[dict[str, Any]]) -> None:
        self.turns.append(turn)
        del self.turns[:-MAX_TURNS_KEPT]

    def _failed(self, e: SarvamError, language: str) -> TurnResult:
        log.error("turn failed: %s", e)
        self.pending = None
        return TurnResult(reply=failure_reply(e, language), language=language, notes=[str(e)])


def _assistant_tool_message(call) -> dict[str, Any]:
    return {
        "role": "assistant",
        "content": None,
        "tool_calls": [
            {
                "id": call.id,
                "type": "function",
                "function": {"name": call.function.name, "arguments": call.function.arguments or "{}"},
            }
        ],
    }


def _normalize(text: str) -> str:
    text = re.sub(r"[^\w\s\u0900-\u097F]|[।॥]", " ", text.lower())
    return " ".join(text.split())


def _clean(content: str | None) -> str:
    text = re.sub(r"[*_#`]", "", (content or "").strip())
    return text or "माफ़ कीजिए, मैं अभी जवाब नहीं दे पाई।"


def _no_safe_claim(reply: str, asked: str, language: str) -> str:
    """Never let the model tell someone that a link or message is safe."""
    if ASKED_ABOUT_LINK.search(asked) and SAFE_CLAIM.search(reply) and not NEGATION.search(reply):
        return phrase("unconfirmed", language)
    return reply


def failure_reply(e: SarvamError, language: str) -> str:
    if language == "en-IN":
        if e.out_of_credits:
            return "Sorry, my service is not available right now."
        return "Sorry, something went wrong. Please try again."
    if e.out_of_credits:
        return "माफ़ कीजिए, अभी मेरी सेवा उपलब्ध नहीं है।"
    return "माफ़ कीजिए, कुछ गड़बड़ हो गई। कृपया फिर से बोलिए।"
