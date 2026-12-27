"""Names the user says, found on the screen even when they are written in another script.

Speech to text writes "देवांशु पे क्लिक करो" while the chat is called "Devanshu". Both are reduced to how they sound, and compared.
Only names that really agree count: close is not enough, because a wrong tap is worse than a question.
"""

from __future__ import annotations

import re
import unicodedata
from difflib import SequenceMatcher

# The Indian scripts share one layout in Unicode, so each letter can be read as its Devanagari one.
_BLOCKS = range(0x0900, 0x0D80, 0x80)
_LETTERS = {
    **dict.fromkeys("कखक़ख़", "k"), **dict.fromkeys("गघग़", "g"), **dict.fromkeys("चछ", "c"), **dict.fromkeys("जझज़", "j"),
    **dict.fromkeys("टठतथ", "t"), **dict.fromkeys("डढदधड़ढ़", "d"), **dict.fromkeys("ङञणनऩ", "n"), **dict.fromkeys("पफफ़", "p"),
    **dict.fromkeys("बभ", "b"), "म": "m", **dict.fromkeys("यय़", "y"), **dict.fromkeys("रऱ", "r"), **dict.fromkeys("लळऴ", "l"), "व": "v",
    **dict.fromkeys("शषस", "s"), "ह": "h", **dict.fromkeys("इईएऐऍऎिीेैॅॆ", "i"), **dict.fromkeys("उऊओऔऑऒुूोौॉॊ", "u"), "ऋ": "ri", "ृ": "ri",
    **dict.fromkeys("ंँ", "n"),
}
_LETTERS["\u093c"] = ""  # the dot below, which is a letter of its own in this file
_LATIN = [
    ("ch", "c"), ("sh", "s"), ("ph", "p"), ("ck", "k"), ("x", "ks"), ("q", "k"), ("f", "p"), ("z", "j"), ("w", "v"), ("ee", "i"), ("oo", "u"),
    ("ai", "i"), ("ei", "i"), ("ay", "i"), ("ey", "i"), ("au", "u"), ("ou", "u"), ("e", "i"), ("o", "u"), ("a", ""),
]


def _plain(text: str) -> str:
    text = unicodedata.normalize("NFKC", text).casefold()
    # Vowel signs are marks, not letters, so they must be kept by hand. Emoji and punctuation go.
    return " ".join("".join(c if c.isalnum() or unicodedata.category(c) in {"Mn", "Mc"} else " " for c in text).split())


def sound(word: str) -> str:
    """Roughly how a word sounds. Without "a", which Indian scripts mostly leave out, and without the h in nhi or rha."""
    out = []
    for c in unicodedata.normalize("NFC", _plain(word)):
        code = ord(c)
        if any(code in range(b, b + 0x80) for b in _BLOCKS):
            if c.isdecimal():
                out.append(str(unicodedata.digit(c)))
                continue
            # Tamil has one letter for s and ch, and names mostly mean s.
            out.append("s" if c == "ச" else _LETTERS.get(chr(0x0900 + (code - 0x0900) % 0x80), ""))
        else:
            out.append(c)
    said = "".join(out)
    if re.search("[a-z]", _plain(word)):
        for a, b in _LATIN:
            said = said.replace(a, b)
        said = said.replace("c", "k") if "c" in said and "ch" not in word.casefold() else said
    said = said[:1] + said[1:].replace("h", "").replace("y", "i")
    said = re.sub(r"(\D)\1+", r"\1", said)
    # नहीं is written nahi, not nahin.
    return said[:-1] if re.search("[\u0902\u0901]$", unicodedata.normalize("NFC", word.strip())) and said.endswith("n") else said


def sounds(text: str) -> list[str]:
    return [s for s in map(sound, _plain(text).split()) if s]


def agreement(name: str, label: str) -> int:
    """3: the same name. 2: the same in another script. 1: the start of a longer one, such as Devanshu for Devanshu Gupta. 0: no."""
    label = re.sub(r"\s*\((you|आप|तुम्ही|আপনি|તમે|ನೀವು|നിങ്ങൾ|ଆପଣ|ਤੁਸੀਂ|நீங்கள்|మీరు)\)\s*$", "", label.split("\n")[0].strip(), flags=re.IGNORECASE)
    if not _plain(name):
        return 0
    if _plain(name) == _plain(label):
        return 3
    said, written = sounds(name), sounds(label)
    if sum(map(len, said)) < 2:
        return 0
    if "".join(said) == "".join(written):
        return 2
    if written[: len(said)] == said and sum(map(len, said)) >= 3:
        return 1
    # "archive" for Archived
    a, b = _plain(name), _plain(label)
    return 1 if len(a) >= 5 and b.startswith(a) and len(b) - len(a) <= 2 else 0


def alike(name: str, label: str) -> bool:
    """Whether both could be the same app: यूट्यूब and YouTube, insta and Instagram. Far looser than `agreement`, so never for a tap."""
    a, b = "".join(sounds(name)), "".join(sounds(label))
    return bool(a and b) and (a in b or b in a or SequenceMatcher(None, a, b).ratio() >= 0.6)


def find(names: list[str], labels: dict[int, str]) -> int | None:
    """The one item with this name. None if there is none, or more than one that fits equally well."""
    for name in names:
        ranked = sorted(((agreement(name, label), n) for n, label in labels.items()), reverse=True)
        if ranked and ranked[0][0]:
            return ranked[0][1] if len(ranked) == 1 or ranked[1][0] < ranked[0][0] else None
    return None


def mentioned(label: str, text: str) -> bool:
    """Did the user say this name somewhere in their words, in any script?"""
    want, said = sounds(label.split("\n")[0].split("(")[0]), sounds(text)
    if sum(map(len, want)) < 3:
        return False
    return any(said[i : i + len(want)] == want for i in range(len(said) - len(want) + 1))


def _words(text: str) -> set[str]:
    return {_plain(w) for w in text.split()}


_PRESS = _words(
    "click clik tap press touch open select choose dabao dabaao dabaiye dabado dabaye kholo kholiye khol kholna khole kholen dabana "
    "क्लिक टैप प्रेस टच ओपन सेलेक्ट दबाओ दबाएं दबाएँ दबाइए दबाना दबा खोलो खोलें खोलिए खोल खोलना खोले दाबा दाब उघडा उघड "
    "ক্লিক ট্যাপ টিপুন টেপো চাপুন চাপো খুলুন খোলো খোল ওপেন ક્લિક ટેપ દબાવો દબાવ ખોલો ખોલ ઓપન ಕ್ಲಿಕ್ ಟ್ಯಾಪ್ ಒತ್ತಿ ಒತ್ತು ತೆರೆಯಿರಿ ತೆರೆ ಓಪನ್ "
    "ക്ലിക്ക് ടാപ്പ് അമർത്തുക അമർത്തൂ തുറക്കുക തുറക്കൂ ഓപ്പൺ କ୍ଲିକ୍ ଟାପ୍ ଦବାନ୍ତୁ ଦବାଅ ଖୋଲନ୍ତୁ ଖୋଲ ଓପନ୍ ਕਲਿੱਕ ਕਲਿਕ ਟੈਪ ਦਬਾਓ ਖੋਲ੍ਹੋ ਖੋਲੋ ਓਪਨ "
    "கிளிக் டேப் அழுத்து அழுத்துங்கள் திற திறக்கவும் ஓபன் క్లిక్ ట్యాప్ నొక్కు నొక్కండి తెరువు తెరవండి ఓపెన్"
)
_HELPERS = _words(
    "karo kar karen kare kariye karna kardo do dijiye dena please plz na now ab zara jara bhai yaar ok okay "
    "करो कर करें करे करिए कीजिए करना करदो दो दीजिए देना दे ना न अब ज़रा जरा भाई यार प्लीज़ प्लीज ओके करा कर द्या দাও করো করুন দিন કરો કર આપો ಮಾಡಿ ಮಾಡು "
    "ചെയ്യുക ചെയ്യൂ ചെയ്യ് କରନ୍ତୁ କର ਕਰੋ ਕਰ ਦਿਓ செய் செய்யவும் செய்யுங்கள் చేయి చేయండి"
)
_AFTER = _words(
    "pe par ko per wale wala wali ki ka ke this that the on in chat button option icon tab vala vali "
    "पे पर को वाले वाला वाली की का के इस उस यह ये चैट बटन ऑप्शन विकल्प आइकन टैब वर ला च्या ची চ্যাট বাটন এ তে এর પર ને ચેટ બટન ਤੇ ਨੂੰ ਚੈਟ ਬਟਨ ਉੱਤੇ "
    "ಮೇಲೆ ಚಾಟ್ ಬಟನ್ ചാറ്റ് ബട്ടൺ ചാറ്റിൽ ഇൽ ଉପରେ ଚାଟ୍ ବଟନ୍ କୁ மேல் சாட் பட்டன் ஐ மீது పై మీద చాట్ బటన్"
)


_AND = re.compile(r"\s+(?:and then|and|then|aur phir|aur|phir|fir|और फिर|और|फिर|आणि मग|आणि|અને|আর|এবং|மற்றும்|మరియు|ಮತ್ತು|ਅਤੇ|ତାପରେ|ଏବଂ|പിന്നെ)\s+", re.IGNORECASE)


def steps(said: str) -> list[str]:
    """ "Go back and open Calls" in its parts."""
    return [part for part in _AND.split(said.strip()) if part]


_SCROLL = re.compile(r"scroll|स्क्रॉल|স্ক্রল|ஸ்க்ரோல்|స్క్రోల్|ಸ್ಕ್ರಾಲ್|സ്ക്രോൾ|સ્ક્રોલ|ਸਕ੍ਰੋਲ|ସ୍କ୍ରୋଲ", re.IGNORECASE)
_UP = re.compile(r"\b(up|upar|oopar|uper)\b|ऊपर|उपर|वर|উপরে|மேலே|పైకి|ಮೇಲೆ|മുകളി|ઉપર|ਉੱਪਰ|ଉପର", re.IGNORECASE)
_FAR = re.compile(r"\b(until|till|tak|end|bottom|top|last|find)\b|तक|आखिर|आख़िर|अंत", re.IGNORECASE)
_BACK = {"go back", "back", "back jao", "wapas jao", "vapas jao", "peeche jao", "piche jao", "back karo", "wapas", "बैक जाओ", "वापस जाओ", "पीछे जाओ", "बैक करो", "back जाओ", "back करो", "वापस"}
_HOME = {"go home", "go to home screen", "go to the home screen", "home screen pe jao", "home screen par jao", "home screen kholo", "होम स्क्रीन पे जाओ", "होम स्क्रीन पर जाओ",
         "home screen पे जाओ", "home screen पर जाओ", "होम स्क्रीन खोलो"}


def movement(said: str) -> str:
    """scroll_down, scroll_up, back or home, if one such move is all they asked for."""
    words = _plain(said)
    bare = " ".join(w for w in words.split() if w not in {"please", "zara", "ज़रा", "जरा", "thoda", "थोड़ा", "aur", "और", "प्लीज़"})
    if bare in {_plain(b) for b in _BACK}:
        return "back"
    if bare in {_plain(h) for h in _HOME}:
        return "home"
    if _SCROLL.search(words) and len(words.split()) <= 5 and not _FAR.search(words) and len(steps(said)) < 2:
        return "scroll_up" if _UP.search(words) else "scroll_down"
    return ""


def pressed(said: str) -> list[str]:
    """What to press, if pressing one thing is all they asked for. The fullest reading first: "Family chat", then "Family"."""
    words = _plain(said).split()
    while words and words[0] in _HELPERS:
        words.pop(0)
    while words and words[-1] in _HELPERS:
        words.pop()
    if len(words) < 2:
        return []
    if words[-1] in _PRESS:
        words = words[:-1]
    elif words[0] in _PRESS:
        words = words[1:]
        while words and words[0] in _HELPERS | {"on", "the"}:
            words.pop(0)
    else:
        return []
    names = [" ".join(words)] if words else []
    while words and (words[-1] in _AFTER or words[0] in {"the", "this", "इस", "उस"}):
        words = words[:-1] if words[-1] in _AFTER else words[1:]
        if words:
            names.append(" ".join(words))
    return names
