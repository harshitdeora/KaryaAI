"""Which voice speaks which language.

Bulbul v4 voices are tied to a language. Languages without a v4 voice in the
installed SDK fall back to Bulbul v3, whose voices speak every language.
"""

from __future__ import annotations

FALLBACK_MODEL = "bulbul:v3"
FALLBACK_SPEAKER = "ishita"

# One clear, friendly voice per language. "enhi" voices handle Hinglish well.
V4_SPEAKERS = {
    "hi-IN": "ishita_enhi_customer",
    "en-IN": "ishita_en_customer",
    "bn-IN": "roopa_bn_conversational",
    "gu-IN": "pooja_gu_conversational",
    "kn-IN": "chaitra_kn_conversation",
    "mr-IN": "ishita_mr_conversational",
    "pa-IN": "anand_pa_conversation",
    "ta-IN": "gokul_ta_narration",
    "te-IN": "kavitha_te_conversation",
}

SUPPORTED_LANGUAGES = set(V4_SPEAKERS) | {"od-IN", "ml-IN"}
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


def typed_language(text: str, app_language: str) -> str:
    """The language of typed text, going by its script, so that the reply is in the same one.

    English letters could be English or Hinglish, so then the app's own language decides. Marathi and Hindi share a script.
    """
    app_language = normalize_language(app_language)
    letters = [_SCRIPTS[block] for c in text if (block := ord(c) & ~0x7F) in _SCRIPTS and c not in "।॥"]
    if not letters:
        return app_language
    most = max(set(letters), key=letters.count)
    return app_language if most == "hi-IN" and app_language == "mr-IN" else most


def pick_voice(language: str, preferred_model: str) -> tuple[str, str]:
    """Return (model, speaker) for a language.

    `preferred_model` is any Bulbul v4 model (it comes from TTS_MODEL). All v4
    models share the same voice IDs, so the table above works for each of them.
    """
    language = normalize_language(language)
    speaker = V4_SPEAKERS.get(language)
    if speaker and preferred_model.startswith("bulbul:v4"):
        return preferred_model, speaker
    return FALLBACK_MODEL, FALLBACK_SPEAKER
