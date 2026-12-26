"""Stand-ins for Sarvam, so nothing here needs a key or spends credits."""

from __future__ import annotations

import io
import json
import re
import wave
from types import SimpleNamespace as NS

from karya.sarvam import Timings, Transcript


def tool_call(name, args, call_id="call_1"):
    arguments = args if isinstance(args, str) else json.dumps(args, ensure_ascii=False)
    return NS(content=None, tool_calls=[NS(id=call_id, function=NS(name=name, arguments=arguments))])


def text_msg(text):
    return NS(content=text, tool_calls=None)


def noul(p):
    return NS(type="noul", noul=p)


def choice(pick, p=0.9):
    return NS(type="choice", choice=pick, probabilities={pick: p})


def prism(mode=None, risky=0.0, yes=None, new_request=0.0):
    answers = {}
    if mode:
        answers |= {"mode": choice(mode), "risky": noul(risky)}
    if yes is not None:
        answers |= {"yes": noul(yes), "new_request": noul(new_request)}
    return answers


def reply_check(claims=0.0, asks=0.0, pays=0.0, steps=0.0, refuses=0.0):
    return {"claims_done": noul(claims), "asks": noul(asks), "pays": noul(pays), "steps": noul(steps), "refuses": noul(refuses)}


def silence(seconds=0.6, rate=16_000) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(b"\0\0" * int(rate * seconds))
    return buf.getvalue()


class ScriptedSarvam:
    """Gives the answers it was handed, in order. An exception in the list is raised."""

    def __init__(self, chats=(), decisions=(), quick=()):
        self.quick = list(quick)
        self.chats, self.decisions = list(chats), list(decisions)
        self.chat_calls, self.decide_calls = [], []
        self.timings = Timings()

    @staticmethod
    def _next(items):
        item = items.pop(0)
        if isinstance(item, Exception):
            raise item
        return item

    def chat(self, messages, tools=None, tool_choice="auto", think=True, room=1024):
        self.chat_calls.append((messages, tool_choice))
        return self._next(self.chats)

    def decide(self, state, questions):
        self.decide_calls.append((state, questions))
        if not self.decisions and set(questions) == {"claims_done", "asks", "pays", "steps", "refuses"}:
            return reply_check()  # most tests are not about this check
        return self._next(self.decisions)

    def operate(self, messages, tools, think=True, room=2048):
        if not think and len(messages) == 2 and len(tools) > 1:  # the first, quick look at a screen
            return self._next(self.quick) if self.quick else text_msg("")
        self.chat_calls.append((messages, "auto"))
        return self._next(self.chats)

    def transcribe(self, wav, language=None):
        return Transcript("text bada karo", "hi-IN")


    def speak(self, text, language, codec="mp3"):
        return silence()


class KeywordSarvam(ScriptedSarvam):
    """Follows simple keyword rules. Good enough to click through the app without credits."""

    def transcribe(self, wav, language=None):
        return Transcript("", "hi-IN")  # nobody is really speaking to the emulator

    RULES = [
        (r"upi|यूपीआई", "practice_upi", {}),
        (r"check|चेक|जाँच|asli|असली", "check_message", {}),
        (r"alarm|अलार्म", "set_alarm", {"hour": 6, "minute": 0, "label": "सुबह"}),
        (r"(bhej|भेज|send).*|(photo|फोटो|फ़ोटो).*(bhej|भेज)", "send_whatsapp_photo", {"contact_name": "Rahul", "photo_in_english": "latest"}),
        (r"photo|फोटो|फ़ोटो", "find_photo", {"photo_in_english": "temple"}),
        (r"ringtone|रिंगटोन", "show_me_how", {"goal": "Change the ringtone", "app": "Settings"}),
        (r"(sikha|सिखा).*(wi-?fi|वाई)|(wi-?fi|वाई).*(sikha|सिखा)", "show_me_how", {"goal": "Turn Wi-Fi on or off", "app": "Settings"}),
        (r"dark|डार्क", "use_phone", {"goal": "Turn on dark theme", "app": "Settings"}),
        (r"timer|टाइमर", "set_timer", {"seconds": 300}),
        (r"screen.*(padh|पढ़)|(padh|पढ़).*screen", "read_screen", {"how": "aloud"}),
        (r"padh|पढ़|kitab|किताब", "read_page", {}),
        (r"form|फ़ॉर्म|फॉर्म", "fill_form", {"details": "none"}),
        (r"aadhaar|आधार", "official_site", {"topic": "aadhaar", "goal": "Download the Aadhaar card"}),
        (r"text|टेक्स्ट|अक्षर|font", "set_text_size", {"level": "larger"}),
        (r"khol|खोल|open", "open_app", {"app_name": "Settings"}),
    ]

    def chat(self, messages, tools=None, tool_choice="auto", think=True, room=1024):
        last = messages[-1]
        if tools and tools[0]["function"]["name"] == "ask_questions":
            return tool_call("ask_questions", {"questions": [{"question": "पौधे खाना कैसे बनाते हैं?", "answer": "धूप से।"}, {"question": "वे कौन सी गैस देते हैं?", "answer": "ऑक्सीजन।"}]})
        if tools is None:
            return text_msg("1. Open Settings\n2. Tap Network & internet\n3. Tap Internet\n4. Turn on Wi-Fi\n"
                            "5. Tap Display\n6. Tap Display size and text\n7. Slide Font size")
        if tool_choice == "none":
            found = re.findall(r'"status": "(\w+)"', last["content"])
            return text_msg({
                "done": "हो गया।", "shown": "यह लीजिए, स्क्रीन पर देखिए।", "cancelled": "ठीक है, नहीं किया।",
                "needs_confirmation": "यह फ़ोटो WhatsApp पर भेज दूँ?", "stopped": "ठीक है, रुक गई।",
                "refused": "इसमें ख़तरा है, इसलिए मैं यह नहीं करूँगी।",
                "error": "माफ़ कीजिए, यह नहीं हो पाया।",
            }.get(found[-1] if found else "", "ठीक है।"))
        said = last["content"].split("] ", 1)[-1].lower()
        for pattern, name, args in self.RULES:
            if re.search(pattern, said):
                to = re.match(r"(\S+) (?:ko|को) ", said)
                if name == "send_whatsapp_photo" and to:
                    args = {**args, "contact_name": to.group(1)}
                return tool_call(name, args)
        return text_msg("नमस्ते! बताइए, फ़ोन पर क्या करना है?")

    def operate(self, messages, tools, think=True, room=2048):
        """Walks to the dark theme switch, whatever was asked. In a lesson, to the setting it is about."""
        names = {t["function"]["name"] for t in tools}
        if "read_lines" in names:
            return tool_call("read_lines", {"ranges": [{"first": 0, "last": 999}]})
        if "report" in names:
            return tool_call("report", {"wants": messages[1]["content"].split("In short: ")[-1], "places": []})
        if "show_item" in names:
            return self._next_on_screen(messages[1]["content"])
        screen = messages[1]["content"].split("SCREEN NOW:")[1]
        if re.search(r"dark theme.*\(on\)", screen, re.IGNORECASE):
            return tool_call("finish", {"result": "Dark theme is on"})
        for wanted in ("dark theme", "display"):
            found = re.search(rf"\[(\d+)\] \w+: {wanted}", screen, re.IGNORECASE)
            if found:
                return tool_call("tap", {"item": int(found[1])})
        return tool_call("scroll", {"direction": "down"}) if "More below: yes" in screen else tool_call("give_up", {"reason": "not found"})

    def decide(self, state, questions):
        answers = {}
        if set(questions) & {"fits", "finished", "wanted"}:
            return {k: noul(0.9 if k in {"fits", "finished", "wanted"} else 0.0) for k in questions}
        said = str(state.get("user_said", "")).lower() if isinstance(state, dict) else ""
        for key, q in questions.items():
            if key == "mode":
                stop = re.search(r"pin|otp|₹|rupay|रुपय|paisa|पैसे", said)
                teach = re.search(r"sikha|सिखा|kaise|कैसे|how", said)
                answers[key] = choice("stop" if stop else "teach" if teach else "do")
            elif q["type"] == "noul":
                words = {w for w in re.findall(r"\w+", json.dumps(state, ensure_ascii=False).lower()) if len(w) > 3}
                hit = bool(words & {"blocked", "otp", "lottery", "prize", "urgent", "arrest", "winner"})
                answers[key] = noul(0.95 if hit and key not in {"done", "risky", "new_request", "claims_done", "asks", "pays"} else 0.05)
        return answers

    @staticmethod
    def _next_on_screen(asked):
        task, done, screen = re.split(r"done so far:|screen now:", asked.lower())
        if "wi-fi" in task:
            wanted = ["wi-fi", "internet", "network & internet"]
        elif "ringtone" in task:
            wanted = ["phone ringtone", "sound & vibration"]
        else:
            wanted = ["font size", "display size and text", "display"]
        for w in wanted:
            found = re.search(rf"\[(\d+)\] [a-z ]+: ({re.escape(w)}[^|\n]*)", screen)
            if found and f"tapped {found[2].strip()}" not in done:
                return tool_call("show_item", {"item": int(found[1])})
        return tool_call("scroll", {"direction": "down"}) if "more below: yes" in screen else tool_call("go_back", {})
