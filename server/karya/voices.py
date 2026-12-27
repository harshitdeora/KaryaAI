"""Which voice speaks which language.

Bulbul v4 voices are tied to a language. Languages without a v4 voice that suits a chat
fall back to Bulbul v3, whose voices speak every language.
"""

from __future__ import annotations

import logging
import re
from contextvars import ContextVar
from typing import Any

log = logging.getLogger(__name__)

FALLBACK_MODEL = "bulbul:v3"
FALLBACK_SPEAKER = "ishita"
FALLBACK_MAN = "shubh"

# Whether KaryaAI speaks as a man in this request. The user chooses it in the app, and it changes the voice and the verbs.
as_man: ContextVar[bool] = ContextVar("as_man", default=False)

# How lively it sounds. Above this, some words come out wrong.
LIVELINESS = 0.75

# One friendly voice per language, in the style of a chat and not of customer care. As a woman, KaryaAI
# has no v4 voice for Punjabi and Tamil. "enhi" voices handle Hinglish well.
V4_SPEAKERS = {
    "hi-IN": "sanchita_enhi_companion",
    "en-IN": "sanchita_en_companion",
    "bn-IN": "roopa_bn_conversational",
    "gu-IN": "pooja_gu_conversational",
    "kn-IN": "chaitra_kn_conversation",
    "mr-IN": "ishita_mr_conversational",
    "te-IN": "kavitha_te_conversation",
}

# The same for someone who chose a man's voice. Tamil and English use v3: the Tamil ones here are for
# reading stories, and the friendly English ones sound almost like a woman.
V4_MEN = {
    "hi-IN": "shubh_enhi_companion",
    "bn-IN": "arnab_bn_conversation",
    "gu-IN": "bhavik_gu_conversation",
    "kn-IN": "chetan_kn_conversation",
    "ml-IN": "midhun_ml_companion",
    "mr-IN": "nilesh_mr_conversation",
    "od-IN": "niranjan_or_companion",
    "pa-IN": "anand_pa_conversation",
    "te-IN": "charan_te_companion",
}

SUPPORTED_LANGUAGES = set(V4_SPEAKERS) | {"od-IN", "ml-IN", "pa-IN", "ta-IN"}
DEFAULT_LANGUAGE = "hi-IN"


def normalize_language(code: str | None) -> str:
    """Map whatever speech-to-text detected onto a language we can speak."""
    if code in SUPPORTED_LANGUAGES:
        return code
    return DEFAULT_LANGUAGE


# Where each script starts in Unicode. Every block is 128 characters long.
_SCRIPTS = {
    0x0900: "hi-IN", 0x0980: "bn-IN", 0x0A00: "pa-IN", 0x0A80: "gu-IN", 0x0B00: "od-IN",
    0x0B80: "ta-IN", 0x0C00: "te-IN", 0x0C80: "kn-IN", 0x0D00: "ml-IN",
}


# Hindi words as people type them in English letters. None of them is an English word.
_HINGLISH = set("""
kya hai hain mein karo karna kardo karke nahi nahin mujhe mera meri mere aap aapka yeh woh kaise kahan kab kyun kyon
lagao lagana lagado bhejo bhejna dikhao dikhana batao batana bolo kholo kholna chahiye wala wali raha rahi rahe tha thi
kar yahan yaha wahan waha hatao hatana hatado dijiye dedo karke karte isko usko iska uska unko mujhko hume humein
hua gaya gayi aur bhi abhi subah shaam baje kitna kitne kitni sunao padho hoga sakte sakta sakti kisne kaun yaar
""".split())


def typed_language(text: str, app_language: str) -> str:
    """The language of typed text, going by its script, so that the reply is in the same one.

    English letters could be any language, so then the app's own language decides, except that Hindi words typed into an
    English app are Hindi. Marathi and Hindi share a script.
    """
    app_language = normalize_language(app_language)
    letters = [_SCRIPTS[block] for c in text if (block := ord(c) & ~0x7F) in _SCRIPTS and c not in "।॥"]
    if not letters:
        hinglish = app_language == "en-IN" and any(w in _HINGLISH for w in re.findall(r"[a-z]+", text.lower()))
        return "hi-IN" if hinglish else app_language
    most = max(set(letters), key=letters.count)
    return app_language if most == "hi-IN" and app_language == "mr-IN" else most


def one_script(text: str) -> str:
    """Repair words that the model wrote half in one script and half in another, such as a Hindi name that ends in a Telugu letter.

    The Indian scripts lie in the same order in Unicode, so the same sound is the same number of places into each block.
    Whole words in another script are left alone: they can be a name or a quote.
    """
    blocks = [b for c in text if (b := ord(c) & ~0x7F) in _SCRIPTS and c not in "।॥"]
    if len(set(blocks)) < 2:
        return text
    most = max(set(blocks), key=blocks.count)

    def repair(word: re.Match[str]) -> str:
        found = {b for c in word[0] if (b := ord(c) & ~0x7F) in _SCRIPTS}
        if most not in found or len(found) < 2:
            return word[0]
        fixed = "".join(chr(most + (ord(c) & 0x7F)) if (ord(c) & ~0x7F) in _SCRIPTS else c for c in word[0])
        return re.sub(r"[\u200b-\u200d]$", "", fixed)

    return re.sub(r"[^\s।॥]+", repair, text)


def pick_voice(language: str, preferred_model: str, man: bool = False) -> tuple[str, str]:
    """Return (model, speaker) for a language.

    `preferred_model` is any Bulbul v4 model (it comes from TTS_MODEL). All v4
    models share the same voice IDs, so the table above works for each of them.
    """
    language = normalize_language(language)
    speaker = (V4_MEN if man else V4_SPEAKERS).get(language)
    if speaker and preferred_model.startswith("bulbul:v4"):
        return preferred_model, speaker
    return FALLBACK_MODEL, FALLBACK_MAN if man else FALLBACK_SPEAKER


LANGUAGE_NAMES = {
    "hi-IN": "Hindi, in Devanagari", "en-IN": "English", "bn-IN": "Bengali", "gu-IN": "Gujarati", "kn-IN": "Kannada", "ml-IN": "Malayalam",
    "mr-IN": "Marathi", "od-IN": "Odia", "pa-IN": "Punjabi", "ta-IN": "Tamil", "te-IN": "Telugu",
}


def in_language(sarvam: Any, text: str, language: str) -> str:
    """The text in the user's language. The model sometimes answers in Hindi whatever it was asked in."""
    indian = sum(c.isalpha() and ord(c) & ~0x7F in _SCRIPTS for c in text)
    # An English sentence can quote a Hindi name, but no whole sentence of the reply may be in Hindi.
    if language == "en-IN":
        parts = [text, *(p for p in re.split(r"[.?!।]", text) if len(p.split()) > 2)]
        wrong = any(2 * sum(c.isalpha() and ord(c) & ~0x7F in _SCRIPTS for c in p) > sum(map(str.isalpha, p)) for p in parts)
    elif not indian:  # a whole sentence in English letters, not only the name of an app
        wrong = len(re.findall(r"[A-Za-z]{2,}", text)) >= 4
    else:
        wrong = typed_language(text, language) != language
    if not wrong:
        return text
    # Without the chat before it: that is what led the model into the other language.
    alone = [
        {"role": "system", "content": f"Translate the user's message into {LANGUAGE_NAMES.get(language, language)}. Keep names, numbers and links as they are. Answer with the translation only."},
        {"role": "user", "content": text},
    ]
    from .sarvam import SarvamError  # it imports this file

    try:
        again = one_script((sarvam.chat(alone, think=False).content or "").strip())
        return again or text
    except SarvamError as e:  # Better in the wrong language than not at all.
        log.warning("this stays in the wrong language: %s", e)
        return text
