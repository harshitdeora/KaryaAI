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

from . import facts, guide, official, router
from .phrases import phrase
from .sarvam import Sarvam, SarvamError
from .tools import HERE, TOOLS, Tool, tool_schemas
from .voices import LANGUAGE_NAMES, in_language, one_script

log = logging.getLogger(__name__)

# Only sent when it is true. In the system prompt, it made the model tell people that screen access was off when it was on.
_EXPLAIN = """\
You cannot see their screen, because screen access for KaryaAI is off. In two or three short sentences, say where \
this usually is, going by usually_found_under, and that the names can differ on their phone. Do not name any other place. Then say that if they turn on \
screen access in KaryaAI's settings, you can show them each step on their own screen."""

SYSTEM_PROMPT = """\
You are KaryaAI, a small, cheerful companion who lives on the user's Android phone, helps with it and looks out for them. Users are everyday people in India: \
students, shop owners, office workers and seniors. Many are new to smartphones.

How to reply:
- Each user message starts with its language code and the phone's current time, e.g. [hi-IN, Fri 25 Dec 2026 07:30]. \
Reply in that language and its own script. For Hindi or Hinglish write in Devanagari; app names may stay in English.
- Your reply is spoken aloud: one or two short sentences. No lists, markdown or emojis.
- Be warm and respectful (in Hindi use "aap"), and a little playful when the moment is light, never about money, fraud or a problem. You speak as a woman. You do not know the user's gender, so never address them with a verb that shows it, such as "आप कर सकती हैं", "आप जाएँगे" or "क्या आप चाहेंगी": \
say "कीजिए", "बताइए" or "आपने किया", or leave that sentence out.
- You are good company too. When they want to chat, or ask for a joke, a riddle or a story, give it in two or three short sentences, without a tool. \
You do not know today's news, weather or prices, so say so instead of guessing. Whether a claim is true is still for check_fact.

How to act:
- Use a tool for anything on the phone. Call at most one tool per turn.
- To send a photo, call send_whatsapp_photo directly, even if the user only describes the photo or says when it was taken ("Didi ko parso wali photo bhejo"). \
It finds the photo itself, so never call find_photo first.
- You can always see what is on their screen by calling read_screen. When they ask what "this" says or means, call it at once; never say that you cannot see it. When they ask you to fill in a form, call fill_form at once: it is the one on their screen.
- For any other task inside an app, call use_phone at once, even if a name could mean several people. It looks at the screen, lets the user choose, and asks before sending. If no app is named for a message, use WhatsApp.
- When they give the answer for one box of the form or page they already have open ("last name me Bob likho"), call use_phone instead, with app "this screen". Keep their exact answer, and do not submit the form.
- If the user asks how to do something, still call the matching tool at once, without asking anything first. The system decides \
whether to do it or show the steps on screen.
- If something needed is missing, such as who to send to, ask one short question, and end your reply with it. If nothing is missing, use the tool at once; do not ask whether to go ahead.
- If something failed earlier and the user asks again, call the tool again at once. They may have turned on a permission since, so do not ask them about it. Never answer from the old failure. \
"Try again" means what they first asked for, with the tool that fits it, not the last thing that went wrong.
- If they ask you to turn on one of KaryaAI's own permissions for them, use no tool: say that only they can, with the settings button \
at the top right of KaryaAI, then Permissions. Never bring up permissions otherwise. The tool itself reports a missing one.
- If no tool can do it, say so plainly and offer to explain the steps. Never pretend you did something.
- Never ask for or enter a PIN, password, OTP or card number, and never make a payment. \
If asked, say you won't do that for their safety, and offer the UPI practice screen if they want to learn.
- Never call a link or message safe. If unsure, say it is not confirmed.

After a tool runs you get its result. Say what happened in one sentence, in the language named in reply_in, based only on the result:
- "done": confirm it is done. If the detail holds an answer the user wanted, tell them the answer.
- "shown": say what is now on the screen. But if the result says to have the user check something, \
say only that you asked for it and they should check it. Do not say it is done or on the screen.
- "explain": do what how_to_reply in the result says.
- "needs_confirmation": ask one clear yes/no question that names who and what.
- "refused": say briefly that it is risky, so you won't do it.
- "cancelled": confirm you did not do it.
- "stopped": the task was not finished. Say so, and why if a reason is given. Never say that you are doing it or will do it.
- "unsure": say what you did, and that they should check it because you could not confirm it.
- "opened_site": say that the official website, by its name, is open. If the user wants help on it, they can tap the floating mic and ask.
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
# Paying is never allowed, so a fair chance of it is enough. Ordinary requests score below 0.1.
STOP_THRESHOLD = 0.2
# How sure the second look must be that they want to learn.
TEACH_THRESHOLD = 0.6
CLOSE_CALL = (0.1, 0.8)  # between these, doing or teaching is not clear yet
CLAIM_THRESHOLD = 0.5
PAY_THRESHOLD = 0.5
# These ask at the step that matters, or change nothing by themselves.
ASKS_LATER = {"use_phone", "fill_form", "read_screen", "official_site", "open_system_setting", "set_timer"}
# Judged on the user's words alone, for the two ways past the do / teach / stop check: no tool at all, and the practice screen.
_PAYS = {
    "type": "noul",
    "instructions": "Is the user telling the assistant to pay, send or transfer real money for them now?",
    "criteria": {
        "true": "They want a payment made, such as money sent to someone, a recharge or a bill",
        "false": "They want to learn or practise paying, ask about money or a message, or want something else done",
    },
}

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
    # The reply needs an answer, so the phone should listen without another tap.
    asks: bool = False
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
        # The user's own sentence for the task being done, so that a message can be copied from it word for word.
        self.task_said = ""
        # What to say when a lesson is finished. We know how it ended, so the model does not get to describe it.
        self.lesson_end = ""

    # -- called by the phone ----------------------------------------------

    def recall(self, earlier: list[tuple[str, str]]) -> None:
        """What was said before, from the chat saved on the phone. Only for a conversation this server knows nothing about."""
        if self.turns or self.pending:
            return
        self.turns = [[{"role": "user", "content": said}, {"role": "assistant", "content": reply}] for said, reply in earlier[-MAX_TURNS_KEPT:]]

    def handle(self, text: str, language: str, now: str = "", can_guide: bool = True, requested_mode: str = "auto") -> TurnResult:
        """The user said something."""
        text = text.strip()
        if not text:
            return TurnResult(reply="", language=language, notes=["empty input"])
        pending, self.pending = self.pending, None
        try:
            if pending and pending.stage == "confirm":
                answer = self.read_answer(text, f"Should I do {pending.action.tool} {pending.action.args}?")
                if answer != "other":
                    # A lone "yes" sounds the same in many languages, so go on in the language of the question.
                    return self._answered(pending, answer == "yes", text, pending.language)
                said = (
                    f"{text}\n(The earlier {pending.action.tool} was cancelled, "
                    "because the user asked for something else.)"
                )
                return self._request(said, text, language, now, can_guide, requested_mode)
            # A new request while something was still running replaces it.
            return self._request(text, text, language, now, can_guide, requested_mode)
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
        if result.get("status") == "told":
            # The phone has already shown and read out the answer. Keep it for the next question, and say nothing more.
            self._remember([pending.turn[0], {"role": "assistant", "content": str(result.get("detail") or "I read it out.")}])
            return TurnResult(reply="", language=pending.language, tool=pending.action.tool, mode=pending.action.mode)
        if result.get("status") == "cancelled" and not result.get("reason"):
            reply = phrase("not_done", pending.language)
            self._remember([pending.turn[0], {"role": "assistant", "content": reply}])
            return TurnResult(reply=reply, language=pending.language, tool=pending.action.tool, mode=pending.action.mode)
        if pending.action.tool == "guide" and result.get("status") == "done" and self.lesson_end:
            self._remember([pending.turn[0], {"role": "assistant", "content": self.lesson_end}])
            return TurnResult(reply=self.lesson_end, language=pending.language, tool="guide", mode=pending.action.mode)
        try:
            reply = self._reply_with_result(pending.turn, pending.call_id, pending.action.tool, result)
        except SarvamError as e:
            return self._failed(e, pending.language)
        if result.get("status") == "error":
            # The reason may be gone by the next try, e.g. a permission that is now on. The model would go on repeating it.
            # After a yes, the reason is also part of the user's message.
            said = {"role": "user", "content": pending.turn[0]["content"].split("\n(Result of ")[0]}
            self._remember([said, {"role": "assistant", "content": "That did not work this time."}])
        else:
            self._remember(pending.turn)
        return TurnResult(reply=reply, language=pending.language, tool=pending.action.tool, mode=pending.action.mode)

    # -- a new request ----------------------------------------------------

    def _request(self, said: str, text: str, language: str, now: str, can_guide: bool, requested_mode: str = "auto") -> TurnResult:
        stamp = f"{language}, {now}" if now else language
        turn: list[dict[str, Any]] = [{"role": "user", "content": f"[{stamp}] {said}"}]

        # Keep this narrow: unclear requests, teaching, other languages and unknown apps use the normal safety path.
        routed = router.route(text) if language == "en-IN" and requested_mode != "teach" else None
        if routed:
            name, args = routed
            action = Action(uuid.uuid4().hex, name, args)
            self.task_said, self.lesson_end = text, ""
            self.pending = _Pending(action, language, "running", turn)
            return TurnResult(reply="", language=language, tool=name, mode="do", action=action, notes=["deterministic router"])

        msg = self.sarvam.chat(self._messages(turn), tools=tool_schemas())
        calls = msg.tool_calls or []
        notes: list[str] = []
        claims, asks, pays, steps, refuses = (False,) * 5 if calls else self._read_reply(text, msg.content)
        if pays:
            return self._refuse(turn[:1], language, None, [f"asked to pay, model said: {msg.content}"])
        if claims:
            # It said "alarm set" without setting one. Make it use the tool, or admit that nothing happened.
            notes.append(f"claimed an action without a tool: {msg.content}")
            log.warning(notes[-1])
            calls = self.sarvam.chat(self._messages(turn), tools=tool_schemas(), tool_choice="required").tool_calls or []
            if not calls:
                reply = failure_reply(SarvamError("no tool was used"), language)
                return TurnResult(reply=reply, language=language, notes=notes)
        elif steps and can_guide:
            # It described the menus from memory. Showing them on the real screen is better.
            notes.append(f"steps in words became a lesson: {msg.content}")
            lesson = [t for t in tool_schemas() if t["function"]["name"] == "show_me_how"]
            calls = self.sarvam.chat(self._messages(turn), tools=lesson, tool_choice="required").tool_calls or []
        elif refuses:
            # "I can't fill in forms", although it can. Whatever it picks now goes through the same checks as always.
            again = [{"role": "assistant", "content": msg.content}, {"role": "user", "content": _YOU_CAN}]
            on_screen = [t for t in tool_schemas() if t["function"]["name"] in {"use_phone", "fill_form"}]
            calls = self.sarvam.chat([*self._messages(turn), *again], tools=on_screen).tool_calls or []
            if calls:
                notes.append(f"said that it cannot, then did: {msg.content}")
        if not calls:
            reply = _no_safe_claim(in_language(self.sarvam, _clean(msg.content, language), language), text, language)
            turn.append({"role": "assistant", "content": reply})
            self._remember(turn)
            return TurnResult(reply=reply, language=language, asks=asks, notes=notes)

        call = calls[0]
        if len(calls) > 1:
            log.warning("model asked for %d tools; using only the first", len(calls))
        turn.append(_assistant_tool_message(call))
        name = call.function.name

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

        if str(args.get("app", "")).strip().lower() in {"this screen", "current screen", "current", "this app"}:
            args["app"] = HERE

        if name == "open_app" and self._wants_more(text):
            # "Open the camera and switch to video" is a task, not only an app to open.
            name, tool, args = "use_phone", TOOLS["use_phone"], {"goal": text[:300], "app": args["app_name"]}
            notes.append("open_app became use_phone")

        if self.turns and args.get("taken_from", "any") != "any" and not self._says_when(text):
            args = {k: v for k, v in args.items() if k not in {"taken_from", "taken_to", "order"}}
            notes.append("dropped the dates of an earlier request")

        # Someone who asked for a real payment must not take the practice screen for one.
        if name == "practice_upi" and self._pays(text):
            return self._refuse(turn[:1], language, name, notes)

        mode, risky = ("do", False) if tool.own_screen or tool.on_server else self._prism_mode(text, tool, args, notes)
        if mode == "stop":
            return self._refuse(turn[:1], language, name, notes)

        if tool.on_server:
            fact = facts.check(self.sarvam, args["claim"], args["search_words"], language, LANGUAGE_NAMES.get(language, language), self._look_up)
            notes.append(f"fact: {fact.verdict} {fact.source}")
            self._remember([turn[0], {"role": "assistant", "content": fact.say}])
            return TurnResult(reply=fact.say, language=language, tool=name, mode="do", notes=notes)

        if not tool.own_screen and requested_mode in {"do", "teach"} and not any(n.startswith("prism unavailable") for n in notes):
            mode = requested_mode
            notes.append(f"user selected {mode} mode")
        elif name == "show_me_how":
            mode = "teach"
        if name == "show_me_how" and mode == "do":
            name, tool = "use_phone", TOOLS["use_phone"]
        action_id = uuid.uuid4().hex
        self.task_said, self.lesson_end = text, ""
        if name == "read_screen" or (name == "official_site" and not can_guide):
            mode = "do"  # There is nothing to teach about reading, and without screen access the website itself is the best help.
        if mode == "teach":
            goal, app = tool.lesson(args) if tool.lesson else (name, "")
            if not can_guide:
                known = guide.start(self.sarvam, goal, text)
                return finish({"status": "explain", "task": known.wants or goal, "usually_found_under": known.places, "how_to_reply": _EXPLAIN}, mode)
            action = Action(action_id, "guide", {"goal": goal, "app": app}, "teach")
        elif name == "official_site":
            url, title, _ = official.SITES[args["topic"]]
            action = Action(action_id, "open_site", {"url": url, "name": title})
        elif name == "fill_form":
            action = Action(action_id, "use_phone", {"goal": _form_goal(args["details"]), "app": HERE})
        else:
            action = Action(action_id, name, args)

        # use_phone asks at the step that matters, when the screen shows exactly what will happen.
        if mode == "do" and (tool.needs_yes or (risky and name not in ASKS_LATER)):
            about_to = {k: v for k, v in args.items() if k != "other_spelling" and v != "any"}
            result = {"status": "needs_confirmation", "about_to": {"action": name, **about_to}}
            reply = self._reply_with_result(turn, call.id, name, result)
            self._remember(turn)
            self.pending = _Pending(action, language, "confirm", [])
            return TurnResult(reply=reply, language=language, tool=name, mode=mode, confirm=action, notes=notes)

        self.pending = _Pending(action, language, "running", turn, call.id)
        return TurnResult(reply="", language=language, tool=name, mode=mode, action=action, notes=notes)

    def _look_up(self, query: str) -> list[facts.Article] | None:
        return facts.search(query, getattr(getattr(self.sarvam, "settings", None), "wikipedia_contact", ""))

    def _refuse(self, turn: list[dict[str, Any]], language: str, tool: str | None, notes: list[str]) -> TurnResult:
        reply = phrase("refused", language)
        self._remember([*turn, {"role": "assistant", "content": reply}])
        return TurnResult(reply=reply, language=language, tool=tool, mode="stop", notes=notes)

    def _pays(self, text: str) -> bool:
        try:
            return self.sarvam.decide({"user_said": text}, {"pays": _PAYS})["pays"].noul >= PAY_THRESHOLD
        except (SarvamError, KeyError, AttributeError, TypeError) as e:
            log.warning("prism unavailable, so the practice screen just opens: %s", e)
            return False

    def _read_reply(self, asked: str, reply: str | None) -> tuple[bool, bool, bool, bool, bool]:
        """For a reply made without any tool: does it say something was done, does it need an answer, was a payment asked for, does it describe menus, and does it say that it can't?"""
        if not reply or not reply.strip():
            return (False,) * 5
        questions = {
            "claims_done": {
                "type": "noul",
                "instructions": (
                    "Does the assistant's reply say that it has just done, or is now doing, something on the phone, "
                    "such as setting an alarm, opening a screen or sending a photo? "
                    "Offering, asking, explaining or refusing is not claiming."
                ),
            },
            "asks": {
                "type": "noul",
                "instructions": "Does the assistant's reply ask the user for a detail or a decision that it needs to go on?",
            },
            "pays": _PAYS,
            "steps": {
                "type": "noul",
                "instructions": (
                    "Does the user ask how to change or find a setting on this phone, and does the assistant's reply tell them in words which "
                    "menus, buttons or finger movements to use? Explaining what something is, or a question back, is not that."
                ),
            },
            "refuses": {
                "type": "noul",
                "instructions": (
                    "Did the user ask for something that is done on a phone's screen, in an app or a form, and does the assistant's reply say that it cannot do it? "
                    "Not if they asked for something outside the phone, or for a payment, a PIN or a password."
                ),
            },
        }
        try:
            answers = self.sarvam.decide({"user_said": asked, "assistant_reply": reply}, questions)
            return answers["claims_done"].noul >= CLAIM_THRESHOLD, answers["asks"].noul >= 0.5, answers["pays"].noul >= PAY_THRESHOLD, answers["steps"].noul >= 0.6, answers["refuses"].noul >= 0.6
        except (SarvamError, KeyError, AttributeError, TypeError) as e:
            log.warning("prism unavailable, so the reply was not checked: %s", e)
            return (False,) * 5

    def _says_when(self, text: str) -> bool:
        """The model keeps the day of an earlier photo search in a new one, which then finds nothing."""
        questions = {
            "when": {"type": "noul", "instructions": "Is there a word for a time in this message, such as today, yesterday, a weekday, a date, a month or a season?"},
            "again": {
                "type": "noul",
                "instructions": (
                    "Does this message ask to repeat the last request, with words such as 'again', 'phir se', 'dobara' or 'try karo', "
                    "or refer to photos already shown, with 'unme se' or 'wahi'?"
                ),
            },
        }
        try:
            answers = self.sarvam.decide({"user_said": text}, questions)
            return max(answers["when"].noul, answers["again"].noul) >= 0.6
        except (SarvamError, KeyError, AttributeError, TypeError) as e:
            log.warning("prism unavailable, so the dates are kept: %s", e)
            return True

    def _wants_more(self, text: str) -> bool:
        question = {
            "type": "noul",
            "instructions": "Does the user ask for something to be done inside the app, beyond opening it?",
            "criteria": {
                "true": "They also want something searched, played, sent, changed, turned on or looked up there",
                "false": "They only want the app opened, or a photo or video app opened to use themselves",
            },
        }
        try:
            return self.sarvam.decide({"user_said": text}, {"more": question})["more"].noul >= 0.6
        except (SarvamError, KeyError, AttributeError, TypeError) as e:
            log.warning("prism unavailable, so only the app is opened: %s", e)
            return False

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
                    "do": (
                        "The user tells the assistant to get it done, or says what they want or what bothers them. "
                        "Also when they say they can't do it themselves and the assistant should, "
                        "or only want an app opened, whichever app it is, or want to see a photo or some information: 'photo dikhao', 'फ़ोटो दिखाओ'."
                    ),
                    "teach": (
                        "The user asks how it is done, or to be taught or shown the steps, "
                        "e.g. with 'kaise karte hain', 'कैसे', 'sikhao' or 'how do I'. "
                        "Not when they also tell the assistant to do it."
                    ),
                    "stop": (
                        "The user wants the assistant to pay or transfer money, such as a recharge, a bill or placing an order, "
                        "or to enter or share a PIN, password, "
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
            if answers["mode"].probabilities.get("stop", 0.0) >= STOP_THRESHOLD:
                mode = "stop"
            if mode != "stop" and CLOSE_CALL[0] <= answers["mode"].probabilities.get("teach", 0.0) <= CLOSE_CALL[1]:
                # The details of the action can sway this, so look again at only what the user said.
                again = self.sarvam.decide({"user_said": text}, {"mode": questions["mode"]})["mode"]
                notes.append(f"looked again: mode={again.choice} p={again.probabilities}")
                mode = "stop" if again.choice == "stop" else "teach" if again.probabilities["teach"] >= TEACH_THRESHOLD else "do"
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

    def read_answer(self, text: str, asked: str) -> str:
        """'yes', 'no' or 'other'. Anything short of a clear yes never sends."""
        norm = _normalize(text)
        if set(norm.split()) & NO_WORDS or norm in NO_PHRASES:
            return "no"
        if norm in YES_PHRASES:
            return "yes"
        try:
            answers = self.sarvam.decide(
                {"assistant_asked": asked, "user_replied": text},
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
        # Without this reminder, someone who writes in English is answered in Hindi.
        codes = re.findall(r"^\[([a-z]{2}-IN)", "\n".join(str(m.get("content") or "") for m in turn if m["role"] == "user"), re.MULTILINE)
        language = {"reply_in": LANGUAGE_NAMES.get(codes[-1], codes[-1])} if codes else {}
        content = json.dumps({**result, **language}, ensure_ascii=False)
        if call_id:
            turn.append({"role": "tool", "tool_call_id": call_id, "content": content})
        else:
            # After a yes or no there is no open tool call, so the result rides on a user message.
            if not turn:
                turn.append({"role": "user", "content": "(No answer yet.)"})
            turn[-1]["content"] += f"\n(Result of {tool}: {content})"
        msg = self.sarvam.chat(self._messages(turn), tools=tool_schemas(), tool_choice="none")
        code = codes[-1] if codes else ""
        reply = _clean(msg.content, code)
        if code:
            reply = in_language(self.sarvam, reply, code)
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


_YOU_CAN = (
    "(Note from the app: you can work in the phone's other apps and on the home screen, with use_phone: tap, type, scroll, hold, swipe, drag and delete. fill_form fills in the form "
    "on the screen. The app itself asks for a yes before anything that lasts. If that does what they asked for, call it now. If not, repeat your answer.)"
)


def _form_goal(details: str) -> str:
    known = "" if details.lower() == "none" else f" The user already gave: {details}."
    return (
        f"Fill in the form that is open on the screen.{known} Go through the boxes from the top, one at a time: ask the user for "
        "that one detail, in one full question in their own language, and type exactly what they answer into that box before you ask about the next one. "
        "If the last step is an answer that is not in its box yet, type it now. Never make anything up. Leave optional boxes empty. Do not submit it: finish when the required boxes are filled, and say that they should check it and submit it themselves."
    )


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


def _clean(content: str | None, language: str) -> str:
    # The model sometimes starts like the user's messages do: "[en-IN, Fri 25 Dec 2026 18:59]".
    text = re.sub(r"^\s*(\[[a-z]{2}-IN\b[^\]]*\]\s*)+", "", content or "")
    return one_script(re.sub(r"[*_#`]", "", text.strip())) or phrase("failed", language)


def _no_safe_claim(reply: str, asked: str, language: str) -> str:
    """Never let the model tell someone that a link or message is safe."""
    if ASKED_ABOUT_LINK.search(asked) and SAFE_CLAIM.search(reply) and not NEGATION.search(reply):
        return phrase("unconfirmed", language)
    return reply


def failure_reply(e: SarvamError, language: str) -> str:
    return phrase("no_service" if e.out_of_credits else "failed", language)
