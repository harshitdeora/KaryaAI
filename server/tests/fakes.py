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

    def __init__(self, chats=(), decisions=()):
        self.chats, self.decisions = list(chats), list(decisions)
        self.chat_calls, self.decide_calls = [], []
        self.timings = Timings()

    @staticmethod
    def _next(items):
        item = items.pop(0)
        if isinstance(item, Exception):
            raise item
        return item

    def chat(self, messages, tools=None, tool_choice="auto", think=True):
        self.chat_calls.append((messages, tool_choice))
        return self._next(self.chats)

    def decide(self, state, questions):
        self.decide_calls.append((state, questions))
        return self._next(self.decisions)

    def transcribe(self, wav, language=None):
        return Transcript("text bada karo", "hi-IN")

    def look(self, messages):
        return self._next(self.chats)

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
        (r"(bhej|भेज|send).*|(photo|फोटो|फ़ोटो).*(bhej|भेज)", "send_whatsapp_photo", {"contact_name": "Rahul", "photo": "latest"}),
        (r"photo|फोटो|फ़ोटो", "find_photo", {"description": "temple"}),
        (r"ringtone|रिंगटोन", "show_me_how", {"goal": "Change the ringtone", "app": "Settings"}),
        (r"wi-?fi|वाई", "show_me_how", {"goal": "Turn Wi-Fi on or off", "app": "Settings"}),
        (r"text|टेक्स्ट|अक्षर|font", "set_text_size", {"level": "larger"}),
        (r"khol|खोल|open", "open_app", {"app_name": "Settings"}),
    ]

    def chat(self, messages, tools=None, tool_choice="auto", think=True):
        last = messages[-1]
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

    def decide(self, state, questions):
        answers = {}
        said = str(state.get("user_said", "")).lower() if isinstance(state, dict) else ""
        for key, q in questions.items():
            if key == "mode":
                stop = re.search(r"pin|otp|₹|rupay|रुपय|paisa|पैसे", said)
                teach = re.search(r"sikha|सिखा|kaise|कैसे|how", said)
                answers[key] = choice("stop" if stop else "teach" if teach else "do")
            elif key == "next":
                answers[key] = self._next_on_screen(state, q["criteria"])
            elif q["type"] == "noul":
                words = {w for w in re.findall(r"\w+", json.dumps(state, ensure_ascii=False).lower()) if len(w) > 3}
                hit = bool(words & {"blocked", "otp", "lottery", "prize", "urgent", "arrest", "winner"})
                if "looking for" in q["instructions"]:
                    hit = str(state["looking_for"]).lower() in q["instructions"].lower()
                answers[key] = noul(0.95 if hit and key not in {"done", "risky", "new_request"} else 0.05)
        return answers

    @staticmethod
    def _next_on_screen(state, options):
        task = state["task"].lower()
        if "wi-fi" in task:
            wanted = ["wi-fi", "internet", "network & internet"]
        elif "ringtone" in task:
            wanted = ["phone ringtone", "sound & vibration"]
        else:
            wanted = ["font size", "display size and text", "display"]
        for w in wanted:
            for key, text in options.items():
                label = text.split(": ", 1)[-1].split("\n")[0].lower()
                if key.startswith("e") and label.startswith(w) and f"tapped {label}" not in [t.lower() for t in state["steps_already_taken"]]:
                    return choice(key)
        return choice("scroll" if "scroll" in options else "none")

    def look(self, messages):
        n = sum(1 for part in messages[0]["content"] if part["type"] == "image_url")
        return json.dumps([f"Photo {i}: a temple with a red flag" if i % 2 == 0 else f"Photo {i}: a paper bill" for i in range(n)])
