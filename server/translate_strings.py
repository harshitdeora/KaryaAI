"""Writes the app's screen text in the languages it does not have yet, with Sarvam 105B. This spends credits.

  cd server
  python translate_strings.py          only what is missing
  python translate_strings.py bn ta    only these languages

English and Hindi are written by hand. The other languages come from here and still need a check by people who speak them.
A line that is already there is never changed, so corrections stay.
"""

from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor

from karya.config import REPO_ROOT, load_settings
from karya.operate import tool
from karya.sarvam import Sarvam, SarvamError

RES = REPO_ROOT / "android/app/src/main/res"
LANGUAGES = {
    "bn": "Bengali", "gu": "Gujarati", "kn": "Kannada", "ml": "Malayalam", "mr": "Marathi", "or": "Odia", "pa": "Punjabi (Gurmukhi script)",
    "ta": "Tamil", "te": "Telugu",
}
BATCH = 12
HOLES = re.compile(r"%(?:\d+\$)?[sd]|%%|\\n")
SCRIPTS = {"bn": 0x0980, "gu": 0x0A80, "kn": 0x0C80, "ml": 0x0D00, "mr": 0x0900, "or": 0x0B00, "pa": 0x0A00, "ta": 0x0B80, "te": 0x0C00}

PROMPT = """\
You translate the text of KaryaAI, a voice helper app on Android phones, into {language}. Its users are everyday people in India, many new to smartphones. \
You get each line in English and Hindi. Call save with every line translated.
- Use the simple words people really say, not formal or bookish ones. Common English phone words (app, PIN, OTP, UPI, link, message, photo, screen, server) stay, \
written in {language} script, except the names KaryaAI, Sarvam AI, Sarvam, WhatsApp, Android, Play Store, Wikipedia and UPI, PIN, OTP, which stay in English letters.
- Speak to the user politely. When KaryaAI says "I", it is a woman speaking.
- Buttons are short: keep the translation about as short as the English.
- Keep %1$s, %2$d, %% and \\n exactly as they are. Keep numbers and ₹ amounts.
- What is said in the English line must all be there. Add nothing."""


def lines(path) -> dict[str, str]:
    if not path.exists():
        return {}
    return {e.get("name"): "".join(e.itertext()) for e in ET.parse(path).getroot() if e.get("translatable") != "false"}


def wordless(text: str) -> bool:
    """Only a placeholder and signs, so it is the same in every language."""
    return not re.search(r"[^\W\d_]", HOLES.sub("", text))


def fault(key: str, source: str, text: str, tag: str) -> str:
    if sorted(HOLES.findall(source)) != sorted(HOLES.findall(text)):
        return "the placeholders differ"
    if re.search(r"[^\W\d_]", text) and not any(SCRIPTS[tag] <= ord(c) < SCRIPTS[tag] + 128 for c in text):
        return "it is not in the right script"
    # Another Indian script in the middle of a word is a slip of the model.
    others = [c for c in text if 0x0900 <= ord(c) < 0x0D80 and not SCRIPTS[tag] <= ord(c) < SCRIPTS[tag] + 128 and c not in "।॥"]
    return f"it has letters of another script: {''.join(others)}" if others else ""


def translate(sarvam: Sarvam, tag: str, batch: list[tuple[str, str, str]]) -> dict[str, str]:
    done: dict[str, str] = {}
    problems = ""
    for _ in range(4):
        left = [row for row in batch if row[0] not in done]
        if not left:
            break
        save = tool("save", "The translated lines.", [k for k, _, _ in left], **{k: {"type": "string"} for k, _, _ in left})
        asked = json.dumps({k: {"english": en, "hindi": hi} for k, en, hi in left}, ensure_ascii=False, indent=1)
        try:
            msg = sarvam.chat([{"role": "system", "content": PROMPT.format(language=LANGUAGES[tag])}, {"role": "user", "content": asked + problems}],
                              tools=[save], tool_choice="required", room=6000)
            got = json.loads(msg.tool_calls[0].function.arguments) if msg.tool_calls else {}
        except (SarvamError, ValueError) as e:
            print(f"{tag}: {e}")
            continue
        wrong = []
        for key, en, _ in left:
            # The files keep apostrophes and line breaks escaped, so that Android reads them as they are.
            text = re.sub(r"(?<!\\)'", r"\\'", str(got.get(key) or "").strip().replace("\n", "\\n"))
            why = fault(key, en, text, tag) if text else "it is missing"
            if why:
                wrong.append(f"{key}: {why}")
            else:
                done[key] = text
        problems = "\n\nLast time these were wrong: " + "; ".join(wrong) if wrong else ""
    return done


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    settings = load_settings()
    english, hindi = lines(RES / "values/strings.xml"), lines(RES / "values-hi/strings.xml")
    tags = [t for t in sys.argv[1:] if t in LANGUAGES] or list(LANGUAGES)
    have = {t: lines(RES / f"values-{t}/strings.xml") for t in tags}
    jobs = []
    for t in tags:
        have[t].update({k: en for k, en in english.items() if wordless(en)})
        missing = [(k, en, hindi.get(k, "")) for k, en in english.items() if k not in have[t]]
        jobs += [(t, missing[i:i + BATCH]) for i in range(0, len(missing), BATCH)]
    with ThreadPoolExecutor(4) as pool:
        for (t, _), done in zip(jobs, pool.map(lambda job: translate(Sarvam(settings), *job), jobs)):
            have[t].update(done)
    short = 0
    for t in tags:
        rows = "".join(f'    <string name="{k}">{have[t][k].replace("&", "&amp;").replace("<", "&lt;")}</string>\n' for k in english if k in have[t])
        path = RES / f"values-{t}/strings.xml"
        path.parent.mkdir(exist_ok=True)
        path.write_text(f'<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by translate_strings.py. Please correct what does not sound right. -->\n<resources>\n{rows}</resources>\n', encoding="utf-8", newline="\n")
        left = [k for k in english if k not in have[t]]
        short += len(left)
        print(f"{t}: {len(english) - len(left)} of {len(english)}", "missing: " + ", ".join(left) if left else "")
    return 1 if short else 0


if __name__ == "__main__":
    sys.exit(main())
